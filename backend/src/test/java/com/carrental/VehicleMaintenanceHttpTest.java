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

/** NV5 (user decision 21/12/2026): planned maintenance confirms the exact affected bookings; an incident locks at once, then lists them. */
@SpringBootTest(properties = {"app.jwt-secret=vehicle-maintenance-test-secret-at-least-32-byte", "app.seed-enabled=true",
    "app.seed-password=VehicleMaintenanceTestOnly123!", "app.deposit-enabled=false", "app.payment-reconcile-ms=86400000",
    "app.contract-acceptance-enabled=false", "app.condition-photos-required=false", "app.vehicle-documents-required=true",
    "spring.jpa.properties.hibernate.type.preferred_instant_jdbc_type=TIMESTAMP"})
@AutoConfigureMockMvc
@Import(VehicleMaintenanceHttpTest.TimeConfig.class)
class VehicleMaintenanceHttpTest {
    static final Path LICENSES;
    static { try { LICENSES = Files.createTempDirectory("maintenance-test-licenses-"); } catch (Exception e) { throw new IllegalStateException(e); } }
    static final String CHANGED = "Danh sách đơn bị ảnh hưởng đã thay đổi. Vui lòng xem lại danh sách trước khi chuyển xe sang bảo trì.";

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry r) {
        String url = System.getenv("KDRIVE_TEST_DB_URL");
        if (url != null) CancelBoundaryTest.verifySafeIsolatedDatabase(url, System.getenv("KDRIVE_TEST_REQUIRED_SCHEMA_PREFIX"),
            System.getenv("KDRIVE_TEST_FIXTURE_MARKER_TOKEN"), System.getenv("KDRIVE_TEST_DB_USER"), System.getenv("KDRIVE_TEST_DB_PASSWORD"));
        r.add("spring.datasource.url", () -> url == null ? "jdbc:h2:mem:vehiclemaintenance;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1" : url);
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
    static class TimeConfig { @Bean @Primary FixtureClock maintenanceClock() { return new FixtureClock(); } }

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
        jdbc.update("update vehicles set current_branch_id='dn',status='ACTIVE' where id='v1'");
        clock.value = Instant.parse("2026-10-23T03:00:00Z");
        var old = licenses.mine(user);
        licenses.save(user, new LicenseService.View(null, "SYNTHETIC-MAINTENANCE-NOT-REAL", "VN_2025", "B", LocalDate.of(2035, 12, 31), false,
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
    String carStatus() { return jdbc.queryForObject("select status from vehicles where id='v1'", String.class); }
    BookingService.View booking(String pickup, String returned) {
        return bookings.create(user, new BookingService.Input("v1", "dn", "dn", null, null, 1300000L, LocalDate.parse(pickup), LocalDate.parse(returned)));
    }
    JsonNode impact(String actorId) throws Exception {
        assertEquals(200, send(get("/api/v1/vehicles/v1/maintenance-impact"), actorId), String.valueOf(body));
        return body;
    }
    List<String> ids(JsonNode impact) { var out = new ArrayList<String>(); impact.path("bookings").forEach(b -> out.add(b.path("bookingId").asText())); return out; }
    int staffStatus(String status, String revision) throws Exception {
        var map = new HashMap<String, Object>(); map.put("status", status); map.put("version", version()); map.put("impactRevision", revision);
        return jsonCall(patch("/api/v1/vehicles/v1/operation"), map, "demo-staff-dn");
    }
    int adminStatus(String status, String revision) throws Exception {
        assertEquals(200, send(get("/api/v1/vehicles/v1"), null));
        var car = (com.fasterxml.jackson.databind.node.ObjectNode) body; car.put("status", status);
        var request = put("/api/v1/admin/vehicles/v1"); if (revision != null) request.param("impactRevision", revision);
        return jsonCall(request, car, "demo-admin");
    }
    String status(String id) { return jdbc.queryForObject("select status from bookings where id=?", String.class, id); }
    int action(String id, Map<String, Object> fields) throws Exception {
        var map = new HashMap<String, Object>(fields); map.put("version", jdbc.queryForObject("select version from bookings where id=?", Long.class, id));
        return jsonCall(post("/api/v1/bookings/" + id + "/actions"), map, "demo-staff-dn");
    }

    @Test
    void impactListsLiveHoldsAndConfirmedTripsLatestFirstForTheCarsBranchOnly() throws Exception {
        var confirmed = booking("2026-10-26", "2026-10-28");
        assertEquals(200, action(confirmed.id(), Map.of("next", "CONFIRMED")));
        var live = booking("2026-11-05", "2026-11-07");
        var expired = booking("2026-11-10", "2026-11-12");
        jdbc.update("update bookings set expires_at=? where id=?", java.sql.Timestamp.from(clock.value.minus(Duration.ofDays(1))), expired.id());
        var cancelled = booking("2026-11-15", "2026-11-17");
        assertEquals(200, action(cancelled.id(), Map.of("next", "CANCELLED", "reason", "Khách đổi ý")));

        var list = impact("demo-staff-dn");
        assertEquals(List.of(live.id(), confirmed.id()), ids(list), "latest first; expired hold and cancelled trip left out");
        assertEquals("PENDING", list.path("bookings").get(0).path("status").asText());
        assertFalse(list.path("bookings").get(0).path("holdExpiresAt").isNull());
        assertTrue(list.path("bookings").get(1).path("holdExpiresAt").isNull());
        assertEquals("ACTIVE", list.path("vehicleStatus").asText());
        assertEquals(16, list.path("revision").asText().length());
        assertFalse(list.toString().contains("demo-user"), "no customer data");
        assertEquals(list.path("revision").asText(), impact("demo-admin").path("revision").asText());

        // A CONFIRMED trip stays on the list after its pickup time until it is handed over.
        clock.value = Instant.parse("2026-10-27T03:00:00Z");
        assertTrue(ids(impact("demo-staff-dn")).contains(confirmed.id()));
        assertEquals(403, send(get("/api/v1/vehicles/v1/maintenance-impact"), "demo-staff-hn"));
        assertEquals(403, send(get("/api/v1/vehicles/v1/maintenance-impact"), "demo-user"));
        assertEquals(401, send(get("/api/v1/vehicles/v1/maintenance-impact"), null));
        assertEquals(404, send(get("/api/v1/vehicles/missing-car/maintenance-impact"), "demo-admin"));
    }

    @Test
    void plannedMaintenanceNeedsTheCurrentListConfirmedOnBothStaffAndAdminPaths() throws Exception {
        // No booking: nothing to confirm.
        assertEquals(200, staffStatus("MAINTENANCE", null), String.valueOf(body));
        assertEquals(0, impact("demo-staff-dn").path("bookings").size());
        assertEquals(200, staffStatus("ACTIVE", null), "leaving maintenance needs no list");

        var first = booking("2026-10-26", "2026-10-28");
        assertEquals(200, action(first.id(), Map.of("next", "CONFIRMED")));
        String seen = impact("demo-staff-dn").path("revision").asText();
        for (String wrong : Arrays.asList(null, "", "0000000000000000")) {
            assertEquals(409, staffStatus("MAINTENANCE", wrong), String.valueOf(wrong)); assertEquals(CHANGED, body.path("message").asText());
            assertEquals(409, adminStatus("MAINTENANCE", wrong)); assertEquals(CHANGED, body.path("message").asText());
        }
        assertEquals("ACTIVE", carStatus());

        // A booking made after the preview changes the list: the old confirmation no longer counts.
        var second = booking("2026-11-05", "2026-11-07");
        assertEquals(409, staffStatus("MAINTENANCE", seen)); assertEquals("ACTIVE", carStatus());
        var now = impact("demo-staff-dn");
        assertEquals(List.of(second.id(), first.id()), ids(now));
        assertNotEquals(seen, now.path("revision").asText());
        // Status changes count too (a hold confirmed after the preview).
        assertEquals(200, action(second.id(), Map.of("next", "CONFIRMED")));
        assertEquals(409, adminStatus("MAINTENANCE", now.path("revision").asText()));
        now = impact("demo-admin");
        assertEquals(200, adminStatus("MAINTENANCE", now.path("revision").asText()), String.valueOf(body));
        assertEquals("MAINTENANCE", carStatus());
        assertEquals(List.of("CONFIRMED", "CONFIRMED"), List.of(status(first.id()), status(second.id())), "nothing is cancelled automatically");
        assertEquals(200, adminStatus("ACTIVE", null));
        assertEquals(200, staffStatus("MAINTENANCE", impact("demo-staff-dn").path("revision").asText()));
        assertEquals("MAINTENANCE", carStatus());
        // While in maintenance the trips cannot be handed over; Staff cancels them latest first.
        clock.value = Instant.parse("2026-10-26T03:00:00Z");
        assertEquals(409, action(first.id(), Map.of("next", "IN_PROGRESS", "condition", "Synthetic handover", "licenseChecked", true, "fuelLevel", 6, "odometerKm", 12000)));
        for (var id : ids(impact("demo-staff-dn")))
            assertEquals(200, action(id, Map.of("next", "CANCELLED", "reason", "Xe bảo trì đột xuất", "cancellationKind", "BUSINESS", "customerContacted", true)), String.valueOf(body));
        assertEquals(0, impact("demo-staff-dn").path("bookings").size());
    }

    @Test
    void anIncidentLocksTheCarAtOnceAndTheListShowsTheTripsItCannotServe() throws Exception {
        var current = booking("2026-10-26", "2026-10-28");
        assertEquals(200, action(current.id(), Map.of("next", "CONFIRMED")));
        var next = booking("2026-11-05", "2026-11-07");
        assertEquals(200, action(next.id(), Map.of("next", "CONFIRMED")));
        clock.value = Instant.parse("2026-10-26T03:00:00Z");
        assertEquals(200, action(current.id(), Map.of("next", "IN_PROGRESS", "condition", "Synthetic handover", "licenseChecked", true, "fuelLevel", 6, "odometerKm", 12000)), String.valueOf(body));
        clock.value = Instant.parse("2026-10-26T06:00:00Z");
        var incident = new HashMap<String, Object>(Map.of("bookingId", current.id(), "kind", "DAMAGE", "occurredAt", "2026-10-26T05:00:00Z",
            "description", "Synthetic damage", "blockVehicle", true));
        assertEquals(200, jsonCall(post("/api/v1/incidents"), incident, "demo-staff-dn"), String.valueOf(body));
        assertEquals("MAINTENANCE", carStatus(), "no confirmation step for an emergency");
        var list = impact("demo-staff-dn");
        assertEquals(List.of(next.id()), ids(list), "the trip on the road is not on the list");
        assertEquals("MAINTENANCE", list.path("vehicleStatus").asText());
    }

    @Test
    void aReturnFlaggedForMaintenanceLocksTheCarWithoutAConfirmation() throws Exception {
        var current = booking("2026-10-26", "2026-10-28");
        assertEquals(200, action(current.id(), Map.of("next", "CONFIRMED")));
        var next = booking("2026-11-05", "2026-11-07");
        assertEquals(200, action(next.id(), Map.of("next", "CONFIRMED")));
        var lapsed = booking("2026-11-10", "2026-11-12");
        clock.value = Instant.parse("2026-10-26T03:00:00Z");
        assertEquals(200, action(current.id(), Map.of("next", "IN_PROGRESS", "condition", "Synthetic handover", "licenseChecked", true, "fuelLevel", 6, "odometerKm", 12000)));
        clock.value = Instant.parse("2026-10-28T03:00:00Z");
        assertEquals(200, action(current.id(), Map.of("next", "RETURNED", "condition", "Synthetic return", "fuelLevel", 5, "odometerKm", 12300, "maintenance", true)), String.valueOf(body));
        assertEquals("MAINTENANCE", carStatus());
        assertEquals(List.of(next.id()), ids(impact("demo-staff-dn")), "the confirmed trip is listed; the hold that lapsed meanwhile is not");
        assertEquals("PENDING", status(lapsed.id()));
    }
}
