package com.carrental;

import com.carrental.modules.booking.service.BookingService;
import com.carrental.modules.operation.service.RentalWorkflow;
import com.carrental.modules.user.service.AccountService;
import com.carrental.modules.user.service.LicenseService;
import com.carrental.security.Actor;
import com.carrental.security.TokenService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/** NV3 (21/12/2026): condition photos before booking, at handover (customer answers the set) and at return. */
@SpringBootTest(properties = {"app.jwt-secret=condition-photo-test-secret-at-least-32-bytes-long", "app.seed-enabled=true",
    "app.seed-password=ConditionPhotoTestOnly123!", "app.deposit-enabled=false", "app.payment-reconcile-ms=86400000",
    "app.contract-acceptance-enabled=false", "app.condition-photos-required=true",
    "spring.jpa.properties.hibernate.type.preferred_instant_jdbc_type=TIMESTAMP"})
@AutoConfigureMockMvc
@Import(ConditionPhotoHttpTest.TimeConfig.class)
class ConditionPhotoHttpTest {
    static final Path LICENSES, PHOTOS;
    static {
        try { LICENSES = Files.createTempDirectory("condition-test-licenses-"); PHOTOS = Files.createTempDirectory("condition-test-photos-"); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }
    static final List<String> PARTS = List.of("front", "back", "left", "right", "interior", "dashboard");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry r) {
        String url = System.getenv("KDRIVE_TEST_DB_URL");
        if (url != null) CancelBoundaryTest.verifySafeIsolatedDatabase(url, System.getenv("KDRIVE_TEST_REQUIRED_SCHEMA_PREFIX"),
            System.getenv("KDRIVE_TEST_FIXTURE_MARKER_TOKEN"), System.getenv("KDRIVE_TEST_DB_USER"), System.getenv("KDRIVE_TEST_DB_PASSWORD"));
        r.add("spring.datasource.url", () -> url == null ? "jdbc:h2:mem:conditionphotos;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1" : url);
        r.add("spring.datasource.username", () -> url == null ? "sa" : System.getenv("KDRIVE_TEST_DB_USER"));
        r.add("spring.datasource.password", () -> url == null ? "" : System.getenv("KDRIVE_TEST_DB_PASSWORD"));
        r.add("app.license-photo-directory", LICENSES::toString);
        r.add("app.condition-photo-directory", PHOTOS::toString);
    }

    static class FixtureClock extends Clock {
        Instant value = Instant.parse("2026-10-23T03:00:00Z");
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId z) { return this; }
        public Instant instant() { return value; }
    }
    @TestConfiguration
    static class TimeConfig { @Bean @Primary FixtureClock conditionPhotoClock() { return new FixtureClock(); } }

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired FixtureClock clock;
    @Autowired LicenseService licenses;
    @Autowired BookingService bookings;
    @Autowired RentalWorkflow rental;
    @Autowired TokenService tokens;
    @Autowired AccountService accounts;
    final ObjectMapper json = new ObjectMapper();
    final Actor user = new Actor("demo-user", "USER", "Synthetic");
    final Actor staff = new Actor("demo-staff-dn", "STAFF", "Synthetic");
    JsonNode body;
    int seed;

    @BeforeEach
    void setup() {
        CancelBoundaryTest.verifySafeIsolatedDatabase(jdbc);
        for (String t : List.of("payment_events", "payment_refunds", "payment_transactions", "reviews", "incident_events", "incident_cases",
            "vehicle_handover_records", "invoice_items", "invoices", "contracts", "booking_status_history", "bookings"))
            jdbc.update("delete from " + t);
        jdbc.update("update vehicles set current_branch_id='dn',status='ACTIVE',condition_photos=null where id='v1'");
        clock.value = Instant.parse("2026-10-23T03:00:00Z");
        var old = licenses.mine(user);
        licenses.save(user, new LicenseService.View(null, "SYNTHETIC-CONDITION-NOT-REAL", "VN_2025", "B", LocalDate.of(2035, 12, 31), false,
            "PENDING", old == null ? 0 : old.version()));
        LicensePhotoFixture.approved(licenses, user);
    }

    // ---- helpers ----
    /** Distinct synthetic pixels per part (no real car), 2000x1000 so the server must scale it down. */
    MockMultipartFile photo(String part, int width, int height) throws Exception {
        var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        var g = image.createGraphics(); g.setColor(new Color((seed++ * 37 + part.hashCode()) & 0xFFFFFF)); g.fillRect(0, 0, width, height);
        g.setColor(Color.WHITE); g.fillRect(seed % 50, 10, 40, 40); g.dispose();
        var out = new ByteArrayOutputStream(); ImageIO.write(image, "png", out);
        return new MockMultipartFile(part, part + ".png", "image/png", out.toByteArray());
    }
    String bearer(String actorId) { return actorId == null ? null : "Bearer " + tokens.issue(accounts.require(actorId)); }
    int send(org.springframework.test.web.servlet.RequestBuilder request) throws Exception {
        MockHttpServletResponse r = mvc.perform(request).andReturn().getResponse();
        byte[] bytes = r.getContentAsByteArray();
        body = bytes.length == 0 || !String.valueOf(r.getContentType()).contains("json") ? null : json.readTree(bytes);
        return r.getStatus();
    }
    <T extends org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder> T as(T request, String actorId) {
        if (actorId != null) request.header("Authorization", bearer(actorId));
        return request;
    }
    int upload(String path, String actorId, String note, List<MockMultipartFile> files) throws Exception {
        MockMultipartHttpServletRequestBuilder request = multipart(path);
        files.forEach(request::file);
        if (note != null) request.param("note", note);
        return send(as(request, actorId));
    }
    List<MockMultipartFile> six() throws Exception {
        var files = new ArrayList<MockMultipartFile>();
        for (String p : PARTS) files.add(photo(p, 2000, 1000));
        return files;
    }
    long files() throws Exception { try (var s = Files.list(PHOTOS)) { return s.count(); } }
    BookingService.View confirmed() {
        var b = bookings.create(user, new BookingService.Input("v1", "dn", "dn", null, null, 1300000L, LocalDate.of(2026, 10, 26), LocalDate.of(2026, 10, 28)));
        rental.apply(staff, b.id(), new BookingService.Action("CONFIRMED", b.version(), null, null, false, false));
        return current(b.id());
    }
    BookingService.View current(String id) { return bookings.view(bookings.require(user, id)); }
    int action(String id, Map<String, Object> fields) throws Exception {
        var map = new HashMap<String, Object>(fields); map.put("version", current(id).version());
        return send(as(post("/api/v1/bookings/" + id + "/actions").contentType("application/json").content(json.writeValueAsString(map)), "demo-staff-dn"));
    }
    int handover(String id) throws Exception {
        return action(id, Map.of("next", "IN_PROGRESS", "condition", "Synthetic handover", "licenseChecked", true, "fuelLevel", 6, "odometerKm", 12000));
    }
    int giveBack(String id) throws Exception {
        return action(id, Map.of("next", "RETURNED", "condition", "Synthetic return", "fuelLevel", 5, "odometerKm", 12300));
    }
    int answer(String id, String actorId, Object revision, Object agreed, String note) throws Exception {
        var map = new HashMap<String, Object>(); map.put("revision", revision); map.put("agreed", agreed); map.put("note", note);
        return send(as(post("/api/v1/bookings/" + id + "/condition-response").contentType("application/json").content(json.writeValueAsString(map)), actorId));
    }
    JsonNode condition(String id, String actorId) throws Exception {
        assertEquals(200, send(as(get("/api/v1/bookings/" + id + "/condition"), actorId)));
        return body;
    }
    JsonNode vehicle(String actorId) throws Exception {
        assertEquals(200, send(as(get("/api/v1/vehicles/v1/condition"), actorId)));
        return body.path("current");
    }
    String status(String id) { return jdbc.queryForObject("select status from bookings where id=?", String.class, id); }
    int records(String id) { return jdbc.queryForObject("select count(*) from vehicle_handover_records where booking_id=?", Integer.class, id); }

    // ---- 3A ----
    @Test
    void staffOfTheCarsBranchPhotographsAnIdleCarAndOnlySignedInUsersSeeIt() throws Exception {
        assertEquals(401, send(get("/api/v1/vehicles/v1/condition")), "a guest cannot see condition photos");
        assertEquals(200, send(get("/api/v1/vehicles/v1")), "the rest of the catalogue stays public");
        assertTrue(vehicle("demo-user").isNull(), "no photos yet");
        long before = files();
        for (String actor : List.of("demo-user", "demo-admin", "demo-staff-hn"))
            assertEquals(403, upload("/api/v1/vehicles/v1/condition", actor, null, six()), actor);
        assertEquals(401, upload("/api/v1/vehicles/v1/condition", null, null, six()));
        var five = six(); five.removeLast();
        assertEquals(400, upload("/api/v1/vehicles/v1/condition", "demo-staff-dn", null, five));
        assertTrue(body.path("message").asText().contains("đồng hồ km/xăng"), body.toString());
        var duplicate = six(); duplicate.set(1, new MockMultipartFile("back", "b.png", "image/png", duplicate.getFirst().getBytes()));
        assertEquals(400, upload("/api/v1/vehicles/v1/condition", "demo-staff-dn", null, duplicate));
        var text = six(); text.set(2, new MockMultipartFile("left", "x.png", "image/png", "not an image".getBytes()));
        assertEquals(400, upload("/api/v1/vehicles/v1/condition", "demo-staff-dn", null, text));
        assertEquals(400, upload("/api/v1/vehicles/v1/condition", "demo-staff-dn", "x".repeat(1001), six()));
        assertEquals(before, files(), "a refused upload leaves no file behind");
        assertTrue(vehicle("demo-user").isNull());

        assertEquals(200, upload("/api/v1/vehicles/v1/condition", "demo-staff-dn", "  Xước nhẹ cản trước  ", six()));
        assertEquals(before + 6, files());
        var current = vehicle("demo-user");
        assertEquals("VEHICLE", current.path("kind").asText());
        assertEquals("Xước nhẹ cản trước", current.path("note").asText());
        assertEquals("dn", current.path("branchId").asText());
        assertEquals(clock.value.toString(), Instant.parse(current.path("takenAt").asText()).toString());
        assertEquals(List.of("FRONT", "BACK", "LEFT", "RIGHT", "INTERIOR", "DASHBOARD"), json.convertValue(current.path("slots"), List.class));
        assertFalse(body.toString().contains("demo-staff-dn"), "no staff identity for customers");
        assertFalse(body.toString().contains(".jpg"), "no storage key leaks");

        var image = mvc.perform(get("/api/v1/vehicles/v1/condition/FRONT").header("Authorization", bearer("demo-user"))).andReturn().getResponse();
        assertEquals(200, image.getStatus()); assertEquals("image/jpeg", image.getContentType());
        assertTrue(image.getHeader("Cache-Control").contains("no-store"));
        var decoded = ImageIO.read(new ByteArrayInputStream(image.getContentAsByteArray()));
        assertEquals(1600, decoded.getWidth(), "scaled to 1600 px on the long side"); assertEquals(800, decoded.getHeight());
        assertEquals(401, send(get("/api/v1/vehicles/v1/condition/FRONT")));
        assertEquals(404, send(as(get("/api/v1/vehicles/v1/condition/ROOF"), "demo-user")));
        assertEquals(404, send(as(get("/api/v1/vehicles/v2/condition/FRONT"), "demo-user")), "a car without photos");

        jdbc.update("update vehicles set current_branch_id='hn' where id='v1'");
        assertEquals(403, upload("/api/v1/vehicles/v1/condition", "demo-staff-dn", null, six()), "the car moved to another branch");
        assertEquals(200, upload("/api/v1/vehicles/v1/condition", "demo-staff-hn", null, six()));
        assertTrue(vehicle("demo-admin").path("note").isNull(), "a new set replaces the note too");
    }

    // ---- 3B ----
    @Test
    void handoverNeedsPhotosForThisBookingAndTheCustomersAnswerOnTheLatestSet() throws Exception {
        var b = confirmed(); String id = b.id(), path = "/api/v1/bookings/" + id + "/condition-photos";
        clock.value = Instant.parse("2026-10-26T03:00:00Z");
        assertEquals(400, handover(id)); assertTrue(body.path("message").asText().contains("6 ảnh"), body.toString());
        assertEquals("CONFIRMED", status(id)); assertEquals(0, records(id));
        assertFalse(condition(id, "demo-user").path("awaitingResponse").asBoolean());

        for (String actor : List.of("demo-user", "demo-admin", "demo-staff-hn")) assertEquals(403, upload(path, actor, null, six()), actor);
        assertEquals(200, upload(path, "demo-staff-dn", "Trầy cửa sau phải", six()));
        var mine = condition(id, "demo-user");
        assertTrue(mine.path("required").asBoolean()); assertTrue(mine.path("awaitingResponse").asBoolean());
        assertEquals(1, mine.path("pending").path("revision").asInt()); assertEquals("HANDOVER", mine.path("pending").path("kind").asText());
        assertTrue(mine.path("pending").path("takenBy").isNull(), "the customer does not see who took it");
        assertEquals(accounts.require("demo-staff-dn").fullName, condition(id, "demo-staff-dn").path("pending").path("takenBy").asText(), "Staff see who took it");
        assertEquals(200, mvc.perform(get("/api/v1/bookings/" + id + "/condition/pending/DASHBOARD").header("Authorization", bearer("demo-user"))).andReturn().getResponse().getStatus());
        assertEquals(404, send(as(get("/api/v1/bookings/" + id + "/condition"), "demo-staff-hn")), "another branch cannot read the booking (hidden like every booking read)");

        assertEquals(409, handover(id)); assertTrue(body.path("message").asText().contains("Khách chưa xác nhận"), body.toString());
        assertEquals(403, answer(id, "demo-staff-dn", 1, true, null));
        assertEquals(400, answer(id, "demo-user", 1, false, "  "), "a difference needs a note");
        assertEquals(400, answer(id, "demo-user", null, true, null));
        assertEquals(409, answer(id, "demo-user", 2, true, null), "unknown revision");
        assertEquals(200, answer(id, "demo-user", 1, false, "Vết trầy ở cửa trước, không phải cửa sau"));
        assertEquals(409, answer(id, "demo-user", 1, true, null), "one answer per set");

        assertEquals(200, upload(path, "demo-staff-dn", "Trầy cửa trước và cửa sau phải", six()), "Staff photograph again");
        var retaken = condition(id, "demo-user").path("pending");
        assertEquals(2, retaken.path("revision").asInt()); assertTrue(retaken.path("response").isNull());
        assertEquals("Vết trầy ở cửa trước, không phải cửa sau", retaken.path("previous").get(0).path("note").asText(), "the earlier answer is kept");
        assertEquals(409, handover(id), "the answer was for the old set");
        assertEquals(409, answer(id, "demo-user", 1, true, null), "the old set cannot be answered any more");
        assertEquals(200, answer(id, "demo-user", 2, true, null));

        assertEquals(200, handover(id), body == null ? "" : body.toString());
        assertEquals("IN_PROGRESS", status(id));
        var copy = json.readTree(jdbc.queryForObject("select condition_photos from vehicle_handover_records where booking_id=? and kind='HANDOVER'", String.class, id));
        assertEquals(2, copy.path("revision").asInt()); assertTrue(copy.path("response").path("agreed").asBoolean());
        assertEquals("Trầy cửa trước và cửa sau phải", copy.path("note").asText());
        assertEquals("HANDOVER", vehicle("demo-user").path("kind").asText(), "the handover set is now the car's condition");
        assertEquals(200, mvc.perform(get("/api/v1/bookings/" + id + "/condition/handover/FRONT").header("Authorization", bearer("demo-user"))).andReturn().getResponse().getStatus());
        assertEquals(409, answer(id, "demo-user", 2, true, null), "no answer after handover");
    }

    @Test
    void bookingPhotosNeedTheCarAtThePickupBranchAndAnOpenBooking() throws Exception {
        var b = confirmed(); String path = "/api/v1/bookings/" + b.id() + "/condition-photos";
        jdbc.update("update vehicles set current_branch_id='hn' where id='v1'");
        assertEquals(409, upload(path, "demo-staff-dn", null, six()));
        jdbc.update("update vehicles set current_branch_id='dn',status='MAINTENANCE' where id='v1'");
        assertEquals(409, upload(path, "demo-staff-dn", null, six()));
        jdbc.update("update vehicles set status='ACTIVE' where id='v1'");
        rental.apply(user, b.id(), new BookingService.Action("CANCELLED", current(b.id()).version(), "Synthetic change of plans", null, false, false));
        assertEquals(409, upload(path, "demo-staff-dn", null, six()), "a cancelled booking");
        assertEquals(404, upload("/api/v1/bookings/missing/condition-photos", "demo-staff-dn", null, six()));
        assertNull(jdbc.queryForObject("select condition_set from bookings where id=?", String.class, b.id()));
    }

    // ---- 3C ----
    @Test
    void returnNeedsReturnPhotosWhichBecomeTheCarsConditionOnlyOnSuccess() throws Exception {
        var b = confirmed(); String id = b.id(), path = "/api/v1/bookings/" + id + "/condition-photos";
        clock.value = Instant.parse("2026-10-26T03:00:00Z");
        assertEquals(200, upload(path, "demo-staff-dn", null, six()));
        assertEquals(200, answer(id, "demo-user", 1, true, null));
        assertEquals(200, handover(id));
        assertEquals(409, upload("/api/v1/vehicles/v1/condition", "demo-staff-dn", null, six()), "the car is out with the customer");

        clock.value = Instant.parse("2026-10-28T03:00:00Z");
        assertEquals(400, giveBack(id)); assertTrue(body.path("message").asText().contains("nhận trả"), body.toString());
        assertEquals("IN_PROGRESS", status(id));
        assertEquals(403, upload(path, "demo-staff-hn", null, six()), "only the return branch");
        assertEquals(200, upload(path, "demo-staff-dn", "Xước cản sau khi trả", six()));
        var pending = condition(id, "demo-user");
        assertEquals("RETURN", pending.path("pending").path("kind").asText()); assertFalse(pending.path("awaitingResponse").asBoolean());
        assertEquals(1, pending.path("pending").path("revision").asInt() - 1, "revisions keep counting per booking");
        assertEquals("HANDOVER", vehicle("demo-user").path("kind").asText(), "not published before the car is received");
        assertEquals(403, answer(id, "demo-staff-dn", 2, true, null));
        assertEquals(409, answer(id, "demo-user", 2, true, null), "no customer answer at return");

        assertEquals(200, giveBack(id), body == null ? "" : body.toString());
        var current = vehicle("demo-user");
        assertEquals("RETURN", current.path("kind").asText()); assertEquals("Xước cản sau khi trả", current.path("note").asText());
        var all = condition(id, "demo-user");
        assertEquals("HANDOVER", all.path("handover").path("kind").asText()); assertEquals("RETURN", all.path("returned").path("kind").asText());
        assertEquals(200, mvc.perform(get("/api/v1/bookings/" + id + "/condition/return/INTERIOR").header("Authorization", bearer("demo-user"))).andReturn().getResponse().getStatus());
        assertEquals(404, send(as(get("/api/v1/bookings/" + id + "/condition/other/FRONT"), "demo-user")));
        assertEquals(409, upload(path, "demo-staff-dn", null, six()), "nothing more to photograph after the return");
        assertEquals(200, upload("/api/v1/vehicles/v1/condition", "demo-staff-dn", null, six()), "the idle car can be photographed again");
    }

    @Test
    void productionRequiresPhotosUnlessExplicitlyTurnedOff() throws Exception {
        String yml = Files.readString(Path.of("src/main/resources/application.yml"));
        assertTrue(yml.contains("condition-photos-required: ${CONDITION_PHOTOS_REQUIRED:true}"));
        assertTrue(yml.contains("max-request-size: 32MB"));
    }
}
