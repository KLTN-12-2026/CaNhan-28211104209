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

/**
 * NV5c (user decision 21/12/2026, money settled with the reviewer): a confirmed booking whose car is in maintenance moves to another
 * car only when its customer accepts; price and deposit stay, the contract is reissued and must be accepted again.
 */
@SpringBootTest(properties = {"app.jwt-secret=vehicle-swap-test-secret-at-least-32-bytes-long", "app.seed-enabled=true",
    "app.seed-password=VehicleSwapTestOnly123!", "app.deposit-enabled=false", "app.payment-reconcile-ms=86400000",
    "app.contract-acceptance-enabled=false", "app.condition-photos-required=false", "app.vehicle-documents-required=true",
    "spring.jpa.properties.hibernate.type.preferred_instant_jdbc_type=TIMESTAMP"})
@AutoConfigureMockMvc
@Import(VehicleSwapHttpTest.TimeConfig.class)
class VehicleSwapHttpTest {
    static final Path LICENSES;
    static { try { LICENSES = Files.createTempDirectory("swap-test-licenses-"); } catch (Exception e) { throw new IllegalStateException(e); } }
    static final String CHANGED = "Danh sách đơn bị ảnh hưởng đã thay đổi. Vui lòng xem lại danh sách trước khi chuyển xe sang bảo trì.";

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry r) {
        String url = System.getenv("KDRIVE_TEST_DB_URL");
        if (url != null) CancelBoundaryTest.verifySafeIsolatedDatabase(url, System.getenv("KDRIVE_TEST_REQUIRED_SCHEMA_PREFIX"),
            System.getenv("KDRIVE_TEST_FIXTURE_MARKER_TOKEN"), System.getenv("KDRIVE_TEST_DB_USER"), System.getenv("KDRIVE_TEST_DB_PASSWORD"));
        r.add("spring.datasource.url", () -> url == null ? "jdbc:h2:mem:vehicleswap;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1" : url);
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
    static class TimeConfig { @Bean @Primary FixtureClock swapClock() { return new FixtureClock(); } }

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired FixtureClock clock;
    @Autowired LicenseService licenses;
    @Autowired BookingService bookings;
    @Autowired RentalWorkflow rental;
    @Autowired TokenService tokens;
    @Autowired AccountService accounts;
    @Autowired com.carrental.modules.contract.service.ContractService contracts;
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
        jdbc.update("update vehicles set current_branch_id='dn',status='ACTIVE',seats=5,transmission='AUTO',inspection_expires_on=?,insurance_expires_on=? where id in ('v1','v3')",
            LocalDate.of(2030, 12, 31), LocalDate.of(2030, 12, 31));
        clock.value = Instant.parse("2026-10-23T03:00:00Z");
        var old = licenses.mine(user);
        licenses.save(user, new LicenseService.View(null, "SYNTHETIC-SWAP-NOT-REAL", "VN_2025", "B", LocalDate.of(2035, 12, 31), false,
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

    String confirmedOnV1() throws Exception {
        var b = booking("2026-10-26", "2026-10-28");
        assertEquals(200, action(b.id(), Map.of("next", "CONFIRMED")), String.valueOf(body));
        return b.id();
    }
    void maintenance() throws Exception {
        assertEquals(200, staffStatus("MAINTENANCE", impact("demo-staff-dn").path("revision").asText()), String.valueOf(body));
    }
    long bookingVersion(String id) { return jdbc.queryForObject("select version from bookings where id=?", Long.class, id); }
    int propose(String id, String car, String actor) throws Exception {
        return jsonCall(post("/api/v1/bookings/" + id + "/vehicle-swap"), Map.of("version", bookingVersion(id), "replacementVehicleId", car,
            "reason", "Xe đang bảo trì phanh"), actor);
    }
    int answer(String id, String proposal, String verb, String actor) throws Exception {
        return jsonCall(post("/api/v1/bookings/" + id + "/vehicle-swap/" + proposal + "/" + verb), Map.of("version", bookingVersion(id)), actor);
    }
    List<String> candidateIds(String id) throws Exception {
        assertEquals(200, send(get("/api/v1/bookings/" + id + "/vehicle-swap/candidates"), "demo-staff-dn"), String.valueOf(body));
        var out = new ArrayList<String>(); body.path("vehicles").forEach(v -> out.add(v.path("vehicleId").asText())); return out;
    }
    Map<String, Object> contractRow(String id) {
        return jdbc.queryForMap("select snapshot,terms_version,accepted_at,revision,revision_history from contracts where booking_id=?", id);
    }

    @Test
    void customerAcceptsMovesTheBookingKeepsTheMoneyAndReissuesTheContract() throws Exception {
        String id = confirmedOnV1();
        // Facts recorded at confirmation must survive a car-only revision even if profile/branch data change meanwhile.
        jdbc.update("update branches set address='Địa chỉ đổi sau khi xác nhận' where id='dn'");
        var before = jdbc.queryForMap("select daily_price,rental_total,total,deposit_amount,one_way_fee from bookings where id=?", id);
        // Agreed article wording (here a hotline) must not be rebuilt from today's settings by a car-only revision.
        var stored = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(jdbc.queryForObject("select snapshot from contracts where booking_id=?", String.class, id));
        var dispute = (com.fasterxml.jackson.databind.node.ArrayNode) java.util.stream.StreamSupport.stream(stored.path("articles").spliterator(), false)
            .filter(article -> article.path("title").asText().equals("Giải quyết tranh chấp")).findFirst().orElseThrow().path("clauses");
        dispute.set(0, dispute.get(0).asText().replaceAll("hotline \\S+", "hotline 1900-0000"));
        jdbc.update("update contracts set snapshot=? where booking_id=?", json.writeValueAsString(stored), id);
        var first = contractRow(id);
        assertEquals(1, ((Number) first.get("revision")).intValue());
        assertEquals("contract-2026-11-12", first.get("terms_version"), "this contract predates the acceptance step");
        assertEquals(409, propose(id, "v3", "demo-staff-dn"), "a car in service is not swapped");
        assertTrue(body.path("message").asText().contains("đang bảo trì"), String.valueOf(body));
        maintenance();

        assertEquals(List.of("v3"), candidateIds(id), "v2 waits in Hà Nội, so only v3 at the pickup branch fits");
        assertEquals(650000, body.path("dailyPrice").asLong());
        assertEquals(403, send(get("/api/v1/bookings/" + id + "/vehicle-swap/candidates"), "demo-admin"), "Admin monitors; Staff of the pickup branch proposes");
        assertEquals(404, send(get("/api/v1/bookings/" + id + "/vehicle-swap/candidates"), "demo-staff-hn"), "Staff of another branch cannot read the booking");
        assertEquals(403, send(get("/api/v1/bookings/" + id + "/vehicle-swap/candidates"), "demo-user"));
        assertEquals(403, propose(id, "v3", "demo-admin"));
        assertEquals(409, propose(id, "v2", "demo-staff-dn"));
        assertTrue(body.path("message").asText().startsWith("Lịch của xe thay thế không phù hợp"), String.valueOf(body));
        assertEquals(400, jsonCall(post("/api/v1/bookings/" + id + "/vehicle-swap"), Map.of("version", bookingVersion(id), "replacementVehicleId", "v3", "reason", " "), "demo-staff-dn"));
        assertEquals(409, jsonCall(post("/api/v1/bookings/" + id + "/vehicle-swap"), Map.of("version", bookingVersion(id) - 1, "replacementVehicleId", "v3", "reason", "Bảo trì"), "demo-staff-dn"));

        assertEquals(200, propose(id, "v3", "demo-staff-dn"), String.valueOf(body));
        var proposal = body.path("vehicleSwap");
        assertEquals("PROPOSED", proposal.path("status").asText());
        assertEquals("v1", body.path("vehicleId").asText(), "nothing moves before the customer answers");
        assertEquals(600000, proposal.path("replacementListDailyPrice").asLong());
        assertEquals(650000, proposal.path("dailyPrice").asLong(), "a cheaper car keeps the agreed price");
        assertEquals("2026-10-24T03:00:00Z", proposal.path("expiresAt").asText(), "24 hours, inside the pickup window");
        String proposalId = proposal.path("id").asText();
        assertEquals(200, send(get("/api/v1/bookings/" + id), "demo-user"));
        assertEquals(proposalId, body.path("booking").path("vehicleSwap").path("id").asText(), "the customer sees the proposal on the booking");

        assertEquals(403, answer(id, proposalId, "accept", "demo-staff-dn"), "only the customer consents");
        assertEquals(409, answer(id, "other-proposal", "accept", "demo-user"));
        assertEquals("v1", jdbc.queryForObject("select vehicle_id from bookings where id=?", String.class, id));

        assertEquals(200, answer(id, proposalId, "accept", "demo-user"), String.valueOf(body));
        assertEquals("v3", body.path("vehicleId").asText());
        assertEquals("Hyundai Accent", body.path("vehicleName").asText());
        assertEquals("ACCEPTED", body.path("vehicleSwap").path("status").asText());
        assertEquals(before, jdbc.queryForMap("select daily_price,rental_total,total,deposit_amount,one_way_fee from bookings where id=?", id), "money unchanged");
        assertEquals(409, answer(id, proposalId, "accept", "demo-user"), "a second press does not swap again");

        var reissued = contractRow(id);
        assertEquals(2, ((Number) reissued.get("revision")).intValue());
        assertEquals("contract-2026-11-12-v2", reissued.get("terms_version"), "the reissued contract always needs the customer's acceptance");
        assertNull(reissued.get("accepted_at"));
        var snapshot = json.readTree((String) reissued.get("snapshot"));
        var old = json.readTree((String) first.get("snapshot"));
        assertEquals("Hyundai Accent", snapshot.path("vehicle").asText());
        assertEquals("DEMO-003", snapshot.path("vehiclePlate").asText());
        assertEquals(old.path("contractNumber").asText(), snapshot.path("contractNumber").asText());
        assertEquals(old.path("total").asLong(), snapshot.path("total").asLong());
        var unchanged = new java.util.TreeSet<String>(); old.fieldNames().forEachRemaining(unchanged::add);
        unchanged.removeAll(Set.of("vehicle", "vehiclePlate", "vehicleSeats", "vehicleTransmission", "issuedAt", "articles"));
        for (String field : unchanged) assertEquals(old.get(field), snapshot.get(field), "kept from the first revision: " + field);
        var oldArticles = old.path("articles"); var newArticles = snapshot.path("articles");
        assertEquals(oldArticles.size(), newArticles.size());
        for (int i = 0; i < oldArticles.size(); i++) {
            if (oldArticles.get(i).path("title").asText().equals("Hiệu lực")) {
                assertEquals(oldArticles.get(i).path("number"), newArticles.get(i).path("number"));
                assertTrue(newArticles.get(i).path("clauses").get(0).asText().contains("bấm \"Đồng ý\""), "only the effect article gains the acceptance step");
            } else assertEquals(oldArticles.get(i), newArticles.get(i), "agreed article kept: " + oldArticles.get(i).path("title"));
        }
        assertTrue(newArticles.toString().contains("hotline 1900-0000"), "the dispute article keeps the hotline agreed at confirmation");
        var history = json.readTree((String) reissued.get("revision_history"));
        assertEquals(1, history.size());
        assertEquals(1, history.get(0).path("revision").asInt());
        assertEquals(old, history.get(0).path("snapshot"), "the earlier revision is kept exactly");

        assertThrows(com.carrental.exception.DomainException.class, () -> contracts.requireAcceptedForHandover(id), "handover waits for the new acceptance");
        assertEquals(409, jsonCall(post("/api/v1/bookings/" + id + "/contract/accept"), Map.of("revision", 1), "demo-user"), "an old page cannot accept the new revision");
        assertEquals(409, send(post("/api/v1/bookings/" + id + "/contract/accept"), "demo-user"), "nor a page that names no revision");
        assertEquals(409, jsonCall(post("/api/v1/bookings/" + id + "/contract/accept"), Map.of(), "demo-user"));
        assertEquals(200, jsonCall(post("/api/v1/bookings/" + id + "/contract/accept"), Map.of("revision", 2), "demo-user"), String.valueOf(body));
        contracts.requireAcceptedForHandover(id);

        assertTrue(ids(impact("demo-staff-dn")).isEmpty(), "the car in maintenance no longer carries the trip");
        var notes = jdbc.queryForList("select reason from booking_status_history where booking_id=? and previous_status='CONFIRMED' and next_status='CONFIRMED' order by occurred_at", String.class, id);
        assertEquals(2, notes.size());
        assertTrue(notes.stream().anyMatch(n -> n.contains("Khách đồng ý đổi")), notes.toString()); // same clock instant: order not defined
    }

    @Test
    void declineExpiryAndSupersedingNeverMoveTheBooking() throws Exception {
        String id = confirmedOnV1();
        maintenance();
        assertEquals(200, propose(id, "v3", "demo-staff-dn"));
        String firstProposal = body.path("vehicleSwap").path("id").asText();
        assertEquals(200, propose(id, "v3", "demo-staff-dn"), "a new proposal replaces the open one");
        String second = body.path("vehicleSwap").path("id").asText();
        assertNotEquals(firstProposal, second);
        assertEquals(409, answer(id, firstProposal, "accept", "demo-user"));

        assertEquals(200, answer(id, second, "decline", "demo-user"), String.valueOf(body));
        assertEquals("DECLINED", body.path("vehicleSwap").path("status").asText());
        assertEquals("v1", body.path("vehicleId").asText());
        assertEquals(409, answer(id, second, "accept", "demo-user"));
        var history = json.readTree(jdbc.queryForObject("select vehicle_swap_history from bookings where id=?", String.class, id));
        assertEquals(List.of("SUPERSEDED", "DECLINED"), List.of(history.get(0).path("status").asText(), history.get(1).path("status").asText()));
        assertEquals(1, ((Number) contractRow(id).get("revision")).intValue(), "no reissue without consent");

        assertEquals(200, propose(id, "v3", "demo-staff-dn"));
        String third = body.path("vehicleSwap").path("id").asText();
        clock.value = clock.value.plus(Duration.ofHours(25));
        assertEquals(200, send(get("/api/v1/bookings/" + id), "demo-user"));
        assertEquals("EXPIRED", body.path("booking").path("vehicleSwap").path("status").asText());
        assertEquals(409, answer(id, third, "accept", "demo-user"));
        assertTrue(body.path("message").asText().contains("hết hạn"), String.valueOf(body));
        assertEquals("v1", jdbc.queryForObject("select vehicle_id from bookings where id=?", String.class, id));

        clock.value = Instant.parse("2026-10-26T17:00:00Z"); // 00:00 on 27/10 in Vietnam: the pickup day is over
        assertEquals(409, propose(id, "v3", "demo-staff-dn"));
        assertTrue(body.path("message").asText().contains("thời hạn nhận xe"), String.valueOf(body));
        // The shop could not supply a car: never a no-show (which could forfeit a deposit), only a business cancellation.
        var noShow = Map.of("expectedVersion", bookingVersion(id), "contacted", true, "customerDidNotCancel", true, "notDelivered", true, "reason", "Khách không đến");
        assertEquals(409, jsonCall(post("/api/v1/bookings/" + id + "/no-show"), noShow, "demo-staff-dn"));
        assertTrue(body.path("message").asText().contains("nguyên nhân kinh doanh"), String.valueOf(body));
        jdbc.update("update vehicles set status='ACTIVE' where id='v1'");
        assertEquals(409, jsonCall(post("/api/v1/bookings/" + id + "/no-show"), noShow, "demo-staff-dn"), "an unanswered swap still blocks a no-show after the car is repaired");
        assertEquals("CONFIRMED", status(id));
    }

    @Test
    void replacementMustSuitTheTripTheCustomerAndItsOwnSchedule() throws Exception {
        String id = confirmedOnV1();
        var pending = bookings.create(user, new BookingService.Input("v1", "dn", "dn", null, null, 1300000L, LocalDate.parse("2026-11-05"), LocalDate.parse("2026-11-07")));
        maintenance();
        assertEquals(409, propose(pending.id(), "v3", "demo-staff-dn"), "a hold is cancelled and booked again, not swapped");

        jdbc.update("update vehicles set transmission='MANUAL' where id='v3'");
        assertTrue(candidateIds(id).isEmpty());
        assertEquals(409, propose(id, "v3", "demo-staff-dn"));
        assertTrue(body.path("message").asText().contains("hộp số"), String.valueOf(body));
        jdbc.update("update vehicles set transmission='AUTO',seats=4 where id='v3'");
        assertTrue(candidateIds(id).isEmpty());
        assertEquals(409, propose(id, "v3", "demo-staff-dn"));
        assertTrue(body.path("message").asText().contains("số chỗ"), String.valueOf(body));
        jdbc.update("update vehicles set seats=7,insurance_expires_on=? where id='v3'", LocalDate.of(2026, 10, 27));
        assertTrue(candidateIds(id).isEmpty(), "papers must cover the trip");
        assertEquals(409, propose(id, "v3", "demo-staff-dn"));
        assertTrue(body.path("message").asText().contains("bảo hiểm"), String.valueOf(body));
        jdbc.update("update vehicles set insurance_expires_on=?,status='MAINTENANCE' where id='v3'", LocalDate.of(2030, 12, 31));
        assertTrue(candidateIds(id).isEmpty());
        jdbc.update("update vehicles set status='ACTIVE' where id='v3'");
        assertEquals(List.of("v3"), candidateIds(id), "more seats is fine");

        // v3 gets its own trip over the same days: the proposal waits on nothing, the acceptance re-checks and refuses.
        assertEquals(200, propose(id, "v3", "demo-staff-dn"));
        String proposal = body.path("vehicleSwap").path("id").asText();
        var other = bookings.create(user, new BookingService.Input("v3", "dn", "dn", null, null, 1200000L, LocalDate.parse("2026-11-20"), LocalDate.parse("2026-11-22")));
        var trip = jdbc.queryForMap("select start_at,end_at from bookings where id=?", id); // read first: MySQL refuses a subquery on the updated table
        jdbc.update("update bookings set start_at=?,end_at=?,status='CONFIRMED' where id=?", trip.get("start_at"), trip.get("end_at"), other.id());
        assertFalse(candidateIds(id).contains("v3"));
        assertEquals(409, answer(id, proposal, "accept", "demo-user"));
        assertTrue(body.path("message").asText().startsWith("Lịch của xe thay thế không phù hợp"), String.valueOf(body));
        assertEquals("v1", jdbc.queryForObject("select vehicle_id from bookings where id=?", String.class, id));
        assertEquals(1, ((Number) contractRow(id).get("revision")).intValue(), "rolled back: no reissue");
    }
}
