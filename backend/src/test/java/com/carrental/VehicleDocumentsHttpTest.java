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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/** NV7 (user decision 21/12/2026): a car needs inspection and insurance dates covering the return day before it is rented. */
@SpringBootTest(properties = {"app.jwt-secret=vehicle-documents-test-secret-at-least-32-bytes", "app.seed-enabled=true",
    "app.seed-password=VehicleDocumentsTestOnly123!", "app.deposit-enabled=false", "app.payment-reconcile-ms=86400000",
    "app.contract-acceptance-enabled=false", "app.condition-photos-required=false", "app.vehicle-documents-required=true",
    "spring.jpa.properties.hibernate.type.preferred_instant_jdbc_type=TIMESTAMP"})
@AutoConfigureMockMvc
@Import(VehicleDocumentsHttpTest.TimeConfig.class)
class VehicleDocumentsHttpTest {
    static final Path LICENSES;
    static { try { LICENSES = Files.createTempDirectory("documents-test-licenses-"); } catch (Exception e) { throw new IllegalStateException(e); } }
    static final String MISSING = "Xe chưa được cập nhật hạn đăng kiểm và bảo hiểm nên chưa thể cho thuê.";

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry r) {
        String url = System.getenv("KDRIVE_TEST_DB_URL");
        if (url != null) CancelBoundaryTest.verifySafeIsolatedDatabase(url, System.getenv("KDRIVE_TEST_REQUIRED_SCHEMA_PREFIX"),
            System.getenv("KDRIVE_TEST_FIXTURE_MARKER_TOKEN"), System.getenv("KDRIVE_TEST_DB_USER"), System.getenv("KDRIVE_TEST_DB_PASSWORD"));
        r.add("spring.datasource.url", () -> url == null ? "jdbc:h2:mem:vehicledocuments;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1" : url);
        r.add("spring.datasource.username", () -> url == null ? "sa" : System.getenv("KDRIVE_TEST_DB_USER"));
        r.add("spring.datasource.password", () -> url == null ? "" : System.getenv("KDRIVE_TEST_DB_PASSWORD"));
        r.add("app.license-photo-directory", LICENSES::toString);
    }
    static class FixtureClock extends Clock {
        Instant value = Instant.parse("2026-10-23T03:00:00Z");
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId z) { return this; }
        public Instant instant() { return value; }
    }
    @TestConfiguration
    static class TimeConfig { @Bean @Primary FixtureClock documentsClock() { return new FixtureClock(); } }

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

    @BeforeEach
    void setup() {
        CancelBoundaryTest.verifySafeIsolatedDatabase(jdbc);
        for (String t : List.of("payment_events", "payment_refunds", "payment_transactions", "reviews", "incident_events", "incident_cases",
            "vehicle_handover_records", "invoice_items", "invoices", "contracts", "booking_status_history", "bookings"))
            jdbc.update("delete from " + t);
        jdbc.update("update vehicles set inspection_expires_on=DATE '2030-12-31', insurance_expires_on=DATE '2030-12-31'");
        jdbc.update("update vehicles set current_branch_id='dn',status='ACTIVE',inspection_expires_on=null,insurance_expires_on=null where id='v1'");
        clock.value = Instant.parse("2026-10-23T03:00:00Z");
        var old = licenses.mine(user);
        licenses.save(user, new LicenseService.View(null, "SYNTHETIC-DOCUMENTS-NOT-REAL", "VN_2025", "B", LocalDate.of(2035, 12, 31), false,
            "PENDING", old == null ? 0 : old.version()));
        LicensePhotoFixture.approved(licenses, user);
    }

    String bearer(String actorId) { return "Bearer " + tokens.issue(accounts.require(actorId)); }
    int send(MockHttpServletRequestBuilder request, String actorId) throws Exception {
        if (actorId != null) request.header("Authorization", bearer(actorId));
        MockHttpServletResponse r = mvc.perform(request).andReturn().getResponse();
        byte[] bytes = r.getContentAsByteArray();
        body = bytes.length == 0 ? null : json.readTree(bytes);
        return r.getStatus();
    }
    int jsonCall(MockHttpServletRequestBuilder request, Object payload, String actorId) throws Exception {
        return send(request.contentType("application/json").content(json.writeValueAsString(payload)), actorId);
    }
    long version() { return jdbc.queryForObject("select version from vehicles where id='v1'", Long.class); }
    Map<String, Object> dates(String inspection, String insurance) {
        var map = new HashMap<String, Object>(); map.put("inspectionExpiresOn", inspection); map.put("insuranceExpiresOn", insurance); map.put("expectedVersion", version()); return map;
    }
    int putDates(Map<String, Object> payload, String actorId) throws Exception { return jsonCall(put("/api/v1/admin/vehicles/v1/documents"), payload, actorId); }
    void setDates(String inspection, String insurance) throws Exception { assertEquals(200, putDates(dates(inspection, insurance), "demo-admin"), String.valueOf(body)); }
    Map<String, Object> trip(String pickup, String returned) {
        return new HashMap<>(Map.of("vehicleId", "v1", "pickupBranchId", "dn", "returnBranchId", "dn", "pickupDate", pickup, "returnDate", returned, "expectedTotal", 1300000));
    }
    int quote(String pickup, String returned) throws Exception { return jsonCall(post("/api/v1/bookings/quote"), trip(pickup, returned), "demo-user"); }
    boolean searchOffersV1(String pickup, String returned) throws Exception {
        assertEquals(200, send(get("/api/v1/vehicles/search").param("pickupBranchId", "dn").param("returnBranchId", "dn")
            .param("pickupDate", pickup).param("returnDate", returned), null));
        for (var item : body.path("items")) if ("v1".equals(item.path("vehicle").path("id").asText())) return true;
        return false;
    }
    JsonNode overview(String id) throws Exception {
        assertEquals(200, send(get("/api/v1/admin/vehicles/documents"), "demo-admin"));
        for (var row : body) if (id.equals(row.path("id").asText())) return row;
        return fail("car missing from overview");
    }
    Map<String, Object> row() { return jdbc.queryForMap("select inspection_expires_on, insurance_expires_on, version from vehicles where id='v1'"); }
    BookingService.View pending(String pickup, String returned) {
        return bookings.create(user, new BookingService.Input("v1", "dn", "dn", null, null, 1300000L, LocalDate.parse(pickup), LocalDate.parse(returned)));
    }
    String status(String id) { return jdbc.queryForObject("select status from bookings where id=?", String.class, id); }
    int action(String id, Map<String, Object> fields) throws Exception {
        var map = new HashMap<String, Object>(fields); map.put("version", jdbc.queryForObject("select version from bookings where id=?", Long.class, id));
        return jsonCall(post("/api/v1/bookings/" + id + "/actions"), map, "demo-staff-dn");
    }

    @Test
    void adminRecordsBothDatesAndTheOverviewShowsMissingExpiringAndExpired() throws Exception {
        var row = overview("v1");
        assertEquals("MISSING", row.path("state").asText()); assertTrue(row.path("daysLeft").isNull()); assertTrue(row.path("inspectionExpiresOn").isNull());
        assertEquals("OK", overview("v2").path("state").asText());
        for (String actor : List.of("demo-staff-dn", "demo-user")) {
            assertEquals(403, send(get("/api/v1/admin/vehicles/documents"), actor), actor);
            assertEquals(403, putDates(dates("2027-01-01", "2027-01-01"), actor), actor);
        }
        assertEquals(401, send(get("/api/v1/admin/vehicles/documents"), null));
        var before = row();
        for (var bad : List.of(dates(null, "2027-01-01"), dates("2027-01-01", null), dates("1999-12-31", "2027-01-01"), dates("2027-01-01", "2101-01-01"))) {
            assertEquals(400, putDates(bad, "demo-admin"), bad.toString()); assertEquals("Cần nhập đủ hạn đăng kiểm và hạn bảo hiểm hợp lệ.", body.path("message").asText());
        }
        var noVersion = dates("2027-01-01", "2027-01-01"); noVersion.remove("expectedVersion"); assertEquals(400, putDates(noVersion, "demo-admin"));
        var stale = dates("2027-01-01", "2027-01-01"); stale.put("expectedVersion", version() + 5); assertEquals(409, putDates(stale, "demo-admin"));
        assertEquals(404, jsonCall(put("/api/v1/admin/vehicles/missing-car/documents"), dates("2027-01-01", "2027-01-01"), "demo-admin"));
        assertEquals(before, row());

        long v = version();
        assertEquals(200, putDates(dates("2026-11-10", "2027-05-01"), "demo-admin"));
        assertEquals(v + 1, body.path("vehicle").path("version").asLong()); assertEquals(0, body.path("affected").size());
        assertEquals(LocalDate.of(2026, 11, 10), row().get("inspection_expires_on") instanceof java.sql.Date d ? d.toLocalDate() : row().get("inspection_expires_on"));
        row = overview("v1");
        assertEquals("EXPIRING", row.path("state").asText()); assertEquals(18, row.path("daysLeft").asLong());
        assertEquals("2026-11-10", row.path("inspectionExpiresOn").asText()); assertEquals("2027-05-01", row.path("insuranceExpiresOn").asText());
        setDates("2027-05-01", "2026-11-23");
        assertEquals("OK", overview("v1").path("state").asText()); assertEquals(31, overview("v1").path("daysLeft").asLong(), "the earlier date counts; 31 days is outside the 30-day warning");
        setDates("2027-05-01", "2026-11-22");
        assertEquals("EXPIRING", overview("v1").path("state").asText()); assertEquals(30, overview("v1").path("daysLeft").asLong());
        setDates("2026-10-22", "2027-05-01");
        assertEquals("EXPIRED", overview("v1").path("state").asText()); assertEquals(-1, overview("v1").path("daysLeft").asLong());
        setDates("2026-10-23", "2027-05-01");
        assertEquals("EXPIRING", overview("v1").path("state").asText(), "valid through today");
        assertEquals(200, send(get("/api/v1/vehicles/v1"), null)); assertFalse(body.has("inspectionExpiresOn"));
    }

    @Test
    void rentingNeedsPapersCoveringTheWholeVietnamReturnDay() throws Exception {
        assertEquals(409, quote("2026-10-26", "2026-10-28")); assertEquals(MISSING, body.path("message").asText());
        assertEquals(409, jsonCall(post("/api/v1/bookings"), trip("2026-10-26", "2026-10-28"), "demo-user")); assertEquals(MISSING, body.path("message").asText());
        assertFalse(searchOffersV1("2026-10-26", "2026-10-28"));
        assertEquals(0, jdbc.queryForObject("select count(*) from bookings", Integer.class));

        setDates("2026-10-27", "2027-05-01");
        assertEquals(409, quote("2026-10-26", "2026-10-28"));
        assertEquals("Hạn đăng kiểm của xe (27/10/2026) kết thúc trước ngày trả xe nên chưa thể cho thuê.", body.path("message").asText());
        assertFalse(searchOffersV1("2026-10-26", "2026-10-28"));
        assertTrue(searchOffersV1("2026-10-26", "2026-10-27"), "a trip ending on the expiry day is fine");
        setDates("2027-05-01", "2026-10-27");
        assertEquals(409, quote("2026-10-26", "2026-10-28"));
        assertEquals("Hạn bảo hiểm của xe (27/10/2026) kết thúc trước ngày trả xe nên chưa thể cho thuê.", body.path("message").asText());

        setDates("2026-10-28", "2026-10-28");
        assertEquals(200, quote("2026-10-26", "2026-10-28"), String.valueOf(body));
        assertTrue(searchOffersV1("2026-10-26", "2026-10-28"));
        assertEquals(201, jsonCall(post("/api/v1/bookings"), trip("2026-10-26", "2026-10-28"), "demo-user"), String.valueOf(body));
    }

    @Test
    void laterStepsRecheckTheDatesAndAnUpdateListsTheBookingsItNoLongerCovers() throws Exception {
        setDates("2027-05-01", "2027-05-01");
        var first = pending("2026-10-26", "2026-10-28");
        var second = pending("2026-11-01", "2026-11-03");
        assertEquals(200, action(first.id(), Map.of("next", "CONFIRMED")));

        // New dates cover the first trip but not the second; nothing is cancelled, the list tells Staff what to handle.
        assertEquals(200, putDates(dates("2026-10-30", "2027-05-01"), "demo-admin"));
        var affected = body.path("affected");
        assertEquals(1, affected.size()); assertEquals(second.id(), affected.get(0).path("bookingId").asText()); assertEquals("PENDING", affected.get(0).path("status").asText());
        assertEquals(409, action(second.id(), Map.of("next", "CONFIRMED")));
        assertEquals("Hạn đăng kiểm của xe (30/10/2026) kết thúc trước ngày trả xe nên chưa thể cho thuê.", body.path("message").asText());
        assertEquals("PENDING", status(second.id()));

        assertEquals(200, putDates(dates("2026-10-27", "2027-05-01"), "demo-admin"));
        assertEquals(List.of(first.id(), second.id()), List.of(body.path("affected").get(0).path("bookingId").asText(), body.path("affected").get(1).path("bookingId").asText()));
        clock.value = Instant.parse("2026-10-26T03:00:00Z");
        var handover = Map.<String, Object>of("next", "IN_PROGRESS", "condition", "Synthetic handover", "licenseChecked", true, "fuelLevel", 6, "odometerKm", 12000);
        assertEquals(409, action(first.id(), handover));
        assertEquals("Hạn đăng kiểm của xe (27/10/2026) kết thúc trước ngày trả xe nên chưa thể cho thuê.", body.path("message").asText());
        assertEquals("CONFIRMED", status(first.id()));
        assertEquals(0, jdbc.queryForObject("select count(*) from vehicle_handover_records", Integer.class));

        setDates("2026-10-28", "2026-10-28");
        assertEquals(200, action(first.id(), handover), String.valueOf(body));
        // Papers lapsing during the trip never block taking the car back.
        jdbc.update("update vehicles set inspection_expires_on=null, insurance_expires_on=null where id='v1'");
        clock.value = Instant.parse("2026-10-28T03:00:00Z");
        assertEquals(200, action(first.id(), Map.of("next", "RETURNED", "condition", "Synthetic return", "fuelLevel", 5, "odometerKm", 12300)), String.valueOf(body));
        assertEquals("RETURNED", status(first.id()));
    }

    @Test
    void theRuleIsOnByDefaultInProduction() throws Exception {
        try (var in = getClass().getResourceAsStream("/application.yml")) {
            String yml = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            assertTrue(yml.contains("vehicle-documents-required: ${VEHICLE_DOCUMENTS_REQUIRED:true}"));
        }
    }
}
