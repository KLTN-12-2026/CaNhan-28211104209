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
 * decisions.md and coverage-matrix.md sections 1/4. B2 (customer/staff/AI writes) and B3 (admin writes) are below.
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
    "app.ai-recommendation-enabled=false", "app.ai-criteria-provider=none", "app.ai-routing-enabled=false",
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
        r("TS8-COORDS", "GET", "/admin/branch-coordinates", "/admin/branch-coordinates", "branch coordinates", "401 401 403 403 403 403 403 403 200"),
        r("API-004", "GET", "/admin/ai/chat-gaps", "/admin/ai/chat-gaps", "gaps", "401 401 403 403 403 403 403 403 200"),
        r("API-010", "GET", "/admin/location-categories", "/admin/location-categories", "categories", "401 401 403 403 403 403 403 403 200"),
        r("API-013", "GET", "/admin/locations", "/admin/locations", "locations", "401 401 403 403 403 403 403 403 200"),
        r("API-015", "GET", "/admin/locations/{id}", "/admin/locations/{location}", "location", "401 401 403 403 403 403 403 403 200"),
        r("API-017", "GET", "/admin/payments", "/admin/payments", "payments", "401 401 403 403 403 403 403 403 200"),
        r("API-026", "GET", "/admin/reports/operations", "/admin/reports/operations?from={from}&to={to}", "report", "401 401 403 403 403 403 403 403 200"),
        r("API-027", "GET", "/admin/reviews", "/admin/reviews", "reviews", "401 401 403 403 403 403 403 403 200"),
        r("API-029", "GET", "/admin/staff-branches", "/admin/staff-branches", "assignments", "401 401 403 403 403 403 403 403 200"),
        r("NV1-HISTORY", "GET", "/admin/vehicles/{id}/spec-corrections", "/admin/vehicles/v1/spec-corrections", "vehicle spec history", "401 401 403 403 403 403 403 403 200"),
        r("NV6-HISTORY", "GET", "/admin/vehicles/{id}/transfers", "/admin/vehicles/v1/transfers", "vehicle transfer history", "401 401 403 403 403 403 403 403 200"),
        r("NV7-OVERVIEW", "GET", "/admin/vehicles/documents", "/admin/vehicles/documents", "inspection/insurance expiry overview", "401 401 403 403 403 403 403 403 200"),
        r("API-034", "GET", "/admin/vehicles/{id}/amenities", "/admin/vehicles/v1/amenities", "amenities", "401 401 403 403 403 403 403 403 200"),
        r("API-036", "GET", "/admin/vehicles/{vehicleId}/images", "/admin/vehicles/v1/images", "images", "401 401 403 403 403 403 403 403 200"),
        r("API-040", "GET", "/admin/{kind:vehicle-brands|vehicle-categories|amenities}", "/admin/vehicle-brands", "brands", "401 401 403 403 403 403 403 403 200"),
        r("API-047", "GET", "/ai/locations", "/ai/locations", "locations", "401 401 200 200 200 403 403 403 403"),
        r("API-112", "GET", "/ai/locations/near-branch/{branchId}", "/ai/locations/near-branch/matrix-area", "branch area", "401 401 200 200 200 403 403 403 403"),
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
        r("API-045", "POST", "/ai/criteria/parse", "/ai/criteria/parse", "criteria reader disabled", "401 401 403 503 503 403 403 403 403"),
        r("API-046", "POST", "/ai/itineraries/preview", "/ai/itineraries/preview", "start location without verified schedule metadata", "401 401 403 200 200 403 403 403 403"),
        r("API-049", "POST", "/ai/recommendations", "/ai/recommendations", "recommendation disabled", "401 401 403 503 503 403 403 403 403"),
        r("API-050", "POST", "/ai/routes/preview", "/ai/routes/preview", "routing disabled; two active locations", "401 401 403 503 503 403 403 403 403"),
        r("TS8-TRIP", "POST", "/ai/trip-routes/suggest", "/ai/trip-routes/suggest", "routing disabled; dn->hn trip date", "401 401 403 503 503 403 403 403 403"),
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
        r("TS6-PROPOSE", "POST", "/bookings/{id}/other-penalties", "/bookings/{b2}/other-penalties", "RETURNED hn; Staff proposal", "401 401 403 403 403 403 200 403 403"),
        r("TS6-DECIDE", "POST", "/bookings/{id}/other-penalties/{penaltyId}/decision", "/bookings/{b2}/other-penalties/{t}/decision", "pending penalty; Admin approval", "401 401 403 403 403 403 403 403 200"),
        r("API-079", "POST", "/bookings/{id}/return-settlements", "/bookings/{b2}/return-settlements", "late hn->hn RETURNED by SR; RECEIPT of the outstanding amount", "401 401 403 403 403 403 200 403 403"),
        r("API-085", "POST", "/incidents", "/incidents", "IN_PROGRESS dn->hn with handover record", "401 401 200 200 404 200 200 404 200"),
        r("API-086", "POST", "/incidents/{id}/actions", "/incidents/{b2incident}/actions", "OPEN incident on COMPLETED dn->hn; ASSESSED", "401 401 403 403 404 200 200 404 200"),
        r("API-089", "POST", "/itineraries", "/itineraries", "routing disabled; unverifiable route", "401 401 403 400 400 403 403 403 403"),
        r("API-099", "POST", "/reviews", "/reviews", "COMPLETED dn->hn without review", "401 401 200 200 404 403 403 403 403"),
        r("API-104", "PATCH", "/vehicles/{id}/operation", "/vehicles/{b2vehicle}/operation", "own ACTIVE vehicle at dn; MAINTENANCE", "401 401 403 403 403 200 403 403 403")
    );
    /*
     * TS1-B3: admin writes. SecurityConfig limits /admin/** to ADMIN, so every other actor is refused before the
     * service; each case still gets a valid request and its own target so the refusal is not an input error.
     * Refunds run on a real QR DEMO receipt (SP approves, SP verifies 100 000 VND, Admin requests a manual refund).
     * VNPAY process/reconcile: Admin reaches the service, which refuses with 409 while the sandbox is not configured.
     */
    static final String ADMIN_ONLY = "401 401 403 403 403 403 403 403 ";
    static final List<Row> B3 = List.of(
        r("API-002", "POST", "/admin/accounts", "/admin/accounts", "unique staff email", ADMIN_ONLY + "200"),
        r("API-003", "PATCH", "/admin/accounts/{id}", "/admin/accounts/{t}", "fresh USER; LOCKED", ADMIN_ONLY + "200"),
        r("API-005", "PUT", "/admin/branch-routes", "/admin/branch-routes", "two fresh branches; new route", ADMIN_ONLY + "200"),
        r("API-006", "POST", "/admin/branches", "/admin/branches", "new branch", ADMIN_ONLY + "200"),
        r("API-007", "DELETE", "/admin/branches/{id}", "/admin/branches/{t}?expectedVersion=0", "unused fresh branch", ADMIN_ONLY + "204"),
        r("API-008", "PUT", "/admin/branches/{id}", "/admin/branches/{t}", "fresh branch; rename", ADMIN_ONLY + "200"),
        r("API-009", "PUT", "/admin/branches/{id}/status", "/admin/branches/{t}/status", "fresh branch; INACTIVE", ADMIN_ONLY + "200"),
        r("TS8-LOCATE", "PUT", "/admin/branches/{id}/coordinates", "/admin/branches/{t}/coordinates", "fresh branch; coordinates", ADMIN_ONLY + "200"),
        r("API-011", "POST", "/admin/location-categories", "/admin/location-categories", "unique category name", ADMIN_ONLY + "201"),
        r("API-012", "PUT", "/admin/location-categories/{id}", "/admin/location-categories/{t}", "fresh category; current revision", ADMIN_ONLY + "200"),
        r("API-014", "POST", "/admin/locations", "/admin/locations", "new ACTIVE location", ADMIN_ONLY + "201"),
        r("API-016", "PUT", "/admin/locations/{id}", "/admin/locations/{t}", "fresh location; current revision", ADMIN_ONLY + "200"),
        r("API-018", "POST", "/admin/payments/{id}/reconcile", "/admin/payments/{t}/reconcile", "QR DEMO receipt; no VNPAY query", ADMIN_ONLY + "200"),
        r("API-019", "POST", "/admin/refunds/create-manual", "/admin/refunds/create-manual", "QR DEMO receipt 100 000; request 50 000", ADMIN_ONLY + "200"),
        r("API-020", "POST", "/admin/refunds/{id}/complete-manual", "/admin/refunds/{t}/complete-manual", "PROCESSING manual refund", ADMIN_ONLY + "200"),
        r("API-021", "POST", "/admin/refunds/{id}/decide", "/admin/refunds/{t}/decide", "REQUESTED manual refund; approve 40 000", ADMIN_ONLY + "200"),
        r("API-022", "POST", "/admin/refunds/{id}/decide-manual", "/admin/refunds/{t}/decide-manual", "REQUESTED manual refund; approve 40 000", ADMIN_ONLY + "200"),
        r("API-023", "POST", "/admin/refunds/{id}/process", "/admin/refunds/{t}/process", "APPROVED refund; VNPAY sandbox not configured", ADMIN_ONLY + "409"),
        r("API-024", "POST", "/admin/refunds/{id}/process-manual", "/admin/refunds/{t}/process-manual", "APPROVED manual refund", ADMIN_ONLY + "200"),
        r("API-025", "POST", "/admin/refunds/{id}/reconcile", "/admin/refunds/{t}/reconcile", "PROCESSING refund; VNPAY sandbox not configured", ADMIN_ONLY + "409"),
        r("API-028", "PATCH", "/admin/reviews/{id}", "/admin/reviews/{t}", "fresh visible review; hide", ADMIN_ONLY + "200"),
        r("API-030", "POST", "/admin/staff-branches", "/admin/staff-branches", "fresh unassigned staff; dn", ADMIN_ONLY + "200"),
        r("NV8-UNASSIGN", "DELETE", "/admin/staff-branches", "/admin/staff-branches?userId={t}&branchId=dn", "fresh staff assigned to dn", ADMIN_ONLY + "200"),
        r("API-031", "POST", "/admin/vehicles", "/admin/vehicles", "new vehicle at dn", ADMIN_ONLY + "200"),
        r("API-032", "DELETE", "/admin/vehicles/{id}", "/admin/vehicles/{t}?version=0", "unused fresh vehicle", ADMIN_ONLY + "204"),
        r("NV1-CORRECT", "POST", "/admin/vehicles/{id}/spec-correction", "/admin/vehicles/{t}/spec-correction", "fresh vehicle; correct seats with reason", ADMIN_ONLY + "200"),
        r("NV7-DOCUMENTS", "PUT", "/admin/vehicles/{id}/documents", "/admin/vehicles/{t}/documents", "fresh vehicle; enter both expiry dates", ADMIN_ONLY + "200"),
        r("NV6-TRANSFER", "POST", "/admin/vehicles/{id}/transfer", "/admin/vehicles/{t}/transfer", "fresh idle vehicle at dn; move to hn with reason", ADMIN_ONLY + "200"),
        r("API-033", "PUT", "/admin/vehicles/{id}", "/admin/vehicles/{t}", "fresh vehicle; rename and reprice", ADMIN_ONLY + "200"),
        r("API-035", "PUT", "/admin/vehicles/{id}/amenities", "/admin/vehicles/{t}/amenities", "fresh vehicle and amenity; current revision", ADMIN_ONLY + "200"),
        r("API-037", "POST", "/admin/vehicles/{vehicleId}/images", "/admin/vehicles/{t}/images", "fresh vehicle; https image", ADMIN_ONLY + "201"),
        r("API-038", "PUT", "/admin/vehicles/{vehicleId}/images/order", "/admin/vehicles/{t}/images/order", "fresh vehicle with two images; reverse", ADMIN_ONLY + "200"),
        r("API-039", "PUT", "/admin/vehicles/{vehicleId}/images/{imageId}", "/admin/vehicles/{t}/images/{i}", "fresh vehicle with one image; new url", ADMIN_ONLY + "200"),
        r("API-041", "POST", "/admin/{kind:vehicle-brands|vehicle-categories|amenities}", "/admin/vehicle-brands", "unique brand name", ADMIN_ONLY + "201"),
        r("API-042", "DELETE", "/admin/{kind:vehicle-brands|vehicle-categories|amenities}/{id}", "/admin/vehicle-brands/{t}?expectedRevision={rev}", "unused fresh brand; current revision", ADMIN_ONLY + "204"),
        r("API-043", "PUT", "/admin/{kind:vehicle-brands|vehicle-categories|amenities}/{id}", "/admin/vehicle-brands/{t}", "fresh brand; current revision", ADMIN_ONLY + "200")
    );
    // U0 is refused with EMAIL_NOT_VERIFIED (email-verification.md); other U0 403s are role/branch refusals.
    static final Set<String> UNVERIFIED = Set.of("API-044", "API-045", "API-046", "API-049", "API-050", "TS8-TRIP", "API-058", "API-068", "API-069", "API-089");

    // TS3: explicit expectations for notice ownership, branch writes and role denial.
    static final List<Row> B4 = List.of(
        r("API-106", "GET", "/incidents/my-violations", "/incidents/my-violations", "owned structured notice", "401 401 200 200 200 403 403 403 403"),
        r("API-107", "POST", "/incidents/{id}/fine-payment", "/incidents/{id}/fine-payment", "UNPAID completed dn->hn notice; customer paid with evidence", "401 401 403 403 403 200 200 404 200"),
        r("API-108", "POST", "/incidents/{id}/resend-notice", "/incidents/{id}/resend-notice", "notice with no successful mail delivery", "401 401 403 403 403 200 200 404 200")
    );
    static final List<Row> B5 = List.of(
        r("API-109", "GET", "/incidents/my-claims", "/incidents/my-claims", "owned compensation claims", "401 401 200 200 200 403 403 403 403"),
        r("API-110", "POST", "/incidents/{id}/claim-payment", "/incidents/{id}/claim-payment", "CLAIMED compensation; full customer payment", "401 401 403 403 403 200 200 404 200"),
        r("API-111", "POST", "/incidents/{id}/resend-claim", "/incidents/{id}/resend-claim", "claim with no successful email", "401 401 403 403 403 200 200 404 200")
    );
    // NV3 (21/12/2026): condition photos. Each case builds its own car/booking (own parameterized test below).
    static final List<Row> B6 = List.of(
        r("NV3-01", "POST", "/vehicles/{id}/condition", "/vehicles/{id}/condition", "fresh idle car at dn; six synthetic photos", "401 401 403 403 403 200 403 403 403"),
        r("NV3-02", "GET", "/vehicles/{id}/condition", "/vehicles/{id}/condition", "fresh car with a published set", "401 401 200 200 200 200 200 200 200"),
        r("NV3-03", "GET", "/vehicles/{id}/condition/{slot}", "/vehicles/{id}/condition/FRONT", "fresh car with a published set", "401 401 200 200 200 200 200 200 200"),
        r("NV3-04", "POST", "/bookings/{id}/condition-photos", "/bookings/{id}/condition-photos", "CONFIRMED dn->hn, fresh car at dn; six photos", "401 401 403 403 403 200 403 403 403"),
        r("NV3-05", "POST", "/bookings/{id}/condition-response", "/bookings/{id}/condition-response", "CONFIRMED dn->hn with set revision 1; agree", "401 401 200 200 404 403 403 403 403"),
        r("NV3-06", "GET", "/bookings/{id}/condition", "/bookings/{id}/condition", "CONFIRMED dn->hn with set revision 1", "401 401 200 200 404 200 200 404 200"),
        r("NV3-07", "GET", "/bookings/{id}/condition/{source}/{slot}", "/bookings/{id}/condition/pending/FRONT", "CONFIRMED dn->hn with set revision 1", "401 401 200 200 404 200 200 404 200"),
        // NV5 (21/12/2026): Admin or Staff of the car's branch read the bookings maintenance would affect.
        r("NV5-IMPACT", "GET", "/vehicles/{id}/maintenance-impact", "/vehicles/{id}/maintenance-impact", "fresh car at dn with a CONFIRMED dn->hn trip", "401 401 403 403 403 200 403 403 200")
    );
    // NV5c (21/12/2026): another car for a confirmed booking whose car is in maintenance; Staff of the pickup branch proposes, the customer answers.
    static final List<Row> B7 = List.of(
        r("NV5C-CANDIDATES", "GET", "/bookings/{id}/vehicle-swap/candidates", "/bookings/{id}/vehicle-swap/candidates", "CONFIRMED dn->hn, car in maintenance, spare car at dn", "401 401 403 403 403 200 403 404 403"),
        r("NV5C-PROPOSE", "POST", "/bookings/{id}/vehicle-swap", "/bookings/{id}/vehicle-swap", "same; propose the spare car", "401 401 403 403 403 200 403 404 403"),
        r("NV5C-ACCEPT", "POST", "/bookings/{id}/vehicle-swap/{proposalId}/accept", "/bookings/{id}/vehicle-swap/{p}/accept", "same with an open proposal and issued contract", "401 401 200 200 404 403 403 403 403"),
        r("NV5C-DECLINE", "POST", "/bookings/{id}/vehicle-swap/{proposalId}/decline", "/bookings/{id}/vehicle-swap/{p}/decline", "same with an open proposal", "401 401 200 200 404 403 403 403 403")
    );
    // B1 + B2 + B3 + B4 + B5 + B6 + B7 together declare every runtime mapping.
    static final List<Row> ALL = Stream.of(B1, B2, B3, B4, B5, B6, B7).flatMap(List::stream).toList();
    static final List<Row> WRITES = Stream.concat(B2.stream(), B3.stream()).toList();

    static Stream<Case> cases() {
        return ALL.stream().filter(row -> !B4.contains(row) && !B5.contains(row) && !B6.contains(row) && !B7.contains(row)).flatMap(row -> Arrays.stream(Who.values()).map(who -> new Case(row, who)));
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
    @Autowired com.carrental.modules.operation.service.VehicleSwapWorkflow swapWorkflow;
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
        r.add("app.condition-photo-directory", () -> PHOTOS.resolve("condition").toString());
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
        // C-ITIN-AREA: an ACTIVE branch with coordinates next to the matrix locations, for the near-branch list.
        jdbc.update("insert into branches(id,name,address,status,version,latitude,longitude) values('matrix-area','Matrix area','x','ACTIVE',0,16.05,108.2)");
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
                assertEquals(Set.of("PUT /api/v1/me/license/photos", "POST /api/v1/vehicles/{id}/condition", "POST /api/v1/bookings/{id}/condition-photos").contains(key)
                    ? Set.of("multipart/form-data") : Set.of(), consumes, key);
                actual.add(key);
            }
        });
        List<String> declared = ALL.stream().map(Row::key).toList();
        // C-ITIN-AREA (14/12/2026): +1 mapping, GET /ai/locations/near-branch/{branchId} (API-112).
        assertEquals(136, actual.size()); assertEquals(136, declared.size());
        assertEquals(declared.size(), new HashSet<>(declared).size(), "A mapping must occur exactly once");
        assertEquals(new TreeSet<>(declared), new TreeSet<>(actual));
        assertEquals(55, B1.size()); assertEquals(27, B2.size()); assertEquals(36, B3.size());
        assertEquals(3, B4.size()); assertEquals(8, B6.size()); assertEquals(4, B7.size());
        assertEquals(136, ALL.stream().map(Row::id).distinct().count(), "API ids are unique");
        for (Row row : ALL) assertEquals(9, row.statuses.split(" ").length, row.id);
        assertTrue(WRITES.stream().allMatch(row -> !row.method.equals("GET")), "B2/B3 hold writes only");
        assertTrue(B3.stream().allMatch(row -> row.pattern.startsWith("/admin/") && row.statuses.startsWith(ADMIN_ONLY)), "B3 is admin-only");
    }

    @ParameterizedTest(name = "{0}") @MethodSource("cases")
    void authorizationMatrix(Case c) throws Exception {
        if (WRITES.contains(c.row)) { b2(c); return; }
        if (!c.row.method.equals("GET")) { mutation(c); return; }
        String url = resolve(c.row.url, c.who);
        var request = get("/api/v1" + url);
        authenticate(request, c.who, actors.get(c.who));
        var response = mvc.perform(request).andReturn().getResponse();
        assertEquals(c.row.status(c.who), response.getStatus(), c.toString() + " -> " + response.getContentAsString());
        if (response.getStatus() >= 400) denied(c, response);
        else readBody(c, response);
    }
    static Stream<Case> noticeCases() {
        return B4.stream().flatMap(row -> Arrays.stream(Who.values()).map(who -> new Case(row,who)));
    }
    @ParameterizedTest(name = "{0}") @MethodSource("noticeCases")
    void violationAuthorizationMatrix(Case c) throws Exception {
        Account owner = account(c.who == Who.U0 ? Who.U0 : Who.U1);
        Account caller = Set.of(Who.U0, Who.U1).contains(c.who) ? owner : actors.get(c.who);
        Booking booking = booking(owner, "COMPLETED", "dn", "hn");
        String id = UUID.randomUUID().toString();
        jdbc.update("insert into incident_cases(id,booking_id,reported_by,kind,occurred_at,reported_at,description,status,assessed_damage,third_party_coverage,requested_amount,version,notice_number,issuing_authority,violation_act,fine_amount,fine_due_date,fine_payment_status) values(?,?,?,'VIOLATION',?,?,'Matrix notice','OPEN',0,0,0,0,'MATRIX-NOTICE','Fixture authority','Fixture violation',1500000,?,'UNPAID')",
            id, booking.id, actors.get(Who.SP).id, java.sql.Timestamp.from(Instant.now().minusSeconds(3600)), java.sql.Timestamp.from(Instant.now()), java.sql.Date.valueOf(LocalDate.now(VN).plusDays(3)));
        String url = c.row.url.replace("{id}", id);
        var request = request(HttpMethod.valueOf(c.row.method), "/api/v1" + url);
        if (c.row.method.equals("POST")) request.contentType("application/json").content(json.writeValueAsString(
            c.row.id.equals("API-107") ? Map.of("version",0,"next","CUSTOMER_PAID","evidence","Matrix receipt") : Map.of("version",0)));
        authenticate(request, c.who, caller);
        String before = businessState();
        var response = mvc.perform(request).andReturn().getResponse();
        assertEquals(c.row.status(c.who), response.getStatus(), c + " -> " + response.getContentAsString());
        if (response.getStatus() >= 400) {
            assertEquals(before, businessState(), "Rejected notice request must preserve all business data");
            denied(c,response);
        } else if (c.row.id.equals("API-106")) {
            JsonNode list = json.readTree(response.getContentAsByteArray());
            assertTrue(list.isArray());
            for (var item : list) assertEquals(caller.id, jdbc.queryForObject("select user_id from bookings where id=?",String.class,item.at("/incident/bookingId").asText()));
            if (Set.of(Who.U0,Who.U1).contains(c.who)) assertTrue(java.util.stream.StreamSupport.stream(list.spliterator(),false).anyMatch(item -> id.equals(item.at("/incident/id").asText())));
            else assertTrue(list.isEmpty(), "Non-owner must not see another customer's notice");
            assertEquals(before,businessState(),"Reading notices must not mutate data");
        } else if (c.row.id.equals("API-107")) {
            var row=jdbc.queryForMap("select fine_payment_status,fine_payment_evidence,requested_amount,status from incident_cases where id=?",id);
            assertEquals("CUSTOMER_PAID",row.get("fine_payment_status"));assertEquals("Matrix receipt",row.get("fine_payment_evidence"));
            assertEquals(0L,((Number)row.get("requested_amount")).longValue());assertEquals("OPEN",row.get("status"));
            assertEquals(1,count("select count(*) from incident_events where case_id=? and actor_id=? and action='CUSTOMER_PAID'",id,caller.id));
        } else {
            assertNotNull(jdbc.queryForObject("select email_sent_at from incident_cases where id=?",Object.class,id));
            assertEquals("UNPAID",jdbc.queryForObject("select fine_payment_status from incident_cases where id=?",String.class,id));
        }
    }

    @Autowired com.carrental.modules.operation.service.ConditionPhotoService conditionPhotos;
    java.util.function.Function<String, org.springframework.web.multipart.MultipartFile> conditionFiles() {
        var files = new HashMap<String, org.springframework.web.multipart.MultipartFile>();
        for (String part : List.of("front", "back", "left", "right", "interior", "dashboard")) files.put(part, conditionPhoto(part));
        return files::get;
    }
    org.springframework.mock.web.MockMultipartFile conditionPhoto(String part) {
        try {
            var image = new java.awt.image.BufferedImage(16, 12, java.awt.image.BufferedImage.TYPE_INT_RGB);
            var g = image.createGraphics(); g.setColor(new java.awt.Color(part.hashCode() & 0xFFFFFF)); g.fillRect(0, 0, 16, 12); g.dispose();
            var out = new java.io.ByteArrayOutputStream(); javax.imageio.ImageIO.write(image, "png", out);
            return new org.springframework.mock.web.MockMultipartFile(part, part + ".png", "image/png", out.toByteArray());
        } catch (java.io.IOException e) { throw new IllegalStateException(e); }
    }
    static Stream<Case> conditionCases() { return B6.stream().flatMap(row -> Arrays.stream(Who.values()).map(who -> new Case(row, who))); }
    @ParameterizedTest(name = "{0}") @MethodSource("conditionCases")
    void conditionPhotoAuthorizationMatrix(Case c) throws Exception {
        int n = b2Serial.incrementAndGet();
        String vehicleId = vehicle("dn", 600000 + n), target = vehicleId;
        Account owner = account(c.who == Who.U0 ? Who.U0 : Who.U1);
        Account caller = Set.of(Who.U0, Who.U1).contains(c.who) ? owner : actors.get(c.who);
        var staff = new Actor(actors.get(Who.SP).id, "STAFF", "Matrix staff");
        if (Set.of("NV3-02", "NV3-03").contains(c.row.id)) conditionPhotos.photographVehicle(staff, vehicleId, conditionFiles(), "Matrix set");
        String impacted = null;
        if (c.row.id.equals("NV5-IMPACT")) {
            Booking b = booking(owner, "CONFIRMED", "dn", "hn");
            jdbc.update("update bookings set vehicle_id=? where id=?", vehicleId, b.id);
            impacted = b.id;
        }
        if (c.row.pattern.startsWith("/bookings/")) {
            Booking b = booking(owner, "CONFIRMED", "dn", "hn");
            jdbc.update("update bookings set vehicle_id=? where id=?", vehicleId, b.id);
            target = b.id;
            if (!c.row.id.equals("NV3-04")) conditionPhotos.photographBooking(staff, b.id, conditionFiles(), "Matrix set");
        }
        var request = c.row.method.equals("GET") ? get("/api/v1" + c.row.url.replace("{id}", target))
            : c.row.id.equals("NV3-05") ? post("/api/v1" + c.row.url.replace("{id}", target)).contentType("application/json")
                .content(json.writeValueAsString(Map.of("revision", 1, "agreed", true)))
            : conditionUpload("/api/v1" + c.row.url.replace("{id}", target));
        authenticate(request, c.who, caller);
        String vehicleBefore = jdbc.queryForObject("select coalesce(condition_photos,'') from vehicles where id=?", String.class, vehicleId);
        String bookingBefore = jdbc.queryForObject("select coalesce(max(condition_set),'') from bookings where id=?", String.class, target);
        var response = mvc.perform(request).andReturn().getResponse();
        assertEquals(c.row.status(c.who), response.getStatus(), c + " -> " + response.getContentAsString());
        String vehicleAfter = jdbc.queryForObject("select coalesce(condition_photos,'') from vehicles where id=?", String.class, vehicleId);
        String bookingAfter = jdbc.queryForObject("select coalesce(max(condition_set),'') from bookings where id=?", String.class, target);
        if (response.getStatus() >= 400) {
            assertEquals(vehicleBefore, vehicleAfter, "a refused request leaves the car's photos"); assertEquals(bookingBefore, bookingAfter, "and the booking's set");
            denied(c, response);
            return;
        }
        switch (c.row.id) {
            case "NV3-01" -> assertEquals(actors.get(Who.SP).fullName, json.readTree(vehicleAfter).path("actorName").asText());
            case "NV3-02" -> assertEquals("Matrix set", json.readTree(response.getContentAsByteArray()).at("/current/note").asText());
            case "NV5-IMPACT" -> { var body = json.readTree(response.getContentAsByteArray());
                assertEquals(impacted, body.at("/bookings/0/bookingId").asText()); assertEquals(1, body.path("bookings").size());
                assertEquals("ACTIVE", jdbc.queryForObject("select status from vehicles where id=?", String.class, vehicleId), "reading changes nothing"); }
            case "NV3-03", "NV3-07" -> { assertEquals("image/jpeg", response.getContentType()); assertEquals("no-store, private", response.getHeader("Cache-Control"));
                assertNotNull(javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(response.getContentAsByteArray()))); }
            case "NV3-04" -> assertEquals(1, json.readTree(bookingAfter).path("revision").asInt());
            case "NV3-05" -> assertTrue(json.readTree(bookingAfter).at("/response/agreed").asBoolean());
            case "NV3-06" -> { var body = json.readTree(response.getContentAsByteArray()); assertEquals(1, body.at("/pending/revision").asInt());
                assertEquals(Set.of(Who.U0, Who.U1).contains(c.who), body.at("/pending/takenBy").isNull(), "only staff/admin see who took the set"); }
            default -> fail(c.row.id);
        }
    }
    static Stream<Case> swapCases() { return B7.stream().flatMap(row -> Arrays.stream(Who.values()).map(who -> new Case(row, who))); }
    @ParameterizedTest(name = "{0}") @MethodSource("swapCases")
    void vehicleSwapAuthorizationMatrix(Case c) throws Exception {
        int n = b2Serial.incrementAndGet();
        String original = vehicle("dn", 700000 + n), spare = vehicle("dn", 800000 + n);
        Account owner = account(c.who == Who.U0 ? Who.U0 : Who.U1);
        Account caller = Set.of(Who.U0, Who.U1).contains(c.who) ? owner : actors.get(c.who);
        license(owner, false);
        Booking b = booking(owner, "CONFIRMED", "dn", "hn");
        b.vehicleId = original; b = bookings.saveAndFlush(b);
        contracts.issue(b);
        jdbc.update("update vehicles set status='MAINTENANCE' where id=?", original);
        String proposal = null;
        if (Set.of("NV5C-ACCEPT", "NV5C-DECLINE").contains(c.row.id)) {
            var staff = new Actor(actors.get(Who.SP).id, "STAFF", "Matrix staff");
            proposal = swapWorkflow.propose(staff, b.id, b.version, spare, "Matrix maintenance").vehicleSwap().get("id").toString();
        }
        long version = jdbc.queryForObject("select version from bookings where id=?", Long.class, b.id);
        String url = "/api/v1" + c.row.url.replace("{id}", b.id).replace("{p}", String.valueOf(proposal));
        var request = c.row.method.equals("GET") ? get(url) : post(url).contentType("application/json").content(json.writeValueAsString(
            c.row.id.equals("NV5C-PROPOSE") ? Map.of("version", version, "replacementVehicleId", spare, "reason", "Matrix maintenance") : Map.of("version", version)));
        authenticate(request, c.who, caller);
        var before = jdbc.queryForMap("select vehicle_id,coalesce(vehicle_swap_proposal,'') proposal,version from bookings where id=?", b.id);
        var response = mvc.perform(request).andReturn().getResponse();
        assertEquals(c.row.status(c.who), response.getStatus(), c + " -> " + response.getContentAsString());
        var after = jdbc.queryForMap("select vehicle_id,coalesce(vehicle_swap_proposal,'') proposal,version from bookings where id=?", b.id);
        int revision = jdbc.queryForObject("select revision from contracts where booking_id=?", Integer.class, b.id);
        if (response.getStatus() >= 400) {
            assertEquals(before, after, "a refused request leaves the booking and its proposal"); assertEquals(1, revision, "and the contract");
            denied(c, response);
            return;
        }
        var body = json.readTree(response.getContentAsByteArray());
        switch (c.row.id) {
            case "NV5C-CANDIDATES" -> { assertEquals(before, after, "reading changes nothing");
                var ids = new ArrayList<String>(); body.path("vehicles").forEach(v -> ids.add(v.path("vehicleId").asText()));
                assertTrue(ids.contains(spare), ids.toString()); assertFalse(ids.contains(original)); }
            case "NV5C-PROPOSE" -> { assertEquals(original, after.get("vehicle_id"));
                assertEquals(spare, json.readTree((String) after.get("proposal")).path("replacementVehicleId").asText()); assertEquals(1, revision); }
            case "NV5C-ACCEPT" -> { assertEquals(spare, after.get("vehicle_id")); assertEquals(2, revision);
                assertEquals("ACCEPTED", json.readTree((String) after.get("proposal")).path("status").asText()); }
            case "NV5C-DECLINE" -> { assertEquals(original, after.get("vehicle_id")); assertEquals(1, revision);
                assertEquals("DECLINED", json.readTree((String) after.get("proposal")).path("status").asText()); }
            default -> fail(c.row.id);
        }
    }
    MockHttpServletRequestBuilder conditionUpload(String url) {
        var request = multipart(url);
        for (String part : List.of("front", "back", "left", "right", "interior", "dashboard")) request.file(conditionPhoto(part));
        return request;
    }

    static Stream<Case> claimCases() { return B5.stream().flatMap(row -> Arrays.stream(Who.values()).map(who -> new Case(row,who))); }
    @ParameterizedTest(name = "{0}") @MethodSource("claimCases")
    void compensationAuthorizationMatrix(Case c) throws Exception {
        Account owner=account(c.who==Who.U0?Who.U0:Who.U1);
        Account caller=Set.of(Who.U0,Who.U1).contains(c.who)?owner:actors.get(c.who);
        Booking booking=booking(owner,"COMPLETED","dn","hn");String id=UUID.randomUUID().toString();
        jdbc.update("insert into incident_cases(id,booking_id,reported_by,kind,occurred_at,reported_at,description,status,assessed_damage,third_party_coverage,requested_amount,responsibility_basis,version,claim_due_date) values(?,?,?,'DAMAGE',?,?,'Matrix claim','CLAIMED',1500000,0,1500000,'Matrix basis',0,?)",id,booking.id,actors.get(Who.SP).id,java.sql.Timestamp.from(Instant.now().minusSeconds(3600)),java.sql.Timestamp.from(Instant.now()),java.sql.Date.valueOf(LocalDate.now(VN).plusDays(3)));
        var request=request(HttpMethod.valueOf(c.row.method),"/api/v1"+c.row.url.replace("{id}",id));
        if(c.row.method.equals("POST"))request.contentType("application/json").content(json.writeValueAsString(c.row.id.equals("API-110")?Map.of("version",0,"next","CUSTOMER_PAID","amount",1500000,"evidence","Matrix claim receipt"):Map.of("version",0)));
        authenticate(request,c.who,caller);String before=businessState();var response=mvc.perform(request).andReturn().getResponse();
        assertEquals(c.row.status(c.who),response.getStatus(),c+" -> "+response.getContentAsString());
        if(response.getStatus()>=400){assertEquals(before,businessState());denied(c,response);}
        else if(c.row.id.equals("API-109")){
            var body=json.readTree(response.getContentAsByteArray());var list=body.path("claims");assertTrue(list.isArray());
            for(var item:list)assertEquals(caller.id,jdbc.queryForObject("select user_id from bookings where id=?",String.class,item.at("/incident/bookingId").asText()));
            if(Set.of(Who.U0,Who.U1).contains(c.who))assertTrue(java.util.stream.StreamSupport.stream(list.spliterator(),false).anyMatch(item->id.equals(item.at("/incident/id").asText())));else assertTrue(list.isEmpty());
            assertEquals(0,body.at("/debt/count").asInt());assertEquals(before,businessState());
        }else if(c.row.id.equals("API-110")){
            assertEquals("CUSTOMER_PAID",jdbc.queryForObject("select claim_payment_status from incident_cases where id=?",String.class,id));
            assertEquals("Matrix claim receipt",jdbc.queryForObject("select claim_payment_evidence from incident_cases where id=?",String.class,id));
            assertEquals(1,count("select count(*) from incident_events where case_id=? and actor_id=? and action='CUSTOMER_PAID'",id,caller.id));
        }else assertNotNull(jdbc.queryForObject("select claim_email_sent_at from incident_cases where id=?",Object.class,id));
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
            case "TS8-COORDS" -> { assertTrue(has(b, "branchId", "dn")); assertTrue(has(b, "branchId", "hn")); }
            case "API-010" -> assertTrue(has(b, "id", "matrix-category"));
            case "API-013", "API-047", "API-112" -> assertTrue(has(b, "id", "matrix-location"));
            case "API-015" -> { assertEquals("matrix-location", b.path("id").asText()); assertEquals("Matrix location", b.path("name").asText()); }
            case "API-017" -> { assertTrue(b.path("payments").isArray()); assertTrue(b.path("refunds").isArray()); }
            case "API-026" -> { assertEquals(fixture.get("from"), b.path("fromDate").asText()); assertEquals("Asia/Ho_Chi_Minh", b.path("timeZone").asText()); }
            case "API-027", "API-105" -> { assertTrue(b.isArray()); assertTrue(has(b, "content", "Matrix review")); }
            case "API-029" -> assertTrue(has(b, "userId", actors.get(Who.SP).id));
            case "NV1-HISTORY", "NV6-HISTORY" -> { assertTrue(b.isArray()); assertTrue(b.isEmpty()); }
            case "NV7-OVERVIEW" -> { assertTrue(b.isArray()); assertTrue(b.size() > 0); assertTrue(b.get(0).has("state")); }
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
            case "API-067" -> { assertEquals(390000, b.path("amount").asLong()); assertFalse(b.path("payload").asText().isBlank()); assertFalse(b.has("warning"), "RT-QRREAL: no simulation warning"); }
            case "API-071" -> { assertEquals(1, b.size()); assertEquals(2800000, b.get(0).path("total").asLong()); assertEquals(2, b.get(0).path("items").size()); }
            case "API-078" -> { assertEquals(0, b.at("/assessment/amountVnd").asLong(-1)); assertEquals("EARLY", b.at("/assessment/timing").asText()); assertTrue(b.has("version")); }
            case "API-080" -> { assertEquals(ownerFixture(c.who, "completed"), b.path("booking_id").asText()); assertEquals(5, b.path("rating").asInt()); }
            case "API-081" -> { assertTrue(b.isArray()); assertFalse(b.isEmpty()); }
            case "API-082" -> { assertTrue(has(b, "id", "dn")); assertTrue(has(b, "id", "hn")); }
            case "API-083" -> { assertEquals("UP", b.path("status").asText()); assertTrue(b.at("/ai/qwen").isMissingNode()); assertEquals("DISABLED", b.at("/ai/criteria/readiness").asText()); }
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
            case "API-097" -> Map.of("fullName", "Matrix updated profile", "phone", "0901234567", "currentPassword", PASSWORD, "version", a.version);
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
    static final Set<String> BOOKING_ROWS = Set.of("TS6-PROPOSE", "TS6-DECIDE", "API-061", "API-063", "API-065", "API-068", "API-069", "API-070", "API-072",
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
        Booking b = null; String vehicle = null, incident = null, target = null, image = null, rev = null;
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
            case "TS8-TRIP" -> { body.put("pickupBranchId", "dn"); body.put("returnBranchId", "hn"); body.put("date", trip.toString()); }
            case "API-058", "API-059" -> {
                // U2 is shared across matrix rows; its earlier successful create must not overlap this quote.
                if ("API-059".equals(id)) trip = trip.plusDays(3);
                vehicle = vehicle("dn", n);
                body.put("vehicleId", vehicle); body.put("pickupBranchId", "dn"); body.put("returnBranchId", "dn");
                body.put("pickupDate", trip.toString()); body.put("returnDate", trip.plusDays(2).toString());
                body.put("expectedTotal", 1300000); body.put("returnPolicyVersion", "return-v2"); body.put("returnPolicyAccepted", true);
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
                    body.put("transactionRef", "MXV" + n); body.put("amountVnd", 390000);
                    body.put("transferTime", transferAfterApproval(b.id));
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
            case "API-079", "TS6-PROPOSE", "TS6-DECIDE" -> {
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
                if (id.startsWith("TS6-")) {
                    body.put("expectedVersion", version(b.id)); body.put("amountVnd", 100000); body.put("reason", "Matrix penalty reason");
                    if (id.equals("TS6-DECIDE")) {
                        JsonNode proposed=send(Who.SR,HttpMethod.POST,"/bookings/"+b.id+"/other-penalties",body,200);
                        target=proposed.at("/returnAssessment/otherPenalties/0/id").asText();
                        body.clear();body.put("status","APPROVED");body.put("expectedVersion",version(b.id));
                    }
                    break;
                }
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
            // ---------------- B3 (admin writes)
            case "API-002" -> { body.put("email", "matrix-staff-" + UUID.randomUUID() + "@example.test"); body.put("fullName", "Matrix new staff"); body.put("password", PASSWORD); }
            case "API-003" -> { var u = account(Who.U1); target = u.id; body.put("status", "LOCKED"); body.put("version", u.version); }
            case "API-005" -> { body.put("pickupBranchId", branch(n + "a")); body.put("returnBranchId", branch(n + "b")); body.put("fee", 200000); body.put("enabled", true); body.put("expectedVersion", 0); }
            case "API-006" -> { body.put("name", "Matrix branch " + n); body.put("address", "Synthetic address " + n); }
            case "API-007" -> target = branch(String.valueOf(n));
            case "API-008" -> { target = branch(String.valueOf(n)); body.put("name", "Matrix renamed " + n); body.put("address", "Synthetic new address"); body.put("version", 0); }
            case "API-009" -> { target = branch(String.valueOf(n)); body.put("status", "INACTIVE"); body.put("expectedVersion", 0); }
            case "TS8-LOCATE" -> { target = branch(String.valueOf(n)); body.put("latitude", new java.math.BigDecimal("16.0544000")); body.put("longitude", new java.math.BigDecimal("108.2022000")); body.put("expectedVersion", 0); }
            case "API-011" -> body.put("name", "Matrix category " + n);
            case "API-012" -> {
                target = UUID.randomUUID().toString();
                jdbc.update("insert into location_categories(id,name) values(?,?)", target, "Matrix old category " + n);
                body.put("name", "Matrix renamed category " + n); body.put("expectedRevision", revision("/admin/location-categories", target));
            }
            case "API-014", "API-016" -> {
                if (id.equals("API-016")) {
                    target = UUID.randomUUID().toString();
                    jdbc.update("insert into locations(id,category_id,name,latitude,longitude,status) values(?,'matrix-category',?,16.07,108.22,'ACTIVE')", target, "Matrix old location " + n);
                    body.put("expectedRevision", send(Who.ADMIN, HttpMethod.GET, "/admin/locations/" + target, null, 200).path("revision").asText());
                }
                body.put("categoryId", "matrix-category"); body.put("name", "Matrix location " + n); body.put("latitude", new java.math.BigDecimal("16.0712345"));
                body.put("longitude", new java.math.BigDecimal("108.2212345")); body.put("status", "ACTIVE");
            }
            case "API-018" -> target = qrPayment(n);
            case "API-019" -> { body.put("paymentId", qrPayment(n)); body.put("amount", 50000); body.put("reason", "Matrix: hoàn một phần theo yêu cầu"); }
            case "API-020", "API-021", "API-022", "API-023", "API-024", "API-025" -> {
                target = send(Who.ADMIN, HttpMethod.POST, "/admin/refunds/create-manual", Map.of("paymentId", qrPayment(n), "amount", 50000, "reason", "Matrix: yêu cầu hoàn"), 200).path("id").asText();
                if (id.equals("API-021") || id.equals("API-022")) { body.put("expectedVersion", refundVersion(target)); body.put("amount", 40000); body.put("reason", "Matrix: duyệt hoàn 40 000"); }
                else {
                    send(Who.ADMIN, HttpMethod.POST, "/admin/refunds/" + target + "/decide", Map.of("expectedVersion", refundVersion(target), "amount", 40000, "reason", "Matrix: duyệt"), 200);
                    if (Set.of("API-020", "API-025").contains(id)) send(Who.ADMIN, HttpMethod.POST, "/admin/refunds/" + target + "/process-manual", Map.of(), 200);
                    if (id.equals("API-020")) { body.put("recipientAccount", "DEMO-PAYER"); body.put("reference", "MXRF-" + n); body.put("transferTime", Instant.now().toString()); body.put("expectedVersion", refundVersion(target)); }
                }
            }
            case "API-028" -> {
                var owner3 = account(Who.U1); var done = booking(owner3, "COMPLETED", "dn", "hn"); done.vehicleId = vehicle("dn", n);
                done.startAt = t.minus(Duration.ofDays(2)); done.endAt = t.minus(Duration.ofDays(1)); bookings.saveAndFlush(done);
                target = UUID.randomUUID().toString();
                jdbc.update("insert into reviews(id,booking_id,rating,content,hidden,created_at,version) values(?,?,5,'Matrix B3 review',false,?,0)", target, done.id, java.sql.Timestamp.from(t));
                body.put("hidden", true); body.put("version", 0);
            }
            case "API-030" -> { target = account(Who.SP).id; body.put("userId", target); body.put("branchId", "dn"); }
            case "NV8-UNASSIGN" -> { target = account(Who.SP).id; jdbc.update("insert into staff_branches(user_id,branch_id) values(?,'dn')", target); }
            case "API-031", "API-033" -> {
                var v1 = jdbc.queryForMap("select brand_id,category_id,seats,transmission from vehicles where id='v1'");
                if (id.equals("API-033")) { target = vehicle("dn", n); body.put("version", 0); }
                body.put("name", "Matrix admin vehicle " + n); body.put("plate", (id.equals("API-033") ? "MXB2-" : "MXB3-") + n);
                body.put("brandId", v1.get("brand_id")); body.put("categoryId", v1.get("category_id")); body.put("homeBranchId", "dn");
                body.put("seats", v1.get("seats")); body.put("transmission", v1.get("transmission")); body.put("dailyPrice", 700000);
                body.put("status", "ACTIVE"); body.put("description", "Matrix synthetic vehicle");
            }
            case "NV1-CORRECT" -> {
                target = vehicle("dn", n);
                var v = jdbc.queryForMap("select plate,brand_id,category_id,seats,transmission from vehicles where id=?", target);
                body.put("plate", v.get("plate")); body.put("brandId", v.get("brand_id")); body.put("categoryId", v.get("category_id"));
                body.put("seats", ((Number)v.get("seats")).intValue() == 7 ? 5 : 7); body.put("transmission", v.get("transmission"));
                body.put("reason", "Registration checked"); body.put("expectedVersion", 0);
            }
            case "API-032" -> target = vehicle("dn", n);
            case "NV7-DOCUMENTS" -> { target = vehicle("dn", n); body.put("inspectionExpiresOn", "2030-06-30"); body.put("insuranceExpiresOn", "2030-07-31"); body.put("expectedVersion", 0); }
            case "NV6-TRANSFER" -> { target = vehicle("dn", n); body.put("toBranchId", "hn"); body.put("reason", "Matrix rebalance"); body.put("expectedVersion", 0); }
            case "API-035" -> {
                target = vehicle("dn", n); image = UUID.randomUUID().toString();
                jdbc.update("insert into amenities(id,name) values(?,?)", image, "Matrix amenity " + n);
                body.put("amenityIds", List.of(image)); body.put("expectedRevision", send(Who.ADMIN, HttpMethod.GET, "/admin/vehicles/" + target + "/amenities", null, 200).path("revision").asText());
            }
            case "API-037", "API-038", "API-039" -> {
                target = vehicle("dn", n);
                List<String> images = new ArrayList<>();
                for (int k = 0; k < (id.equals("API-038") ? 2 : id.equals("API-039") ? 1 : 0); k++) {
                    String img = UUID.randomUUID().toString(); images.add(img);
                    jdbc.update("insert into vehicle_images(id,vehicle_id,url,sort_order,attribution) values(?,?,?,?,'Matrix')", img, target, "https://images.example.test/matrix-" + n + "-" + k + ".jpg", k);
                }
                String revision = send(Who.ADMIN, HttpMethod.GET, "/admin/vehicles/" + target + "/images", null, 200).path("revision").asText();
                body.put("expectedRevision", revision);
                if (id.equals("API-038")) body.put("imageIds", List.of(images.get(1), images.get(0)));
                else { body.put("url", "https://images.example.test/matrix-" + n + "-new.jpg"); body.put("attribution", "Matrix new"); }
                if (id.equals("API-039")) image = images.get(0);
            }
            case "API-041" -> body.put("name", "Matrix brand " + n);
            case "API-042", "API-043" -> {
                target = UUID.randomUUID().toString();
                jdbc.update("insert into vehicle_brands(id,name) values(?,?)", target, "Matrix old brand " + n);
                rev = revision("/admin/vehicle-brands", target);
                if (id.equals("API-043")) { body.put("name", "Matrix renamed brand " + n); body.put("expectedRevision", rev); }
            }
            default -> throw new IllegalStateException("Missing B2 fixture " + c);
        }
        String url = c.row.url.replace("{b2}", b == null ? "-" : b.id).replace("{b2incident}", Objects.toString(incident, "-"))
            .replace("{b2vehicle}", Objects.toString(vehicle, "-")).replace("{t}", Objects.toString(target, "-"))
            .replace("{i}", Objects.toString(image, "-")).replace("{rev}", Objects.toString(rev, "-"));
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
            case "TS6-PROPOSE", "TS6-DECIDE" -> {
                var stored=json.readTree((String)col(bid,"return_assessment"));
                assertEquals(id.equals("TS6-PROPOSE")?"PENDING_APPROVAL":"APPROVED",stored.at("/otherPenalties/0/status").asText());
                assertEquals(100000,stored.at("/otherPenalties/0/amountVnd").asLong());
                assertEquals(stored.at("/otherPenalties"),r.at("/returnAssessment/otherPenalties"));
            }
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
            // ---------------- B3 readbacks
            case "API-002" -> {
                var a = accounts.findByEmail((String) body.get("email")).orElseThrow();
                assertEquals("STAFF", a.role); assertEquals("ACTIVE", a.status); assertEquals(a.id, r.path("id").asText());
                assertTrue(encoder.matches(PASSWORD, a.passwordHash)); assertFalse(r.toString().contains("passwordHash"));
            }
            case "API-003" -> { assertEquals("LOCKED", accounts.findById(target).orElseThrow().status); assertEquals("LOCKED", r.path("status").asText()); }
            case "API-005" -> {
                var row = jdbc.queryForMap("select fee,enabled from branch_routes where pickup_branch_id=? and return_branch_id=?", body.get("pickupBranchId"), body.get("returnBranchId"));
                assertEquals(200000L, ((Number) row.get("fee")).longValue()); assertEquals(Boolean.TRUE, row.get("enabled"));
            }
            case "API-006" -> { assertEquals("ACTIVE", jdbc.queryForObject("select status from branches where id=?", String.class, r.path("id").asText())); assertEquals(body.get("name"), r.path("name").asText()); }
            case "API-007" -> assertEquals(0, count("select count(*) from branches where id=?", target));
            case "API-008" -> { var row = jdbc.queryForMap("select name,version from branches where id=?", target); assertEquals(body.get("name"), row.get("name")); assertEquals(1L, ((Number) row.get("version")).longValue()); }
            case "API-009" -> assertEquals("INACTIVE", jdbc.queryForObject("select status from branches where id=?", String.class, target));
            case "TS8-LOCATE" -> {
                var row = jdbc.queryForMap("select latitude,longitude,version from branches where id=?", target);
                assertEquals(0, new java.math.BigDecimal("16.0544000").compareTo((java.math.BigDecimal) row.get("latitude")));
                assertEquals(0, new java.math.BigDecimal("108.2022000").compareTo((java.math.BigDecimal) row.get("longitude")));
                assertEquals(1L, ((Number) row.get("version")).longValue()); assertEquals(target, r.path("branchId").asText());
            }
            case "API-011" -> assertEquals(body.get("name"), jdbc.queryForObject("select name from location_categories where id=?", String.class, r.path("id").asText()));
            case "API-012" -> assertEquals(body.get("name"), jdbc.queryForObject("select name from location_categories where id=?", String.class, target));
            case "API-014", "API-016" -> {
                String lid = id.equals("API-016") ? target : r.path("id").asText();
                var row = jdbc.queryForMap("select name,category_id,status,latitude from locations where id=?", lid);
                assertEquals(body.get("name"), row.get("name")); assertEquals("matrix-category", row.get("category_id")); assertEquals("ACTIVE", row.get("status"));
                assertEquals(0, new java.math.BigDecimal("16.0712345").compareTo((java.math.BigDecimal) row.get("latitude")));
            }
            case "API-018" -> assertEquals(before, businessState(), "QR DEMO receipts are not reconciled through VNPAY");
            case "API-019" -> {
                var row = jdbc.queryForMap("select payment_id,amount,status from payment_refunds where id=?", r.path("id").asText());
                assertEquals(body.get("paymentId"), row.get("payment_id")); assertEquals(50000L, ((Number) row.get("amount")).longValue()); assertEquals("REQUESTED", row.get("status"));
            }
            case "API-021", "API-022" -> { var row = refund(target); assertEquals("APPROVED", row.get("status")); assertEquals(40000L, ((Number) row.get("amount")).longValue()); }
            case "API-024" -> assertEquals("PROCESSING", refund(target).get("status"));
            case "API-020" -> {
                assertEquals("SUCCEEDED", refund(target).get("status"));
                assertEquals(1, count("select count(*) from payment_events where kind='REFUND_SUCCEEDED' and booking_id=(select booking_id from payment_refunds where id=?)", target));
            }
            case "API-028" -> { var row = jdbc.queryForMap("select hidden,moderated_by,version from reviews where id=?", target); assertEquals(Boolean.TRUE, row.get("hidden")); assertEquals(caller.id, row.get("moderated_by")); assertEquals(1L, ((Number) row.get("version")).longValue()); }
            case "API-030" -> assertEquals(1, count("select count(*) from staff_branches where user_id=? and branch_id='dn'", target));
            case "NV8-UNASSIGN" -> { assertEquals(0, count("select count(*) from staff_branches where user_id=? and branch_id='dn'", target)); assertTrue(r.path("remainingStaff").isNumber()); }
            case "API-031", "API-033" -> {
                String vid = id.equals("API-033") ? target : r.path("id").asText();
                var row = jdbc.queryForMap("select name,plate,daily_price,current_branch_id,status from vehicles where id=?", vid);
                assertEquals(body.get("name"), row.get("name")); assertEquals(body.get("plate"), row.get("plate")); assertEquals(700000L, ((Number) row.get("daily_price")).longValue());
                assertEquals("dn", row.get("current_branch_id")); assertEquals("ACTIVE", row.get("status"));
            }
            case "NV1-CORRECT" -> {
                assertEquals(body.get("seats"), jdbc.queryForObject("select seats from vehicles where id=?", Integer.class, target));
                assertEquals(1L, jdbc.queryForObject("select version from vehicles where id=?", Long.class, target));
                var history = json.readTree(jdbc.queryForObject("select spec_history from vehicles where id=?", String.class, target));
                assertEquals(1, history.size()); assertEquals("Registration checked", history.get(0).path("reason").asText());
            }
            case "API-032" -> assertEquals(0, count("select count(*) from vehicles where id=?", target));
            case "NV7-DOCUMENTS" -> {
                assertEquals(0, r.path("affected").size()); assertEquals(1L, r.path("vehicle").path("version").asLong());
                var row = jdbc.queryForMap("select inspection_expires_on,insurance_expires_on from vehicles where id=?", target);
                assertEquals("2030-06-30", row.get("inspection_expires_on").toString()); assertEquals("2030-07-31", row.get("insurance_expires_on").toString());
            }
            case "NV6-TRANSFER" -> {
                assertEquals("hn", r.path("currentBranchId").asText());
                var row = jdbc.queryForMap("select current_branch_id,home_branch_id,transfer_history from vehicles where id=?", target);
                assertEquals("hn", row.get("current_branch_id")); assertEquals("dn", row.get("home_branch_id"));
                var history = json.readTree((String) row.get("transfer_history"));
                assertEquals(1, history.size()); assertEquals("dn", history.get(0).path("fromBranchId").asText()); assertEquals("Matrix rebalance", history.get(0).path("reason").asText());
            }
            case "API-035" -> assertEquals(List.of(image), jdbc.queryForList("select amenity_id from vehicle_amenities where vehicle_id=?", String.class, target));
            case "API-037", "API-039" -> assertEquals(List.of(body.get("url")), jdbc.queryForList("select url from vehicle_images where vehicle_id=? order by sort_order", String.class, target));
            case "API-038" -> assertEquals(body.get("imageIds"), jdbc.queryForList("select id from vehicle_images where vehicle_id=? order by sort_order", String.class, target));
            case "API-041" -> assertEquals(body.get("name"), jdbc.queryForObject("select name from vehicle_brands where id=?", String.class, r.path("id").asText()));
            case "API-042" -> assertEquals(0, count("select count(*) from vehicle_brands where id=?", target));
            case "API-043" -> assertEquals(body.get("name"), jdbc.queryForObject("select name from vehicle_brands where id=?", String.class, target));
            default -> fail("Missing B2 readback " + c);
        }
    }
    String branch(String suffix) {
        String branchId = UUID.randomUUID().toString();
        jdbc.update("insert into branches(id,name,address,status,version) values(?,?,'Synthetic address','ACTIVE',0)", branchId, "Matrix B3 branch " + suffix);
        return branchId;
    }
    String revision(String listUrl, String itemId) throws Exception {
        for (var item : send(Who.ADMIN, HttpMethod.GET, listUrl, null, 200)) if (itemId.equals(item.path("id").asText())) return item.path("revision").asText();
        throw new IllegalStateException("No revision for " + itemId + " in " + listUrl);
    }
    /** A real QR DEMO receipt: SP approves the deposit, SP verifies 100 000 VND (booking stays PENDING). */
    String qrPayment(int n) throws Exception {
        Account owner = account(Who.U1); license(owner, true);
        jdbc.update("update driver_licenses set photo_review_status='APPROVED' where user_id=?", owner.id);
        Booking b = depositBooking(owner, n, "dn");
        send(Who.SP, HttpMethod.POST, "/bookings/" + b.id + "/deposit/approve", Map.of("expectedVersion", version(b.id)), 200);
        var verify = new LinkedHashMap<String, Object>();
        verify.put("transactionRef", "MXP" + n); verify.put("amountVnd", 100000);
        verify.put("transferTime", transferAfterApproval(b.id));
        verify.put("transferNote", com.carrental.modules.booking.service.BookingService.requestCode(b.id)); verify.put("sourceAccount", "DEMO-PAYER");
        verify.put("idempotencyKey", UUID.randomUUID().toString()); verify.put("expectedVersion", version(b.id)); verify.put("verified", true);
        send(Who.SP, HttpMethod.POST, "/bookings/" + b.id + "/deposit/verify", verify, 200);
        return jdbc.queryForObject("select id from payment_transactions where booking_id=?", String.class, b.id);
    }
    /**
     * A transfer time the server accepts: not before the stored approval, not after its clock. The database rounds
     * approvedAt UP to microseconds and the Windows clock advances in coarse ticks, so right after approval the stored
     * value can be ahead of Instant.now() (B2/B3 H2 runs: sent 04:24:10.062740 while the clock still read .0627397).
     * Wait, bounded, until the clock has passed the stored approval.
     */
    String transferAfterApproval(String bookingId) {
        Instant approved = bookings.findById(bookingId).orElseThrow().depositApprovedAt;
        long deadline = System.nanoTime() + 2_000_000_000L;
        while (!Instant.now().isAfter(approved)) {
            assertTrue(System.nanoTime() < deadline, "Clock did not pass the stored approval time " + approved);
            Thread.onSpinWait();
        }
        return approved.toString();
    }
    long refundVersion(String refundId) { return jdbc.queryForObject("select version from payment_refunds where id=?", Long.class, refundId); }
    Map<String, Object> refund(String refundId) { return jdbc.queryForMap("select status,amount from payment_refunds where id=?", refundId); }
    void refused(Case c, MockHttpServletResponse response) throws Exception {
        JsonNode body = json.readTree(response.getContentAsByteArray());
        String message = switch (response.getStatus()) {
            case 401 -> c.who == Who.BAD ? "Phiên đăng nhập không hợp lệ hoặc đã hết hạn." : "Vui lòng đăng nhập.";
            case 404 -> "Không tìm thấy dữ liệu.";
            case 403 -> c.row.pattern.startsWith("/admin/") ? "Không có quyền truy cập."
                : c.who == Who.U0 && UNVERIFIED.contains(c.row.id) ? "Bạn cần xác thực email trước khi dùng chức năng này." : "Không có quyền thực hiện thao tác.";
            default -> switch (c.row.id) {
                case "API-045" -> "Chưa bật đọc nhu cầu bằng AI; hãy dùng biểu mẫu.";
                case "API-049" -> "Gợi ý xe chưa được bật.";
                case "API-050", "TS8-TRIP" -> "Tính năng xem tuyến chưa được bật.";
                case "API-069" -> "Phương thức chuyển khoản QR không tạo phiên thanh toán trực tuyến; hãy dùng mã QR và báo chuyển khoản.";
                case "API-023", "API-025" -> "VNPAY Sandbox chưa được cấu hình. Chưa phát sinh thanh toán.";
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
