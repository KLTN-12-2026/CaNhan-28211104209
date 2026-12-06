package com.carrental;

import com.carrental.modules.booking.service.BookingService;
import com.carrental.modules.operation.service.RentalWorkflow;
import com.carrental.modules.user.service.AccountService;
import com.carrental.modules.user.service.LicenseService;
import com.carrental.security.Actor;
import com.carrental.security.TokenService;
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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

@SpringBootTest(properties = {"app.jwt-secret=business-cancel-test-secret-at-least-32-bytes", "app.seed-enabled=true",
    "app.seed-password=BusinessCancelTestOnly123!", "app.deposit-enabled=false", "app.payment-reconcile-ms=86400000",
    "spring.jpa.properties.hibernate.type.preferred_instant_jdbc_type=TIMESTAMP"})
@AutoConfigureMockMvc
@Import(BusinessCancellationHttpTest.TimeConfig.class)
class BusinessCancellationHttpTest {
    static final Path ROOT;
    static {
        try { ROOT = Files.createTempDirectory("business-cancel-synthetic-photos-"); } catch (Exception e) { throw new IllegalStateException(e); }
    }

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry r) {
        String url = System.getenv("KDRIVE_TEST_DB_URL");
        if (url != null) CancelBoundaryTest.verifySafeIsolatedDatabase(url, System.getenv("KDRIVE_TEST_REQUIRED_SCHEMA_PREFIX"),
            System.getenv("KDRIVE_TEST_FIXTURE_MARKER_TOKEN"), System.getenv("KDRIVE_TEST_DB_USER"), System.getenv("KDRIVE_TEST_DB_PASSWORD"));
        r.add("spring.datasource.url", () -> url == null ? "jdbc:h2:mem:businesscancel;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1" : url);
        r.add("spring.datasource.username", () -> url == null ? "sa" : System.getenv("KDRIVE_TEST_DB_USER"));
        r.add("spring.datasource.password", () -> url == null ? "" : System.getenv("KDRIVE_TEST_DB_PASSWORD"));
        r.add("app.license-photo-directory", ROOT::toString);
    }

    static class FixtureClock extends Clock {
        Instant value = Instant.parse("2026-10-23T03:00:00Z");
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId z) { return this; }
        public Instant instant() { return value; }
    }

    @TestConfiguration
    static class TimeConfig { @Bean @Primary FixtureClock businessCancelClock() { return new FixtureClock(); } }

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired FixtureClock clock;
    @Autowired LicenseService licenses;
    @Autowired BookingService bookings;
    @Autowired RentalWorkflow rental;
    @Autowired TokenService tokens;
    @Autowired AccountService accounts;
    final Actor user = new Actor("demo-user", "USER", "Synthetic");
    final Actor staff = new Actor("demo-staff-dn", "STAFF", "Synthetic");

    @BeforeEach
    void setup() {
        CancelBoundaryTest.verifySafeIsolatedDatabase(jdbc);
        for (String t : List.of("payment_events", "payment_refunds", "payment_transactions", "reviews", "incident_events", "incident_cases",
            "vehicle_handover_records", "invoice_items", "invoices", "contracts", "booking_status_history", "bookings"))
            jdbc.update("delete from " + t);
        jdbc.update("update vehicles set current_branch_id='dn',status='ACTIVE' where id='v1'");
        clock.value = Instant.parse("2026-10-23T03:00:00Z");
        var old = licenses.mine(user);
        licenses.save(user, new LicenseService.View(null, "SYNTHETIC-BUSINESS-CANCEL-NOT-REAL", "VN_2025", "B", LocalDate.of(2035, 12, 31), false,
            "PENDING", old == null ? 0 : old.version()));
        LicensePhotoFixture.approved(licenses, user);
    }

    /** A one-way booking without a deposit (pickup dn, return hn), confirmed by pickup-branch Staff. */
    BookingService.View confirmedOneWay() {
        var b = bookings.create(user, new BookingService.Input("v1", "dn", "hn", null, null, 2800000L, LocalDate.of(2026, 10, 26), LocalDate.of(2026, 10, 28)));
        assertFalse(b.deposit().required(), "fixture must be a booking without a deposit");
        rental.apply(staff, b.id(), new BookingService.Action("CONFIRMED", b.version(), null, null, false, false));
        return current(b.id());
    }

    BookingService.View current(String id) {
        return bookings.list(user).stream().filter(x -> x.id().equals(id)).findFirst().orElseThrow();
    }

    String bearer(String actorId) { return "Bearer " + tokens.issue(accounts.require(actorId)); }

    int cancel(String actorId, String id, long version, String reason, String kind, Boolean contacted) throws Exception {
        var body = new java.util.LinkedHashMap<String, Object>();
        body.put("next", "CANCELLED"); body.put("version", version); body.put("reason", reason);
        if (kind != null) body.put("cancellationKind", kind);
        if (contacted != null) body.put("customerContacted", contacted);
        return mvc.perform(post("/api/v1/bookings/" + id + "/actions").header("Authorization", bearer(actorId))
            .contentType("application/json").content(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(body)))
            .andReturn().getResponse().getStatus();
    }

    /** Q-NS (4.2): a Staff cancellation with when and how the customer asked; null leaves a field out. */
    int cancelReported(String actorId, String id, long version, String reason, String kind, String reportedAt, String channel) throws Exception {
        var body = new java.util.LinkedHashMap<String, Object>();
        body.put("next", "CANCELLED"); body.put("version", version); body.put("reason", reason); body.put("cancellationKind", kind);
        if (reportedAt != null) body.put("customerReportedAt", reportedAt);
        if (channel != null) body.put("reportChannel", channel);
        if ("BUSINESS".equals(kind)) body.put("customerContacted", true);
        return mvc.perform(post("/api/v1/bookings/" + id + "/actions").header("Authorization", bearer(actorId))
            .contentType("application/json").content(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(body)))
            .andReturn().getResponse().getStatus();
    }

    String cancelledReason(String id) {
        return jdbc.queryForObject("select reason from booking_status_history where booking_id=? and next_status='CANCELLED'", String.class, id);
    }

    int cancelledRows(String id) {
        return jdbc.queryForObject("select count(*) from booking_status_history where booking_id=? and next_status='CANCELLED'", Integer.class, id);
    }

    String kind(String id) { return jdbc.queryForObject("select cancellation_kind from bookings where id=?", String.class, id); }

    @Test
    void businessCancellationNeedsAReasonAContactedCustomerAndThePickupBranch() throws Exception {
        var b = confirmedOneWay();
        assertEquals("CONFIRMED", b.status());
        // 23/10, three days before pickup: the pickup branch learns the car cannot be delivered.
        assertEquals(403, cancel("demo-staff-hn", b.id(), b.version(), "Synthetic: chi nhánh trả không hủy", "BUSINESS", true),
            "the return branch reads the booking but does not cancel it");
        assertEquals(400, cancel("demo-staff-dn", b.id(), b.version(), "Synthetic: xe hỏng", "BUSINESS", false), "contact must be confirmed");
        assertEquals(400, cancel("demo-staff-dn", b.id(), b.version(), "Synthetic: xe hỏng", "BUSINESS", null));
        assertEquals(400, cancel("demo-staff-dn", b.id(), b.version(), "  ", "BUSINESS", true), "a reason is required");
        assertEquals(400, cancel("demo-staff-dn", b.id(), b.version(), "Synthetic", "NO_SHOW", true), "no-show has its own action");
        assertEquals(400, cancel("demo-staff-dn", b.id(), b.version(), "Synthetic", "EARLY_USER", true));
        assertEquals("CONFIRMED", current(b.id()).status());
        assertNull(kind(b.id()));

        assertEquals(200, cancel("demo-staff-dn", b.id(), b.version(), "Synthetic: xe hỏng, đã gọi báo khách", "BUSINESS", true));
        assertEquals("CANCELLED", current(b.id()).status());
        assertEquals("BUSINESS", kind(b.id()));
        assertEquals("Synthetic: xe hỏng, đã gọi báo khách", jdbc.queryForObject(
            "select reason from booking_status_history where booking_id=? and next_status='CANCELLED'", String.class, b.id()));
        assertEquals(0, jdbc.queryForObject("select count(*) from payment_refunds where booking_id=?", Integer.class, b.id()),
            "no deposit, nothing to refund");
    }

    @Test
    void cancellationsWithoutACauseKeepWorkingAndTheCustomerCannotChooseTheCause() throws Exception {
        var staffCancel = confirmedOneWay();
        assertEquals(200, cancel("demo-staff-dn", staffCancel.id(), staffCancel.version(), "Synthetic: khách gọi hủy", null, null));
        assertNull(kind(staffCancel.id()), "a booking without deposit may still be cancelled without a cause");

        setup();
        var own = confirmedOneWay();
        assertEquals(200, cancel("demo-user", own.id(), own.version(), "Synthetic: đổi kế hoạch", "BUSINESS", true));
        assertNull(kind(own.id()), "the customer cannot mark a cancellation as the business's");

        setup();
        var admin = confirmedOneWay();
        assertEquals(400, cancel("demo-admin", admin.id(), admin.version(), "Synthetic", "BUSINESS", false));
        assertEquals(200, cancel("demo-admin", admin.id(), admin.version(), "Synthetic: Admin hủy thay chi nhánh", "BUSINESS", true));
        assertEquals("BUSINESS", kind(admin.id()));

        setup();
        var late = confirmedOneWay();
        clock.value = Instant.parse("2026-10-25T05:00:00Z"); // 12 hours before the pickup day starts in Vietnam
        assertEquals(200, cancel("demo-staff-dn", late.id(), late.version(), "Synthetic: khách xin hủy sát giờ", "LATE_CUSTOMER", null));
        assertEquals("LATE_CUSTOMER", kind(late.id()), "under 24 hours before the pickup day the customer cause stays late");
    }

    // Pickup 26/10/2026 (Vietnam): the pickup day ends at 2026-10-26T17:00:00Z.
    static final String DAY_END = "2026-10-26T17:00:00Z", LAST_SECOND = "2026-10-26T16:59:59Z";

    @Test
    void qnsAfterThePickupDayStaffMustRecordWhenAndHowTheCustomerAsked() throws Exception {
        var b = confirmedOneWay();
        clock.value = Instant.parse(DAY_END); // 00:00 on 27/10 in Vietnam: the pickup day is over
        String id = b.id(); long v = b.version();
        assertEquals(400, cancelReported("demo-staff-dn", id, v, "Synthetic: khách báo hủy", "LATE_CUSTOMER", null, null), "both fields required");
        assertEquals(400, cancelReported("demo-staff-dn", id, v, "Synthetic", "LATE_CUSTOMER", LAST_SECOND, null), "channel missing");
        assertEquals(400, cancelReported("demo-staff-dn", id, v, "Synthetic", "LATE_CUSTOMER", null, "PHONE"), "time missing");
        assertEquals(400, cancelReported("demo-staff-dn", id, v, "Synthetic", "LATE_CUSTOMER", LAST_SECOND, "EMAIL"), "unknown channel");
        assertEquals(400, cancelReported("demo-staff-dn", id, v, "Synthetic", "LATE_CUSTOMER", "2026-10-27T03:00:00Z", "PHONE"), "in the future");
        assertEquals(400, cancelReported("demo-staff-dn", id, v, "Synthetic", "LATE_CUSTOMER", "2026-10-22T03:00:00Z", "PHONE"), "before the booking existed");
        assertEquals(400, cancelReported("demo-staff-dn", id, v, "Synthetic", "LATE_CUSTOMER", DAY_END, "PHONE"),
            "first asked at 00:00 after the pickup day: a no-show, not a cancellation");
        assertEquals("CONFIRMED", current(id).status(), "refused requests change nothing");
        assertEquals(0, cancelledRows(id));
        assertNull(kind(id));

        // Asked at 23:59:59 on the pickup day, entered late by Staff: still a customer cancellation.
        assertEquals(200, cancelReported("demo-staff-dn", id, v, "Synthetic: khách gọi hủy tối ngày nhận", "LATE_CUSTOMER", LAST_SECOND, "PHONE"));
        assertEquals("CANCELLED", current(id).status());
        assertEquals("LATE_CUSTOMER", kind(id));
        assertEquals("Synthetic: khách gọi hủy tối ngày nhận | Khách báo hủy lúc 23:59 26/10/2026 (giờ Việt Nam) qua Điện thoại/hotline",
            cancelledReason(id));
    }

    @Test
    void qnsWithinThePickupDayTheRecordIsOptionalAndTheReportTimeSetsThe24HourMark() throws Exception {
        var plain = confirmedOneWay();
        clock.value = Instant.parse("2026-10-25T10:00:00Z"); // 17:00 on 25/10, 7 hours before the pickup day
        assertEquals(200, cancelReported("demo-staff-dn", plain.id(), plain.version(), "Synthetic: khách xin hủy", "LATE_CUSTOMER", null, null));
        assertEquals("LATE_CUSTOMER", kind(plain.id()));
        assertEquals("Synthetic: khách xin hủy", cancelledReason(plain.id()), "nothing added without a record");

        setup();
        var reported = confirmedOneWay();
        clock.value = Instant.parse("2026-10-25T10:00:00Z");
        // The customer messaged 31 hours before the pickup day; Staff enters it later: counted as an early cancellation.
        assertEquals(400, cancelReported("demo-staff-dn", reported.id(), reported.version(), "Synthetic", "LATE_CUSTOMER", "2026-10-25T10:00:01Z", "CHAT"),
            "a time given within the day is still checked");
        assertEquals(200, cancelReported("demo-staff-dn", reported.id(), reported.version(), "Synthetic: khách nhắn hủy hôm trước",
            "LATE_CUSTOMER", "2026-10-24T10:00:00Z", "CHAT"));
        assertEquals("EARLY_USER", kind(reported.id()), "the 24-hour mark counts from the customer's message");
        assertEquals("Synthetic: khách nhắn hủy hôm trước | Khách báo hủy lúc 17:00 24/10/2026 (giờ Việt Nam) qua Tin nhắn/chat",
            cancelledReason(reported.id()));
    }

    @Test
    void qnsLeavesBusinessCancellationsAndAdminUnchanged() throws Exception {
        var business = confirmedOneWay();
        clock.value = Instant.parse(DAY_END);
        assertEquals(200, cancelReported("demo-staff-dn", business.id(), business.version(), "Synthetic: xe hỏng", "BUSINESS", null, null));
        assertEquals("BUSINESS", kind(business.id()));
        assertEquals("Synthetic: xe hỏng", cancelledReason(business.id()));

        setup();
        var admin = confirmedOneWay();
        clock.value = Instant.parse(DAY_END);
        assertEquals(200, cancelReported("demo-admin", admin.id(), admin.version(), "Synthetic: Admin xử lý", "LATE_CUSTOMER", null, null),
            "the existing Admin exception is not checked");
        assertEquals("LATE_CUSTOMER", kind(admin.id()));
    }

    /** OP-06: a confirmed round trip at dn (Staff hn works at neither end). */
    BookingService.View confirmedRoundTrip() {
        var input = new BookingService.Input("v1", "dn", "dn", null, null, null, LocalDate.of(2026, 10, 26), LocalDate.of(2026, 10, 28));
        long total = bookings.quote(user, input).total();
        var b = bookings.create(user, new BookingService.Input("v1", "dn", "dn", null, null, total, LocalDate.of(2026, 10, 26), LocalDate.of(2026, 10, 28)));
        rental.apply(staff, b.id(), new BookingService.Action("CONFIRMED", b.version(), null, null, false, false));
        return current(b.id());
    }

    long version(String id) { return jdbc.queryForObject("select version from bookings where id=?", Long.class, id); }

    @Test
    void op06OnlyPickupBranchStaffCancelAndRefusalsLeaveTheBookingAsItWas() throws Exception {
        var oneWay = confirmedOneWay();
        long before = version(oneWay.id());
        assertEquals(403, cancel("demo-staff-hn", oneWay.id(), oneWay.version(), "Synthetic: chi nhánh trả", "LATE_CUSTOMER", null), "return-branch Staff");
        assertEquals("CONFIRMED", current(oneWay.id()).status());
        assertEquals(before, version(oneWay.id()), "a refused cancellation writes nothing");
        assertEquals(0, cancelledRows(oneWay.id()));
        assertNull(kind(oneWay.id()));
        assertEquals(200, cancel("demo-staff-dn", oneWay.id(), oneWay.version(), "Synthetic: chi nhánh nhận hủy", "LATE_CUSTOMER", null));

        setup();
        var round = confirmedRoundTrip();
        assertEquals(403, cancel("demo-staff-hn", round.id(), round.version(), "Synthetic: chi nhánh ngoài tuyến", "LATE_CUSTOMER", null), "Staff outside the route");
        assertEquals("CONFIRMED", current(round.id()).status());
        assertEquals(200, cancel("demo-admin", round.id(), round.version(), "Synthetic: Admin hủy", "LATE_CUSTOMER", null), "Admin keeps the exception");
    }

    @Test
    void op06TheCustomerCancelsUntilExactly24HoursBeforePickup() throws Exception {
        var late = confirmedOneWay();
        clock.value = Instant.parse("2026-10-24T17:00:01Z"); // pickup day starts 2026-10-25T17:00:00Z
        assertEquals(400, cancel("demo-user", late.id(), late.version(), "Synthetic: khách tự hủy", null, null), "under 24 hours");
        assertEquals("CONFIRMED", current(late.id()).status());
        clock.value = Instant.parse("2026-10-24T17:00:00Z");
        assertEquals(200, cancel("demo-user", late.id(), late.version(), "Synthetic: khách tự hủy", null, null), "exactly 24 hours");
        assertEquals("CANCELLED", current(late.id()).status());
    }
}
