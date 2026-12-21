package com.carrental;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.carrental.modules.ai.AiRequestDeadline;
import com.carrental.modules.ai.routing.OsrmRoutingClient;
import com.carrental.modules.ai.routing.OsrmRoutingClient.Point;
import com.carrental.modules.ai.routing.OsrmRoutingClient.Status;
import com.carrental.modules.booking.service.RentalTerms;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** TS8 (B3 + A4): trip route suggestions between branches, places along the route, chosen stops and the Google Maps link. */
@SpringBootTest(properties = {
    "app.seed-enabled=true",
    "app.seed-password=TripRouteTestOnly123!",
    "app.jwt-secret=trip-route-http-test-secret-at-least-32-bytes",
    "app.ai-criteria-provider=none",
    "app.ai-routing-enabled=true",
    "spring.jpa.properties.hibernate.jdbc.time_zone=UTC"
})
@AutoConfigureMockMvc
class TripRouteHttpTest {
    private static final String SUGGEST = "/api/v1/ai/trip-routes/suggest";
    // Đà Nẵng-like and Huế-like test points; a straight test line runs between them.
    private static final Point DN = new Point(16.0544, 108.2022), HUE = new Point(16.4637, 107.5909);

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @MockBean OsrmRoutingClient osrm;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        String url = System.getenv("KDRIVE_TEST_DB_URL");
        if (url != null && !url.isBlank()) {
            CancelBoundaryTest.verifySafeIsolatedDatabase(url, System.getenv("KDRIVE_TEST_REQUIRED_SCHEMA_PREFIX"),
                System.getenv("KDRIVE_TEST_FIXTURE_MARKER_TOKEN"), System.getenv("KDRIVE_TEST_DB_USER"), System.getenv("KDRIVE_TEST_DB_PASSWORD"));
            registry.add("spring.datasource.username", () -> System.getenv("KDRIVE_TEST_DB_USER"));
            registry.add("spring.datasource.password", () -> System.getenv("KDRIVE_TEST_DB_PASSWORD"));
        }
        registry.add("spring.datasource.url", () -> url == null || url.isBlank()
            ? "jdbc:h2:mem:triproute;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1" : url);
    }

    // Logins are rate limited per client, so each account signs in once for the whole class.
    static String user, admin, staff, other;
    String near1, near2, far, inactive, loopNear;
    final Map<String, Point> placed = new HashMap<>();

    @BeforeEach
    void setUp() throws Exception {
        if (user == null) user = token("user@example.test");
        if (admin == null) admin = token("admin@example.test");
        if (staff == null) staff = token("staff.dn@example.test");
        if (jdbc.queryForObject("select count(*) from users where id='trip-other'", Integer.class) == 0)
            jdbc.update("insert into users(id,email,password_hash,full_name,role,status,token_version,version,email_verification_required) "
                + "select 'trip-other','trip-other@example.test',password_hash,'Khách khác','USER','ACTIVE',0,0,false from users where id='demo-user'");
        if (other == null) other = token("trip-other@example.test");
        locate("dn", DN.latitude(), DN.longitude());
        locate("hn", HUE.latitude(), HUE.longitude());
        jdbc.update("delete from locations where id like 'trip-%'");
        jdbc.update("delete from location_categories where id='trip-cat'");
        jdbc.update("insert into location_categories(id,name) values('trip-cat','Tham quan lộ trình')");
        String suffix = Long.toString(System.nanoTime());
        near1 = place("trip-near1-" + suffix, "Điểm gần đầu tuyến", 16.1572, 108.0485, "ACTIVE");   // ~25% along, on the line
        near2 = place("trip-near2-" + suffix, "Điểm gần cuối tuyến", 16.3800, 107.7350, "ACTIVE");  // ~75% along, ~1.6 km off
        far = place("trip-far-" + suffix, "Điểm xa tuyến", 16.1000, 107.7000, "ACTIVE");          // ~30 km off
        inactive = place("trip-off-" + suffix, "Điểm tạm ngưng", 16.2590, 107.8965, "INACTIVE");   // on the line but not active
        loopNear = place("trip-loop-" + suffix, "Điểm gần chi nhánh", 16.0544, 108.2900, "ACTIVE"); // ~9.4 km behind DN, off the corridor
        // Closed every Saturday; 2026-12-19 is a Saturday.
        jdbc.update("update locations set visit_metadata=? where id=?", """
            {"timezone":"Asia/Ho_Chi_Minh","weekly":{"SATURDAY":{"state":"CLOSED","intervals":[]}},"exceptions":{},
             "estimatedVisitMinutes":60,"evidence":{"url":"https://example.test/hours","verifiedAt":"2026-11-01T00:00:00Z"}}""", near1);
        stubRouting(Status.VERIFIED);
    }

    /** Main route DN→HUE 100 km; detours: near1 +2 km/+200 s, near2 unreachable, anything else +5 km; loops 6 km. */
    void stubRouting(Status main) {
        when(osrm.routeWithPath(anyList(), any(AiRequestDeadline.class))).thenAnswer(call -> {
            List<Point> points = call.getArgument(0);
            if (points.size() == 2 && main != Status.VERIFIED)
                return new OsrmRoutingClient.Traced(new OsrmRoutingClient.Estimate(main, null, null, "© OpenStreetMap contributors"), List.of());
            var line = new ArrayList<Point>(points);
            double meters = 100000 + 1000.0 * (points.size() - 2);
            if (points.get(0).equals(points.get(points.size() - 1))) meters = 6000.0 * (points.size() - 2);
            return new OsrmRoutingClient.Traced(new OsrmRoutingClient.Estimate(Status.VERIFIED, meters, meters / 14, "© OpenStreetMap contributors; OSRM driving estimate"), line);
        });
        when(osrm.route(anyList(), any(AiRequestDeadline.class))).thenAnswer(call -> {
            List<Point> points = call.getArgument(0);
            Point via = points.get(1);
            if (points.get(0).equals(points.get(2)))
                return new OsrmRoutingClient.Estimate(Status.VERIFIED, 6000.0, 600.0, "© OpenStreetMap contributors; OSRM driving estimate");
            if (via.equals(placed.get(near2))) return new OsrmRoutingClient.Estimate(Status.NO_ROUTE, null, null, "© OpenStreetMap contributors");
            double extra = via.equals(placed.get(near1)) ? 2000 : 5000;
            return new OsrmRoutingClient.Estimate(Status.VERIFIED, 100000 + extra, 100000 / 14.0 + extra / 10, "© OpenStreetMap contributors; OSRM driving estimate");
        });
    }

    @Test
    void oneWayListsOnlyActivePlacesInsideTheCorridorInRouteOrderWithDetourAndHours() throws Exception {
        var plan = ok(suggest(user, manual("dn", "hn", null)));
        assertEquals("ONE_WAY", plan.path("mode").asText());
        assertEquals("VERIFIED", plan.path("status").asText());
        assertEquals(100000, plan.path("mainDistanceMeters").asDouble(), 0.001);
        assertEquals(List.of(near1, near2), ids(plan.path("candidates")), "far and inactive places are left out; order follows the route");
        var first = plan.path("candidates").get(0);
        assertEquals("VERIFIED", first.path("detourStatus").asText());
        assertEquals(2000, first.path("detourMeters").asDouble(), 0.001);
        assertEquals(200, first.path("detourSeconds").asDouble(), 0.01);
        assertEquals("CLOSED", first.path("hoursOnDate").path("state").asText(), "closed on the trip date is shown");
        assertTrue(first.path("alongRouteKm").asDouble() < plan.path("candidates").get(1).path("alongRouteKm").asDouble());
        var second = plan.path("candidates").get(1);
        assertEquals("NO_ROUTE", second.path("detourStatus").asText());
        assertTrue(second.path("detourMeters").isNull(), "no detour is guessed");
        assertTrue(second.path("offRouteKm").asDouble() <= 5);
        String url = plan.path("googleMapsUrl").asText();
        assertTrue(url.startsWith("https://www.google.com/maps/dir/?api=1&travelmode=driving"), url);
        assertEquals("16.0544000,108.2022000", param(url, "origin"));
        assertEquals("16.4637000,107.5909000", param(url, "destination"));
        assertNull(param(url, "waypoints"));
        assertEquals(2, plan.path("path").size(), "the drawn line is the routed geometry as returned by the routing stub");
    }

    @Test
    void chosenStopsAreRoutedInRouteOrderAndLinkedAsWaypoints() throws Exception {
        var body = manual("dn", "hn", List.of(near2, near1));
        var plan = ok(suggest(user, body));
        assertEquals(List.of(near1, near2), texts(plan.path("stopIds")), "stops follow the route, not the click order");
        assertEquals(102000, plan.path("distanceMeters").asDouble(), 0.001);
        assertEquals(4, plan.path("path").size());
        String url = plan.path("googleMapsUrl").asText();
        assertTrue(url.contains("&waypoints=16.1572000%2C108.0485000%7C16.3800000%2C107.7350000"), url);
        assertEquals("16.1572000,108.0485000|16.3800000,107.7350000", param(url, "waypoints"));
    }

    @Test
    void stopsOutsideTheSuggestionsDuplicatesOrTooManyAreRefused() throws Exception {
        assertEquals(400, suggest(user, manual("dn", "hn", List.of(far))).getStatus(), "a place off the corridor cannot be added");
        assertEquals(400, suggest(user, manual("dn", "hn", List.of(inactive))).getStatus());
        assertEquals(400, suggest(user, manual("dn", "hn", List.of(near1, near1))).getStatus());
        assertEquals(400, suggest(user, manual("dn", "hn", List.of("a", "b", "c", "d", "e", "f", "g"))).getStatus());
        var missing = new LinkedHashMap<String, Object>(); missing.put("pickupBranchId", "dn"); missing.put("returnBranchId", "hn");
        assertEquals(400, suggest(user, missing).getStatus(), "a date is required without a booking");
    }

    @Test
    void routingFailureReturnsItsStatusWithoutInventingARoute() throws Exception {
        stubRouting(Status.UNAVAILABLE);
        var plan = ok(suggest(user, manual("dn", "hn", null)));
        assertEquals("UNAVAILABLE", plan.path("status").asText());
        assertEquals(0, plan.path("candidates").size());
        assertEquals(0, plan.path("path").size());
        assertTrue(plan.path("googleMapsUrl").isNull());
        assertTrue(plan.path("distanceMeters").isNull());
        stubRouting(Status.NO_ROUTE);
        var none = ok(suggest(user, manual("dn", "hn", null)));
        assertEquals("NO_ROUTE", none.path("status").asText());
        assertTrue(none.path("note").asText().contains("không ước lượng thay"));
    }

    @Test
    void sameBranchTripSuggestsNearbyRoundTrips() throws Exception {
        var plan = ok(suggest(user, manual("dn", "dn", null)));
        assertEquals("LOOP", plan.path("mode").asText());
        assertEquals(List.of(loopNear), ids(plan.path("candidates")), "only places within 15 km of the branch (near1 is ~20 km away)");
        assertEquals(6000, plan.path("candidates").get(0).path("detourMeters").asDouble(), 0.001);
        assertTrue(plan.path("googleMapsUrl").isNull(), "no link without a stop on a round trip");
        var withStop = ok(suggest(user, manual("dn", "dn", List.of(loopNear))));
        String url = withStop.path("googleMapsUrl").asText();
        assertEquals(param(url, "origin"), param(url, "destination"));
        assertEquals("16.0544000,108.2900000", param(url, "waypoints"));
    }

    @Test
    void bookingModeUsesTheOwnBookingOnly() throws Exception {
        String mine = booking("trip-own-" + System.nanoTime(), "demo-user");
        var body = new LinkedHashMap<String, Object>(); body.put("bookingId", mine);
        var plan = ok(suggest(user, body));
        assertEquals("dn", plan.path("pickup").path("branchId").asText());
        assertEquals("hn", plan.path("destination").path("branchId").asText());
        assertEquals("2026-12-20", plan.path("date").asText());
        assertEquals(404, suggest(other, body).getStatus(), "another customer's booking is not revealed");
        body.put("pickupBranchId", "dn");
        assertEquals(400, suggest(user, body).getStatus(), "booking and branch inputs are not mixed");
    }

    @Test
    void branchWithoutCoordinatesOrInactiveIsExplained() throws Exception {
        locate("hn", null, null);
        var r = suggest(user, manual("dn", "hn", null));
        assertEquals(409, r.getStatus());
        assertTrue(r.getContentAsString(StandardCharsets.UTF_8).contains("chưa có tọa độ"));
        locate("hn", HUE.latitude(), HUE.longitude());
        jdbc.update("update branches set status='INACTIVE' where id='hn'");
        try { assertEquals(409, suggest(user, manual("dn", "hn", null)).getStatus()); }
        finally { jdbc.update("update branches set status='ACTIVE' where id='hn'"); }
    }

    @Test
    void onlyCustomersMayAskAndOnlyAdminsMayLocateBranches() throws Exception {
        assertEquals(401, mvc.perform(post(SUGGEST).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(manual("dn", "hn", null))))
            .andReturn().getResponse().getStatus());
        assertEquals(403, suggest(staff, manual("dn", "hn", null)).getStatus());
        assertEquals(403, suggest(admin, manual("dn", "hn", null)).getStatus());
        long version = version("dn");
        assertEquals(403, send(put("/api/v1/admin/branches/dn/coordinates"), user, Map.of("latitude", 16.0, "longitude", 108.0, "expectedVersion", version)).getStatus());
        assertEquals(400, send(put("/api/v1/admin/branches/dn/coordinates"), admin, Map.of("latitude", 16.0, "expectedVersion", version)).getStatus(), "both or neither");
        assertEquals(400, send(put("/api/v1/admin/branches/dn/coordinates"), admin, Map.of("latitude", 91, "longitude", 108.0, "expectedVersion", version)).getStatus());
        assertEquals(409, send(put("/api/v1/admin/branches/dn/coordinates"), admin, Map.of("latitude", 16.0, "longitude", 108.0, "expectedVersion", version + 5)).getStatus());
        var list = json.readTree(send(get("/api/v1/admin/branch-coordinates"), admin, null).getContentAsString(StandardCharsets.UTF_8));
        boolean found = false;
        for (var b : list) if ("dn".equals(b.path("branchId").asText())) { found = true; assertEquals(16.0544, b.path("latitude").asDouble(), 1e-7); }
        assertTrue(found);
        assertEquals(403, send(get("/api/v1/admin/branch-coordinates"), user, null).getStatus());
        assertEquals(16.0544, jdbc.queryForObject("select latitude from branches where id='dn'", Double.class), 1e-7, "refused writes change nothing");
    }

    // ------------------------------------------------------------------ RT-TRIPMAP: weekly hours, arrival time, timetable

    /** Like stubRouting, but every leg takes {@code legSeconds} and near2 is reachable; legs are returned per segment. */
    void stubLegs(double legSeconds) {
        when(osrm.routeWithPath(anyList(), any(AiRequestDeadline.class))).thenAnswer(call -> {
            List<Point> points = call.getArgument(0);
            var legs = new ArrayList<OsrmRoutingClient.Leg>();
            for (int i = 0; i + 1 < points.size(); i++) legs.add(new OsrmRoutingClient.Leg(1000, legSeconds));
            double meters = 100000 + 1000.0 * (points.size() - 2);
            return new OsrmRoutingClient.Traced(new OsrmRoutingClient.Estimate(Status.VERIFIED, meters, legSeconds * legs.size(),
                "© OpenStreetMap contributors; OSRM driving estimate", legs), new ArrayList<>(points));
        });
        when(osrm.route(anyList(), any(AiRequestDeadline.class))).thenAnswer(call -> {
            List<Point> points = call.getArgument(0);
            var legs = List.of(new OsrmRoutingClient.Leg(1000, legSeconds), new OsrmRoutingClient.Leg(1000, legSeconds));
            return new OsrmRoutingClient.Estimate(Status.VERIFIED, 102000.0, 100000 / 14.0 + 200, "© OpenStreetMap contributors; OSRM driving estimate", legs);
        });
    }

    private static final String SATURDAY_SPLIT = """
        {"timezone":"Asia/Ho_Chi_Minh","weekly":{"SATURDAY":{"state":"INTERVALS","intervals":[{"start":"07:00","end":"11:30","nextDay":false},
         {"start":"13:30","end":"17:00","nextDay":false}]},"SUNDAY":{"state":"CLOSED","intervals":[]}},"exceptions":{},
         "durationMinutes":60,"hoursEvidence":{"url":"https://example.test/hours","verifiedAt":"2026-11-01T00:00:00Z"},
         "durationEvidence":{"url":"https://example.test/duration","verifiedAt":"2026-11-01T00:00:00Z"}}""";

    private Map<String, Object> at(String time, List<String> stops) {
        var body = manual("dn", "hn", stops); body.put("departureTime", time); return body;
    }

    private static JsonNode candidate(JsonNode plan, String id) {
        for (var c : plan.path("candidates")) if (id.equals(c.path("locationId").asText())) return c;
        throw new AssertionError("missing candidate " + id);
    }

    @Test
    void eachPlaceCarriesItsWeeklyHoursAndTheirSource() throws Exception {
        jdbc.update("update locations set visit_metadata=? where id=?", SATURDAY_SPLIT, near1);
        var c = candidate(ok(suggest(user, manual("dn", "hn", null))), near1);
        var week = c.path("weeklyHours");
        assertEquals(List.of("MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY", "SATURDAY", "SUNDAY"), fieldNames(week), "Monday to Sunday, in order");
        assertEquals("UNKNOWN", week.path("MONDAY").path("state").asText(), "a day without facts stays unverified");
        assertEquals("13:30", week.path("SATURDAY").path("intervals").get(1).path("start").asText());
        assertEquals("CLOSED", week.path("SUNDAY").path("state").asText(), "weekend hours are part of the week");
        assertEquals("https://example.test/hours", c.path("hoursEvidence").path("url").asText());
        assertEquals(60, c.path("visitMinutes").asInt());
        assertTrue(c.path("arrival").isNull(), "no arrival time without a departure time");
        var plain = candidate(ok(suggest(user, manual("dn", "hn", null))), near2);
        assertTrue(plain.path("weeklyHours").isNull() && plain.path("hoursEvidence").isNull(), "a place without facts gets no invented week");
    }

    @Test
    void arrivalStraightFromThePickupBranchIsCheckedAgainstTheHours() throws Exception {
        jdbc.update("update locations set visit_metadata=? where id=?", SATURDAY_SPLIT, near1);
        stubLegs(3600); // one hour from the pickup branch to each place
        var morning = ok(suggest(user, at("06:30", null)));
        assertEquals("06:30", morning.path("departure").path("time").asText());
        var a = candidate(morning, near1).path("arrival");
        assertEquals("07:30", a.path("time").asText());
        assertEquals("2026-12-19", a.path("date").asText());
        assertEquals("OPEN", a.path("availability").asText());
        var lunch = candidate(ok(suggest(user, at("11:00", null))), near1).path("arrival");
        assertEquals("OPENS_LATER", lunch.path("availability").asText());
        assertEquals("13:30", lunch.path("opensAt").asText(), "the afternoon opening is given, the customer is not told it is open");
        assertEquals("CLOSED", candidate(ok(suggest(user, at("16:30", null))), near1).path("arrival").path("availability").asText());
        assertEquals("UNKNOWN", candidate(morning, near2).path("arrival").path("availability").asText(), "no facts → unverified, never open");
        assertEquals("07:30", morning.path("destinationArrival").path("time").asText(), "without stops: straight to the return branch");
        assertEquals(400, suggest(user, at("25:00", null)).getStatus());
        assertEquals(400, suggest(user, at("7:5", null)).getStatus());
    }

    @Test
    void lateDeparturesArriveTheNextDayAndUseTheOvernightHours() throws Exception {
        jdbc.update("update locations set visit_metadata=? where id=?", """
            {"timezone":"Asia/Ho_Chi_Minh","weekly":{"SATURDAY":{"state":"INTERVALS","intervals":[{"start":"18:00","end":"02:00","nextDay":true}]},
             "SUNDAY":{"state":"CLOSED","intervals":[]}},"exceptions":{},"durationMinutes":null,
             "hoursEvidence":{"url":"https://example.test/night","verifiedAt":"2026-11-01T00:00:00Z"},"durationEvidence":null}""", near1);
        stubLegs(3600);
        var a = candidate(ok(suggest(user, at("23:30", null))), near1).path("arrival");
        assertEquals("2026-12-20", a.path("date").asText(), "arrival crosses midnight");
        assertEquals("00:30", a.path("time").asText());
        assertEquals("OPEN", a.path("availability").asText(), "Saturday's night opening covers early Sunday");
    }

    @Test
    void chosenStopsGetATimetableThatStopsWhereAVisitTimeIsMissing() throws Exception {
        jdbc.update("update locations set visit_metadata=? where id=?", SATURDAY_SPLIT, near1);
        stubLegs(1800); // half an hour per leg
        var plan = ok(suggest(user, at("08:00", List.of(near2, near1))));
        var stops = plan.path("schedule");
        assertEquals(2, stops.size());
        assertEquals(near1, stops.get(0).path("locationId").asText(), "route order");
        assertEquals("08:30", stops.get(0).path("arrival").path("time").asText());
        assertEquals("OPEN", stops.get(0).path("arrival").path("availability").asText());
        assertEquals("09:30", stops.get(0).path("leave").path("time").asText(), "60 curated minutes of visit");
        assertEquals("10:00", stops.get(1).path("arrival").path("time").asText());
        assertTrue(stops.get(1).path("leave").isNull(), "no visit time → no leave time is guessed");
        assertTrue(plan.path("destinationArrival").isNull());
        assertTrue(plan.path("scheduleNote").asText().contains("Điểm gần cuối tuyến"), plan.path("scheduleNote").asText());

        jdbc.update("update locations set visit_metadata=? where id=?", SATURDAY_SPLIT.replace("\"durationMinutes\":60", "\"durationMinutes\":30"), near2);
        var full = ok(suggest(user, at("08:00", List.of(near1, near2))));
        assertEquals("10:30", full.path("schedule").get(1).path("leave").path("time").asText());
        assertEquals("11:00", full.path("destinationArrival").path("time").asText(), "last leg to the return branch");
        assertTrue(full.path("scheduleNote").isNull());

        var noTime = ok(suggest(user, manual("dn", "hn", List.of(near1))));
        assertEquals(0, noTime.path("schedule").size());
        assertTrue(noTime.path("scheduleNote").asText().contains("giờ khởi hành"));
    }

    @Test
    void missingFirstVisitTimeLeavesAllLaterScheduleTimesUnknown() throws Exception {
        var firstMetadata = json.readTree(SATURDAY_SPLIT);
        ((com.fasterxml.jackson.databind.node.ObjectNode) firstMetadata).putNull("durationMinutes").putNull("durationEvidence");
        jdbc.update("update locations set visit_metadata=? where id=?", json.writeValueAsString(firstMetadata), near1);
        jdbc.update("update locations set visit_metadata=? where id=?",
            SATURDAY_SPLIT.replace("\"durationMinutes\":60", "\"durationMinutes\":30"), near2);
        stubLegs(1800);

        var plan = ok(suggest(user, at("08:00", List.of(near1, near2))));
        var stops = plan.path("schedule");
        assertEquals(List.of(near1, near2), ids(stops), "schedule follows route order");
        assertEquals("08:30", stops.get(0).path("arrival").path("time").asText());
        assertEquals("OPEN", stops.get(0).path("arrival").path("availability").asText());
        assertTrue(stops.get(0).path("leave").isNull(), "missing visit duration leaves departure unknown");
        assertTrue(stops.get(0).path("visitMinutes").isNull());
        assertEquals(30, candidate(plan, near2).path("visitMinutes").asInt());
        assertEquals(30, stops.get(1).path("visitMinutes").asInt(), "known duration remains available");
        assertTrue(stops.get(1).path("arrival").isNull(), "the previous stop has no known departure time");
        assertTrue(stops.get(1).path("leave").isNull(), "a known duration cannot recover an unknown arrival");
        assertTrue(plan.path("destinationArrival").isNull());
        assertTrue(plan.path("scheduleNote").asText().contains("Điểm gần đầu tuyến"), plan.path("scheduleNote").asText());
    }

    @Test
    void bookingModeUsesTheBookedDateAndOnlyADepartureTimeTheCustomerGives() throws Exception {
        stubLegs(600);
        String mine = booking("trip-time-" + System.nanoTime(), "demo-user");
        var body = new LinkedHashMap<String, Object>(); body.put("bookingId", mine);
        var plain = ok(suggest(user, body));
        assertTrue(plain.path("departure").isNull(), "a booking keeps a pickup date, not a clock time: none is assumed");
        assertTrue(plain.path("candidates").get(0).path("arrival").isNull());
        body.put("departureTime", "07:00");
        var plan = ok(suggest(user, body));
        assertEquals("2026-12-20", plan.path("departure").path("date").asText(), "the booked pickup date");
        assertEquals("07:00", plan.path("departure").path("time").asText());
        assertEquals("07:10", plan.path("candidates").get(0).path("arrival").path("time").asText());
        body.put("departureTime", "7h");
        assertEquals(400, suggest(user, body).getStatus());
    }

    // ------------------------------------------------------------------ helpers
    private Map<String, Object> manual(String pickup, String ret, List<String> stops) {
        var body = new LinkedHashMap<String, Object>();
        body.put("pickupBranchId", pickup); body.put("returnBranchId", ret); body.put("date", "2026-12-19");
        if (stops != null) body.put("stopIds", stops);
        return body;
    }
    private String place(String id, String name, double lat, double lon, String status) {
        jdbc.update("insert into locations(id,category_id,name,latitude,longitude,status) values(?,?,?,?,?,?)", id, "trip-cat", name, lat, lon, status);
        placed.put(id, new Point(lat, lon));
        return id;
    }
    private String booking(String id, String owner) {
        Instant start = Instant.parse("2026-12-20T03:00:00Z"), end = Instant.parse("2026-12-22T03:00:00Z");
        jdbc.update("insert into bookings(id,user_id,vehicle_id,customer_name,vehicle_name,pickup_branch_id,return_branch_id,pickup_name,return_name,"
            + "start_at,end_at,expires_at,daily_price,rental_days,rental_total,one_way_fee,total,status,policy_version,created_at,version) "
            + "values(?,?,'v1','Khách','Toyota Vios','dn','hn','Đà Nẵng','Huế',?,?,?,650000,2,1300000,1500000,2800000,'CONFIRMED',?,?,0)",
            id, owner, Timestamp.from(start), Timestamp.from(end), Timestamp.from(start), RentalTerms.CALENDAR_POLICY, Timestamp.from(Instant.parse("2026-12-01T03:00:00Z")));
        return id;
    }
    private void locate(String branch, Double lat, Double lon) throws Exception {
        var body = new HashMap<String, Object>(); body.put("latitude", lat); body.put("longitude", lon); body.put("expectedVersion", version(branch));
        var r = send(put("/api/v1/admin/branches/" + branch + "/coordinates"), admin, body);
        assertEquals(200, r.getStatus(), r.getContentAsString(StandardCharsets.UTF_8));
    }
    private long version(String branch) { return jdbc.queryForObject("select version from branches where id=?", Long.class, branch); }
    private MockHttpServletResponse suggest(String token, Map<String, Object> body) throws Exception { return send(post(SUGGEST), token, body); }
    private MockHttpServletResponse send(MockHttpServletRequestBuilder request, String token, Object body) throws Exception {
        request.header("Authorization", "Bearer " + token);
        if (body != null) request.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
        return mvc.perform(request).andReturn().getResponse();
    }
    private JsonNode ok(MockHttpServletResponse r) throws Exception {
        String text = r.getContentAsString(StandardCharsets.UTF_8);
        assertEquals(200, r.getStatus(), text);
        return json.readTree(text);
    }
    private String token(String email) throws Exception {
        var r = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("email", email, "password", "TripRouteTestOnly123!")))).andReturn().getResponse();
        assertEquals(200, r.getStatus(), r.getContentAsString(StandardCharsets.UTF_8));
        return json.readTree(r.getContentAsString()).path("token").asText();
    }
    private static List<String> ids(JsonNode candidates) { var out = new ArrayList<String>(); candidates.forEach(c -> out.add(c.path("locationId").asText())); return out; }
    private static List<String> fieldNames(JsonNode node) { var out = new ArrayList<String>(); node.fieldNames().forEachRemaining(out::add); return out; }
    private static List<String> texts(JsonNode array) { var out = new ArrayList<String>(); array.forEach(c -> out.add(c.asText())); return out; }
    private static String param(String url, String name) {
        for (String part : url.substring(url.indexOf('?') + 1).split("&")) {
            int eq = part.indexOf('=');
            if (part.substring(0, eq).equals(name)) return URLDecoder.decode(part.substring(eq + 1), StandardCharsets.UTF_8);
        }
        return null;
    }

    // P7b: the chat lists catalog places along a branch-to-branch route, without the model and without the allowance.
    private JsonNode chat(String message) throws Exception {
        return ok(send(post("/api/v1/ai/chat"), user, Map.of("message", message)));
    }

    @Test
    void chatListsVerifiedPlacesAlongTheRouteWithTheApprovedEntryAndNoAllowance() throws Exception {
        var answer = chat("Từ Đà Nẵng · mẫu đến Hà Nội · mẫu có chỗ nào tham quan ghé được không?");
        assertEquals("ANSWER", answer.path("intent").asText());
        assertEquals(List.of("K-D07"), answer.path("citations").findValuesAsText("id"));
        var places = answer.path("routePlaces");
        assertEquals("VERIFIED", places.path("status").asText());
        assertEquals("dn", places.path("pickupBranchId").asText());
        assertEquals("hn", places.path("returnBranchId").asText());
        assertEquals(List.of(near1), ids(places.path("places")), "near2 has no verified detour; far, inactive and off-corridor places stay out");
        assertEquals(2.0, places.path("places").get(0).path("detourKm").asDouble(), 0.001);
        String reply = answer.path("reply").asText();
        assertTrue(reply.contains("1. Điểm gần đầu tuyến (Tham quan lộ trình) — đi vòng thêm khoảng 2 km"), reply);
        assertFalse(reply.contains("Điểm gần cuối tuyến") || reply.contains("Điểm xa tuyến") || reply.contains("nổi bật"), reply);
        assertEquals(0, answer.path("quota").path("used").asInt(), "answered without the model: no allowance used");
    }

    @Test
    void chatSaysWhenTheRouteCannotBeComputedAndKeepsTheGuideOtherwise() throws Exception {
        stubRouting(Status.NO_ROUTE);
        var none = chat("từ Đà Nẵng · mẫu tới Hà Nội · mẫu có điểm tham quan nào không");
        assertEquals("NO_ROUTE", none.path("routePlaces").path("status").asText());
        assertEquals(0, none.path("routePlaces").path("places").size());
        assertTrue(none.path("reply").asText().startsWith("Bản đồ định tuyến không tìm được đường lái xe"), none.path("reply").asText());
        stubRouting(Status.UNAVAILABLE);
        var down = chat("từ Đà Nẵng · mẫu đến Hà Nội · mẫu có điểm tham quan nào không");
        assertEquals("UNAVAILABLE", down.path("routePlaces").path("status").asText());
        assertTrue(down.path("reply").asText().startsWith("Dịch vụ định tuyến chưa phản hồi lúc này"), down.path("reply").asText());
        stubRouting(Status.VERIFIED);
        for (String guide : List.of("từ Đà Nẵng · mẫu đến Đà Nẵng · mẫu có điểm tham quan nào không",
                "từ chi nhánh này đến chi nhánh kia có điểm tham quan nào không")) {
            var answer = chat(guide);
            assertTrue(answer.path("routePlaces").isNull() || answer.path("routePlaces").isMissingNode(), guide);
            assertTrue(answer.path("reply").asText().contains("Lộ trình chuyến đi"), guide);
        }
    }

    // NEWFEATURES F1: a route-places question during a search keeps the search and still carries the places and link.
    @Test
    void routePlacesDuringASearchKeepBothTheSearchAndThePlaces() throws Exception {
        var criteria = new java.util.LinkedHashMap<String, Object>();
        criteria.put("pickupDate", "2027-01-10"); criteria.put("returnDate", "2027-01-12");
        criteria.put("pickupBranchId", "dn"); criteria.put("returnBranchId", "dn");
        var answer = ok(send(post("/api/v1/ai/chat"), user, Map.of("message",
            "Từ Đà Nẵng · mẫu đến Hà Nội · mẫu có chỗ nào tham quan ghé được không?", "criteria", criteria)));
        assertEquals("VERIFIED", answer.path("routePlaces").path("status").asText(), answer.toString());
        assertEquals(List.of(near1), ids(answer.path("routePlaces").path("places")));
        assertEquals("2027-01-10", answer.path("criteria").path("pickupDate").asText(), "the search stays: " + answer.path("criteria"));
        assertEquals("dn", answer.path("criteria").path("pickupBranchId").asText());
        assertEquals(0, answer.path("quota").path("used").asInt());
    }

    // NEWFEATURES F2: places near the road whose detours all fail are not reported as an empty catalog.
    @Test
    void placesNearTheRoadWithNoVerifiedDetourAreReportedAsUnavailable() throws Exception {
        when(osrm.route(anyList(), any(AiRequestDeadline.class)))
            .thenReturn(new OsrmRoutingClient.Estimate(Status.UNAVAILABLE, null, null, "© OpenStreetMap contributors"));
        var answer = chat("Từ Đà Nẵng · mẫu đến Hà Nội · mẫu có chỗ nào tham quan ghé được không?");
        assertEquals("UNAVAILABLE", answer.path("routePlaces").path("status").asText(), answer.toString());
        assertEquals(0, answer.path("routePlaces").path("places").size());
        String reply = answer.path("reply").asText();
        assertTrue(reply.startsWith("Dịch vụ định tuyến chưa phản hồi lúc này"), reply);
        assertFalse(reply.contains("chưa có điểm tham quan"), reply);
    }
}
