package com.carrental;

import com.carrental.modules.booking.service.BookingService;
import com.carrental.modules.booking.service.RentalTerms;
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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

@SpringBootTest(properties = {
    "app.jwt-secret=one-active-booking-test-secret-at-least-32-bytes",
    "app.seed-enabled=true",
    "app.seed-password=OneActiveBookingOnly123!",
    "app.deposit-enabled=false",
    "app.payment-reconcile-ms=86400000",
    "app.contract-acceptance-enabled=false",
    "spring.jpa.properties.hibernate.type.preferred_instant_jdbc_type=TIMESTAMP"
})
@AutoConfigureMockMvc
@Import(OneActiveBookingHttpTest.TimeConfig.class)
class OneActiveBookingHttpTest {
    static final Path ROOT;
    static {
        try { ROOT = Files.createTempDirectory("one-active-booking-photos-"); } catch (Exception e) { throw new IllegalStateException(e); }
    }

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry r) {
        String url = System.getenv("KDRIVE_TEST_DB_URL");
        if (url != null && !url.isBlank()) {
            CancelBoundaryTest.verifySafeIsolatedDatabase(url, System.getenv("KDRIVE_TEST_REQUIRED_SCHEMA_PREFIX"),
                System.getenv("KDRIVE_TEST_FIXTURE_MARKER_TOKEN"), System.getenv("KDRIVE_TEST_DB_USER"), System.getenv("KDRIVE_TEST_DB_PASSWORD"));
        }
        r.add("spring.datasource.url", () -> url == null ? "jdbc:h2:mem:oneactivebooking;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1" : url);
        r.add("spring.datasource.username", () -> url == null ? "sa" : System.getenv("KDRIVE_TEST_DB_USER"));
        r.add("spring.datasource.password", () -> url == null ? "" : System.getenv("KDRIVE_TEST_DB_PASSWORD"));
        r.add("app.license-photo-directory", ROOT::toString);
    }

    static class FixtureClock extends Clock {
        Instant value = Instant.parse("2026-10-20T03:00:00Z");
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId z) { return this; }
        public Instant instant() { return value; }
    }

    @TestConfiguration
    static class TimeConfig { @Bean @Primary FixtureClock oneActiveBookingClock() { return new FixtureClock(); } }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired FixtureClock clock;
    @Autowired LicenseService licenses;
    @Autowired BookingService bookings;
    @Autowired RentalWorkflow rental;
    @Autowired TokenService tokens;
    @org.springframework.boot.test.mock.mockito.SpyBean AccountService accounts;

    final Actor user = new Actor("demo-user", "USER", "Khách hàng 1");
    final Actor staffDn = new Actor("demo-staff-dn", "STAFF", "Staff Đà Nẵng");
    String otherUserId;
    String userToken;
    String otherUserToken;
    String staffDnToken;

    @BeforeEach
    void setup() {
        CancelBoundaryTest.verifySafeIsolatedDatabase(jdbc);
        for (String t : List.of("payment_events", "payment_refunds", "payment_transactions", "reviews", "incident_events", "incident_cases",
            "vehicle_handover_records", "invoice_items", "invoices", "contracts", "booking_status_history", "bookings")) {
            jdbc.update("delete from " + t);
        }
        jdbc.update("update vehicles set current_branch_id='dn',status='ACTIVE' where id in ('v1','v3')");
        jdbc.update("update vehicles set current_branch_id='hn',status='ACTIVE' where id='v2'");
        clock.value = Instant.parse("2026-10-20T03:00:00Z");

        ensureApprovedLicense(user, "29A-ONE-001");
        if (accounts.list(new Actor("demo-admin", "ADMIN", "Admin")).stream().noneMatch(p -> "other-oneorder@example.test".equals(p.email()))) {
            var acc = accounts.registerUserPendingVerification("other-oneorder@example.test", "Khách hàng 2", "OtherUserPass123!");
            jdbc.update("update users set email_verification_required=false where id=?", acc.id);
        }
        otherUserId = jdbc.queryForObject("select id from users where email='other-oneorder@example.test'", String.class);
        ensureApprovedLicense(new Actor(otherUserId, "USER", "Khách hàng 2"), "29A-ONE-002");

        userToken = bearer("demo-user");
        otherUserToken = bearer(otherUserId);
        staffDnToken = bearer("demo-staff-dn");
    }

    private void ensureApprovedLicense(Actor actor, String number) {
        var existing = licenses.mine(actor);
        licenses.save(actor, new LicenseService.View(
            existing == null ? null : existing.id(), number, "VN_2025", "B", LocalDate.of(2035, 12, 31),
            false, "PENDING", existing == null ? 0 : existing.version()
        ));
        LicensePhotoFixture.approved(licenses, actor);
    }

    private String bearer(String actorId) {
        return "Bearer " + tokens.issue(accounts.require(actorId));
    }

    private JsonNode postJson(String path, String token, Object body, int expectedStatus) throws Exception {
        MvcResult res = mvc.perform(post(path)
                .header("Authorization", token)
                .contentType("application/json")
                .content(json.writeValueAsString(body)))
            .andReturn();
        assertEquals(expectedStatus, res.getResponse().getStatus(), res.getResponse().getContentAsString());
        String content = res.getResponse().getContentAsString();
        return content.isBlank() ? json.createObjectNode() : json.readTree(content);
    }

    private Map<String, Object> calendarInput(String vehicleId, LocalDate pickup, LocalDate ret, Long expectedTotal) {
        if (expectedTotal == null) {
            return Map.of("vehicleId", vehicleId, "pickupBranchId", "dn", "returnBranchId", "dn",
                "pickupDate", pickup.toString(), "returnDate", ret.toString());
        }
        return Map.of("vehicleId", vehicleId, "pickupBranchId", "dn", "returnBranchId", "dn",
            "pickupDate", pickup.toString(), "returnDate", ret.toString(), "expectedTotal", expectedTotal);
    }

    private JsonNode createCalendarBooking(String token, String vehicleId, LocalDate pickup, LocalDate ret) throws Exception {
        JsonNode quoted = postJson("/api/v1/bookings/quote", token, calendarInput(vehicleId, pickup, ret, null), 200);
        return postJson("/api/v1/bookings", token, calendarInput(vehicleId, pickup, ret, quoted.path("total").asLong()), 201);
    }

    private int bookingCount() {
        return jdbc.queryForObject("select count(*) from bookings", Integer.class);
    }

    @Test
    void otherCustomersHoldNoticeIsPrivateAndExpiryReleasesQuoteAndCreate() throws Exception {
        var pickup = LocalDate.of(2026, 10, 26);
        var ret = LocalDate.of(2026, 10, 28);
        JsonNode first = createCalendarBooking(userToken, "v1", pickup, ret);
        String firstId = first.path("id").asText();
        String ownerName = jdbc.queryForObject("select customer_name from bookings where id=?", String.class, firstId);
        assertNotNull(ownerName);
        assertFalse(ownerName.isBlank());
        int count = bookingCount();
        String notice = "Xe đang được giữ tạm cho một yêu cầu khác trong thời gian này. Lượt giữ có thể hết hạn trong tối đa 2 giờ; bạn có thể thử lại sau hoặc chọn xe khác.";
        for (String path : List.of("/api/v1/bookings/quote", "/api/v1/bookings")) {
            JsonNode error = postJson(path, otherUserToken,
                calendarInput("v1", pickup, ret, first.path("total").asLong()), 409);
            assertEquals(notice, error.path("message").asText());
            String body = error.toString();
            assertFalse(body.contains(firstId));
            assertFalse(body.contains(ownerName));
            assertFalse(body.contains(user.id()));
            assertFalse(body.contains(first.path("expiresAt").asText()));
        }
        assertEquals(count, bookingCount(), "Rejected requests must not insert bookings");
        assertEquals("PENDING", jdbc.queryForObject("select status from bookings where id=?", String.class, firstId));
        jdbc.update("update bookings set expires_at=? where id=?",
            java.time.LocalDateTime.ofInstant(clock.instant().minusSeconds(1), ZoneOffset.UTC), firstId);
        JsonNode replacement = createCalendarBooking(otherUserToken, "v1", pickup, ret);
        assertEquals("PENDING", replacement.path("status").asText());
        assertNotEquals(firstId, replacement.path("id").asText());
        assertEquals(otherUserId, jdbc.queryForObject("select user_id from bookings where id=?",
            String.class, replacement.path("id").asText()));
        assertEquals(count + 1, bookingCount());
    }

    @Test
    void otherCustomersConfirmedBookingKeepsGenericQuoteAndCreateConflict() throws Exception {
        var pickup = LocalDate.of(2026, 10, 26);
        var ret = LocalDate.of(2026, 10, 28);
        JsonNode first = createCalendarBooking(userToken, "v1", pickup, ret);
        JsonNode confirmed = postJson("/api/v1/bookings/" + first.path("id").asText() + "/actions", staffDnToken,
            Map.of("next", "CONFIRMED", "version", first.path("version").asLong()), 200);
        assertEquals("CONFIRMED", confirmed.path("status").asText());
        int count = bookingCount();
        for (String path : List.of("/api/v1/bookings/quote", "/api/v1/bookings")) {
            JsonNode error = postJson(path, otherUserToken,
                calendarInput("v1", pickup, ret, first.path("total").asLong()), 409);
            assertEquals("Xe đã có đơn trùng khoảng thuê.", error.path("message").asText());
        }
        assertEquals(count, bookingCount());
    }

    @Test
    void activePendingBlocksOverlappingQuoteAndCreateOnDifferentVehicleWithoutIncrementingBookings() throws Exception {
        JsonNode first = createCalendarBooking(userToken, "v1", LocalDate.of(2026, 10, 26), LocalDate.of(2026, 10, 28));
        String firstId = first.path("id").asText();
        int countBefore = bookingCount();

        JsonNode quoteErr = postJson("/api/v1/bookings/quote", userToken,
            calendarInput("v3", LocalDate.of(2026, 10, 27), LocalDate.of(2026, 10, 29), null), 409);
        assertEquals("ACTIVE_BOOKING_OVERLAP", quoteErr.path("code").asText());
        assertTrue(quoteErr.path("message").asText().contains(firstId));
        assertTrue(quoteErr.path("message").asText().contains("26/10/2026"));
        assertTrue(quoteErr.path("message").asText().contains("28/10/2026"));

        JsonNode createErr = postJson("/api/v1/bookings", userToken,
            calendarInput("v3", LocalDate.of(2026, 10, 27), LocalDate.of(2026, 10, 29), 1200000L), 409);
        assertEquals("ACTIVE_BOOKING_OVERLAP", createErr.path("code").asText());
        assertTrue(createErr.path("message").asText().contains(firstId));
        assertEquals(countBefore, bookingCount(), "Failed overlap create must not insert a booking");
    }

    @Test
    void nonOverlappingConsecutiveAndSeparateDatesAreAllowed() throws Exception {
        createCalendarBooking(userToken, "v1", LocalDate.of(2026, 10, 26), LocalDate.of(2026, 10, 28));

        // Nối tiếp ngay sau ngày trả (29/10 -> 30/10) được phép
        JsonNode consecutiveAfter = createCalendarBooking(userToken, "v3", LocalDate.of(2026, 10, 29), LocalDate.of(2026, 10, 30));
        assertEquals("PENDING", consecutiveAfter.path("status").asText());

        // Nối tiếp ngay trước ngày nhận (24/10 -> 25/10) được phép
        JsonNode consecutiveBefore = createCalendarBooking(userToken, "v3", LocalDate.of(2026, 10, 24), LocalDate.of(2026, 10, 25));
        assertEquals("PENDING", consecutiveBefore.path("status").asText());

        // Khoảng ngày tách biệt hoàn toàn được phép
        JsonNode separate = createCalendarBooking(userToken, "v3", LocalDate.of(2026, 11, 10), LocalDate.of(2026, 11, 12));
        assertEquals("PENDING", separate.path("status").asText());
    }

    @Test
    void expiredPendingCancelledRejectedAndCompletedDoNotBlock() throws Exception {
        // 1. PENDING hết hạn giữ
        JsonNode expired = createCalendarBooking(userToken, "v1", LocalDate.of(2026, 10, 26), LocalDate.of(2026, 10, 28));
        clock.value = Instant.parse("2026-10-20T05:00:01Z"); // qua 2 giờ giữ chỗ
        JsonNode afterExpire = createCalendarBooking(userToken, "v3", LocalDate.of(2026, 10, 26), LocalDate.of(2026, 10, 28));
        assertNotEquals(expired.path("id").asText(), afterExpire.path("id").asText());

        // 2. CANCELLED
        postJson("/api/v1/bookings/" + afterExpire.path("id").asText() + "/actions", userToken,
            Map.of("next", "CANCELLED", "version", afterExpire.path("version").asLong(), "reason", "Đổi kế hoạch"), 200);
        JsonNode afterCancel = createCalendarBooking(userToken, "v1", LocalDate.of(2026, 10, 26), LocalDate.of(2026, 10, 28));

        // 3. REJECTED
        postJson("/api/v1/bookings/" + afterCancel.path("id").asText() + "/actions", staffDnToken,
            Map.of("next", "REJECTED", "version", afterCancel.path("version").asLong(), "reason", "Từ chối thử nghiệm"), 200);
        JsonNode toComplete = createCalendarBooking(userToken, "v3", LocalDate.of(2026, 10, 26), LocalDate.of(2026, 10, 28));

        // 4. COMPLETED
        JsonNode confirmed = postJson("/api/v1/bookings/" + toComplete.path("id").asText() + "/actions", staffDnToken,
            Map.of("next", "CONFIRMED", "version", toComplete.path("version").asLong()), 200);
        clock.value = LocalDate.of(2026, 10, 26).atStartOfDay(RentalTerms.VIETNAM).toInstant().plusSeconds(3600);
        JsonNode handed = postJson("/api/v1/bookings/" + toComplete.path("id").asText() + "/actions", staffDnToken,
            Map.of("next", "IN_PROGRESS", "version", confirmed.path("version").asLong(), "condition", "Tốt", "licenseChecked", true, "fuelLevel", 7, "odometerKm", 1000), 200);
        JsonNode returned = postJson("/api/v1/bookings/" + toComplete.path("id").asText() + "/actions", staffDnToken,
            Map.of("next", "RETURNED", "version", handed.path("version").asLong(), "condition", "Tốt", "fuelLevel", 6, "odometerKm", 1100), 200);
        postJson("/api/v1/bookings/" + toComplete.path("id").asText() + "/actions", staffDnToken,
            Map.of("next", "COMPLETED", "version", returned.path("version").asLong()), 200);

        // Sau COMPLETED: cùng ngày trả 28/10 vẫn được phép đặt xe khác v1 (28/10 -> 29/10)
        JsonNode afterComplete = createCalendarBooking(userToken, "v1", LocalDate.of(2026, 10, 28), LocalDate.of(2026, 10, 29));
        assertEquals("PENDING", afterComplete.path("status").asText());
    }

    @Test
    void confirmedInProgressAndOverdueInProgressBlockProperly() throws Exception {
        JsonNode created = createCalendarBooking(userToken, "v1", LocalDate.of(2026, 10, 26), LocalDate.of(2026, 10, 28));
        String bookingId = created.path("id").asText();
        JsonNode confirmed = postJson("/api/v1/bookings/" + bookingId + "/actions", staffDnToken,
            Map.of("next", "CONFIRMED", "version", created.path("version").asLong()), 200);

        // CONFIRMED chặn đơn trùng trên v3
        JsonNode confirmedOverlap = postJson("/api/v1/bookings/quote", userToken,
            calendarInput("v3", LocalDate.of(2026, 10, 27), LocalDate.of(2026, 10, 29), null), 409);
        assertEquals("ACTIVE_BOOKING_OVERLAP", confirmedOverlap.path("code").asText());

        // Chuyển sang IN_PROGRESS (trong hạn)
        clock.value = LocalDate.of(2026, 10, 26).atStartOfDay(RentalTerms.VIETNAM).toInstant().plusSeconds(3600);
        JsonNode inProgress = postJson("/api/v1/bookings/" + bookingId + "/actions", staffDnToken,
            Map.of("next", "IN_PROGRESS", "version", confirmed.path("version").asLong(), "condition", "Tốt", "licenseChecked", true, "fuelLevel", 7, "odometerKm", 2000), 200);

        // IN_PROGRESS trong hạn chặn đơn trùng, nhưng chưa chặn đơn ở ngày sau (29/10 -> 30/10)
        JsonNode inProgressOverlap = postJson("/api/v1/bookings/quote", userToken,
            calendarInput("v3", LocalDate.of(2026, 10, 27), LocalDate.of(2026, 10, 29), null), 409);
        assertEquals("ACTIVE_BOOKING_OVERLAP", inProgressOverlap.path("code").asText());
        postJson("/api/v1/bookings/quote", userToken,
            calendarInput("v3", LocalDate.of(2026, 10, 29), LocalDate.of(2026, 10, 30), null), 200);

        // Quá hạn trả: sang 00:00 ngày 29/10 giờ VN -> IN_PROGRESS quá hạn chặn cả đơn ở sau (02/11 -> 04/11)
        clock.value = LocalDate.of(2026, 10, 29).atStartOfDay(RentalTerms.VIETNAM).toInstant();
        JsonNode overdueQuoteErr = postJson("/api/v1/bookings/quote", userToken,
            calendarInput("v3", LocalDate.of(2026, 11, 2), LocalDate.of(2026, 11, 4), null), 409);
        assertEquals("ACTIVE_BOOKING_OVERLAP", overdueQuoteErr.path("code").asText());
        assertTrue(overdueQuoteErr.path("message").asText().contains(bookingId));

        JsonNode overdueCreateErr = postJson("/api/v1/bookings", userToken,
            calendarInput("v3", LocalDate.of(2026, 11, 2), LocalDate.of(2026, 11, 4), 1200000L), 409);
        assertEquals("ACTIVE_BOOKING_OVERLAP", overdueCreateErr.path("code").asText());

        // Sau khi trả xe (RETURNED), user được đặt lại
        postJson("/api/v1/bookings/" + bookingId + "/actions", staffDnToken,
            Map.of("next", "RETURNED", "version", inProgress.path("version").asLong(), "condition", "Trả muộn", "fuelLevel", 6, "odometerKm", 2200), 200);
        JsonNode afterReturn = createCalendarBooking(userToken, "v3", LocalDate.of(2026, 11, 2), LocalDate.of(2026, 11, 4));
        assertEquals("PENDING", afterReturn.path("status").asText());
    }

    @Test
    void differentUserCanBookOverlappingDatesAndErrorDoesNotLeakOtherUsersBookings() throws Exception {
        // User 2 đặt v1 từ 20/11 đến 22/11 (mã sentinel để kiểm tra không lộ)
        String secretOtherId = "other-user-secret-booking-999";
        Instant otherStart = LocalDate.of(2026, 11, 20).atStartOfDay(RentalTerms.VIETNAM).toInstant();
        Instant otherEnd = LocalDate.of(2026, 11, 23).atStartOfDay(RentalTerms.VIETNAM).toInstant().minusSeconds(1);
        jdbc.update(
            "insert into bookings(id,user_id,vehicle_id,customer_name,vehicle_name,pickup_branch_id,return_branch_id,pickup_name,return_name,start_at,end_at,expires_at,daily_price,rental_days,rental_total,one_way_fee,total,status,policy_version,created_at,version) values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
            secretOtherId, otherUserId, "v1", "Khách hàng 2", "Toyota Vios", "dn", "dn", "DN", "DN",
            java.time.LocalDateTime.ofInstant(otherStart, ZoneOffset.UTC), java.time.LocalDateTime.ofInstant(otherEnd, ZoneOffset.UTC), java.time.LocalDateTime.ofInstant(clock.instant().plusSeconds(3600), ZoneOffset.UTC),
            650000L, 2, 1300000L, 0L, 1300000L, "CONFIRMED", RentalTerms.CALENDAR_POLICY, java.time.LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC), 0L
        );

        // User 1 vẫn đặt được v3 trùng ngày với User 2 (không chặn chéo người)
        JsonNode user1Booking = createCalendarBooking(userToken, "v3", LocalDate.of(2026, 11, 20), LocalDate.of(2026, 11, 24));
        String user1BookingId = user1Booking.path("id").asText();

        // Khi User 1 đặt trùng đơn của chính mình, thông báo chỉ chứa đơn của User 1, không lộ thông tin User 2
        JsonNode overlapErr = postJson("/api/v1/bookings/quote", userToken,
            calendarInput("v1", LocalDate.of(2026, 11, 25), LocalDate.of(2026, 11, 26), null), 200);
        assertEquals(650000L, overlapErr.path("total").asLong());

        JsonNode ownOverlapErr = postJson("/api/v1/bookings/quote", userToken,
            calendarInput("v3", LocalDate.of(2026, 11, 20), LocalDate.of(2026, 11, 22), null), 409);
        assertEquals("Xe đã có đơn trùng khoảng thuê.", ownOverlapErr.path("message").asText());

        // Đặt v1 trùng ngày với đơn v3 của User 1 nhưng khác ngày với User 2 -> ACTIVE_BOOKING_OVERLAP không chứa thông tin User 2
        JsonNode user1OwnOverlap = postJson("/api/v1/bookings/quote", userToken,
            calendarInput("v1", LocalDate.of(2026, 11, 23), LocalDate.of(2026, 11, 24), null), 409);
        assertEquals("ACTIVE_BOOKING_OVERLAP", user1OwnOverlap.path("code").asText());
        String msg = user1OwnOverlap.path("message").asText();
        assertTrue(msg.contains(user1BookingId));
        assertFalse(msg.contains(secretOtherId), "Message must never leak another user's booking ID");
        assertFalse(msg.contains(otherUserId), "Message must never leak another user's ID");
        assertFalse(msg.contains("Khách hàng 2"), "Message must never leak another user's name");
    }

    @Test
    void staffConfirmSecondOverlappingLegacyBookingReturns409AndKeepsPending() throws Exception {
        JsonNode first = createCalendarBooking(userToken, "v1", LocalDate.of(2026, 10, 26), LocalDate.of(2026, 10, 28));
        postJson("/api/v1/bookings/" + first.path("id").asText() + "/actions", staffDnToken,
            Map.of("next", "CONFIRMED", "version", first.path("version").asLong()), 200);

        // Chèn trực tiếp đơn thứ hai của cùng user ở trạng thái PENDING trùng khoảng để mô phỏng dữ liệu cũ
        String legacySecondId = "legacy-overlap-pending-2";
        Instant s = LocalDate.of(2026, 10, 27).atStartOfDay(RentalTerms.VIETNAM).toInstant();
        Instant e = LocalDate.of(2026, 10, 30).atStartOfDay(RentalTerms.VIETNAM).toInstant().minusSeconds(1);
        jdbc.update(
            "insert into bookings(id,user_id,vehicle_id,customer_name,vehicle_name,pickup_branch_id,return_branch_id,pickup_name,return_name,start_at,end_at,expires_at,daily_price,rental_days,rental_total,one_way_fee,total,status,policy_version,created_at,version) values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
            legacySecondId, "demo-user", "v3", "Khách mẫu", "Hyundai Accent", "dn", "dn", "DN", "DN",
            java.time.LocalDateTime.ofInstant(s, ZoneOffset.UTC), java.time.LocalDateTime.ofInstant(e, ZoneOffset.UTC), java.time.LocalDateTime.ofInstant(clock.instant().plusSeconds(3600), ZoneOffset.UTC),
            600000L, 2, 1200000L, 0L, 1200000L, "PENDING", RentalTerms.CALENDAR_POLICY, java.time.LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC), 0L
        );

        JsonNode err = postJson("/api/v1/bookings/" + legacySecondId + "/actions", staffDnToken,
            Map.of("next", "CONFIRMED", "version", 0L), 409);
        assertEquals("ACTIVE_BOOKING_OVERLAP", err.path("code").asText());
        assertTrue(err.path("message").asText().contains(first.path("id").asText()));
        assertEquals("PENDING", jdbc.queryForObject("select status from bookings where id=?", String.class, legacySecondId));
        assertEquals(0, jdbc.queryForObject("select count(*) from contracts where booking_id=?", Integer.class, legacySecondId));
    }
    @Test
    void exactEndBoundaryAndExpiryBoundaryAreAllowed() throws Exception {
        Instant start = Instant.parse("2026-11-02T03:00:00Z");
        Instant end = start.plusSeconds(86400);
        var first = bookings.create(user, new BookingService.Input("v1", "dn", "dn", start, end, 650000L));
        var next = bookings.create(user, new BookingService.Input("v3", "dn", "dn", end, end.plusSeconds(86400), 600000L));
        assertEquals("PENDING", next.status());
        clock.value = first.expiresAt();
        var replacement = bookings.create(user, new BookingService.Input("v3", "dn", "dn", start, end, 600000L));
        assertEquals("PENDING", replacement.status());
        assertEquals(3, bookingCount());
    }

    @Test
    void concurrentHttpCreatesOnDifferentVehiclesHaveOneCreatedAndOneOverlap() throws Exception {
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        var ready = new java.util.concurrent.CountDownLatch(2);
        var start = new java.util.concurrent.CountDownLatch(1);
        try {
            var futures = new java.util.ArrayList<java.util.concurrent.Future<org.springframework.mock.web.MockHttpServletResponse>>();
            for (String vehicle : List.of("v1", "v3")) futures.add(pool.submit(() -> {
                ready.countDown();
                assertTrue(start.await(10, java.util.concurrent.TimeUnit.SECONDS));
                return mvc.perform(post("/api/v1/bookings").header("Authorization", userToken)
                    .contentType("application/json").content(json.writeValueAsString(calendarInput(vehicle,
                        LocalDate.of(2026, 10, 26), LocalDate.of(2026, 10, 28), vehicle.equals("v1") ? 1300000L : 1200000L))))
                    .andReturn().getResponse();
            }));
            assertTrue(ready.await(10, java.util.concurrent.TimeUnit.SECONDS));
            start.countDown();
            var responses = new java.util.ArrayList<org.springframework.mock.web.MockHttpServletResponse>();
            for (var future : futures) responses.add(future.get(20, java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(List.of(201, 409), responses.stream().map(r -> r.getStatus()).sorted().toList());
            var rejected = responses.stream().filter(r -> r.getStatus() == 409).findFirst().orElseThrow();
            assertEquals("ACTIVE_BOOKING_OVERLAP", json.readTree(rejected.getContentAsByteArray()).path("code").asText());
            assertEquals(1, bookingCount());
        } finally {
            start.countDown();
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(10, java.util.concurrent.TimeUnit.SECONDS));
        }
    }

    @Test
    void confirmationSeesOverlapCommittedAfterOwnerLookupBeforeAccountLock() throws Exception {
        var candidate = createCalendarBooking(userToken, "v3", LocalDate.of(2026, 10, 26), LocalDate.of(2026, 10, 28));
        String id = candidate.path("id").asText();
        var reachedLock = new java.util.concurrent.CountDownLatch(1);
        var committed = new java.util.concurrent.CountDownLatch(1);
        org.mockito.Mockito.doAnswer(invocation -> {
            // BookingService has already looked up the owner (a non-locking read).
            assertEquals(java.sql.Connection.TRANSACTION_READ_COMMITTED,
                jdbc.execute((org.springframework.jdbc.core.ConnectionCallback<Integer>) c -> c.getTransactionIsolation()));
            reachedLock.countDown();
            assertTrue(committed.await(10, java.util.concurrent.TimeUnit.SECONDS));
            return invocation.callRealMethod();
        }).when(accounts).lock(user.id());
        var pool = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            var result = pool.submit(() -> postJson("/api/v1/bookings/" + id + "/actions", staffDnToken,
                Map.of("next", "CONFIRMED", "version", candidate.path("version").asLong()), 409));
            assertTrue(reachedLock.await(10, java.util.concurrent.TimeUnit.SECONDS));
            // Simulate committed legacy data without taking the reader's account lock.
            jdbc.update("insert into bookings(id,user_id,vehicle_id,customer_name,vehicle_name,pickup_branch_id,return_branch_id,pickup_name,return_name,start_at,end_at,expires_at,daily_price,rental_days,rental_total,one_way_fee,total,status,policy_version,created_at,version) "
                + "select 'committed-overlap',user_id,'v1',customer_name,vehicle_name,pickup_branch_id,return_branch_id,pickup_name,return_name,start_at,end_at,expires_at,daily_price,rental_days,rental_total,one_way_fee,total,'CONFIRMED',policy_version,created_at,0 from bookings where id=?", id);
            committed.countDown();
            assertEquals("ACTIVE_BOOKING_OVERLAP", result.get(20, java.util.concurrent.TimeUnit.SECONDS).path("code").asText());
            assertEquals("PENDING", jdbc.queryForObject("select status from bookings where id=?", String.class, id));
            assertEquals(0, jdbc.queryForObject("select count(*) from contracts where booking_id=?", Integer.class, id));
        } finally {
            committed.countDown();
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(10, java.util.concurrent.TimeUnit.SECONDS));
            org.mockito.Mockito.reset(accounts);
        }
    }


    /** P5-LAPSE-LIMIT: an approved, unreported deposit hold of this customer that lapsed {@code agoSeconds} ago. */
    private void lapsedHold(String userId, long agoSeconds, boolean approved, boolean reported, String status) {
        String id = java.util.UUID.randomUUID().toString();
        Instant start = LocalDate.of(2026, 11, 2).atStartOfDay(RentalTerms.VIETNAM).toInstant();
        jdbc.update(
            "insert into bookings(id,user_id,vehicle_id,customer_name,vehicle_name,pickup_branch_id,return_branch_id,pickup_name,return_name,start_at,end_at,expires_at,daily_price,rental_days,rental_total,one_way_fee,total,status,policy_version,created_at,version,deposit_required,deposit_amount,deposit_approved_at,reported_at) values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
            id, userId, "v2", "Khách", "Xe", "dn", "dn", "DN", "DN",
            java.time.LocalDateTime.ofInstant(start, ZoneOffset.UTC), java.time.LocalDateTime.ofInstant(start.plusSeconds(86399), ZoneOffset.UTC),
            java.time.LocalDateTime.ofInstant(clock.instant().minusSeconds(agoSeconds), ZoneOffset.UTC),
            650000L, 1, 650000L, 0L, 650000L, status, RentalTerms.CALENDAR_POLICY,
            java.time.LocalDateTime.ofInstant(clock.instant().minusSeconds(agoSeconds + 3600), ZoneOffset.UTC), 0L, true, 195000L,
            approved ? java.time.LocalDateTime.ofInstant(clock.instant().minusSeconds(agoSeconds + 1800), ZoneOffset.UTC) : null,
            reported ? java.time.LocalDateTime.ofInstant(clock.instant().minusSeconds(agoSeconds + 600), ZoneOffset.UTC) : null);
    }

    @Test
    void twoLapsedDepositHoldsIn24HoursPauseQuoteAndCreateForEveryCar() throws Exception {
        var pickup = LocalDate.of(2026, 10, 26);
        var ret = LocalDate.of(2026, 10, 28);
        lapsedHold(user.id(), 5 * 3600, true, false, "PENDING");
        assertEquals(650000L * 2, postJson("/api/v1/bookings/quote", userToken, calendarInput("v1", pickup, ret, null), 200).path("rentalTotal").asLong(),
            "one lapse does not pause requests");
        lapsedHold(user.id(), 3600, true, false, "PENDING");
        String until = java.time.format.DateTimeFormatter.ofPattern("HH:mm dd/MM/yyyy")
            .format(clock.instant().minusSeconds(5 * 3600).plus(java.time.Duration.ofHours(24)).atZone(RentalTerms.VIETNAM));
        String expected = "Bạn đã để quá hạn đóng cọc 2 lần trong 24 giờ qua nên tạm thời chưa thể gửi yêu cầu thuê mới. Bạn có thể đặt lại sau " + until + ".";
        int count = bookingCount();
        for (String vehicle : List.of("v1", "v3"))
            for (String path : List.of("/api/v1/bookings/quote", "/api/v1/bookings"))
                assertEquals(expected, postJson(path, userToken, calendarInput(vehicle, pickup, ret, 1300000L), 409).path("message").asText(), vehicle + path);
        assertEquals(count, bookingCount(), "paused requests write nothing");
        assertNotNull(createCalendarBooking(otherUserToken, "v1", pickup, ret).path("id").asText(), "another customer is not paused");
    }

    /** FINALTEST (Codex): the window is (now-24h, now]; the pause ends exactly when the older lapse leaves it. */
    @Test
    void lapseWindowBoundariesAndSeveralLapsesUseTheSecondMostRecent() throws Exception {
        var pickup = LocalDate.of(2026, 10, 26);
        var ret = LocalDate.of(2026, 10, 28);
        var quote = calendarInput("v1", pickup, ret, 1300000L);
        String prefix = "Bạn đã để quá hạn đóng cọc 2 lần trong 24 giờ qua nên tạm thời chưa thể gửi yêu cầu thuê mới. Bạn có thể đặt lại sau ";
        // A lapse exactly 24 hours ago is outside the window; one lapsing exactly now is inside: one counts, no pause.
        lapsedHold(user.id(), 24 * 3600, true, false, "PENDING");
        lapsedHold(user.id(), 0, true, false, "PENDING");
        postJson("/api/v1/bookings/quote", userToken, quote, 200);
        // One second inside the window: two count; the pause ends one second from now, shown rounded up (10:01 VN).
        lapsedHold(user.id(), 24 * 3600 - 1, true, false, "PENDING");
        assertEquals(prefix + "10:01 20/10/2026.", postJson("/api/v1/bookings/quote", userToken, quote, 409).path("message").asText());
        Instant base = clock.value;
        clock.value = base.plusSeconds(1); // that lapse leaves the window: requests reopen
        postJson("/api/v1/bookings/quote", userToken, quote, 200);
        clock.value = base;
        // Four lapses in the window (24h-1s, 10h, 5h ago and now): the pause follows the second most recent, 5 hours
        // ago, not the oldest; it still holds once the oldest has left the window.
        lapsedHold(user.id(), 5 * 3600, true, false, "PENDING");
        lapsedHold(user.id(), 10 * 3600, true, false, "PENDING");
        String later = prefix + "05:00 21/10/2026."; // 5 hours before 10:00 20/10 VN, plus 24 hours
        assertEquals(later, postJson("/api/v1/bookings/quote", userToken, quote, 409).path("message").asText());
        clock.value = base.plusSeconds(1);
        assertEquals(later, postJson("/api/v1/bookings/quote", userToken, quote, 409).path("message").asText(),
            "with four lapses the second most recent, 5 hours ago, sets the reopening time");
    }

    @Test
    void holdsNotApprovedReportedOrNoLongerPendingAndOldLapsesDoNotCount() throws Exception {
        lapsedHold(user.id(), 3600, false, false, "PENDING");   // Staff never approved the deposit
        lapsedHold(user.id(), 3600, true, true, "PENDING");     // the customer reported a transfer
        lapsedHold(user.id(), 3600, true, false, "CANCELLED");  // cancelled, not lapsed
        lapsedHold(user.id(), 3600, true, false, "CONFIRMED");  // paid and confirmed
        lapsedHold(user.id(), 25 * 3600, true, false, "PENDING"); // outside the 24-hour window
        lapsedHold(user.id(), 2 * 3600, true, false, "PENDING");  // the only lapse that counts
        JsonNode created = createCalendarBooking(userToken, "v1", LocalDate.of(2026, 10, 26), LocalDate.of(2026, 10, 28));
        assertEquals("PENDING", created.path("status").asText());
    }
}
