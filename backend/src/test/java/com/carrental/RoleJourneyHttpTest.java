package com.carrental;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import com.carrental.modules.auth.service.EmailOtpSender;
import com.carrental.modules.booking.service.BookingService;
import com.carrental.modules.user.entity.Account;
import com.carrental.modules.user.repository.AccountRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * TS1-C (27/11/2026): role journeys end to end over HTTP with every current flag on together — QR deposit (policy v2), remaining
 * rent before handover, the customer's contract acceptance and the same-branch return policy. Customers self-register and verify
 * the OTP; Staff accounts, their branches and every vehicle are created by Admin through the API. A fixed test clock moves each
 * journey through its days; every milestone is read back from the database, and every refusal checks status, message and that
 * nothing was written.
 * Expected values are written by hand from docs/modules/booking-deposit.md, rental-balance.md, return-policy.md,
 * email-verification.md, docs/requirements/use-cases.md and decisions.md (650 000 đ/day; 2 days; 30% deposit; one-way fee 1 500 000 đ).
 */
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:role-journey;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
    "spring.datasource.username=sa", "spring.datasource.password=",
    "app.jwt-secret=role-journey-test-only-secret-at-least-32-bytes",
    "app.email-otp-secret=role-journey-otp-only-secret-at-least-32-bytes",
    "app.mail.mode=dev-log", "app.seed-enabled=true", "app.seed-password=JourneyFixtureOnly123!",
    "app.deposit-enabled=true", "app.deposit-method=DEMO_QR_MANUAL", "app.rental-balance-enabled=true",
    "app.return-policy-enabled=true", "app.contract-acceptance-enabled=true", "app.payment-reconcile-ms=86400000",
    "app.ai-recommendation-enabled=false", "app.qwen-parser-enabled=false", "app.gemini-parser-enabled=false", "app.ai-routing-enabled=false",
    "spring.jpa.properties.hibernate.type.preferred_instant_jdbc_type=TIMESTAMP"
})
@AutoConfigureMockMvc
@Import(RoleJourneyHttpTest.Config.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RoleJourneyHttpTest {
    static final String PASSWORD = "JourneyFixtureOnly123!";
    static final long DAILY = 650000, RENT = 1300000, DEPOSIT = 390000, ROUTE_FEE = 1500000;
    static final String TERMS = "contract-2026-11-12-v2";
    static final Path PHOTOS = photoDirectory();
    static Path photoDirectory() {
        try { return Files.createTempDirectory("ts1-c-journey-photos-"); } catch (Exception e) { throw new IllegalStateException(e); }
    }

    static class FixtureClock extends Clock {
        Instant value = Instant.parse("2026-12-01T03:00:00Z");
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId z) { return this; }
        public Instant instant() { return value; }
    }
    static class CaptureSender implements EmailOtpSender {
        final Map<String, String> codes = new HashMap<>();
        public void send(String recipient, String code) { codes.put(recipient, code); }
    }
    @TestConfiguration static class Config {
        @Bean @Primary FixtureClock journeyClock() { return new FixtureClock(); }
        @Bean @Primary CaptureSender journeySender() { return new CaptureSender(); }
    }

    @DynamicPropertySource static void database(DynamicPropertyRegistry r) {
        String url = System.getenv("KDRIVE_TEST_DB_URL");
        if (url != null) {
            CancelBoundaryTest.verifySafeIsolatedDatabase(url, System.getenv("KDRIVE_TEST_REQUIRED_SCHEMA_PREFIX"),
                System.getenv("KDRIVE_TEST_FIXTURE_MARKER_TOKEN"), System.getenv("KDRIVE_TEST_DB_USER"), System.getenv("KDRIVE_TEST_DB_PASSWORD"));
            r.add("spring.datasource.url", () -> url);
            r.add("spring.datasource.username", () -> System.getenv("KDRIVE_TEST_DB_USER"));
            r.add("spring.datasource.password", () -> System.getenv("KDRIVE_TEST_DB_PASSWORD"));
        }
        r.add("app.license-photo-directory", () -> PHOTOS.toString());
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired AccountRepository accounts;
    @Autowired FixtureClock clock;
    @Autowired CaptureSender sender;
    @Autowired org.springframework.security.crypto.password.PasswordEncoder encoder;

    /** Bearer tokens obtained through register/login; Admin is the only account inserted directly. */
    String admin, sp, sr;
    String spId, srId;
    int serial;

    @BeforeAll void staffCreatedByAdmin() throws Exception {
        CancelBoundaryTest.verifySafeIsolatedDatabase(jdbc);
        if (System.getenv("KDRIVE_TEST_DB_URL") != null) {
            try (var c = jdbc.getDataSource().getConnection()) {
                assertEquals("MySQL", c.getMetaData().getDatabaseProductName());
                assertEquals(System.getenv("KDRIVE_TEST_EXPECTED_SCHEMA"), c.getCatalog());
            }
        }
        Account a = new Account(); a.email = "journey-admin-" + UUID.randomUUID() + "@example.test"; a.fullName = "Journey Admin";
        a.passwordHash = encoder.encode(PASSWORD); a.status = "ACTIVE"; a.role = "ADMIN"; a.emailVerificationRequired = false;
        accounts.saveAndFlush(a);
        admin = login(a.email);
        // Admin creates the pickup (dn) and return (hn) Staff and assigns them; they log in with the password Admin set.
        spId = staff("dn"); sp = login(accounts.findById(spId).orElseThrow().email);
        srId = staff("hn"); sr = login(accounts.findById(srId).orElseThrow().email);
        for (String token : List.of(sp, sr)) {
            var me = call(token, HttpMethod.GET, "/auth/me", null, 200);
            assertEquals("STAFF", me.path("role").asText());
        }
        var mine = call(sp, HttpMethod.GET, "/me/branches", null, 200);
        assertEquals(1, mine.size()); assertEquals("dn", mine.get(0).asText());
    }

    String staff(String branch) throws Exception {
        String email = "journey-staff-" + branch + "-" + UUID.randomUUID() + "@example.test";
        String id = call(admin, HttpMethod.POST, "/admin/accounts", m("email", email, "fullName", "Journey Staff " + branch, "password", PASSWORD), 200).path("id").asText();
        call(admin, HttpMethod.POST, "/admin/staff-branches", m("userId", id, "branchId", branch), 200);
        assertEquals("STAFF", jdbc.queryForObject("select role from users where id=?", String.class, id));
        assertEquals(List.of(branch), jdbc.queryForList("select branch_id from staff_branches where user_id=?", String.class, id));
        return id;
    }

    String login(String email) throws Exception {
        return call(null, HttpMethod.POST, "/auth/login", m("email", email, "password", PASSWORD), 200).path("token").asText();
    }

    /** Admin adds a 650 000 đ/day car at Đà Nẵng (same brand, category, seats and gearbox as the seed car). */
    String vehicle() throws Exception {
        int n = ++serial;
        var r = call(admin, HttpMethod.POST, "/admin/vehicles", m("name", "Journey car " + n, "plate", "JRN-" + n + "-" + UUID.randomUUID().toString().substring(0, 6),
            "brandId", "toyota", "categoryId", "sedan", "homeBranchId", "dn", "seats", 5, "transmission", "AUTO", "dailyPrice", DAILY,
            "status", "ACTIVE", "description", "TS1-C synthetic vehicle"), 200);
        String id = r.path("id").asText();
        var row = jdbc.queryForMap("select current_branch_id,status,daily_price from vehicles where id=?", id);
        assertEquals("dn", row.get("current_branch_id")); assertEquals("ACTIVE", row.get("status")); assertEquals(DAILY, ((Number) row.get("daily_price")).longValue());
        return id;
    }

    record Customer(String id, String token, String email) {}

    /** Self-registration, declared license and both photos; verified with the e-mailed OTP unless {@code verify} is false. */
    Customer customer(boolean verify) throws Exception {
        String email = "journey-user-" + UUID.randomUUID() + "@example.test";
        var r = call(null, HttpMethod.POST, "/auth/register", m("email", email, "password", PASSWORD, "fullName", "Journey customer"), 201);
        assertFalse(r.at("/user/emailVerified").asBoolean());
        var c = new Customer(r.at("/user/id").asText(), r.path("token").asText(), email);
        var account = accounts.findById(c.id).orElseThrow();
        assertEquals("USER", account.role); assertTrue(account.emailVerificationRequired); assertNull(account.emailVerifiedAt);
        assertNotNull(sender.codes.get(email), "OTP delivered");
        var license = call(c.token, HttpMethod.PUT, "/me/license", m("licenseNumber", "JRN-" + c.id.substring(0, 8), "scheme", "VN_2025",
            "licenseClass", "B", "expiresOn", "2031-12-31", "automaticOnly", false, "version", 0), 200);
        var upload = multipart(HttpMethod.PUT, "/api/v1/me/license/photos").file(LicensePhotoFixture.image("front")).file(LicensePhotoFixture.image("back"))
            .param("version", String.valueOf(license.path("version").asLong()));
        perform(upload, c.token, 200);
        assertEquals("PENDING", jdbc.queryForObject("select photo_review_status from driver_licenses where user_id=?", String.class, c.id));
        if (verify) verifyEmail(c);
        return c;
    }

    void verifyEmail(Customer c) throws Exception {
        var v = call(c.token, HttpMethod.POST, "/auth/email/verify", m("code", sender.codes.get(c.email)), 200);
        assertTrue(v.path("emailVerified").asBoolean());
        assertNotNull(accounts.findById(c.id).orElseThrow().emailVerifiedAt);
    }

    Map<String, Object> bookingBody(String vehicle, String returnBranch, LocalDate pickup, LocalDate back, long expectedTotal) {
        var body = m("vehicleId", vehicle, "pickupBranchId", "dn", "returnBranchId", returnBranch, "pickupDate", pickup.toString(),
            "returnDate", back.toString(), "expectedTotal", expectedTotal);
        body.put("returnPolicyVersion", "return-v2"); body.put("returnPolicyAccepted", true);
        return body;
    }

    /** Customer books; SP approves the photos and the deposit; the customer reports the transfer; SP verifies 390 000 đ. */
    String confirmed(Customer c, String vehicle, String returnBranch, LocalDate pickup, LocalDate back, long total) throws Exception {
        String id = call(c.token, HttpMethod.POST, "/bookings", bookingBody(vehicle, returnBranch, pickup, back, total), 201).path("id").asText();
        var row = jdbc.queryForMap("select user_id,status,total,deposit_required,deposit_amount,deposit_policy,rental_balance_policy from bookings where id=?", id);
        assertEquals(c.id, row.get("user_id")); assertEquals("PENDING", row.get("status"));
        assertEquals(total, ((Number) row.get("total")).longValue()); assertEquals(Boolean.TRUE, row.get("deposit_required"));
        assertEquals(DEPOSIT, ((Number) row.get("deposit_amount")).longValue(), "30% of the rent, route fee excluded");
        assertEquals("demo-qr-manual-30-v2", row.get("deposit_policy"));
        assertNotNull(row.get("rental_balance_policy"));
        long licenseVersion = jdbc.queryForObject("select version from driver_licenses where user_id=?", Long.class, c.id);
        call(sp, HttpMethod.POST, "/bookings/" + id + "/license-photo-review", m("version", licenseVersion, "approve", true, "reason", "Ảnh hai mặt rõ, khớp GPLX"), 200);
        assertEquals("APPROVED", jdbc.queryForObject("select photo_review_status from driver_licenses where user_id=?", String.class, c.id));
        call(sp, HttpMethod.POST, "/bookings/" + id + "/deposit/approve", m("expectedVersion", version(id)), 200);
        assertEquals(1, count("select count(*) from payment_events where booking_id=? and kind='DEPOSIT_APPROVED_QR'", id));
        String at = clock.instant().toString();
        call(c.token, HttpMethod.POST, "/bookings/" + id + "/deposit/report", m("transactionRef", "JRN-R-" + id.substring(0, 8), "transferTime", at,
            "transferNote", BookingService.requestCode(id), "sourceAccount", "DEMO-PAYER", "idempotencyKey", UUID.randomUUID().toString()), 200);
        assertEquals(1, count("select count(*) from payment_events where booking_id=? and kind='TRANSFER_REPORTED'", id));
        call(sp, HttpMethod.POST, "/bookings/" + id + "/deposit/verify", m("transactionRef", "JRN-V-" + id.substring(0, 8), "amountVnd", DEPOSIT,
            "transferTime", at, "transferNote", BookingService.requestCode(id), "sourceAccount", "DEMO-PAYER",
            "idempotencyKey", UUID.randomUUID().toString(), "expectedVersion", version(id), "verified", true), 200);
        assertEquals("CONFIRMED", col(id, "status"), "a full 30% deposit confirms the booking by itself");
        assertEquals(1, count("select count(*) from payment_transactions where booking_id=? and amount=? and status='SUCCEEDED'", id, DEPOSIT));
        assertEquals(1, count("select count(*) from contracts where booking_id=?", id));
        assertEquals(TERMS, jdbc.queryForObject("select terms_version from contracts where booking_id=?", String.class, id));
        assertNull(jdbc.queryForObject("select accepted_at from contracts where booking_id=?", Object.class, id));
        return id;
    }

    Map<String, Object> rent(long amount, String id) {
        return m("amountVnd", amount, "method", "CASH", "reference", "PT-" + UUID.randomUUID().toString().substring(0, 8),
            "idempotencyKey", UUID.randomUUID().toString(), "expectedVersion", version(id), "confirmed", true);
    }
    Map<String, Object> handover(String id) {
        return m("next", "IN_PROGRESS", "version", version(id), "condition", "Xe sạch, đủ giấy tờ", "licenseChecked", true, "fuelLevel", 6, "odometerKm", 12000);
    }

    // ------------------------------------------------------------------ J1
    @Test
    void sameBranchJourneyFromRegistrationToLateReturnInvoiceAndModeratedReview() throws Exception {
        clock.value = Instant.parse("2026-12-01T03:00:00Z");
        String car = vehicle();
        LocalDate pickup = LocalDate.of(2026, 12, 5), back = LocalDate.of(2026, 12, 7);
        // Registration: an unverified customer may quote but not book.
        var c = customer(false);
        var quote = call(c.token, HttpMethod.POST, "/bookings/quote", bookingBody(car, "dn", pickup, back, RENT), 200);
        assertEquals(RENT, quote.path("total").asLong()); assertEquals(2, quote.path("rentalDays").asInt());
        var refused = refused(c.token, HttpMethod.POST, "/bookings", bookingBody(car, "dn", pickup, back, RENT), 403, "Bạn cần xác thực email trước khi dùng chức năng này.");
        assertEquals("EMAIL_NOT_VERIFIED", refused.path("code").asText());
        verifyEmail(c);
        String id = confirmed(c, car, "dn", pickup, back, RENT);
        var contract = call(c.token, HttpMethod.GET, "/bookings/" + id + "/contract", null, 200);
        assertEquals(RENT - DEPOSIT, json.readTree(contract.get(0).path("snapshot").asText()).path("remainingRent").asLong());

        // Pickup day 05/12, 10:00 Vietnam: the gates hold in order — remaining rent, then the customer's "Đồng ý".
        clock.value = Instant.parse("2026-12-05T03:00:00Z");
        var noRent = refused(sp, HttpMethod.POST, "/bookings/" + id + "/actions", handover(id), 400, null);
        assertTrue(noRent.path("message").asText().contains(String.valueOf(RENT - DEPOSIT)), noRent.toString());
        // rental-balance.md: a wrong amount is 409 and nothing is recorded.
        refused(sp, HttpMethod.POST, "/bookings/" + id + "/rental-balance", rent(RENT, id), 409, null);
        call(sp, HttpMethod.POST, "/bookings/" + id + "/rental-balance", rent(RENT - DEPOSIT, id), 200);
        assertEquals(RENT - DEPOSIT, ((Number) col(id, "rental_balance_amount")).longValue());
        refused(sp, HttpMethod.POST, "/bookings/" + id + "/actions", handover(id), 409, "Khách chưa bấm Đồng ý hợp đồng trên hệ thống; chưa thể bàn giao xe.");
        refused(sp, HttpMethod.POST, "/bookings/" + id + "/contract/accept", m(), 403, "Không có quyền thực hiện thao tác.");
        call(c.token, HttpMethod.POST, "/bookings/" + id + "/contract/accept", m(), 200);
        assertNotNull(jdbc.queryForObject("select accepted_at from contracts where booking_id=?", Object.class, id));
        call(sp, HttpMethod.POST, "/bookings/" + id + "/actions", handover(id), 200);
        assertEquals("IN_PROGRESS", col(id, "status"));
        var handed = jdbc.queryForMap("select kind,branch_id,actor_id,fuel_level,odometer_km from vehicle_handover_records where booking_id=?", id);
        assertEquals("HANDOVER", handed.get("kind")); assertEquals("dn", handed.get("branch_id")); assertEquals(spId, handed.get("actor_id"));
        assertEquals(12000L, ((Number) handed.get("odometer_km")).longValue());

        // Returned on 08/12, one Vietnam day after the booked return day: 1 × 650 000 đ + 65 000 đ penalty, collected before completion.
        clock.value = Instant.parse("2026-12-08T03:00:00Z");
        var preview = call(sp, HttpMethod.GET, "/bookings/" + id + "/return-preview", null, 200);
        assertEquals(715000, preview.at("/assessment/amountVnd").asLong());
        assertEquals(650000, preview.at("/assessment/lateRent").asLong());
        assertEquals(65000, preview.at("/assessment/latePenalty").asLong());
        assertEquals("2026-12-08", preview.at("/assessment/actualReturnDate").asText());
        call(sp, HttpMethod.POST, "/bookings/" + id + "/actions", m("next", "RETURNED", "version", preview.path("version").asLong(), "condition", "Xe trả đủ",
            "returnPreviewDate", "2026-12-08", "expectedLateAmount", 715000, "fuelLevel", 5, "odometerKm", 12150), 200);
        assertEquals("RETURNED", col(id, "status")); assertEquals("dn", col(id, "actual_return_branch_id"));
        refused(sp, HttpMethod.POST, "/bookings/" + id + "/actions", m("next", "COMPLETED", "version", version(id)), 409,
            "Khoản vượt hạn chưa thu. Chưa thể hoàn tất đơn; cần xử lý khoản còn phải thu.");
        assertEquals(0, count("select count(*) from invoices where booking_id=?", id));
        call(sp, HttpMethod.POST, "/bookings/" + id + "/return-settlements", m("kind", "RECEIPT", "amountVnd", 715000, "reason", "Thu khoản vượt hạn 1 ngày",
            "expectedVersion", version(id), "idempotencyKey", UUID.randomUUID().toString(), "confirmed", true, "method", "CASH", "reference", "VH-" + id.substring(0, 8)), 200);
        call(sp, HttpMethod.POST, "/bookings/" + id + "/actions", m("next", "COMPLETED", "version", version(id)), 200);
        assertEquals("COMPLETED", col(id, "status"));
        var invoice = call(c.token, HttpMethod.GET, "/bookings/" + id + "/invoice", null, 200);
        assertEquals(1, invoice.size());
        assertEquals(RENT + 715000, invoice.get(0).path("total").asLong(), "rent + late amount (return-policy.md)");
        assertEquals(0, count("select count(*) from payment_transactions where booking_id=? and amount<>?", id, DEPOSIT), "rent and late amount stay out of the deposit ledger");
        var car1 = jdbc.queryForMap("select current_branch_id,status from vehicles where id=?", car);
        assertEquals("dn", car1.get("current_branch_id")); assertEquals("ACTIVE", car1.get("status"));
        assertEquals(List.of("PENDING", "CONFIRMED", "IN_PROGRESS", "RETURNED", "COMPLETED"), history(id));

        // Review by the customer; Admin hides it and the public list of the car no longer shows it.
        call(c.token, HttpMethod.POST, "/reviews", m("bookingId", id, "rating", 5, "content", "TS1-C: xe sạch, giao đúng giờ"), 200);
        assertTrue(call(null, HttpMethod.GET, "/vehicles/" + car + "/reviews", null, 200).toString().contains("TS1-C: xe sạch, giao đúng giờ"));
        String review = jdbc.queryForObject("select id from reviews where booking_id=?", String.class, id);
        refused(sp, HttpMethod.PATCH, "/admin/reviews/" + review, m("hidden", true, "version", 0), 403, "Không có quyền truy cập.");
        call(admin, HttpMethod.PATCH, "/admin/reviews/" + review, m("hidden", true, "version", 0), 200);
        var moderated = jdbc.queryForMap("select hidden,moderated_by from reviews where id=?", review);
        assertEquals(Boolean.TRUE, moderated.get("hidden")); assertNotNull(moderated.get("moderated_by"));
        assertFalse(call(null, HttpMethod.GET, "/vehicles/" + car + "/reviews", null, 200).toString().contains("TS1-C: xe sạch, giao đúng giờ"));
    }

    // ------------------------------------------------------------------ J2
    @Test
    void oneWayJourneyReturnsAtTheOtherBranchThenTheIncidentGoesThroughClaimAndDispute() throws Exception {
        clock.value = Instant.parse("2026-12-01T03:00:00Z");
        String car = vehicle();
        LocalDate pickup = LocalDate.of(2026, 12, 5), back = LocalDate.of(2026, 12, 7);
        var c = customer(true);
        long total = RENT + ROUTE_FEE;
        assertEquals(total, call(c.token, HttpMethod.POST, "/bookings/quote", bookingBody(car, "hn", pickup, back, total), 200).path("total").asLong());
        String id = confirmed(c, car, "hn", pickup, back, total);
        long remaining = total - DEPOSIT;
        assertEquals(remaining, json.readTree(call(c.token, HttpMethod.GET, "/bookings/" + id + "/contract", null, 200).get(0).path("snapshot").asText()).path("remainingRent").asLong());

        clock.value = Instant.parse("2026-12-05T03:00:00Z");
        call(sp, HttpMethod.POST, "/bookings/" + id + "/rental-balance", rent(remaining, id), 200);
        call(c.token, HttpMethod.POST, "/bookings/" + id + "/contract/accept", m(), 200);
        refused(sr, HttpMethod.POST, "/bookings/" + id + "/actions", handover(id), 403, "Không có quyền thực hiện thao tác.");
        call(sp, HttpMethod.POST, "/bookings/" + id + "/actions", handover(id), 200);

        // Back on time at Hà Nội: only the return branch receives it; v2 also applies to one-way bookings.
        clock.value = Instant.parse("2026-12-07T03:00:00Z");
        var returned = m("next", "RETURNED", "version", version(id), "condition", "Xe trả tại Hà Nội", "fuelLevel", 5, "odometerKm", 12900);
        refused(sp, HttpMethod.POST, "/bookings/" + id + "/actions", returned, 403, "Không có quyền thực hiện thao tác.");
        var preview = call(sr, HttpMethod.GET, "/bookings/" + id + "/return-preview", null, 200);
        assertEquals(0, preview.at("/assessment/lateTotal").asLong());
        returned.put("returnPreviewDate", "2026-12-07"); returned.put("expectedLateAmount", 0);
        call(sr, HttpMethod.POST, "/bookings/" + id + "/actions", returned, 200);
        assertEquals("hn", col(id, "actual_return_branch_id"));
        assertEquals("hn", jdbc.queryForObject("select current_branch_id from vehicles where id=?", String.class, car), "the car is now at the return branch");
        var back1 = jdbc.queryForMap("select branch_id,actor_id,odometer_km from vehicle_handover_records where booking_id=? and kind='RETURN'", id);
        assertEquals("hn", back1.get("branch_id")); assertEquals(srId, back1.get("actor_id"));
        refused(sp, HttpMethod.POST, "/bookings/" + id + "/actions", m("next", "COMPLETED", "version", version(id)), 403, "Không có quyền thực hiện thao tác.");
        call(sr, HttpMethod.POST, "/bookings/" + id + "/actions", m("next", "COMPLETED", "version", version(id)), 200);
        assertEquals(total, call(c.token, HttpMethod.GET, "/bookings/" + id + "/invoice", null, 200).get(0).path("total").asLong());

        // Incident reported later; occurred_at must lie inside the actual custody (handover 05/12 03:00Z → return 07/12 03:00Z).
        clock.value = Instant.parse("2026-12-07T05:00:00Z");
        long payments = count("select count(*) from payment_transactions where booking_id=?", id), refunds = count("select count(*) from payment_refunds where booking_id=?", id);
        refused(c.token, HttpMethod.POST, "/incidents", m("bookingId", id, "kind", "DAMAGE", "occurredAt", "2026-12-04T03:00:00Z", "description", "Trầy cửa sau",
            "evidenceReference", null, "blockVehicle", false), 400, "Thời điểm sự việc phải trong thời gian khách giữ xe thực tế.");
        var created = call(c.token, HttpMethod.POST, "/incidents", m("bookingId", id, "kind", "DAMAGE", "occurredAt", "2026-12-06T03:00:00Z",
            "description", "Trầy cửa sau", "evidenceReference", null, "blockVehicle", false), 200);
        String incident = created.path("id").asText();
        assertEquals("OPEN", created.path("status").asText());
        assertEquals(Instant.parse("2026-12-07T05:00:00Z"), Instant.parse(created.path("reportedAt").asText()), "reported later than it occurred");
        assertEquals(Instant.parse("2026-12-06T03:00:00Z"), Instant.parse(created.path("occurredAt").asText()));
        String url = "/incidents/" + incident + "/actions";
        refused(sr, HttpMethod.POST, url, assess(0, 2000000, 500000, 1600000), 400, "Khoản yêu cầu phải trong thiệt hại còn lại sau chi trả bên khác.");
        tick();
        call(sr, HttpMethod.POST, url, assess(0, 2000000, 500000, 1500000), 200);
        refused(c.token, HttpMethod.POST, url, step("DISPUTED", 1), 403, "Không có quyền thực hiện thao tác.");
        refused(sr, HttpMethod.POST, url, step("CLAIMED", 1), 403, "Không có quyền thực hiện thao tác.");
        tick();
        refused(admin, HttpMethod.POST, url, step("CLAIMED", 1), 400, "Hạn trả bồi thường phải sau hôm nay theo giờ Việt Nam.");
        call(admin, HttpMethod.POST, url, claim(1, LocalDate.of(2026, 12, 14)), 200);
        tick();
        call(c.token, HttpMethod.POST, url, step("DISPUTED", 3), 200);
        tick();
        call(sr, HttpMethod.POST, url, assess(4, 1000000, 0, 1000000), 200);
        tick();
        call(admin, HttpMethod.POST, url, claim(5, LocalDate.of(2026, 12, 15)), 200);
        tick();
        refused(admin, HttpMethod.POST, url, step("CLOSED", 7), 409, "Cần ghi nhận đã trả hoặc miễn trước khi đóng hồ sơ.");
        call(sr, HttpMethod.POST, "/incidents/" + incident + "/claim-payment",
            m("next", "CUSTOMER_PAID", "version", 7, "amount", 1000000, "evidence", "Khách đã chuyển khoản đủ bồi thường"), 200);
        tick();
        call(admin, HttpMethod.POST, url, step("CLOSED", 8), 200);
        refused(admin, HttpMethod.POST, url, assess(9, 1000000, 0, 1000000), 409, "Hồ sơ đã đóng.");
        var closed = jdbc.queryForMap("select status,assessed_damage,third_party_coverage,requested_amount from incident_cases where id=?", incident);
        assertEquals("CLOSED", closed.get("status")); assertEquals(1000000L, ((Number) closed.get("requested_amount")).longValue());
        var events = call(c.token, HttpMethod.GET, "/incidents/" + incident + "/events", null, 200);
        List<String> actions = new ArrayList<>(); events.forEach(e -> actions.add(e.path("action").asText()));
        assertEquals(List.of("OPEN", "ASSESSED", "CLAIMED", "DISPUTED", "ASSESSED", "CLAIMED", "CUSTOMER_PAID", "CLOSED"), actions);
        assertEquals("COMPLETED", col(id, "status"), "the incident has its own lifecycle");
        assertEquals(payments, count("select count(*) from payment_transactions where booking_id=?", id), "no automatic deduction from the deposit");
        assertEquals(refunds, count("select count(*) from payment_refunds where booking_id=?", id));
    }
    /** Each incident step a minute later: events are listed by time. */
    void tick() { clock.value = clock.value.plusSeconds(60); }
    Map<String, Object> assess(long version, long damage, long coverage, long requested) {
        return m("next", "ASSESSED", "version", version, "assessedDamage", damage, "thirdPartyCoverage", coverage, "requestedAmount", requested,
            "responsibilityBasis", "Biên bản giao nhận và ảnh hiện trạng", "note", "Đánh giá thiệt hại");
    }
    Map<String, Object> step(String next, long version) {
        return m("next", next, "version", version, "assessedDamage", 0, "thirdPartyCoverage", 0, "requestedAmount", 0, "note", "Bước " + next);
    }
    Map<String, Object> claim(long version, LocalDate dueDate) {
        return m("next", "CLAIMED", "version", version, "assessedDamage", 0, "thirdPartyCoverage", 0, "requestedAmount", 0, "note", "Bước CLAIMED", "claimDueDate", dueDate.toString());
    }

    // ------------------------------------------------------------------ J3
    @Test
    void earlyCustomerCancellationRefundsTheWholeDepositAndAdminCompletesTheDemoRefund() throws Exception {
        clock.value = Instant.parse("2026-12-01T03:00:00Z");
        String car = vehicle();
        LocalDate pickup = LocalDate.of(2026, 12, 10), back = LocalDate.of(2026, 12, 12);
        var c = customer(true);
        String id = confirmed(c, car, "dn", pickup, back, RENT);
        call(c.token, HttpMethod.POST, "/bookings/" + id + "/actions", m("next", "CANCELLED", "version", version(id), "reason", "Đổi kế hoạch"), 200);
        assertEquals("CANCELLED", col(id, "status")); assertEquals("EARLY_USER", col(id, "cancellation_kind"));
        var refund = jdbc.queryForMap("select id,status,amount,kind from payment_refunds where booking_id=?", id);
        assertEquals("APPROVED", refund.get("status")); assertEquals(DEPOSIT, ((Number) refund.get("amount")).longValue()); assertEquals("EARLY_USER", refund.get("kind"));
        String rid = (String) refund.get("id");
        refused(c.token, HttpMethod.POST, "/admin/refunds/" + rid + "/process-manual", m(), 403, "Không có quyền truy cập.");
        call(admin, HttpMethod.POST, "/admin/refunds/" + rid + "/process-manual", m(), 200);
        assertEquals("PROCESSING", jdbc.queryForObject("select status from payment_refunds where id=?", String.class, rid));
        clock.value = Instant.parse("2026-12-01T04:00:00Z");
        call(admin, HttpMethod.POST, "/admin/refunds/" + rid + "/complete-manual", m("recipientAccount", "DEMO-PAYER", "reference", "HT-" + rid.substring(0, 8),
            "transferTime", clock.instant().toString(), "expectedVersion", jdbc.queryForObject("select version from payment_refunds where id=?", Long.class, rid)), 200);
        assertEquals("SUCCEEDED", jdbc.queryForObject("select status from payment_refunds where id=?", String.class, rid));
        assertEquals(1, count("select count(*) from payment_events where booking_id=? and kind='REFUND_SUCCEEDED'", id));
        // The cancelled booking released the car: another customer books the same dates.
        var other = customer(true);
        call(other.token, HttpMethod.POST, "/bookings", bookingBody(car, "dn", pickup, back, RENT), 201);
    }

    @Test
    void underTwentyFourHoursTheCustomerCallsTheBranchAndTheLateCancellationIsStillRefundedInFull() throws Exception {
        clock.value = Instant.parse("2026-12-04T03:00:00Z"); // 04/12 10:00 Vietnam, 14 hours before the 05/12 pickup day starts
        String car = vehicle();
        var c = customer(true);
        String id = confirmed(c, car, "dn", LocalDate.of(2026, 12, 5), LocalDate.of(2026, 12, 7), RENT);
        refused(c.token, HttpMethod.POST, "/bookings/" + id + "/actions", m("next", "CANCELLED", "version", version(id), "reason", "Bận việc"), 400,
            "Cần liên hệ Staff khi còn dưới 24 giờ.");
        call(sp, HttpMethod.POST, "/bookings/" + id + "/actions", m("next", "CANCELLED", "version", version(id), "reason", "Khách gọi hotline xin hủy",
            "cancellationKind", "LATE_CUSTOMER"), 200);
        assertEquals("CANCELLED", col(id, "status")); assertEquals("LATE_CUSTOMER", col(id, "cancellation_kind"));
        var refund = jdbc.queryForMap("select status,amount,kind from payment_refunds where booking_id=?", id);
        assertEquals("APPROVED", refund.get("status"), "policy v2: no Admin decision");
        assertEquals(DEPOSIT, ((Number) refund.get("amount")).longValue()); assertEquals("LATE_CUSTOMER", refund.get("kind"));
    }

    // ------------------------------------------------------------------ J4
    @Test
    void noShowWithAQrDepositKeepsTheAppliedDepositOnlyAfterThePickupDayEnds() throws Exception {
        clock.value = Instant.parse("2026-12-01T03:00:00Z");
        String car = vehicle();
        var c = customer(true);
        String id = confirmed(c, car, "dn", LocalDate.of(2026, 12, 5), LocalDate.of(2026, 12, 7), RENT);
        var noShow = m("expectedVersion", version(id), "contacted", true, "customerDidNotCancel", true, "notDelivered", true,
            "reason", "Gọi điện 2 lần lúc 09:00 và 16:00, khách không nghe");
        clock.value = Instant.parse("2026-12-05T10:00:00Z"); // 17:00 on the pickup day
        refused(sp, HttpMethod.POST, "/bookings/" + id + "/no-show", noShow, 400,
            "Chỉ ghi nhận sau hết ngày nhận; cần xác nhận đã liên hệ, khách không báo hủy trước khi hết ngày nhận và chưa giao xe.");
        clock.value = Instant.parse("2026-12-05T17:30:00Z"); // 06/12 00:30 Vietnam
        refused(sr, HttpMethod.POST, "/bookings/" + id + "/no-show", noShow, 403, "Không có quyền thực hiện thao tác.");
        call(sp, HttpMethod.POST, "/bookings/" + id + "/no-show", noShow, 200);
        assertEquals("CANCELLED", col(id, "status")); assertEquals("NO_SHOW", col(id, "cancellation_kind"));
        var refunds = jdbc.queryForList("select status,amount,kind from payment_refunds where booking_id=?", id);
        assertEquals(1, refunds.size(), "only the explanation record: nothing beyond the applied deposit was received");
        assertEquals("DECLINED", refunds.get(0).get("status")); assertEquals(0L, ((Number) refunds.get(0).get("amount")).longValue());
        assertEquals("NO_SHOW", refunds.get(0).get("kind"));
        refused(c.token, HttpMethod.POST, "/bookings/" + id + "/actions", m("next", "CANCELLED", "version", version(id), "reason", "Hủy muộn"), 409,
            "Không thể hủy ở trạng thái này.");
        assertEquals(List.of("PENDING", "CONFIRMED", "CANCELLED"), history(id));
    }

    // ------------------------------------------------------------------ helpers
    static Map<String, Object> m(Object... kv) {
        var map = new LinkedHashMap<String, Object>();
        for (int i = 0; i < kv.length; i += 2) map.put((String) kv[i], kv[i + 1]);
        return map;
    }
    JsonNode call(String token, HttpMethod method, String url, Object body, int expected) throws Exception {
        var request = request(method, "/api/v1" + url);
        if (body != null) request.contentType("application/json").content(json.writeValueAsString(body));
        return perform(request, token, expected);
    }
    JsonNode perform(MockHttpServletRequestBuilder request, String token, int expected) throws Exception {
        request.with(q -> { q.setRemoteAddr(UUID.randomUUID().toString()); return q; });
        if (token != null) request.header("Authorization", "Bearer " + token);
        var response = mvc.perform(request).andReturn().getResponse();
        assertEquals(expected, response.getStatus(), request + " -> " + response.getContentAsString());
        return response.getContentAsByteArray().length == 0 ? json.nullNode() : json.readTree(response.getContentAsByteArray());
    }
    /** A refusal: exact status and (when given) message, and the whole business state is unchanged. */
    JsonNode refused(String token, HttpMethod method, String url, Object body, int status, String message) throws Exception {
        String before = state();
        var r = call(token, method, url, body, status);
        if (message != null) assertEquals(message, r.path("message").asText(), url);
        else assertFalse(r.path("message").asText().isBlank(), url);
        assertEquals(before, state(), "refused " + method + " " + url + " wrote data");
        return r;
    }
    long version(String booking) { return jdbc.queryForObject("select version from bookings where id=?", Long.class, booking); }
    Object col(String booking, String column) { return jdbc.queryForObject("select " + column + " from bookings where id=?", Object.class, booking); }
    long count(String sql, Object... args) { return jdbc.queryForObject(sql, Long.class, args); }
    /** Status chain rebuilt from previous_status links (several rows share one fixed-clock instant, so time order is not enough). */
    List<String> history(String booking) {
        var rows = jdbc.queryForList("select previous_status,next_status from booking_status_history where booking_id=?", booking);
        var chain = new ArrayList<String>();
        String prev = null;
        for (int i = 0; i < rows.size(); i++) {
            final String p = prev;
            var next = rows.stream().filter(r -> Objects.equals(p, r.get("previous_status"))).toList();
            assertEquals(1, next.size(), "one transition from " + p + ": " + rows);
            prev = (String) next.get(0).get("next_status");
            chain.add(prev);
        }
        return chain;
    }
    List<String> tables;
    String state() throws Exception {
        if (tables == null) {
            var list = new ArrayList<String>();
            try (var c = jdbc.getDataSource().getConnection(); var rs = c.getMetaData().getTables(c.getCatalog(), c.getSchema(), "%", new String[] {"TABLE"})) {
                while (rs.next()) list.add(rs.getString("TABLE_NAME").toLowerCase(Locale.ROOT));
            }
            list.remove("flyway_schema_history"); Collections.sort(list);
            assertEquals(29, list.size(), "29 business tables + Flyway history: " + list);
            tables = list;
        }
        var digest = java.security.MessageDigest.getInstance("SHA-256");
        for (String table : tables) {
            digest.update(table.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            List<String> rows = new ArrayList<>();
            for (var row : jdbc.queryForList("select * from " + table)) {
                var values = new TreeMap<String, String>();
                for (var e : row.entrySet()) values.put(e.getKey().toLowerCase(Locale.ROOT), EndpointAuthorizationMatrixTest.text(e.getValue()));
                rows.add(values.toString());
            }
            Collections.sort(rows);
            for (String row : rows) digest.update(row.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        return HexFormat.of().formatHex(digest.digest());
    }
}
