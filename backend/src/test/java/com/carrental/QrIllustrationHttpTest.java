package com.carrental;

import com.carrental.modules.booking.service.BookingService;
import com.carrental.modules.operation.service.DepositWorkflow;
import com.carrental.modules.payment.service.QrGenerator;
import com.carrental.modules.user.service.*;
import com.carrental.security.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.*;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.*;
import org.springframework.test.web.servlet.MockMvc;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * TS1-QRIMG (owner decision 29/11/2026, "chỉ để minh họa"): with DEPOSIT_QR_IMAGE set, the DEMO deposit page gets that
 * picture instead of the generated DEMO QR, behind exactly the same checks; the QR details keep the DEMO warning,
 * amount and transfer content and say the picture is an illustration. Synthetic picture only.
 */
@SpringBootTest(properties={"app.jwt-secret=qr-illustration-test-only-secret-32-bytes", "app.seed-enabled=true", "app.seed-password=QRIllustrationTestOnly123!", "app.deposit-enabled=true", "app.deposit-method=DEMO_QR_MANUAL", "app.payment-reconcile-ms=86400000", "spring.jpa.properties.hibernate.type.preferred_instant_jdbc_type=TIMESTAMP"})
@AutoConfigureMockMvc
@Import(QrIllustrationHttpTest.TimeConfig.class)
class QrIllustrationHttpTest {
    static final Path ROOT, PICTURE;
    static final byte[] BYTES = QrGenerator.generatePng("SYNTHETIC-BANK-QR-ILLUSTRATION", 180);
    static {
        try {
            ROOT = Files.createTempDirectory("qr-illustration-");
            PICTURE = Files.write(ROOT.resolve("bank-qr.png"), BYTES);
        } catch (Exception e) { throw new IllegalStateException(e); }
    }
    @DynamicPropertySource static void settings(DynamicPropertyRegistry r) {
        String url = System.getenv("KDRIVE_TEST_DB_URL");
        if (url != null) CancelBoundaryTest.verifySafeIsolatedDatabase(url, System.getenv("KDRIVE_TEST_REQUIRED_SCHEMA_PREFIX"), System.getenv("KDRIVE_TEST_FIXTURE_MARKER_TOKEN"), System.getenv("KDRIVE_TEST_DB_USER"), System.getenv("KDRIVE_TEST_DB_PASSWORD"));
        r.add("spring.datasource.url", () -> url == null ? "jdbc:h2:mem:qr-illustration;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1" : url);
        r.add("spring.datasource.username", () -> url == null ? "sa" : System.getenv("KDRIVE_TEST_DB_USER"));
        r.add("spring.datasource.password", () -> url == null ? "" : System.getenv("KDRIVE_TEST_DB_PASSWORD"));
        r.add("app.license-photo-directory", () -> ROOT.resolve("photos").toString());
        r.add("app.deposit-qr-image", PICTURE::toString);
    }
    static class FixtureClock extends Clock { Instant value = Instant.parse("2026-10-23T03:00:00Z"); public ZoneId getZone() { return ZoneOffset.UTC; } public Clock withZone(ZoneId z) { return this; } public Instant instant() { return value; } }
    @TestConfiguration static class TimeConfig { @Bean @Primary FixtureClock qrIllustrationClock() { return new FixtureClock(); } }
    @Autowired MockMvc mvc; @Autowired ObjectMapper json; @Autowired JdbcTemplate jdbc;
    @Autowired LicenseService licenses; @Autowired BookingService bookings; @Autowired DepositWorkflow workflow;
    @Autowired TokenService tokens; @Autowired AccountService accounts;
    final Actor user = new Actor("demo-user", "USER", "Synthetic"), staff = new Actor("demo-staff-dn", "STAFF", "Synthetic");

    @BeforeEach void setup() {
        CancelBoundaryTest.verifySafeIsolatedDatabase(jdbc);
        for (String t : List.of("payment_events", "payment_refunds", "payment_transactions", "contracts", "booking_status_history", "bookings")) jdbc.update("delete from " + t);
        jdbc.update("update vehicles set current_branch_id='dn',status='ACTIVE' where id='v1'");
        var old = licenses.mine(user);
        licenses.save(user, new LicenseService.View(null, "SYNTHETIC-QR-ILLUSTRATION", "VN_2025", "B", LocalDate.of(2035, 12, 31), false, "PENDING", old == null ? 0 : old.version()));
        LicensePhotoFixture.approved(licenses, user);
    }
    BookingService.View create() { return bookings.create(user, new BookingService.Input("v1", "dn", "dn", null, null, 1300000L, LocalDate.of(2026, 10, 26), LocalDate.of(2026, 10, 28))); }
    org.springframework.mock.web.MockHttpServletResponse get(Actor actor, String url) throws Exception {
        var request = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/v1" + url);
        if (actor != null) request.header("Authorization", "Bearer " + tokens.issue(accounts.require(actor.id())));
        return mvc.perform(request).andReturn().getResponse();
    }

    @Test void theConfiguredPictureReplacesTheGeneratedQrAndTheDetailsCarryNoDemoWording() throws Exception {
        var created = create();
        var b = (BookingService.View) workflow.approve(staff, created.id(), created.version());
        var image = get(user, "/bookings/" + b.id() + "/deposit/qr");
        assertEquals(200, image.getStatus());
        assertEquals("image/png", image.getContentType());
        assertArrayEquals(BYTES, image.getContentAsByteArray());
        var details = json.readTree(get(user, "/bookings/" + b.id() + "/deposit/qr-payload").getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
        assertTrue(details.path("illustrativeQr").asBoolean());
        // RT-QRREAL: the QR deposit is a real payment channel; no simulation warning and no made-up receiving account.
        assertFalse(details.has("warning"));
        String receiver = details.path("receiverSnapshot").asText();
        assertTrue(receiver.contains("Tài khoản nhận: theo mã QR ở trên"), receiver);
        assertTrue(receiver.contains("Số tiền: 390000 VND"), receiver);
        for (String old : List.of("Mô phỏng", "Không chuyển tiền thật", "DEMO", "Demo", "0000000000")) assertFalse(receiver.contains(old), old);
        assertEquals(390000, details.path("amount").asLong());
        assertEquals(BookingService.requestCode(b.id()), details.path("requestCode").asText());
        assertEquals("KDRIVE_DEMO|" + BookingService.requestCode(b.id()) + "|390000", details.path("payload").asText());
    }

    @Test void thePictureKeepsEveryCheckOfTheDemoQr() throws Exception {
        var b = create();
        var notApproved = get(user, "/bookings/" + b.id() + "/deposit/qr");
        assertEquals(409, notApproved.getStatus());
        assertFalse(Arrays.equals(BYTES, notApproved.getContentAsByteArray()));
        var approved = (BookingService.View) workflow.approve(staff, b.id(), b.version());
        assertEquals(401, get(null, "/bookings/" + approved.id() + "/deposit/qr").getStatus());
        assertEquals(404, get(new Actor("demo-staff-hn", "STAFF", "Other"), "/bookings/" + approved.id() + "/deposit/qr").getStatus());
    }
}
