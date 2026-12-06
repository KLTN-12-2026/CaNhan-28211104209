package com.carrental;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import com.carrental.modules.auth.service.EmailOtpSender;
import com.carrental.modules.user.entity.Account;
import com.carrental.modules.user.repository.AccountRepository;
import com.carrental.modules.user.service.LicenseService;
import com.carrental.modules.booking.entity.Booking;
import com.carrental.modules.booking.repository.BookingRepository;
import com.carrental.modules.booking.service.ReturnPolicy;
import com.carrental.security.Actor;
import com.carrental.security.TokenService;
import com.fasterxml.jackson.databind.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.stream.Stream;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.*;
import org.springframework.context.annotation.*;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.*;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * TS1-B1: explicit contract table, never inferred from annotations or authorization services.
 * Sources: SecurityConfig/TokenFilter (public/auth/admin), use-cases UC-U04/U08/S06,
 * docs/modules/license-photos.md, ai-itinerary.md, booking-deposit.md, return-policy.md,
 * decisions.md and coverage-matrix.md sections 1/4. B2 (customer/staff/AI writes) is below; B3 is inventory only, NOT tested here.
 * Column order: ANON, BAD, U0, U1, U2, SP, SR, SX, ADMIN. U0 owns a separate copy of
 * each booking fixture; U2 is never its owner. SP=dn, SR=hn, SX=third branch.
 */
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:endpoint-matrix;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
    "spring.datasource.username=sa", "spring.datasource.password=",
    "app.jwt-secret=endpoint-matrix-test-only-secret-at-least-32-bytes",
    "app.email-otp-secret=endpoint-matrix-otp-only-secret-at-least-32-bytes",
    "app.mail.mode=dev-log", "app.seed-enabled=true", "app.seed-password=MatrixFixtureOnly123!",
    "app.deposit-enabled=true", "app.deposit-method=DEMO_QR_MANUAL", "app.return-policy-enabled=true",
    "app.ai-recommendation-enabled=false", "app.qwen-parser-enabled=false",
    "app.gemini-parser-enabled=false", "app.ai-routing-enabled=false",
    "app.payment-reconcile-ms=86400000",
    // Product default (application.yml); src/test/resources turns it off for older suites.
    "app.contract-acceptance-enabled=true",
    "spring.jpa.properties.hibernate.type.preferred_instant_jdbc_type=TIMESTAMP"
})
@AutoConfigureMockMvc
@Import(EndpointAuthorizationMatrixTest.Config.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class EndpointAuthorizationMatrixTest {
    enum Who { ANON, BAD, U0, U1, U2, SP, SR, SX, ADMIN }
    record Row(String id, String method, String pattern, String url, String fixture, String statuses) {
        int status(Who who) { return Integer.parseInt(statuses.split(" ")[who.ordinal()]); }
        String key() { return method + " /api/v1" + pattern; }
    }
    record Case(Row row, Who who) {
        @Override public String toString() { return row.id + " | " + row.method + " " + row.pattern + " | " + who + " | " + row.fixture + " | " + row.status(who); }
    }
    static Row r(String id, String method, String pattern, String url, String fixture, String statuses) {
        return new Row(id, method, pattern, url, fixture, statuses);
    }
    // Handwritten expectations. Shared status vectors are deliberately NOT computed from roles.
    static final List<Row> B1 = List.of(
        r("API-001", "GET", "/admin/accounts", "/admin/accounts", "accounts", "401 401 403 403 403 403 403 403 200"),
        r("API-004", "GET", "/admin/ai/chat-gaps", "/admin/ai/chat-gaps", "gaps", "401 401 403 403 403 403 403 403 200"),
        r("API-010", "GET", "/admin/location-categories", "/admin/location-categories", "categories", "401 401 403 403 403 403 403 403 200"),
        r("API-013", "GET", "/admin/locations", "/admin/locations", "locations", "401 401 403 403 403 403 403 403 200"),
        r("API-015", "GET", "/admin/locations/{id}", "/admin/locations/{location}", "location", "401 401 403 403 403 403 403 403 200"),
        r("API-017", "GET", "/admin/payments", "/admin/payments", "payments", "401 401 403 403 403 403 403 403 200"),
        r("API-026", "GET", "/admin/reports/operations", "/admin/reports/operations?from={from}&to={to}", "report", "401 401 403 403 403 403 403 403 200"),
        r("API-027", "GET", "/admin/reviews", "/admin/reviews", "reviews", "401 401 403 403 403 403 403 403 200"),
        r("API-029", "GET", "/admin/staff-branches", "/admin/staff-branches", "assignments", "401 401 403 403 403 403 403 403 200"),
        r("API-034", "GET", "/admin/vehicles/{id}/amenities", "/admin/vehicles/v1/amenities", "amenities", "401 401 403 403 403 403 403 403 200"),
        r("API-036", "GET", "/admin/vehicles/{vehicleId}/images", "/admin/vehicles/v1/images", "images", "401 401 403 403 403 403 403 403 200"),
        r("API-040", "GET", "/admin/{kind:vehicle-brands|vehicle-categories|amenities}", "/admin/vehicle-brands", "brands", "401 401 403 403 403 403 403 403 200"),
        r("API-047", "GET", "/ai/locations", "/ai/locations", "locations", "401 401 200 200 200 403 403 403 403"),
        r("API-048", "GET", "/ai/quota", "/ai/quota", "quota", "401 401 200 200 200 403 403 403 403"),
        r("API-051", "POST", "/auth/email/resend", "/auth/email/resend", "fresh account; OTP older than 60 seconds", "401 401 204 409 409 403 403 403 403"),
        r("API-052", "POST", "/auth/email/verify", "/auth/email/verify", "fresh account; valid captured OTP", "401 401 200 200 200 403 403 403 403"),
        r("API-053", "POST", "/auth/login", "/auth/login", "fresh active account; correct password", "200 401 200 200 200 200 200 200 200"),
        r("API-054", "POST", "/auth/logout", "/auth/logout", "fresh active token", "401 401 204 204 204 204 204 204 204"),
        r("API-055", "GET", "/auth/me", "/auth/me", "own profile", "401 401 200 200 200 200 200 200 200"),
        r("API-056", "POST", "/auth/register", "/auth/register", "unique new email; valid password", "201 401 201 201 201 201 201 201 201"),
        r("API-057", "GET", "/bookings", "/bookings", "one-way booking visibility", "401 401 200 200 200 200 200 200 200"),
        r("API-060", "GET", "/bookings/{id}", "/bookings/{booking}", "one-way PENDING owner booking", "401 401 200 200 404 200 200 404 200"),
        r("API-062", "GET", "/bookings/{id}/contract", "/bookings/{completed}/contract", "issued contract on completed one-way booking", "401 401 200 200 404 200 200 404 200"),
        r("API-064", "GET", "/bookings/{id}/deposit", "/bookings/{booking}/deposit", "approved QR one-way booking", "401 401 403 200 404 200 200 404 200"),
        r("API-066", "GET", "/bookings/{id}/deposit/qr", "/bookings/{booking}/deposit/qr", "approved QR one-way booking", "401 401 403 200 404 200 200 404 200"),
        r("API-067", "GET", "/bookings/{id}/deposit/qr-payload", "/bookings/{booking}/deposit/qr-payload", "approved QR one-way booking", "401 401 403 200 404 200 200 404 200"),
        r("API-071", "GET", "/bookings/{id}/invoice", "/bookings/{completed}/invoice", "issued invoice on completed one-way booking", "401 401 200 200 404 200 200 404 200"),
        r("API-073", "GET", "/bookings/{id}/license-photos/{side}", "/bookings/{booking}/license-photos/front", "PENDING one-way booking; synthetic PNG", "401 401 403 403 404 200 403 404 403"),
        r("API-078", "GET", "/bookings/{id}/return-preview", "/bookings/{return}/return-preview", "IN_PROGRESS same-branch hn; SR only", "401 401 403 403 404 404 200 404 403"),
        r("API-080", "GET", "/bookings/{id}/review", "/bookings/{completed}/review", "completed one-way booking with review", "401 401 200 200 404 200 200 404 200"),
        r("API-081", "GET", "/branch-routes", "/branch-routes", "seed routes", "200 401 200 200 200 200 200 200 200"),
        r("API-082", "GET", "/branches", "/branches", "seed branches", "200 401 200 200 200 200 200 200 200"),
        r("API-083", "GET", "/health", "/health", "providers disabled", "200 401 200 200 200 200 200 200 200"),
        r("API-084", "GET", "/incidents", "/incidents?bookingId={completed}", "one-way booking incident", "401 401 200 200 404 200 200 404 200"),
        r("API-087", "GET", "/incidents/{id}/events", "/incidents/{incident}/events", "one-way booking incident with OPEN event", "401 401 200 200 404 200 200 404 200"),
        r("API-088", "GET", "/itineraries", "/itineraries", "persisted synthetic snapshot; providers disabled", "401 401 403 200 200 403 403 403 403"),
        r("API-090", "GET", "/itineraries/{id}", "/itineraries/{itinerary}", "U1-owned persisted snapshot", "401 401 403 200 404 403 403 403 403"),
        r("API-091", "GET", "/me/branches", "/me/branches", "own assignments", "401 401 200 200 200 200 200 200 200"),
        r("API-092", "GET", "/me/license", "/me/license", "USER synthetic license; staff/admin none", "401 401 200 200 200 200 200 200 200"),
        r("API-093", "PUT", "/me/license", "/me/license", "fresh account; valid license and version", "401 401 200 200 200 403 403 403 403"),
        r("API-094", "PUT", "/me/license/photos", "/me/license/photos", "fresh account; license; two PNGs; current version", "401 401 200 200 200 403 403 403 403"),
        r("API-095", "GET", "/me/license/photos/{side}", "/me/license/photos/front", "own synthetic PNG", "401 401 200 200 200 403 403 403 403"),
        r("API-096", "PUT", "/me/password", "/me/password", "fresh account; correct old and strong new password", "401 401 200 200 200 200 200 200 200"),
        r("API-097", "PUT", "/me/profile", "/me/profile", "fresh account; current version", "401 401 200 200 200 200 200 200 200"),
        r("API-098", "GET", "/payments/vnpay/ipn", "/payments/vnpay/ipn", "unsigned callback; token boundary only", "200 401 200 200 200 200 200 200 200"),
        r("API-100", "GET", "/vehicles", "/vehicles", "seed v1", "200 401 200 200 200 200 200 200 200"),
        r("API-101", "GET", "/vehicles/catalog", "/vehicles/catalog", "seed catalog", "200 401 200 200 200 200 200 200 200"),
        r("API-102", "GET", "/vehicles/search", "/vehicles/search?pickupBranchId=dn&returnBranchId=dn&pickupDate={from}&returnDate={to}", "valid future dates", "200 401 200 200 200 200 200 200 200"),
        r("API-103", "GET", "/vehicles/{id}", "/vehicles/v1", "seed v1", "200 401 200 200 200 200 200 200 200"),
        r("API-105", "GET", "/vehicles/{id}/reviews", "/vehicles/v1/reviews", "public completed-booking review", "200 401 200 200 200 200 200 200 200")
    );

    /*
     * TS1-B2: customer, staff and AI writes. Every case gets its own vehicle (a copy of seed v1) and its own
     * booking, so schedule checks never see another case. Booking owner: a fresh verified USER for U1 and all
     * non-USER callers, a fresh self-registered USER for U0; U2 is the shared non-owner.
     * Sources: use-cases, email-verification.md (U0 blocked from booking create, all deposit/QR, chat, parse,
     * recommendation, route/itinerary preview, itinerary read/write; allowed quote and review), booking-deposit.md,
     * rental-balance and return-policy docs, decisions.md (Admin does not inherit Staff handover/receipt).
     * 2xx/409/503 in a column are business outcomes for an authorized caller, never an authorization denial.
     */
    static final List<Row> B2 = List.of(
        r("API-044", "POST", "/ai/chat", "/ai/chat", "greeting; providers disabled; fresh caller", "401 401 403 200 200 403 403 403 403"),
        r("API-045", "POST", "/ai/criteria/parse", "/ai/criteria/parse", "Qwen parser disabled", "401 401 403 503 503 403 403 403 403"),
        r("API-046", "POST", "/ai/itineraries/preview", "/ai/itineraries/preview", "start location without verified schedule metadata", "401 401 403 200 200 403 403 403 403"),
        r("API-049", "POST", "/ai/recommendations", "/ai/recommendations", "recommendation disabled", "401 401 403 503 503 403 403 403 403"),
        r("API-050", "POST", "/ai/routes/preview", "/ai/routes/preview", "routing disabled; two active locations", "401 401 403 503 503 403 403 403 403"),
        r("API-058", "POST", "/bookings", "/bookings", "own vehicle dn->dn; calendar dates; license with photos", "401 401 403 201 201 403 403 403 403"),
        r("API-059", "POST", "/bookings/quote", "/bookings/quote", "own vehicle dn->dn; calendar dates", "401 401 200 200 200 403 403 403 403"),
        r("API-061", "POST", "/bookings/{id}/actions", "/bookings/{b2}/actions", "PENDING dn->dn without deposit; REJECTED", "401 401 403 403 403 200 403 403 403"),
        r("API-063", "POST", "/bookings/{id}/contract/accept", "/bookings/{b2}/contract/accept", "CONFIRMED dn->hn with issued contract", "401 401 200 200 404 403 403 404 403"),
        r("API-065", "POST", "/bookings/{id}/deposit/approve", "/bookings/{b2}/deposit/approve", "PENDING QR deposit not yet approved; photos approved", "401 401 403 403 403 200 403 403 403"),
        r("API-068", "POST", "/bookings/{id}/deposit/report", "/bookings/{b2}/deposit/report", "approved QR deposit before payment due", "401 401 403 200 404 403 403 403 403"),
        r("API-069", "POST", "/bookings/{id}/deposit/session", "/bookings/{b2}/deposit/session", "approved QR deposit dn->hn; QR creates no online session", "401 401 403 409 404 409 409 404 409"),
        r("API-070", "POST", "/bookings/{id}/deposit/verify", "/bookings/{b2}/deposit/verify", "approved QR deposit; full 30% received", "401 401 403 403 403 200 403 403 403"),
        r("API-072", "POST", "/bookings/{id}/license-photo-review", "/bookings/{b2}/license-photo-review", "PENDING dn->hn; owner photos PENDING", "401 401 403 403 404 200 403 404 403"),
        r("API-074", "POST", "/bookings/{id}/no-show", "/bookings/{b2}/no-show", "CONFIRMED dn->dn; pickup day passed; no handover", "401 401 403 403 403 200 403 403 403"),
        r("API-075", "POST", "/bookings/{id}/rental-balance", "/bookings/{b2}/rental-balance", "CONFIRMED dn->dn; rental-balance policy; full rent", "401 401 403 403 403 200 403 403 403"),
        r("API-076", "POST", "/bookings/{id}/rental-balance/refund", "/bookings/{b2}/rental-balance/refund", "rent recorded by SP, then business cancellation", "401 401 403 403 403 403 403 403 200"),
        r("API-077", "POST", "/bookings/{id}/rental-balance/reverse", "/bookings/{b2}/rental-balance/reverse", "rent recorded by SP", "401 401 403 403 403 403 403 403 200"),
        r("API-079", "POST", "/bookings/{id}/return-settlements", "/bookings/{b2}/return-settlements", "late hn->hn RETURNED by SR; RECEIPT of the outstanding amount", "401 401 403 403 403 403 200 403 403"),
        r("API-085", "POST", "/incidents", "/incidents", "IN_PROGRESS dn->hn with handover record", "401 401 200 200 404 200 200 404 200"),
        r("API-086", "POST", "/incidents/{id}/actions", "/incidents/{b2incident}/actions", "OPEN incident on COMPLETED dn->hn; ASSESSED", "401 401 403 403 404 200 200 404 200"),
        r("API-089", "POST", "/itineraries", "/itineraries", "routing disabled; unverifiable route", "401 401 403 400 400 403 403 403 403"),
        r("API-099", "POST", "/reviews", "/reviews", "COMPLETED dn->hn without review", "401 401 200 200 404 403 403 403 403"),
        r("API-104", "PATCH", "/vehicles/{id}/operation", "/vehicles/{b2vehicle}/operation", "own ACTIVE vehicle at dn; MAINTENANCE", "401 401 403 403 403 200 403 403 403")
    );
    // U0 is refused with EMAIL_NOT_VERIFIED (email-verification.md); other U0 403s are role/branch refusals.
    static final Set<String> UNVERIFIED = Set.of("API-044", "API-045", "API-046", "API-049", "API-050", "API-058", "API-068", "API-069", "API-089");

    // Explicit inventory debt, not permission expectations. No runtime annotation-derived allowlist.
    static final Map<String, String> PENDING = pending();
    static Map<String, String> pending() {
        Map<String, String> result = new LinkedHashMap<>();
        addPending(result, "B3", """
            POST /admin/accounts
            PATCH /admin/accounts/{id}
            PUT /admin/branch-routes
            POST /admin/branches
            DELETE /admin/branches/{id}
            PUT /admin/branches/{id}
            PUT /admin/branches/{id}/status
            POST /admin/location-categories
            PUT /admin/location-categories/{id}
            POST /admin/locations
            PUT /admin/locations/{id}
            POST /admin/payments/{id}/reconcile
            POST /admin/refunds/create-manual
            POST /admin/refunds/{id}/complete-manual
            POST /admin/refunds/{id}/decide
            POST /admin/refunds/{id}/decide-manual
            POST /admin/refunds/{id}/process
            POST /admin/refunds/{id}/process-manual
            POST /admin/refunds/{id}/reconcile
            PATCH /admin/reviews/{id}
            POST /admin/staff-branches
            POST /admin/vehicles
            DELETE /admin/vehicles/{id}
            PUT /admin/vehicles/{id}
            PUT /admin/vehicles/{id}/amenities
            POST /admin/vehicles/{vehicleId}/images
            PUT /admin/vehicles/{vehicleId}/images/order
            PUT /admin/vehicles/{vehicleId}/images/{imageId}
            POST /admin/{kind:vehicle-brands|vehicle-categories|amenities}
            DELETE /admin/{kind:vehicle-brands|vehicle-categories|amenities}/{id}
            PUT /admin/{kind:vehicle-brands|vehicle-categories|amenities}/{id}
            """);
        return Collections.unmodifiableMap(result);
    }
    static void addPending(Map<String, String> target, String phase, String lines) {
        lines.lines().filter(s -> !s.isBlank()).forEach(s -> {
            int space = s.indexOf(' ');
            String key = s.substring(0, space) + " /api/v1" + s.substring(space + 1);
            if (target.put(key, phase) != null) throw new IllegalStateException("Duplicate pending " + key);
        });
    }

    static Stream<Case> cases() {
        return Stream.concat(B1.stream(), B2.stream()).flatMap(row -> Arrays.stream(Who.values()).map(who -> new Case(row, who)));
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired AccountRepository accounts;
    @Autowired BookingRepository bookings;
    @Autowired LicenseService licenses;
    @Autowired TokenService tokens;
    @Autowired RequestMappingHandlerMapping mappings;
    @Autowired CaptureSender sender;
    @Autowired ReturnPolicy returnPolicy;
    @Autowired com.carrental.modules.contract.service.ContractService contracts;
    @Autowired com.carrental.modules.invoice.service.InvoiceService invoices;
    @Autowired org.springframework.security.crypto.password.PasswordEncoder encoder;
    static final String PASSWORD = "MatrixFixtureOnly123!";
    static final String NEXT_PASSWORD = "NewMatrixFixtureOnly456!";
    static final Path PHOTOS = photoDirectory();
    static Path photoDirectory() {
        try { return Files.createTempDirectory("ts1-b1-synthetic-photos-"); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }
    @TestConfiguration static class Config {
        @Bean @Primary CaptureSender matrixSender() { return new CaptureSender(); }
    }
    static class CaptureSender implements EmailOtpSender {
        final Map<String, String> codes = new HashMap<>();
        int deliveries;
        public void send(String recipient, String code) { codes.put(recipient, code); deliveries++; }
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
    final EnumMap<Who, Account> actors = new EnumMap<>(Who.class);
    final Map<String, String> fixture = new HashMap<>();
    final Instant now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
    String passwordHash;

    @BeforeAll void fixtures() throws Exception {
        CancelBoundaryTest.verifySafeIsolatedDatabase(jdbc);
        if (System.getenv("KDRIVE_TEST_DB_URL") != null) {
            try (var c = jdbc.getDataSource().getConnection()) {
                assertEquals("MySQL", c.getMetaData().getDatabaseProductName());
                assertEquals(System.getenv("KDRIVE_TEST_EXPECTED_SCHEMA"), c.getCatalog());
            }
        }
        passwordHash = encoder.encode(PASSWORD);
        for (Who who : Who.values()) if (who != Who.ANON && who != Who.BAD) actors.put(who, account(who));
        jdbc.update("insert into branches(id,name,address,status,version) values('matrix-x','Matrix outside','Synthetic address','ACTIVE',0)");
        jdbc.update("insert into staff_branches(user_id,branch_id) values(?,?)", actors.get(Who.SP).id, "dn");
        jdbc.update("insert into staff_branches(user_id,branch_id) values(?,?)", actors.get(Who.SR).id, "hn");
        jdbc.update("insert into staff_branches(user_id,branch_id) values(?,?)", actors.get(Who.SX).id, "matrix-x");
        for (Who who : List.of(Who.U0, Who.U1, Who.U2)) license(actors.get(who), true);
        for (Who who : List.of(Who.U0, Who.U1)) {
            String prefix = who == Who.U0 ? "u0-" : "";
            var pending = booking(actors.get(who), "PENDING", "dn", "hn");
            pending.depositRequired = true; pending.depositAmount = 390000;
            pending.depositMethod = "DEMO_QR_MANUAL"; // depositMode stays null until money is received (FULL/PARTIAL/EXCESS)
            pending.depositPolicy = "demo-qr-manual-30-v2";
            pending.depositApprovedAt = now; pending.depositApprovedBy = actors.get(Who.SP).id;
            pending.originalHoldUntil = now.plusSeconds(7200); pending.paymentDueAt = now.plusSeconds(1800);
            pending.reviewDueAt = now.plusSeconds(3600); pending.depositReceiverSnapshot = "Synthetic receiver; do not transfer";
            bookings.saveAndFlush(pending); fixture.put(prefix + "booking", pending.id);
            var complete = booking(actors.get(who), "COMPLETED", "dn", "hn");
            complete.startAt = now.minusSeconds(172800); complete.endAt = now.minusSeconds(86400);
            complete.actualReturnBranchId = "hn"; bookings.saveAndFlush(complete);
            contracts.issue(complete); invoices.issue(complete); fixture.put(prefix + "completed", complete.id);
            jdbc.update("insert into reviews(id,booking_id,rating,content,hidden,created_at,version) values(?,?,5,'Matrix review',false,?,0)", UUID.randomUUID().toString(), complete.id, java.sql.Timestamp.from(now));
            String incident = UUID.randomUUID().toString();
            jdbc.update("insert into incident_cases(id,booking_id,reported_by,kind,occurred_at,reported_at,description,status,assessed_damage,third_party_coverage,requested_amount,version) values(?,?,?,'DAMAGE',?,?,'Matrix incident','OPEN',0,0,0,0)", incident, complete.id, actors.get(who).id, java.sql.Timestamp.from(complete.startAt), java.sql.Timestamp.from(now));
            jdbc.update("insert into incident_events(id,case_id,actor_id,occurred_at,action,note) values(?,?,?,?,'OPEN','Matrix event')", UUID.randomUUID().toString(), incident, actors.get(who).id, java.sql.Timestamp.from(now));
            fixture.put(prefix + "incident", incident);
            var returned = booking(actors.get(who), "IN_PROGRESS", "hn", "hn");
            returned.startAt = now.minusSeconds(86400); returned.endAt = now.plusSeconds(86400);
            returned.returnPolicyVersion = "same-branch-return-v1";
            returned.returnPolicySnapshot = returnPolicy.snapshot(650000); returned.returnPolicyAcceptedAt = now.minusSeconds(172800);
            bookings.saveAndFlush(returned); fixture.put(prefix + "return", returned.id);
        }
        fixture.put("from", LocalDate.now().plusDays(20).toString());
        fixture.put("to", LocalDate.now().plusDays(22).toString());
        fixture.put("location", "matrix-location");
        jdbc.update("insert into location_categories(id,name) values('matrix-category','Matrix category')");
        jdbc.update("insert into locations(id,category_id,name,latitude,longitude,status) values('matrix-location','matrix-category','Matrix location',16.05,108.2,'ACTIVE')");
        jdbc.update("insert into locations(id,category_id,name,latitude,longitude,status) values('matrix-location-2','matrix-category','Matrix location two',16.06,108.21,'ACTIVE')");
        itinerary();
    }
    Account account(Who who) throws Exception {
        if (who == Who.U0) {
            String email = "matrix-" + UUID.randomUUID() + "@example.test";
            var response = mvc.perform(post("/api/v1/auth/register").with(q -> { q.setRemoteAddr(UUID.randomUUID().toString()); return q; })
                .contentType("application/json").content(json.writeValueAsString(Map.of("email", email, "password", PASSWORD, "fullName", "Matrix pending"))))
                .andReturn().getResponse();
            assertEquals(201, response.getStatus(), "U0 must actually self-register");
            var a = accounts.findByEmail(email).orElseThrow();
            assertEquals("USER", a.role); assertTrue(a.emailVerificationRequired); assertNull(a.emailVerifiedAt);
            return a;
        }
        Account a = new Account(); a.email = "matrix-" + UUID.randomUUID() + "@example.test";
        a.fullName = "Matrix " + who; a.passwordHash = passwordHash; a.status = "ACTIVE";
        a.role = switch (who) { case SP, SR, SX -> "STAFF"; case ADMIN -> "ADMIN"; default -> "USER"; };
        a.emailVerificationRequired = a.role.equals("USER");
        a.emailVerifiedAt = a.role.equals("USER") ? now : null;
        return accounts.saveAndFlush(a);
    }
    Actor actor(Account a) { return new Actor(a.id, a.role, a.fullName); }
    void license(Account a, boolean photos) {
        var view = licenses.save(actor(a), new LicenseService.View(null, "MATRIX-SYNTHETIC", "VN_2025", "B", LocalDate.now().plusYears(3), false, null, 0));
        if (photos) licenses.upload(actor(a), view.version(), LicensePhotoFixture.image("front"), LicensePhotoFixture.image("back"));
    }
    Booking booking(Account owner, String state, String pickup, String returned) {
        Booking b = new Booking(); b.userId = owner.id; b.vehicleId = "v1";
        b.pickupBranchId = pickup; b.returnBranchId = returned; b.status = state;
        b.startAt = now.plusSeconds(259200); b.endAt = now.plusSeconds(432000);
        b.createdAt = now; b.expiresAt = now.plusSeconds(7200);
        b.dailyPrice = 650000; b.rentalDays = 2; b.rentalTotal = 1300000;
        b.oneWayFee = pickup.equals(returned) ? 0 : 1500000; b.total = b.rentalTotal + b.oneWayFee;
        b.customerName = owner.fullName; b.vehicleName = "Matrix vehicle"; b.pickupName = pickup; b.returnName = returned;
        b.policyVersion = "calendar-2026-10-17";
        return bookings.saveAndFlush(b);
    }
    void itinerary() throws Exception {
        String id = UUID.randomUUID().toString(), day = UUID.randomUUID().toString(); fixture.put("itinerary", id);
        // Persisted read fixture only: no claim that routing was executed or validated by this suite.
        String criteria = json.writeValueAsString(Map.of("contractVersion", "matrix-synthetic", "planVersion", 1,
            "tripDate", fixture.get("from"), "startTime", "08:00", "endTime", "17:00",
            "startLocationId", "matrix-location", "startLocationName", "Matrix location", "fingerprint", "synthetic-read-fixture"));
        jdbc.update("insert into itineraries(id,user_id,title,criteria,created_at) values(?,?,'Matrix itinerary',?,?)", id, actors.get(Who.U1).id, criteria, java.sql.Timestamp.from(now));
        jdbc.update("insert into itinerary_days(id,itinerary_id,trip_date) values(?,?,?)", day, id, fixture.get("from"));
        String snapshot = "{\"sortOrder\":0,\"locationId\":\"matrix-location\",\"locationName\":\"Matrix location\",\"categoryName\":\"Matrix category\",\"latitude\":16.05,\"longitude\":108.2,\"dwellMinutes\":30,\"travelToNextMinutes\":0,\"distanceToNextMeters\":0}";
        jdbc.update("insert into itinerary_items(id,day_id,location_id,sort_order,snapshot) values(?,?,?,0,?)", UUID.randomUUID().toString(), day, "matrix-location", snapshot);
    }

    @Test void runtimeInventoryIsExactlyDeclaredOnce() {
        List<String> actual = new ArrayList<>();
        mappings.getHandlerMethods().forEach((info, handler) -> {
            // Exclude BasicErrorController and framework infrastructure, never application controllers.
            // Implicit HEAD/OPTIONS are not registered RequestMappingInfo methods.
            if (!handler.getBeanType().getPackageName().startsWith("com.carrental")) return;
            assertTrue(info.getParamsCondition().isEmpty(), "New params condition needs explicit inventory: " + info);
            assertTrue(info.getHeadersCondition().isEmpty(), "New headers condition needs explicit inventory: " + info);
            assertTrue(info.getProducesCondition().isEmpty(), "New produces condition needs explicit inventory: " + info);
            for (var method : info.getMethodsCondition().getMethods()) for (var path : info.getPatternValues()) {
                String key = method + " " + path;
                Set<String> consumes = info.getConsumesCondition().getConsumableMediaTypes().stream().map(Object::toString).collect(java.util.stream.Collectors.toSet());
                assertEquals(key.equals("PUT /api/v1/me/license/photos") ? Set.of("multipart/form-data") : Set.of(), consumes, key);
                actual.add(key);
            }
        });
        List<String> declared = new ArrayList<>(B1.stream().map(Row::key).toList());
        declared.addAll(B2.stream().map(Row::key).toList()); declared.addAll(PENDING.keySet());
        assertEquals(105, actual.size()); assertEquals(105, declared.size());
        assertEquals(declared.size(), new HashSet<>(declared).size(), "A mapping must occur exactly once");
        assertEquals(new TreeSet<>(declared), new TreeSet<>(actual));
        assertEquals(50, B1.size()); assertEquals(24, B2.size()); assertEquals(31, PENDING.size());
        assertTrue(PENDING.values().stream().allMatch("B3"::equals));
        for (Row row : B1) assertEquals(9, row.statuses.split(" ").length, row.id);
        for (Row row : B2) assertEquals(9, row.statuses.split(" ").length, row.id);
        assertTrue(B2.stream().allMatch(row -> !row.method.equals("GET")), "B2 holds writes only");
    }

    @ParameterizedTest(name = "{0}") @MethodSource("cases")
    void authorizationMatrix(Case c) throws Exception {
        if (B2.contains(c.row)) { b2(c); return; }
        if (!c.row.method.equals("GET")) { mutation(c); return; }
        String url = resolve(c.row.url, c.who);
        var request = get("/api/v1" + url);
        authenticate(request, c.who, actors.get(c.who));
        var response = mvc.perform(request).andReturn().getResponse();
        assertEquals(c.row.status(c.who), response.getStatus(), c.toString() + " -> " + response.getContentAsString());
        if (response.getStatus() >= 400) denied(c, response);
        else readBody(c, response);
    }
    String resolve(String url, Who who) {
        for (var e : fixture.entrySet()) if (!e.getKey().startsWith("u0-")) {
            String value = who == Who.U0 ? fixture.getOrDefault("u0-" + e.getKey(), e.getValue()) : e.getValue();
            url = url.replace("{" + e.getKey() + "}", value);
        }
        return url;
    }
    void authenticate(MockHttpServletRequestBuilder request, Who who, Account a) {
        if (who == Who.BAD) request.header("Authorization", "Bearer invalid.matrix.token");
        else if (who != Who.ANON) request.header("Authorization", "Bearer " + tokens.issue(accounts.findById(a.id).orElseThrow()));
    }
    void denied(Case c, MockHttpServletResponse response) throws Exception {
        JsonNode body = json.readTree(response.getContentAsByteArray());
        String message;
        if (c.who == Who.BAD) message = "Phiên đăng nhập không hợp lệ hoặc đã hết hạn.";
        else if (response.getStatus() == 401) message = "Vui lòng đăng nhập.";
        else if (response.getStatus() == 404) message = "Không tìm thấy dữ liệu.";
        else if (response.getStatus() == 409) message = "Email đã được xác thực.";
        else if (c.who == Who.U0 && (c.row.pattern.contains("/deposit") || c.row.pattern.startsWith("/itineraries"))) {
            message = "Bạn cần xác thực email trước khi dùng chức năng này.";
            assertEquals("EMAIL_NOT_VERIFIED", body.path("code").asText());
        } else message = c.row.pattern.startsWith("/admin/") ? "Không có quyền truy cập." : "Không có quyền thực hiện thao tác.";
        assertEquals(message, body.path("message").asText(), c.toString());
        assertTrue(response.getContentType().startsWith("application/json"));
    }

    void readBody(Case c, MockHttpServletResponse response) throws Exception {
        String id = c.row.id;
        if (Set.of("API-066", "API-073", "API-095").contains(id)) {
            assertEquals("image/png", response.getContentType());
            assertNotNull(javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(response.getContentAsByteArray())));
            if (!id.equals("API-066")) {
                assertEquals("no-store, private", response.getHeader("Cache-Control"));
                assertEquals("no-cache", response.getHeader("Pragma"));
                assertEquals("nosniff", response.getHeader("X-Content-Type-Options"));
            }
            return;
        }
        if (id.equals("API-092") && Set.of(Who.SP, Who.SR, Who.SX, Who.ADMIN).contains(c.who)) {
            assertEquals("", response.getContentAsString(), "No invented license for staff/admin"); return;
        }
        JsonNode b = json.readTree(response.getContentAsByteArray()); assertNotNull(b);
        switch (id) {
            case "API-001" -> { assertTrue(has(b, "id", actors.get(Who.U0).id)); assertFalse(b.toString().contains("passwordHash")); }
            case "API-004" -> { assertTrue(b.path("days").isArray()); assertTrue(b.path("since").isTextual()); }
            case "API-010" -> assertTrue(has(b, "id", "matrix-category"));
            case "API-013", "API-047" -> assertTrue(has(b, "id", "matrix-location"));
            case "API-015" -> { assertEquals("matrix-location", b.path("id").asText()); assertEquals("Matrix location", b.path("name").asText()); }
            case "API-017" -> { assertTrue(b.path("payments").isArray()); assertTrue(b.path("refunds").isArray()); }
            case "API-026" -> { assertEquals(fixture.get("from"), b.path("fromDate").asText()); assertEquals("Asia/Ho_Chi_Minh", b.path("timeZone").asText()); }
            case "API-027", "API-105" -> { assertTrue(b.isArray()); assertTrue(has(b, "content", "Matrix review")); }
            case "API-029" -> assertTrue(has(b, "userId", actors.get(Who.SP).id));
            case "API-034" -> { assertTrue(b.path("amenities").isArray()); assertFalse(b.path("revision").asText().isBlank()); }
            case "API-036" -> { assertTrue(b.path("images").isArray()); assertFalse(b.path("revision").asText().isBlank()); }
            case "API-040" -> { assertTrue(b.isArray()); assertFalse(b.isEmpty()); assertTrue(b.get(0).hasNonNull("name")); }
            case "API-048" -> { assertEquals(0, b.path("used").asInt(-1)); assertTrue(b.path("limit").asInt() > 0); assertEquals(b.path("limit"), b.path("remaining")); }
            case "API-055" -> { assertEquals(actors.get(c.who).id, b.path("id").asText()); assertEquals(c.who != Who.U0, b.path("emailVerified").asBoolean()); assertFalse(b.has("passwordHash")); }
            case "API-057" -> {
                assertTrue(b.isArray());
                assertEquals(!Set.of(Who.U2, Who.SX).contains(c.who), has(b, "id", ownerFixture(c.who, "booking")));
                if (Set.of(Who.U0, Who.U1, Who.U2).contains(c.who)) for (var row : b) assertEquals(actors.get(c.who).id, row.path("userId").asText());
            }
            case "API-060" -> {
                assertEquals(ownerFixture(c.who, "booking"), b.at("/booking/id").asText());
                assertEquals("dn", b.at("/booking/pickupBranchId").asText()); assertEquals("hn", b.at("/booking/returnBranchId").asText());
                assertTrue(b.path("history").isArray());
                if (Set.of(Who.U0, Who.U1, Who.ADMIN).contains(c.who)) assertFalse(b.has("license"));
            }
            case "API-062" -> { assertEquals(1, b.size()); assertEquals(2800000, json.readTree(b.get(0).path("snapshot").asText()).path("total").asLong()); }
            case "API-064" -> {
                assertTrue(b.path("sandbox").asBoolean()); assertEquals(390000, b.at("/deposit/amount").asLong());
                assertTrue(b.path("payments").isArray()); assertTrue(b.path("refunds").isArray());
                if (c.who == Who.U1) assertFalse(b.has("events"));
            }
            case "API-067" -> { assertEquals(390000, b.path("amount").asLong()); assertFalse(b.path("payload").asText().isBlank()); assertEquals("Mô phỏng — Không chuyển tiền thật", b.path("warning").asText()); }
            case "API-071" -> { assertEquals(1, b.size()); assertEquals(2800000, b.get(0).path("total").asLong()); assertEquals(2, b.get(0).path("items").size()); }
            case "API-078" -> { assertEquals(0, b.at("/assessment/amountVnd").asLong(-1)); assertEquals("EARLY", b.at("/assessment/timing").asText()); assertTrue(b.has("version")); }
            case "API-080" -> { assertEquals(ownerFixture(c.who, "completed"), b.path("booking_id").asText()); assertEquals(5, b.path("rating").asInt()); }
            case "API-081" -> { assertTrue(b.isArray()); assertFalse(b.isEmpty()); }
            case "API-082" -> { assertTrue(has(b, "id", "dn")); assertTrue(has(b, "id", "hn")); }
            case "API-083" -> { assertEquals("UP", b.path("status").asText()); assertFalse(b.at("/ai/qwen/configuredEnabled").asBoolean()); }
            case "API-084" -> { assertEquals(1, b.size()); assertEquals(ownerFixture(c.who, "incident"), b.get(0).path("id").asText()); }
            case "API-087" -> { assertEquals(1, b.size()); assertEquals("OPEN", b.get(0).path("action").asText()); }
            case "API-088" -> {
                assertTrue(b.isArray());
                if (c.who == Who.U1) { assertEquals(1, b.size()); assertEquals(fixture.get("itinerary"), b.get(0).path("id").asText()); }
                else assertTrue(b.isEmpty(), "U2 cannot see U1 itinerary");
            }
            case "API-090" -> { assertEquals(fixture.get("itinerary"), b.path("id").asText()); assertEquals("Matrix itinerary", b.path("title").asText()); assertEquals(1, b.path("items").size()); }
            case "API-091" -> {
                assertTrue(b.isArray());
                String branch = switch (c.who) { case SP -> "dn"; case SR -> "hn"; case SX -> "matrix-x"; default -> null; };
                if (branch == null) assertTrue(b.isEmpty()); else { assertEquals(1, b.size()); assertEquals(branch, b.get(0).asText()); }
            }
            case "API-092" -> { assertEquals("MATRIX-SYNTHETIC", b.path("licenseNumber").asText()); assertTrue(b.at("/photos/front").asBoolean()); assertFalse(b.has("frontPhoto")); }
            case "API-098" -> { assertEquals("97", b.path("RspCode").asText()); assertEquals("Invalid notification", b.path("Message").asText()); }
            case "API-100" -> assertTrue(has(b, "id", "v1"));
            case "API-101" -> { assertTrue(b.path("brands").isArray()); assertFalse(b.path("brands").isEmpty()); assertTrue(b.path("categories").isArray()); }
            case "API-102" -> { assertEquals(2, b.path("rentalDays").asInt()); assertEquals("dn", b.path("pickupBranchId").asText()); assertTrue(b.path("items").isArray()); }
            case "API-103" -> { assertEquals("v1", b.path("id").asText()); assertEquals(650000, b.path("dailyPrice").asLong()); }
            default -> fail("Missing success assertion for " + c);
        }
    }
    String ownerFixture(Who who, String key) { return fixture.get((who == Who.U0 ? "u0-" : "") + key); }
    boolean has(JsonNode list, String key, String value) {
        assertTrue(list.isArray(), "Expected array");
        for (var entry : list) if (value.equals(entry.path(key).asText())) return true;
        return false;
    }

    void mutation(Case c) throws Exception {
        // A new persisted actor and current token for EVERY write case, including denied cases.
        Account a = account(c.who == Who.ANON || c.who == Who.BAD ? Who.U1 : c.who);
        if (c.row.id.equals("API-094") && a.role.equals("USER")) license(a, false);
        if (c.row.id.equals("API-051") && c.who == Who.U0) {
            // Through the entity, not a JDBC Timestamp: a local-time Timestamp would be read back as UTC (+7 h) and look recent.
            var pending = accounts.findById(a.id).orElseThrow();
            pending.emailOtpSentAt = Instant.now().minusSeconds(120); accounts.saveAndFlush(pending);
        }
        a = accounts.findById(a.id).orElseThrow();
        String registeredEmail = "matrix-new-" + UUID.randomUUID() + "@example.test";
        Map<String, Object> body = switch (c.row.id) {
            case "API-051", "API-054" -> Map.of();
            case "API-052" -> Map.of("code", sender.codes.getOrDefault(a.email, "123456"));
            case "API-053" -> Map.of("email", a.email, "password", PASSWORD);
            case "API-056" -> Map.of("email", registeredEmail, "password", PASSWORD, "fullName", "Matrix registration");
            case "API-093" -> Map.of("licenseNumber", "MATRIX-UPDATED", "scheme", "VN_2025", "licenseClass", "B", "expiresOn", LocalDate.now().plusYears(3).toString(), "automaticOnly", false, "version", 0);
            case "API-094" -> Map.of();
            case "API-096" -> Map.of("current", PASSWORD, "next", NEXT_PASSWORD);
            case "API-097" -> Map.of("fullName", "Matrix updated profile", "phone", "0901234567", "version", a.version);
            default -> throw new IllegalStateException("Missing mutation " + c);
        };
        MockHttpServletRequestBuilder request;
        if (c.row.id.equals("API-094")) request = multipart(HttpMethod.PUT, "/api/v1/me/license/photos")
            .file(LicensePhotoFixture.image("front")).file(LicensePhotoFixture.image("back"))
            .param("version", "0");
        else request = request(HttpMethod.valueOf(c.row.method), "/api/v1" + c.row.url)
            .contentType("application/json").content(json.writeValueAsString(body));
        request.with(q -> { q.setRemoteAddr(UUID.randomUUID().toString()); return q; });
        authenticate(request, c.who, a);
        String oldToken = tokens.issue(a);
        String before = personalState(); int sentBefore = sender.deliveries;
        var response = mvc.perform(request).andReturn().getResponse();
        // Read back even when a status assertion fails: a denied write must not silently mutate.
        if (c.row.status(c.who) >= 400) {
            String after = personalState();
            assertAll(c.toString(),
                () -> assertEquals(c.row.status(c.who), response.getStatus(), response.getContentAsString()),
                () -> assertEquals(before, after, "Denied request changed users/licenses/files"),
                () -> assertEquals(sentBefore, sender.deliveries, "Denied request sent OTP"),
                () -> denied(c, response));
            return;
        }
        assertEquals(c.row.status(c.who), response.getStatus(), c + " -> " + response.getContentAsString());
        Account after = accounts.findById(a.id).orElseThrow();
        JsonNode result = response.getContentAsByteArray().length == 0 ? json.nullNode() : json.readTree(response.getContentAsByteArray());
        switch (c.row.id) {
            case "API-051" -> { assertEquals(sentBefore + 1, sender.deliveries); assertNotNull(after.emailOtpHash); assertNotEquals(a.emailOtpHash, after.emailOtpHash); assertNull(after.emailVerifiedAt); }
            case "API-052" -> { assertTrue(result.path("emailVerified").asBoolean()); assertEquals(a.id, result.path("id").asText()); assertNotNull(after.emailVerifiedAt); assertNull(after.emailOtpHash); }
            case "API-053" -> {
                assertEquals(a.id, result.at("/user/id").asText()); assertFalse(result.path("token").asText().isBlank());
                assertEquals(a.id, tokens.decode(result.path("token").asText()).getSubject()); assertEquals(before, personalState());
            }
            case "API-054" -> { assertEquals(a.tokenVersion + 1, after.tokenVersion); assertRevoked(oldToken); }
            case "API-056" -> {
                Account registered = accounts.findByEmail(registeredEmail).orElseThrow();
                assertEquals("USER", registered.role); assertTrue(registered.emailVerificationRequired); assertNull(registered.emailVerifiedAt);
                assertEquals(registered.id, result.at("/user/id").asText()); assertFalse(result.at("/user/emailVerified").asBoolean());
                assertEquals(registered.id, tokens.decode(result.path("token").asText()).getSubject()); assertEquals(sentBefore + 1, sender.deliveries);
                assertTrue(encoder.matches(PASSWORD, registered.passwordHash));
            }
            case "API-093" -> {
                assertEquals("MATRIX-UPDATED", result.path("licenseNumber").asText());
                assertEquals("MATRIX-UPDATED", jdbc.queryForObject("select license_number from driver_licenses where user_id=?", String.class, a.id));
                assertEquals("PENDING", result.path("status").asText());
            }
            case "API-094" -> {
                assertTrue(result.at("/photos/front").asBoolean()); assertTrue(result.at("/photos/back").asBoolean());
                assertEquals("PENDING", result.at("/photos/status").asText());
                var stored = jdbc.queryForMap("select front_photo,back_photo,photo_review_status from driver_licenses where user_id=?", a.id);
                assertNotNull(stored.get("front_photo")); assertNotNull(stored.get("back_photo")); assertEquals("PENDING", stored.get("photo_review_status"));
                for (String side : List.of("front", "back")) assertNotNull(javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(licenses.photo(a.id, side))));
            }
            case "API-096" -> { assertTrue(encoder.matches(NEXT_PASSWORD, after.passwordHash)); assertFalse(encoder.matches(PASSWORD, after.passwordHash)); assertEquals(a.tokenVersion + 1, after.tokenVersion); assertRevoked(oldToken); }
            case "API-097" -> { assertEquals("Matrix updated profile", result.path("fullName").asText()); assertEquals("Matrix updated profile", after.fullName); assertEquals("0901234567", after.phone); assertEquals(a.version + 1, after.version); }
            default -> fail("Missing mutation readback " + c);
        }
    }
    void assertRevoked(String token) throws Exception {
        var r = mvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + token)).andReturn().getResponse();
        assertEquals(401, r.getStatus());
        assertEquals("Phiên đăng nhập không hợp lệ hoặc đã hết hạn.", json.readTree(r.getContentAsByteArray()).path("message").asText());
    }
    String personalState() throws Exception {
        // Compare all affected rows, not just row counts; digest avoids printing synthetic password/OTP hashes.
        var digest = java.security.MessageDigest.getInstance("SHA-256");
        for (String table : List.of("users", "driver_licenses")) digest.update(json.writeValueAsBytes(jdbc.queryForList("select * from " + table + " order by id")));
        try (var paths = Files.walk(PHOTOS)) {
            for (Path path : paths.filter(Files::isRegularFile).sorted().toList()) {
                digest.update(PHOTOS.relativize(path).toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)); digest.update(Files.readAllBytes(path));
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    // ---------------------------------------------------------------- TS1-B2
    static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");
    static final Set<String> BOOKING_ROWS = Set.of("API-061", "API-063", "API-065", "API-068", "API-069", "API-070", "API-072",
        "API-074", "API-075", "API-076", "API-077", "API-079", "API-085", "API-086", "API-099");
    static final Set<String> APPROVED_PHOTOS = Set.of("API-065", "API-068", "API-069", "API-070");
    final java.util.concurrent.atomic.AtomicInteger b2Serial = new java.util.concurrent.atomic.AtomicInteger();
    List<String> tables;

    void b2(Case c) throws Exception {
        int n = b2Serial.incrementAndGet();
        String id = c.row.id; Who who = c.who;
        Instant t = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        boolean customer = Set.of(Who.ANON, Who.BAD, Who.U0, Who.U1).contains(who);
        Account caller = customer ? null : actors.get(who), owner = null;
        Booking b = null; String vehicle = null, incident = null;
        Map<String, Object> body = new LinkedHashMap<>();
        if (BOOKING_ROWS.contains(id)) {
            owner = account(who == Who.U0 ? Who.U0 : Who.U1); license(owner, true);
            if (APPROVED_PHOTOS.contains(id)) jdbc.update("update driver_licenses set photo_review_status='APPROVED' where user_id=?", owner.id);
            if (customer) caller = owner;
        } else if (customer) {
            caller = account(who == Who.U0 ? Who.U0 : Who.U1);
            // Quote and create need a declared license; U0 may quote (email-verification.md).
            if (Set.of("API-058", "API-059").contains(id)) license(caller, true);
        }
        LocalDate trip = LocalDate.now(VN).plusDays(20);
        switch (id) {
            case "API-044" -> body.put("message", "Xin chào");
            case "API-045" -> body.put("text", "Tôi cần thuê xe 4 chỗ ở Đà Nẵng ba ngày");
            case "API-046" -> { body.put("tripDate", trip.toString()); body.put("startTime", "08:00"); body.put("endTime", "17:00"); body.put("startLocationId", "matrix-location"); }
            case "API-049" -> body.put("requestId", "matrix-b2-" + n);
            case "API-050" -> body.put("locationIds", List.of("matrix-location", "matrix-location-2"));
            case "API-058", "API-059" -> {
                vehicle = vehicle("dn", n);
                body.put("vehicleId", vehicle); body.put("pickupBranchId", "dn"); body.put("returnBranchId", "dn");
                body.put("pickupDate", trip.toString()); body.put("returnDate", trip.plusDays(2).toString());
                body.put("expectedTotal", 1300000); body.put("returnPolicyVersion", "same-branch-return-v1"); body.put("returnPolicyAccepted", true);
            }
            case "API-089" -> {
                body.put("title", "Matrix B2 itinerary"); body.put("fingerprint", "matrix-unverified"); body.put("tripDate", trip.toString());
                body.put("startTime", "08:00"); body.put("endTime", "17:00"); body.put("startLocationId", "matrix-location");
                body.put("orderedLocationIds", List.of("matrix-location", "matrix-location-2"));
            }
            case "API-104" -> { vehicle = vehicle("dn", n); body.put("status", "MAINTENANCE"); body.put("version", 0); }
            case "API-061" -> { b = b2Booking(owner, "PENDING", "dn", "dn", n); body.put("next", "REJECTED"); body.put("version", b.version); body.put("reason", "Matrix: xe không sẵn sàng"); }
            // dn->hn where SR must be a reader that is still refused (not the pickup branch / not the customer).
            case "API-063" -> {
                b = b2Booking(owner, "CONFIRMED", "dn", "hn", n); contracts.issue(b);
                assertEquals(com.carrental.modules.contract.service.ContractTerms.VERSION, jdbc.queryForObject("select terms_version from contracts where booking_id=?", String.class, b.id));
            }
            case "API-065" -> { b = depositBooking(owner, n, "dn"); body.put("expectedVersion", version(b.id)); }
            case "API-068", "API-069", "API-070" -> {
                b = depositBooking(owner, n, id.equals("API-069") ? "hn" : "dn");
                send(Who.SP, HttpMethod.POST, "/bookings/" + b.id + "/deposit/approve", Map.of("expectedVersion", version(b.id)), 200);
                if (id.equals("API-068")) {
                    body.put("transactionRef", "MXR" + n); body.put("transferTime", Instant.now().toString());
                    body.put("transferNote", com.carrental.modules.booking.service.BookingService.requestCode(b.id));
                    body.put("sourceAccount", "DEMO-PAYER"); body.put("idempotencyKey", UUID.randomUUID().toString());
                } else if (id.equals("API-070")) {
                    // The stored approval time, not Instant.now(): the database rounds approvedAt to microseconds, so a
                    // transfer read in the same microsecond could fall before it (suite run 1, H2, flaky 400).
                    body.put("transactionRef", "MXV" + n); body.put("amountVnd", 390000);
                    body.put("transferTime", bookings.findById(b.id).orElseThrow().depositApprovedAt.toString());
                    body.put("transferNote", com.carrental.modules.booking.service.BookingService.requestCode(b.id));
                    body.put("sourceAccount", "DEMO-PAYER"); body.put("idempotencyKey", UUID.randomUUID().toString());
                    body.put("expectedVersion", version(b.id)); body.put("verified", true);
                }
            }
            case "API-072" -> {
                b = b2Booking(owner, "PENDING", "dn", "hn", n);
                body.put("version", jdbc.queryForObject("select version from driver_licenses where user_id=?", Long.class, owner.id));
                body.put("approve", true); body.put("reason", "Matrix: ảnh hai mặt rõ, khớp GPLX");
            }
            case "API-074" -> {
                b = booking(owner, "CONFIRMED", "dn", "dn"); b.vehicleId = vehicle("dn", n);
                b.startAt = t.minus(Duration.ofDays(3)); b.endAt = t.minus(Duration.ofDays(1)); b = bookings.saveAndFlush(b);
                body.put("expectedVersion", b.version); body.put("contacted", true); body.put("customerDidNotCancel", true);
                body.put("notDelivered", true); body.put("reason", "Matrix: đã gọi khách, khách không đến");
            }
            case "API-075", "API-076", "API-077" -> {
                b = booking(owner, "CONFIRMED", "dn", "dn"); b.vehicleId = vehicle("dn", n);
                b.rentalBalancePolicy = com.carrental.modules.booking.service.RentalBalanceService.VERSION; b = bookings.saveAndFlush(b);
                if (!id.equals("API-075")) send(Who.SP, HttpMethod.POST, "/bookings/" + b.id + "/rental-balance", balance(1300000, "PT-" + n, version(b.id)), 200);
                if (id.equals("API-076")) send(Who.SP, HttpMethod.POST, "/bookings/" + b.id + "/actions", Map.of("next", "CANCELLED", "version", version(b.id),
                    "reason", "Matrix: xe hỏng, không giao được", "cancellationKind", "BUSINESS", "customerContacted", true), 200);
                if (id.equals("API-077")) { body.put("reason", "Matrix: nhập nhầm"); body.put("idempotencyKey", UUID.randomUUID().toString()); body.put("expectedVersion", version(b.id)); body.put("confirmed", true); }
                else body.putAll(balance(1300000, id.equals("API-075") ? "PT-" + n : null, version(b.id)));
            }
            case "API-079" -> {
                b = booking(owner, "IN_PROGRESS", "hn", "hn"); b.vehicleId = vehicle("hn", n);
                b.startAt = t.minus(Duration.ofDays(4)); b.endAt = t.minus(Duration.ofDays(2));
                b.returnPolicyVersion = ReturnPolicy.VERSION; b.returnPolicySnapshot = returnPolicy.snapshot(650000);
                b.returnPolicyAcceptedAt = t.minus(Duration.ofDays(5)); b = bookings.saveAndFlush(b);
                handover(b, actors.get(Who.SR), "hn", b.startAt);
                JsonNode preview = send(Who.SR, HttpMethod.GET, "/bookings/" + b.id + "/return-preview", null, 200);
                long late = preview.at("/assessment/amountVnd").asLong();
                assertTrue(late > 0, "Fixture must be a late return: " + preview);
                send(Who.SR, HttpMethod.POST, "/bookings/" + b.id + "/actions", Map.of("next", "RETURNED", "version", preview.path("version").asLong(),
                    "condition", "Matrix return", "returnPreviewDate", preview.at("/assessment/actualReturnDate").asText(),
                    "expectedLateAmount", late, "fuelLevel", 5, "odometerKm", 12150), 200);
                body.put("kind", "RECEIPT"); body.put("amountVnd", late); body.put("reason", "Matrix: thu khoản vượt hạn");
                body.put("expectedVersion", version(b.id)); body.put("idempotencyKey", UUID.randomUUID().toString()); body.put("confirmed", true);
                body.put("method", "CASH"); body.put("reference", "MXS-" + n);
            }
            case "API-085" -> {
                b = booking(owner, "IN_PROGRESS", "dn", "hn"); b.vehicleId = vehicle("dn", n);
                b.startAt = t.minus(Duration.ofDays(1)); b.endAt = t.plus(Duration.ofDays(1)); b = bookings.saveAndFlush(b);
                handover(b, actors.get(Who.SP), "dn", b.startAt);
                body.put("bookingId", b.id); body.put("kind", "DAMAGE"); body.put("occurredAt", t.minus(Duration.ofHours(1)).toString());
                body.put("description", "Matrix: trầy cửa sau"); body.put("evidenceReference", null); body.put("blockVehicle", false);
            }
            case "API-086", "API-099" -> {
                b = booking(owner, "COMPLETED", "dn", "hn"); b.vehicleId = vehicle("dn", n);
                b.startAt = t.minus(Duration.ofDays(2)); b.endAt = t.minus(Duration.ofDays(1)); b.actualReturnBranchId = "hn"; b = bookings.saveAndFlush(b);
                if (id.equals("API-099")) { body.put("bookingId", b.id); body.put("rating", 4); body.put("content", "Matrix B2: xe sạch, giao đúng giờ"); }
                else {
                    incident = UUID.randomUUID().toString();
                    jdbc.update("insert into incident_cases(id,booking_id,reported_by,kind,occurred_at,reported_at,description,status,assessed_damage,third_party_coverage,requested_amount,version) values(?,?,?,'DAMAGE',?,?,'Matrix B2 incident','OPEN',0,0,0,0)",
                        incident, b.id, owner.id, java.sql.Timestamp.from(b.startAt), java.sql.Timestamp.from(t));
                    jdbc.update("insert into incident_events(id,case_id,actor_id,occurred_at,action,note) values(?,?,?,?,'OPEN','Matrix B2 event')", UUID.randomUUID().toString(), incident, owner.id, java.sql.Timestamp.from(t));
                    body.put("next", "ASSESSED"); body.put("version", 0); body.put("assessedDamage", 500000); body.put("thirdPartyCoverage", 0);
                    body.put("requestedAmount", 500000); body.put("responsibilityBasis", "Matrix: biên bản giao nhận"); body.put("note", "Matrix: đánh giá thiệt hại");
                }
            }
            default -> throw new IllegalStateException("Missing B2 fixture " + c);
        }
        String url = c.row.url.replace("{b2}", b == null ? "-" : b.id).replace("{b2incident}", Objects.toString(incident, "-"))
            .replace("{b2vehicle}", Objects.toString(vehicle, "-"));
        var request = request(HttpMethod.valueOf(c.row.method), "/api/v1" + url).contentType("application/json").content(json.writeValueAsString(body));
        request.with(q -> { q.setRemoteAddr(UUID.randomUUID().toString()); return q; });
        authenticate(request, who, caller);
        String before = businessState();
        var response = mvc.perform(request).andReturn().getResponse();
        int expected = c.row.status(who);
        if (expected >= 400) {
            // Denials and business refusals alike: nothing persisted may change (all 29 business tables + photo files).
            String after = businessState();
            assertAll(c.toString(),
                () -> assertEquals(expected, response.getStatus(), response.getContentAsString()),
                () -> assertEquals(before, after, "Refused request changed persisted state"),
                () -> refused(c, response));
            return;
        }
        assertEquals(expected, response.getStatus(), c + " -> " + response.getContentAsString());
        JsonNode r = response.getContentAsByteArray().length == 0 ? json.nullNode() : json.readTree(response.getContentAsByteArray());
        String bid = b == null ? null : b.id;
        switch (id) {
            case "API-044" -> { assertFalse(r.path("reply").asText().isBlank()); assertFalse(r.path("intent").asText().isBlank()); assertTrue(r.at("/quota/limit").asInt() > 0); }
            case "API-046" -> { assertEquals("NEEDS_DATA", r.path("status").asText()); assertEquals(0, r.path("orderedLocationIds").size()); assertEquals(before, businessState(), "Preview must not persist"); }
            case "API-058" -> {
                var row = jdbc.queryForMap("select user_id,vehicle_id,status,total,deposit_required,deposit_amount from bookings where id=?", r.path("id").asText());
                assertEquals(caller.id, row.get("user_id")); assertEquals(vehicle, row.get("vehicle_id")); assertEquals("PENDING", row.get("status"));
                assertEquals(1300000L, ((Number) row.get("total")).longValue()); assertEquals(Boolean.TRUE, row.get("deposit_required"));
                assertEquals(390000L, ((Number) row.get("deposit_amount")).longValue());
            }
            case "API-059" -> { assertEquals(1300000, r.path("total").asLong()); assertEquals(2, r.path("rentalDays").asInt()); assertEquals(before, businessState(), "Quote must not persist"); }
            case "API-061" -> {
                assertEquals("REJECTED", col(bid, "status")); assertEquals("BUSINESS", col(bid, "cancellation_kind"));
                assertEquals(1, count("select count(*) from booking_status_history where booking_id=?", bid));
            }
            case "API-063" -> assertNotNull(jdbc.queryForObject("select accepted_at from contracts where booking_id=?", Object.class, bid));
            case "API-065" -> {
                assertNotNull(col(bid, "deposit_approved_at")); assertEquals("PARTIAL", col(bid, "deposit_mode"));
                assertEquals(1, count("select count(*) from payment_events where booking_id=? and kind='DEPOSIT_APPROVED_QR'", bid));
            }
            case "API-068" -> { assertNotNull(col(bid, "reported_at")); assertEquals(1, count("select count(*) from payment_events where booking_id=? and kind='TRANSFER_REPORTED'", bid)); }
            case "API-070" -> {
                assertEquals(1, count("select count(*) from payment_transactions where booking_id=? and amount=390000", bid));
                assertEquals("CONFIRMED", col(bid, "status")); assertEquals(1, count("select count(*) from contracts where booking_id=?", bid));
            }
            case "API-072" -> {
                var row = jdbc.queryForMap("select photo_review_status,photo_reviewed_by from driver_licenses where user_id=?", owner.id);
                assertEquals("APPROVED", row.get("photo_review_status")); assertEquals(caller.id, row.get("photo_reviewed_by"));
            }
            case "API-074" -> { assertEquals("CANCELLED", col(bid, "status")); assertEquals("NO_SHOW", col(bid, "cancellation_kind")); }
            case "API-075" -> { assertEquals("RECORDED", r.at("/rentalBalance/status").asText()); assertEquals(1300000L, ((Number) col(bid, "rental_balance_amount")).longValue()); }
            case "API-076" -> { assertEquals("REFUNDED", r.at("/rentalBalance/status").asText()); assertEquals("CANCELLED", col(bid, "status")); }
            case "API-077" -> { assertEquals("DUE", r.at("/rentalBalance/status").asText()); assertNull(col(bid, "rental_balance_amount")); }
            case "API-079" -> {
                var row = jdbc.queryForMap("select kind,amount,actor_id from booking_return_settlements where booking_id=?", bid);
                assertEquals("RECEIPT", row.get("kind")); assertEquals(((Number) body.get("amountVnd")).longValue(), ((Number) row.get("amount")).longValue()); assertEquals(caller.id, row.get("actor_id"));
            }
            case "API-085" -> {
                var row = jdbc.queryForMap("select reported_by,status,kind from incident_cases where booking_id=?", bid);
                assertEquals(caller.id, row.get("reported_by")); assertEquals("OPEN", row.get("status")); assertEquals("DAMAGE", row.get("kind"));
            }
            case "API-086" -> {
                var row = jdbc.queryForMap("select status,requested_amount from incident_cases where id=?", incident);
                assertEquals("ASSESSED", row.get("status")); assertEquals(500000L, ((Number) row.get("requested_amount")).longValue());
                assertEquals(1, count("select count(*) from incident_events where case_id=? and actor_id=?", incident, caller.id));
            }
            case "API-099" -> assertEquals(4, ((Number) jdbc.queryForObject("select rating from reviews where booking_id=?", Object.class, bid)).intValue());
            case "API-104" -> { var row = jdbc.queryForMap("select status,version from vehicles where id=?", vehicle); assertEquals("MAINTENANCE", row.get("status")); assertEquals(1L, ((Number) row.get("version")).longValue()); }
            default -> fail("Missing B2 readback " + c);
        }
    }
    void refused(Case c, MockHttpServletResponse response) throws Exception {
        JsonNode body = json.readTree(response.getContentAsByteArray());
        String message = switch (response.getStatus()) {
            case 401 -> c.who == Who.BAD ? "Phiên đăng nhập không hợp lệ hoặc đã hết hạn." : "Vui lòng đăng nhập.";
            case 404 -> "Không tìm thấy dữ liệu.";
            case 403 -> c.who == Who.U0 && UNVERIFIED.contains(c.row.id) ? "Bạn cần xác thực email trước khi dùng chức năng này." : "Không có quyền thực hiện thao tác.";
            default -> switch (c.row.id) {
                case "API-045" -> "Chưa bật đọc nhu cầu bằng Qwen; hãy dùng biểu mẫu.";
                case "API-049" -> "Gợi ý xe chưa được bật.";
                case "API-050" -> "Tính năng xem tuyến chưa được bật.";
                case "API-069" -> "Phương thức QR DEMO không tạo phiên thanh toán trực tuyến; hãy dùng mã QR và báo chuyển khoản.";
                default -> null;
            };
        };
        if (response.getStatus() == 403 && message.startsWith("Bạn cần")) assertEquals("EMAIL_NOT_VERIFIED", body.path("code").asText(), c.toString());
        if (message == null) assertFalse(body.path("message").asText().isBlank(), c.toString());
        else assertEquals(message, body.path("message").asText(), c.toString());
        assertTrue(response.getContentType().startsWith("application/json"));
    }
    String vehicle(String branch, int n) {
        String id = UUID.randomUUID().toString();
        var v1 = jdbc.queryForMap("select brand_id,category_id,seats,transmission,daily_price from vehicles where id='v1'");
        jdbc.update("insert into vehicles(id,name,plate,brand_id,category_id,home_branch_id,current_branch_id,seats,transmission,daily_price,status,version) values(?,'Matrix B2 vehicle',?,?,?,?,?,?,?,?,'ACTIVE',0)",
            id, "MXB2-" + n, v1.get("brand_id"), v1.get("category_id"), branch, branch, v1.get("seats"), v1.get("transmission"), v1.get("daily_price"));
        return id;
    }
    Booking b2Booking(Account owner, String state, String pickup, String returned, int n) {
        Booking b = booking(owner, state, pickup, returned); b.vehicleId = vehicle(pickup, n);
        return bookings.saveAndFlush(b);
    }
    Booking depositBooking(Account owner, int n, String returned) {
        Booking b = booking(owner, "PENDING", "dn", returned); b.vehicleId = vehicle("dn", n);
        b.depositRequired = true; b.depositAmount = 390000; b.depositMethod = "DEMO_QR_MANUAL"; b.depositPolicy = "demo-qr-manual-30-v2";
        b.expiresAt = Instant.now().plusSeconds(7200);
        return bookings.saveAndFlush(b);
    }
    Map<String, Object> balance(long amount, String reference, long version) {
        var m = new LinkedHashMap<String, Object>(); m.put("amountVnd", amount); m.put("method", "CASH"); m.put("reference", reference);
        m.put("idempotencyKey", UUID.randomUUID().toString()); m.put("expectedVersion", version); m.put("confirmed", true); return m;
    }
    void handover(Booking b, Account staff, String branch, Instant at) {
        jdbc.update("insert into vehicle_handover_records(id,booking_id,kind,actor_id,branch_id,occurred_at,condition_note,maintenance,fuel_level,odometer_km) values(?,?,'HANDOVER',?,?,?,'Matrix handover',false,6,12000)",
            UUID.randomUUID().toString(), b.id, staff.id, branch, java.sql.Timestamp.from(at));
    }
    JsonNode send(Who who, HttpMethod method, String url, Object body, int expected) throws Exception {
        var request = request(method, "/api/v1" + url);
        if (body != null) request.contentType("application/json").content(json.writeValueAsString(body));
        authenticate(request, who, actors.get(who));
        var response = mvc.perform(request).andReturn().getResponse();
        assertEquals(expected, response.getStatus(), "fixture " + method + " " + url + " -> " + response.getContentAsString());
        return json.readTree(response.getContentAsByteArray());
    }
    long version(String booking) { return jdbc.queryForObject("select version from bookings where id=?", Long.class, booking); }
    Object col(String booking, String column) { return jdbc.queryForObject("select " + column + " from bookings where id=?", Object.class, booking); }
    long count(String sql, Object... args) { return jdbc.queryForObject(sql, Long.class, args); }
    String businessState() throws Exception {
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
                for (var e : row.entrySet()) values.put(e.getKey().toLowerCase(Locale.ROOT), text(e.getValue()));
                rows.add(values.toString());
            }
            Collections.sort(rows);
            for (String row : rows) digest.update(row.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        digest.update(personalState().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return HexFormat.of().formatHex(digest.digest());
    }
    static String text(Object value) throws Exception {
        if (value instanceof java.sql.Clob clob) return clob.getSubString(1, (int) clob.length());
        if (value instanceof byte[] bytes) return HexFormat.of().formatHex(bytes);
        return String.valueOf(value);
    }
}
