package com.carrental;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import com.carrental.modules.auth.service.EmailOtpSender;
import com.carrental.modules.user.entity.Account;
import com.carrental.modules.user.repository.AccountRepository;
import com.carrental.security.TokenService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.time.LocalDate;
import java.util.concurrent.*;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockHttpServletResponse;
import com.carrental.modules.user.service.AccountService;
import com.carrental.modules.user.service.LicenseService;
import com.carrental.security.Actor;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** HTTP proof for persisted OTP state and public email-verification contracts. */
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:email-verification-http;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
    "spring.datasource.username=sa", "spring.datasource.password=",
    "app.jwt-secret=email-verification-http-test-secret-at-least-32-bytes",
    "app.mail.mode=dev-log", "app.email-otp-secret=email-verification-http-test-secret-at-least-32-bytes",
    "app.seed-enabled=true", "app.seed-password=EmailFixtureOnly123!", "app.deposit-enabled=false", "app.ai-recommendation-enabled=false",
    "app.qwen-parser-enabled=false", "app.gemini-parser-enabled=false", "app.ai-routing-enabled=false"
})
@AutoConfigureMockMvc
@Import(EmailVerificationHttpTest.CaptureConfig.class)
class EmailVerificationHttpTest {
    @TestConfiguration
    static class CaptureConfig {
        @Bean @Primary CaptureSender captureSender() { return new CaptureSender(); }
    }

    static class CaptureSender implements EmailOtpSender {
        final List<String> codes = new CopyOnWriteArrayList<>();
        boolean failNext;
        @Override public void send(String recipient, String code) {
            if (failNext) { failNext = false; throw new IllegalStateException("synthetic delivery failure"); }
            codes.add(code);
        }
        String lastCode() { return codes.getLast(); }
    }

    /** Runs on H2 by default; the isolated MySQL runner (c14-core) points it at a marked fixture schema. */
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r) {
        String url = System.getenv("KDRIVE_TEST_DB_URL");
        if (url != null) {
            CancelBoundaryTest.verifySafeIsolatedDatabase(url, System.getenv("KDRIVE_TEST_REQUIRED_SCHEMA_PREFIX"), System.getenv("KDRIVE_TEST_FIXTURE_MARKER_TOKEN"), System.getenv("KDRIVE_TEST_DB_USER"), System.getenv("KDRIVE_TEST_DB_PASSWORD"));
            r.add("spring.datasource.url", () -> url);
            r.add("spring.datasource.username", () -> System.getenv("KDRIVE_TEST_DB_USER"));
            r.add("spring.datasource.password", () -> System.getenv("KDRIVE_TEST_DB_PASSWORD"));
        }
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired AccountRepository accounts;
    @Autowired TokenService tokens;
    @Autowired JdbcTemplate jdbc;
    @Autowired CaptureSender sender;
    @Autowired AccountService accountService;
    @Autowired LicenseService licenses;
    private String clientAddress;

    @BeforeEach void reset() {
        CancelBoundaryTest.verifySafeIsolatedDatabase(jdbc);
        if (System.getenv("KDRIVE_TEST_DB_URL") != null) {
            try (var connection = jdbc.getDataSource().getConnection()) {
                assertEquals("MySQL", connection.getMetaData().getDatabaseProductName());
                assertEquals(System.getenv("KDRIVE_TEST_EXPECTED_SCHEMA"), connection.getCatalog());
            } catch (java.sql.SQLException e) { throw new IllegalStateException(e); }
        }
        clientAddress = "test-" + UUID.randomUUID();
        sender.codes.clear();
        sender.failNext = false;
    }

    @Test void registerCreatesOnlyPendingUserAndDeliveryFailureRollsBackAccount() throws Exception {
        JsonNode registered = register("pending@example.test");
        String id = registered.path("user").path("id").asText();
        assertFalse(registered.path("user").path("emailVerified").asBoolean());
        Account account = accounts.findById(id).orElseThrow();
        assertEquals("USER", account.role);
        assertTrue(account.emailVerificationRequired);
        assertNull(account.emailVerifiedAt);
        assertEquals(1, sender.codes.size());

        sender.failNext = true;
        var response = mvc.perform(post("/api/v1/auth/register").with(r -> { r.setRemoteAddr(clientAddress); return r; }).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"delivery-failure@example.test\",\"fullName\":\"Delivery failure\",\"password\":\"Q7!purpleCobalt42\"}"))
            .andReturn().getResponse();
        assertEquals(503, response.getStatus());
        assertTrue(accounts.findByEmail("delivery-failure@example.test").isEmpty());
        assertFalse(register("delivery-failure@example.test").path("user").path("emailVerified").asBoolean());
    }

    // R3: the profile carries when the current code was sent, only while verification is pending, so the code page
    // resumes the resend wait after a reload instead of restarting it.
    @Test void profileShowsWhenTheCodeWasSentOnlyWhilePending() throws Exception {
        JsonNode registered = register("sent-at@example.test");
        String token = registered.path("token").asText(), id = registered.path("user").path("id").asText();
        Instant sentAt = accounts.findById(id).orElseThrow().emailOtpSentAt;
        assertNotNull(sentAt);
        assertSameInstant(sentAt, registered.path("user").path("emailCodeSentAt").asText(), "register response");
        var me = json.readTree(mvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + token)).andReturn().getResponse().getContentAsString());
        assertSameInstant(sentAt, me.path("emailCodeSentAt").asText(), "profile after reload");
        Instant earlier = Instant.now().minusSeconds(61).truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
        jdbc.update("update users set email_otp_sent_at=? where id=?", java.sql.Timestamp.from(earlier), id);
        me = json.readTree(mvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + token)).andReturn().getResponse().getContentAsString());
        assertSameInstant(earlier, me.path("emailCodeSentAt").asText(), "the stored time, not the request time");
        var verified = json.readTree(verify(token, sender.lastCode()).getContentAsString());
        assertTrue(verified.path("emailVerified").asBoolean());
        assertTrue(verified.path("emailCodeSentAt").isNull(), "hidden once verified");
        Account seed = accounts.findById("demo-user").orElseThrow();
        var seedMe = json.readTree(mvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + tokens.issue(seed))).andReturn().getResponse().getContentAsString());
        assertTrue(seedMe.path("emailVerified").asBoolean());
        assertTrue(seedMe.path("emailCodeSentAt").isNull(), "accounts that never had to verify show no send time");
    }

    /** The database keeps microseconds; the page needs whole seconds. */
    private static void assertSameInstant(Instant expected, String actual, String message) {
        assertTrue(java.time.Duration.between(expected, Instant.parse(actual)).abs().toMillis() < 1, message + ": " + expected + " vs " + actual);
    }

    @Test void correctOtpMarksProfileVerifiedAndOldCodeCannotBeReusedAfterResend() throws Exception {
        JsonNode registered = register("verified@example.test");
        String token = registered.path("token").asText();
        String oldCode = sender.lastCode();
        jdbc.update("update users set email_otp_sent_at=? where id=?", Instant.now().minusSeconds(61), registered.path("user").path("id").asText());
        assertEquals(204, resend(token).getStatus());
        String newCode = sender.lastCode();
        assertNotEquals(oldCode, newCode);
        assertEquals(400, verify(token, oldCode).getStatus());
        var response = verify(token, newCode);
        assertEquals(200, response.getStatus());
        assertTrue(json.readTree(response.getContentAsString()).path("emailVerified").asBoolean());
        Account account = accounts.findByEmail("verified@example.test").orElseThrow();
        assertNotNull(account.emailVerifiedAt);
        var profile = mvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + token)).andReturn().getResponse();
        assertEquals(200, profile.getStatus());
        assertTrue(json.readTree(profile.getContentAsString()).path("emailVerified").asBoolean());
        assertNull(account.emailOtpHash);
    }

    @Test void fiveWrongAttemptsAndExpiredCodePersistTheirInvalidation() throws Exception {
        JsonNode registered = register("attempts@example.test");
        String token = registered.path("token").asText();
        String code = sender.lastCode();
        String wrong = code.equals("000000") ? "999999" : "000000";
        for (int attempt = 1; attempt <= 5; attempt++) {
            assertEquals(400, verify(token, wrong).getStatus());
            if (attempt < 5) assertEquals(attempt, accounts.findByEmail("attempts@example.test").orElseThrow().emailOtpAttempts);
        }
        assertNull(accounts.findByEmail("attempts@example.test").orElseThrow().emailOtpHash);
        assertEquals(400, verify(token, code).getStatus());
        jdbc.update("update users set email_otp_sent_at=? where id=?", Instant.now().minusSeconds(61), registered.path("user").path("id").asText());
        assertEquals(204, resend(token).getStatus());
        assertEquals(200, verify(token, sender.lastCode()).getStatus());

        JsonNode expired = register("expired@example.test");
        String expiredToken = expired.path("token").asText();
        jdbc.update("update users set email_otp_expires_at=? where id=?", Instant.now().minusSeconds(1), expired.path("user").path("id").asText());
        assertEquals(400, verify(expiredToken, sender.lastCode()).getStatus());
        assertNull(accounts.findByEmail("expired@example.test").orElseThrow().emailOtpHash);
    }

    @Test void resendCooldownAuthenticationAndRoleRestrictionsAreEnforced() throws Exception {
        JsonNode registered = register("restricted@example.test");
        String token = registered.path("token").asText();
        assertEquals(429, resend(token).getStatus());
        assertEquals(401, verify("", "123456").getStatus());
        assertEquals(401, resend("").getStatus());
        for (String role : List.of("STAFF", "ADMIN")) {
            Account account = account(role.toLowerCase()+"-"+UUID.randomUUID()+"@example.test", role);
            String roleToken = tokens.issue(account);
            assertEquals(403, verify(roleToken, "123456").getStatus());
            assertEquals(403, resend(roleToken).getStatus());
        }
    }

    record Guard(String method, String path, String body, int allowedStatus) {
        @Override public String toString() { return method + " " + path; }
    }

    static Stream<Guard> guardedEndpoints() {
        String booking = "{\"vehicleId\":\"missing\",\"pickupBranchId\":\"dn\",\"returnBranchId\":\"dn\",\"pickupDate\":\"2027-01-01\",\"returnDate\":\"2027-01-02\"}";
        String preview = "{\"tripDate\":\"2020-01-01\",\"startTime\":\"08:00\",\"endTime\":\"17:00\",\"startLocationId\":\"missing\"}";
        String create = "{\"title\":\"Test itinerary\",\"fingerprint\":\"test\",\"tripDate\":\"2020-01-01\",\"startTime\":\"08:00\",\"endTime\":\"17:00\",\"startLocationId\":\"missing\",\"orderedLocationIds\":[\"missing\",\"also-missing\"]}";
        return Stream.of(
            new Guard("POST", "/bookings", booking, 404),
            new Guard("POST", "/bookings/missing/deposit/session", "{}", 404),
            new Guard("GET", "/bookings/missing/deposit", null, 404),
            new Guard("GET", "/bookings/missing/deposit/qr", null, 404),
            new Guard("GET", "/bookings/missing/deposit/qr-payload", null, 404),
            new Guard("POST", "/bookings/missing/deposit/report", "{}", 404),
            new Guard("POST", "/ai/chat", "{\"message\":\"Xin chào\"}", 200),
            new Guard("POST", "/ai/criteria/parse", "{\"text\":\"Thuê xe đi Đà Nẵng\"}", 503),
            new Guard("POST", "/ai/recommendations", "{\"requestId\":\"email-guard\"}", 503),
            new Guard("POST", "/ai/routes/preview", "{\"locationIds\":[\"first\",\"second\"]}", 503),
            new Guard("POST", "/ai/trip-routes/suggest", "{\"pickupBranchId\":\"dn\",\"returnBranchId\":\"hn\",\"date\":\"2027-01-01\"}", 503),
            new Guard("POST", "/ai/itineraries/preview", preview, 400),
            new Guard("POST", "/itineraries", create, 400),
            new Guard("GET", "/itineraries", null, 200),
            new Guard("GET", "/itineraries/missing", null, 404));
    }

    @ParameterizedTest(name = "{0}") @MethodSource("guardedEndpoints")
    void everyGuardBlocksPendingAndAllowsVerifiedLegacyAndSeed(Guard endpoint) throws Exception {
        JsonNode registered = register("guard-" + UUID.randomUUID() + "@example.test");
        String token = registered.path("token").asText();
        var blocked = call(endpoint, token);
        assertEquals(403, blocked.getStatus(), endpoint.toString());
        assertEquals("EMAIL_NOT_VERIFIED", json.readTree(blocked.getContentAsString()).path("code").asText());
        assertFalse(json.readTree(blocked.getContentAsString()).path("message").asText().isBlank());
        assertEquals(200, verify(token, sender.lastCode()).getStatus());
        assertAllowed(endpoint, token);
        Account legacy = account("legacy-"+UUID.randomUUID()+"@example.test", "USER");
        assertFalse(legacy.emailVerificationRequired);
        assertNull(legacy.emailVerifiedAt);
        assertAllowed(endpoint, tokens.issue(legacy));
        Account seed = accounts.findById("demo-user").orElseThrow();
        assertFalse(seed.emailVerificationRequired);
        assertNull(seed.emailVerifiedAt);
        assertAllowed(endpoint, tokens.issue(seed));
    }

    private MockHttpServletResponse call(Guard endpoint, String token) throws Exception {
        var request = request(HttpMethod.valueOf(endpoint.method()), "/api/v1" + endpoint.path())
            .header("Authorization", "Bearer " + token);
        if (endpoint.body() != null) request.contentType(MediaType.APPLICATION_JSON).content(endpoint.body());
        return mvc.perform(request).andReturn().getResponse();
    }

    private void assertAllowed(Guard endpoint, String token) throws Exception {
        var result = call(endpoint, token);
        assertEquals(endpoint.allowedStatus(), result.getStatus(), endpoint.toString());
        assertNotEquals("EMAIL_NOT_VERIFIED", json.readTree(result.getContentAsString()).path("code").asText());
    }

    @Test void pendingUserCanViewVehiclesAndObtainRealQuote() throws Exception {
        JsonNode registered = register("quote@example.test");
        String token = registered.path("token").asText();
        String id = registered.path("user").path("id").asText();
        LocalDate start = LocalDate.now().plusDays(7);
        licenses.save(new Actor(id, "USER", "Quote fixture"), new LicenseService.View(null, "synthetic-license", "VN_2025", "B", start.plusYears(1), false, null, 0));
        var quote = call(new Guard("POST", "/bookings/quote", json.writeValueAsString(java.util.Map.of(
            "vehicleId", "v1", "pickupBranchId", "dn", "returnBranchId", "dn", "pickupDate", start.toString(), "returnDate", start.plusDays(1).toString())), 200), token);
        assertEquals(200, quote.getStatus());
        assertEquals(650000, json.readTree(quote.getContentAsString()).path("total").asLong());
        assertEquals(200, call(new Guard("GET", "/vehicles/v1", null, 200), token).getStatus());
        assertFalse(accounts.findById(id).orElseThrow().emailVerifiedAt != null);
    }

    @Test void accountCreationPathsKeepPublicUserPendingAndStaffExempt() throws Exception {
        Account direct = accountService.registerUserPendingVerification("direct@example.test", "Direct", "Q7!purpleCobalt42");
        assertEquals("USER", direct.role);
        assertTrue(direct.emailVerificationRequired);
        assertNull(direct.emailVerifiedAt);
        var staff = accountService.staff(new Actor("demo-admin", "ADMIN", "Admin"), "created-staff@example.test", "Staff", "Q7!purpleCobalt42");
        assertEquals("STAFF", staff.role());
        assertTrue(staff.emailVerified());
        assertFalse(accounts.findById(staff.id()).orElseThrow().emailVerificationRequired);
        var response = mvc.perform(post("/api/v1/auth/register").with(r -> { r.setRemoteAddr(clientAddress); return r; })
            .contentType(MediaType.APPLICATION_JSON).content("{\"email\":\"injected-flags@example.test\",\"fullName\":\"Flag fixture\",\"password\":\"Q7!purpleCobalt42\",\"role\":\"ADMIN\",\"emailVerificationRequired\":false,\"emailVerified\":true}"))
            .andReturn().getResponse();
        assertEquals(201, response.getStatus());
        Account injected = accounts.findByEmail("injected-flags@example.test").orElseThrow();
        assertEquals("USER", injected.role);
        assertTrue(injected.emailVerificationRequired);
        assertNull(injected.emailVerifiedAt);
    }

    @Test void failedResendPersistsInvalidationAndCanRecover() throws Exception {
        JsonNode registered = register("resend-failure@example.test");
        String token = registered.path("token").asText(), id = registered.path("user").path("id").asText();
        String oldCode = sender.lastCode();
        jdbc.update("update users set email_otp_sent_at=? where id=?", Instant.now().minusSeconds(61), id);
        sender.failNext = true;
        assertEquals(503, resend(token).getStatus());
        Account failed = accounts.findById(id).orElseThrow();
        assertNull(failed.emailOtpHash);
        assertNull(failed.emailOtpExpiresAt);
        assertEquals(400, verify(token, oldCode).getStatus());
        jdbc.update("update users set email_otp_sent_at=? where id=?", Instant.now().minusSeconds(61), id);
        assertEquals(204, resend(token).getStatus());
        assertEquals(200, verify(token, sender.lastCode()).getStatus());
    }

    @Test void concurrentVerifyAndResendKeepOneConsistentState() throws Exception {
        JsonNode registered = register("race@example.test");
        String token = registered.path("token").asText(), id = registered.path("user").path("id").asText();
        String oldCode = sender.lastCode();
        jdbc.update("update users set email_otp_sent_at=? where id=?", Instant.now().minusSeconds(61), id);
        var gate = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var verifyResult = pool.submit(() -> { gate.await(); return verify(token, oldCode).getStatus(); });
            var resendResult = pool.submit(() -> { gate.await(); return resend(token).getStatus(); });
            gate.countDown();
            int verified = verifyResult.get(15, TimeUnit.SECONDS), resent = resendResult.get(15, TimeUnit.SECONDS);
            Account account = accounts.findById(id).orElseThrow();
            if (verified == 200) {
                assertEquals(409, resent);
                assertNotNull(account.emailVerifiedAt);
                assertNull(account.emailOtpHash);
            } else {
                assertEquals(400, verified);
                assertEquals(204, resent);
                assertNull(account.emailVerifiedAt);
                assertNotNull(account.emailOtpHash);
                assertEquals(200, verify(token, sender.lastCode()).getStatus());
            }
        } finally {
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(15, TimeUnit.SECONDS));
        }
    }

    private JsonNode register(String email) throws Exception {
        var response = mvc.perform(post("/api/v1/auth/register").with(r -> { r.setRemoteAddr(clientAddress); return r; }).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\""+email+"\",\"fullName\":\"Pending user\",\"password\":\"Q7!purpleCobalt42\"}"))
            .andReturn().getResponse();
        assertEquals(201, response.getStatus());
        return json.readTree(response.getContentAsString());
    }

    private org.springframework.mock.web.MockHttpServletResponse verify(String token, String code) throws Exception {
        var request = post("/api/v1/auth/email/verify").contentType(MediaType.APPLICATION_JSON).content("{\"code\":\""+code+"\"}");
        if (!token.isEmpty()) request.header("Authorization", "Bearer "+token);
        return mvc.perform(request).andReturn().getResponse();
    }

    private org.springframework.mock.web.MockHttpServletResponse resend(String token) throws Exception {
        var request = post("/api/v1/auth/email/resend").with(r -> { r.setRemoteAddr(clientAddress); return r; });
        if (!token.isEmpty()) request.header("Authorization", "Bearer "+token);
        return mvc.perform(request).andReturn().getResponse();
    }

    private Account account(String email, String role) {
        Account account = new Account();
        account.email = email;
        account.fullName = role+" synthetic";
        account.passwordHash = "not-used";
        account.role = role;
        account.status = "ACTIVE";
        return accounts.saveAndFlush(account);
    }
}
