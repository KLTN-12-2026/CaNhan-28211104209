package com.carrental;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.http.*;
import com.carrental.security.TokenService;
import com.carrental.security.Actor;
import com.carrental.modules.vehicle.service.VehicleService;

import java.time.Instant;
import java.time.Duration;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties={
    "app.jwt-secret=integration-test-only-secret-at-least-32-bytes",
    "app.token-minutes=30",
    "app.seed-enabled=true",
    "app.seed-password=kdrive_seed_pw_c7_incident_http_20261011",
    "spring.jpa.properties.hibernate.jdbc.time_zone=UTC",
    "spring.jpa.properties.hibernate.type.preferred_instant_jdbc_type=TIMESTAMP"
})
@Import(ViolationNoticeHttpTest.TimeConfig.class)
public class ViolationNoticeHttpTest {

    @LocalServerPort
    private int port;

    @Autowired
    private TestRestTemplate restTemplate;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry r) {
        String url = null;
        if (url != null && !url.isBlank()) {
            CancelBoundaryTest.verifySafeIsolatedDatabase(url,
                System.getenv("KDRIVE_TEST_REQUIRED_SCHEMA_PREFIX"),
                System.getenv("KDRIVE_TEST_FIXTURE_MARKER_TOKEN"),
                System.getenv("KDRIVE_TEST_DB_USER"),
                System.getenv("KDRIVE_TEST_DB_PASSWORD"));
        }
        r.add("spring.datasource.url", () -> url == null ? "jdbc:h2:mem:violationnoticehttp;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1" : url);
        r.add("spring.datasource.username", () -> url == null ? "sa" : System.getenv("KDRIVE_TEST_DB_USER"));
        r.add("spring.datasource.password", () -> url == null ? "" : System.getenv("KDRIVE_TEST_DB_PASSWORD"));
    }

    static class MutableClock extends java.time.Clock {
        Instant value = Instant.parse("2026-10-15T12:00:00Z");
        public java.time.ZoneId getZone() { return java.time.ZoneOffset.UTC; }
        public java.time.Clock withZone(java.time.ZoneId z) { return this; }
        public Instant instant() { return value; }
    }

    @TestConfiguration
    static class TimeConfig {
        @Bean @Primary MutableClock testClock() { return new MutableClock(); }
    }

    @org.springframework.test.context.bean.override.mockito.MockitoBean
    com.carrental.common.mail.TextEmailSender sender;
    @Autowired JdbcTemplate jdbc;
    @Autowired TokenService tokens;
    @Autowired com.carrental.modules.user.service.AccountService accountService;
    @Autowired MutableClock clock;
    @Autowired VehicleService vehicleService;

    private String userToken;
    private String otherUserToken;
    private String staffHnToken;
    private String staffDnToken;
    private String staffSgnToken;
    private String unassignedStaffToken;
    private String adminToken;

    @BeforeEach
    void setupTokens() {
        clock.value = Instant.parse("2026-10-15T12:00:00Z");

        ensureUserExists("other-user-http", "Khách khác HTTP", "other.http@example.com", "USER");
        ensureUserExists("demo-staff-sgn-http", "Staff Sài Gòn HTTP", "staff.sgn.http@example.com", "STAFF");
        ensureUserExists("unassigned-staff-http", "Staff Không Chi Nhánh HTTP", "unassigned.http@example.com", "STAFF");
        if (jdbc.queryForObject("select count(*) from branches where id='sgn'", Long.class) == 0) {
            jdbc.update("insert into branches(id, name, address, status, version) values('sgn', 'Sài Gòn · mẫu', 'Điểm mẫu SG', 'ACTIVE', 0)");
        }
        if (jdbc.queryForObject("select count(*) from staff_branches where user_id='demo-staff-sgn-http' and branch_id='sgn'", Long.class) == 0) {
            jdbc.update("insert into staff_branches(user_id, branch_id) values(?, ?)", "demo-staff-sgn-http", "sgn");
        }

        userToken = "Bearer " + tokens.issue(accountService.require("demo-user"));
        otherUserToken = "Bearer " + tokens.issue(accountService.require("other-user-http"));
        staffHnToken = "Bearer " + tokens.issue(accountService.require("demo-staff-hn"));
        staffDnToken = "Bearer " + tokens.issue(accountService.require("demo-staff-dn"));
        staffSgnToken = "Bearer " + tokens.issue(accountService.require("demo-staff-sgn-http"));
        unassignedStaffToken = "Bearer " + tokens.issue(accountService.require("unassigned-staff-http"));
        adminToken = "Bearer " + tokens.issue(accountService.require("demo-admin"));

        IncidentEvidence.ensurePopulatedRepresentativeRows(jdbc);
    }

    private void ensureUserExists(String id, String fullName, String email, String role) {
        Long cnt = jdbc.queryForObject("select count(*) from users where id=?", Long.class, id);
        if (cnt == 0) {
            jdbc.update("insert into users(id, full_name, email, phone, password_hash, role, status, token_version, version) values(?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, fullName, email, "0900000000", "pw_dummy", role, "ACTIVE", 0L, 0L);
        }
    }

    private record FixtureContext(String bookingId, String vehicleId, Instant handoverTime, Instant returnTime) {}

    private FixtureContext createBookingFixture(String status, String pickupBranch, String returnBranch, String vehicleCurrentBranch, boolean withHandover, boolean withReturn) {
        String bookingId = "bkh-" + UUID.randomUUID().toString().substring(0, 8);
        String vehicleId = "vehh-" + UUID.randomUUID().toString().substring(0, 8);

        jdbc.update("insert into vehicles(id, name, plate, brand_id, category_id, home_branch_id, current_branch_id, seats, transmission, daily_price, status, description, version) values(?,?,?,?,?,?,?,?,?,?,?,?,?)",
            vehicleId, "Xe HTTP " + vehicleId, "29A-" + UUID.randomUUID().toString().substring(0, 5).toUpperCase(), "toyota", "sedan", pickupBranch, vehicleCurrentBranch, 5, "AUTO", 1000000L, "ACTIVE", "Mô tả", 0L);

        Instant startAt = clock.value.minus(Duration.ofDays(4));
        Instant endAt = clock.value.minus(Duration.ofDays(1));
        Instant handoverTime = startAt.plus(Duration.ofHours(1));
        Instant returnTime = endAt.minus(Duration.ofHours(1));

        jdbc.update("insert into bookings(id, user_id, vehicle_id, customer_name, vehicle_name, pickup_branch_id, return_branch_id, pickup_name, return_name, actual_return_branch_id, start_at, end_at, expires_at, status, daily_price, rental_days, rental_total, one_way_fee, total, policy_version, version, created_at) values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
            bookingId, "demo-user", vehicleId, "Khách hàng", "Xe HTTP " + vehicleId, pickupBranch, returnBranch, pickupBranch, returnBranch, null,
            java.sql.Timestamp.from(startAt), java.sql.Timestamp.from(endAt), java.sql.Timestamp.from(startAt), status, 1000000L, 3, 3000000L, 0L, 3000000L, "rental-2026-09-28", 0L, java.sql.Timestamp.from(startAt.minus(Duration.ofDays(1))));

        if (withHandover) {
            jdbc.update("insert into vehicle_handover_records(id, booking_id, kind, actor_id, branch_id, occurred_at, condition_note, maintenance) values(?,?,?,?,?,?,?,?)",
                UUID.randomUUID().toString(), bookingId, "HANDOVER", "demo-staff-hn", pickupBranch, java.sql.Timestamp.from(handoverTime), "Bàn giao xe", false);
        }

        if (withReturn) {
            jdbc.update("insert into vehicle_handover_records(id, booking_id, kind, actor_id, branch_id, occurred_at, condition_note, maintenance) values(?,?,?,?,?,?,?,?)",
                UUID.randomUUID().toString(), bookingId, "RETURN", "demo-staff-dn", returnBranch, java.sql.Timestamp.from(returnTime), "Nhận xe", false);
        }

        return new FixtureContext(bookingId, vehicleId, handoverTime, returnTime);
    }

    private HttpHeaders authHeaders(String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (token != null) headers.set("Authorization", token);
        return headers;
    }

    private Map<String,Object> payload(FixtureContext fix, String due){
        var fine=new HashMap<String,Object>();
        fine.put("noticeNumber","VN-2026-123");fine.put("issuingAuthority","Cơ quan thông báo");
        fine.put("violationAct","Vượt đèn đỏ");fine.put("fineAmount",1500000);fine.put("fineDueDate",due);
        return new HashMap<>(Map.of("bookingId",fix.bookingId,"kind","VIOLATION","occurredAt",fix.handoverTime.plusSeconds(60).toString(),
            "description","Vi phạm tại địa điểm ghi trong biên bản","evidenceReference","BB-123","fine",fine));
    }
    private ResponseEntity<Map> post(String path,String token,Object body){
        return restTemplate.exchange("http://localhost:"+port+"/api/v1/incidents"+path,HttpMethod.POST,new HttpEntity<>(body,authHeaders(token)),Map.class);
    }
    private List<Map> mine(String token){
        var response=restTemplate.exchange("http://localhost:"+port+"/api/v1/incidents/my-violations",HttpMethod.GET,new HttpEntity<>(authHeaders(token)),List.class);
        assertEquals(HttpStatus.OK,response.getStatusCode());return response.getBody();
    }
    private Map read(String id){return (Map)mine(userToken).stream().map(x->(Map)x.get("incident")).filter(x->id.equals(x.get("id"))).findFirst().orElseThrow();}
    private long version(Map c){return ((Number)c.get("version")).longValue();}
    private Map create(String actor,String due){
        var fix=createBookingFixture("COMPLETED","hn","dn","dn",true,true);
        var response=post("",actor,payload(fix,due));assertEquals(HttpStatus.OK,response.getStatusCode(),response.toString());
        return read((String)response.getBody().get("id"));
    }
    @Test void staffAndAdminCreateOwnedNoticesAndSendToBookingOwner(){
        for(String actor:List.of(staffHnToken,adminToken)){
            Map c=create(actor,"2026-10-20");Map fine=(Map)c.get("fine");
            assertEquals("VN-2026-123",fine.get("noticeNumber"));assertEquals("UNPAID",fine.get("paymentStatus"));
            assertEquals(clock.value.toString(),fine.get("emailSentAt"));assertEquals(1500000,((Number)fine.get("fineAmount")).intValue());
            assertTrue(mine(otherUserToken).isEmpty());
            var item=mine(userToken).stream().filter(x->((Map)x.get("incident")).get("id").equals(c.get("id"))).findFirst().orElseThrow();
            assertNotNull(item.get("vehicleId"));assertNotNull(item.get("vehicleName"));
        }
        org.mockito.Mockito.verify(sender,org.mockito.Mockito.times(2)).send(org.mockito.ArgumentMatchers.eq(accountService.profile("demo-user").email()),org.mockito.ArgumentMatchers.eq("Thông báo vi phạm KDrive"),org.mockito.ArgumentMatchers.contains("VN-2026-123"));
        var content=org.mockito.ArgumentCaptor.forClass(String.class);
        org.mockito.Mockito.verify(sender,org.mockito.Mockito.times(2)).send(org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString(),content.capture());
        for(String body:content.getAllValues()){assertTrue(body.contains("1.500.000 VND"));assertTrue(body.contains("11/10/2026 20:01"));assertTrue(body.contains("20/10/2026"));assertFalse(body.contains("[Asia/Ho_Chi_Minh]"));}

    }
    @Test void invalidAmountsMissingFieldsCustodyAndPermissionsDoNotWrite(){
        var fix=createBookingFixture("COMPLETED","hn","dn","dn",true,true);
        int before=jdbc.queryForObject("select count(*) from incident_cases",Integer.class);
        assertEquals(HttpStatus.FORBIDDEN,post("",userToken,payload(fix,"2026-10-20")).getStatusCode());
        assertEquals(HttpStatus.NOT_FOUND,post("",staffSgnToken,payload(fix,"2026-10-20")).getStatusCode());
        for(Object amount:List.of(0,-1,1.5,"9223372036854775808")){
            var p=payload(fix,"2026-10-20");((Map)p.get("fine")).put("fineAmount",amount);
            assertEquals(HttpStatus.BAD_REQUEST,post("",staffHnToken,p).getStatusCode());
        }
        for(String field:List.of("noticeNumber","issuingAuthority","violationAct","fineAmount","fineDueDate")){
            var p=payload(fix,"2026-10-20");((Map)p.get("fine")).remove(field);
            assertEquals(HttpStatus.BAD_REQUEST,post("",adminToken,p).getStatusCode());
        }
        for(Instant time:List.of(fix.handoverTime.minusSeconds(60),fix.returnTime.plusSeconds(60))){
            var p=payload(fix,"2026-10-20");p.put("occurredAt",time.toString());assertEquals(HttpStatus.BAD_REQUEST,post("",adminToken,p).getStatusCode());
        }
        assertEquals(before,jdbc.queryForObject("select count(*) from incident_cases",Integer.class));
        org.mockito.Mockito.verifyNoInteractions(sender);
    }
    @Test void failedEmailPersistsAndAuthorizedRetrySendsOnce(){
        org.mockito.Mockito.doThrow(new RuntimeException("provider failure")).doNothing().when(sender).send(org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString());
        Map c=create(staffHnToken,"2026-10-20");String id=(String)c.get("id");assertNull(((Map)c.get("fine")).get("emailSentAt"));
        assertEquals(HttpStatus.FORBIDDEN,post("/"+id+"/resend-notice",userToken,Map.of("version",version(c))).getStatusCode());
        assertEquals(HttpStatus.NOT_FOUND,post("/"+id+"/resend-notice",staffSgnToken,Map.of("version",version(c))).getStatusCode());
        assertEquals(HttpStatus.OK,post("/"+id+"/resend-notice",staffDnToken,Map.of("version",version(c))).getStatusCode());
        Map sent=read(id);assertNotNull(((Map)sent.get("fine")).get("emailSentAt"));
        assertEquals(HttpStatus.CONFLICT,post("/"+id+"/resend-notice",adminToken,Map.of("version",version(sent))).getStatusCode());
        org.mockito.Mockito.verify(sender,org.mockito.Mockito.times(2)).send(org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString());
    }
    @Test void customerPaymentRequiresEvidencePermissionAndFreshVersion(){
        Map c=create(adminToken,"2026-10-20");String path="/"+c.get("id")+"/fine-payment";
        var payment=new HashMap<String,Object>(Map.of("next","CUSTOMER_PAID","version",version(c),"evidence","Biên lai khách nộp"));
        assertEquals(HttpStatus.FORBIDDEN,post(path,userToken,payment).getStatusCode());
        assertEquals(HttpStatus.NOT_FOUND,post(path,staffSgnToken,payment).getStatusCode());
        payment.put("evidence","");assertEquals(HttpStatus.BAD_REQUEST,post(path,staffHnToken,payment).getStatusCode());payment.put("evidence","Biên lai khách nộp");
        payment.put("version",version(c)+1);assertEquals(HttpStatus.CONFLICT,post(path,staffHnToken,payment).getStatusCode());payment.put("version",version(c));
        var response=post(path,staffDnToken,payment);assertEquals(HttpStatus.OK,response.getStatusCode());
        assertEquals("CUSTOMER_PAID",((Map)response.getBody().get("fine")).get("paymentStatus"));assertEquals(0,((Number)response.getBody().get("requestedAmount")).intValue());
        payment.put("version",version(response.getBody()));assertEquals(HttpStatus.CONFLICT,post(path,adminToken,payment).getStatusCode());
    }
    @Test void companyPaysOnlyAfterVietnamDueDateThenExistingClaimFlow(){
        Map c=create(staffHnToken,"2026-10-15");String id=(String)c.get("id"),path="/"+id+"/fine-payment";
        var payment=Map.of("next","COMPANY_PAID","version",version(c),"evidence","Biên lai công ty nộp thay");
        assertEquals(HttpStatus.FORBIDDEN,post(path,staffHnToken,payment).getStatusCode());
        assertEquals(HttpStatus.CONFLICT,post(path,adminToken,payment).getStatusCode());
        clock.value=Instant.parse("2026-10-15T16:59:59Z");setupFreshTokens();
        assertEquals(HttpStatus.CONFLICT,post(path,adminToken,payment).getStatusCode());
        clock.value=Instant.parse("2026-10-15T17:00:00Z");setupFreshTokens();
        var response=post(path,adminToken,payment);assertEquals(HttpStatus.OK,response.getStatusCode());Map paid=response.getBody();
        assertEquals("ASSESSED",paid.get("status"));assertEquals(1500000,((Number)paid.get("requestedAmount")).intValue());
        assertEquals("COMPANY_PAID",((Map)paid.get("fine")).get("paymentStatus"));
        var claim=post("/"+id+"/actions",adminToken,Map.of("next","CLAIMED","version",version(paid),"note","Gửi yêu cầu hoàn trả","claimDueDate","2026-10-20"));
        assertEquals(HttpStatus.OK,claim.getStatusCode());assertEquals("CLAIMED",claim.getBody().get("status"));
        assertEquals(1,jdbc.queryForObject("select count(*) from incident_events where case_id=? and action='COMPANY_PAID' and requested_amount=1500000",Integer.class,id));
    }
    private void setupFreshTokens(){adminToken="Bearer "+tokens.issue(accountService.require("demo-admin"));userToken="Bearer "+tokens.issue(accountService.require("demo-user"));}
}
