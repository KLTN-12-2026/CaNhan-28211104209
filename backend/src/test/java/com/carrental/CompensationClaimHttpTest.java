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
    "app.license-photo-directory=target/test-license-photos/compensation-claims",
    "app.seed-enabled=true",
    "app.seed-password=kdrive_seed_pw_c7_incident_http_20261011",
    "spring.jpa.properties.hibernate.jdbc.time_zone=UTC",
    "spring.jpa.properties.hibernate.type.preferred_instant_jdbc_type=TIMESTAMP"
})
@Import(CompensationClaimHttpTest.TimeConfig.class)
public class CompensationClaimHttpTest {

    @LocalServerPort
    private int port;

    @Autowired
    private TestRestTemplate restTemplate;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry r) {
        String url = System.getenv("KDRIVE_TEST_DB_URL");
        if (url != null && !url.isBlank()) {
            CancelBoundaryTest.verifySafeIsolatedDatabase(url,
                System.getenv("KDRIVE_TEST_REQUIRED_SCHEMA_PREFIX"),
                System.getenv("KDRIVE_TEST_FIXTURE_MARKER_TOKEN"),
                System.getenv("KDRIVE_TEST_DB_USER"),
                System.getenv("KDRIVE_TEST_DB_PASSWORD"));
        }
        r.add("spring.datasource.url", () -> url == null ? "jdbc:h2:mem:compensationclaimhttp;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1" : url);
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
    private Map profile(String token){
        var response=restTemplate.exchange("http://localhost:"+port+"/api/v1/incidents/my-claims",HttpMethod.GET,new HttpEntity<>(authHeaders(token)),Map.class);
        assertEquals(HttpStatus.OK,response.getStatusCode());return response.getBody();
    }
    private Map read(String id){
        String booking=jdbc.queryForObject("select booking_id from incident_cases where id=?",String.class,id);
        var response=restTemplate.exchange("http://localhost:"+port+"/api/v1/incidents?bookingId="+booking,HttpMethod.GET,new HttpEntity<>(authHeaders(userToken)),List.class);
        assertEquals(HttpStatus.OK,response.getStatusCode());
        return (Map)response.getBody().stream().filter(x->id.equals(((Map)x).get("id"))).findFirst().orElseThrow();
    }
    private long version(Map c){return ((Number)c.get("version")).longValue();}

    @Autowired com.carrental.modules.user.service.LicenseService licenses;
    private final List<String> createdIds=new ArrayList<>();
    @org.junit.jupiter.api.AfterEach void removeDebtFixture(){
        // Keep rows/evidence; settle outstanding test claims so another test's user has no debt.
        for(String id:createdIds)jdbc.update("update incident_cases set claim_payment_status='WAIVED',claim_payment_evidence='Test cleanup',claim_settled_at=? where id=? and requested_amount>0",java.sql.Timestamp.from(clock.value),id);
        createdIds.clear();
    }
    private Map assessed(String bookingStatus){
        var fix=createBookingFixture(bookingStatus,"hn","dn","dn",true,true);
        var response=post("",staffHnToken,Map.of("bookingId",fix.bookingId,"kind","DAMAGE","occurredAt",fix.handoverTime.plusSeconds(60).toString(),"description","Hư hại được ghi nhận","evidenceReference","TS4-BB"));
        assertEquals(HttpStatus.OK,response.getStatusCode(),response.toString());String id=(String)response.getBody().get("id");createdIds.add(id);
        var assessed=post("/"+id+"/actions",staffDnToken,Map.of("next","ASSESSED","version",version(response.getBody()),"assessedDamage",2000000,"thirdPartyCoverage",500000,"requestedAmount",1500000,"responsibilityBasis","Biên bản thiệt hại TS4","note","Thẩm định"));
        assertEquals(HttpStatus.OK,assessed.getStatusCode(),assessed.toString());return assessed.getBody();
    }
    private ResponseEntity<Map> claim(Map c,Object due){
        var body=new HashMap<String,Object>(Map.of("next","CLAIMED","version",version(c),"note","Thông báo yêu cầu"));if(due!=null)body.put("claimDueDate",due);
        return post("/"+c.get("id")+"/actions",adminToken,body);
    }
    private Map claimed(){Map c=assessed("RETURNED");assertEquals(HttpStatus.OK,claim(c,"2026-10-16").getStatusCode());return read((String)c.get("id"));}
    private ResponseEntity<Map> settle(Map c,String actor,String next,Object amount,String evidence){
        var body=new HashMap<String,Object>(Map.of("next",next,"version",version(c),"evidence",evidence));if(amount!=null)body.put("amount",amount);
        return post("/"+c.get("id")+"/claim-payment",actor,body);
    }
    private void refreshTokens(){
        adminToken="Bearer "+tokens.issue(accountService.require("demo-admin"));userToken="Bearer "+tokens.issue(accountService.require("demo-user"));
        staffDnToken="Bearer "+tokens.issue(accountService.require("demo-staff-dn"));staffHnToken="Bearer "+tokens.issue(accountService.require("demo-staff-hn"));
    }
    @Test void dueDateValidationOwnershipEmailFormattingAndAudit(){
        Map c=assessed("RETURNED");String id=(String)c.get("id");
        for(Object due:Arrays.asList(null,"2026-10-15","2026-10-14","invalid"))assertEquals(HttpStatus.BAD_REQUEST,claim(c,due).getStatusCode());
        assertEquals("ASSESSED",read(id).get("status"));org.mockito.Mockito.verifyNoInteractions(sender);
        assertEquals(HttpStatus.OK,claim(c,"2026-10-16").getStatusCode());c=read(id);
        assertEquals("2026-10-16",((Map)c.get("claim")).get("dueDate"));assertNotNull(((Map)c.get("claim")).get("emailSentAt"));
        assertTrue(((List<Map>)profile(userToken).get("claims")).stream().anyMatch(x->id.equals(((Map)x.get("incident")).get("id"))));
        assertTrue(((List)profile(otherUserToken).get("claims")).isEmpty());
        var body=org.mockito.ArgumentCaptor.forClass(String.class);
        org.mockito.Mockito.verify(sender).send(org.mockito.ArgumentMatchers.eq(accountService.profile("demo-user").email()),org.mockito.ArgumentMatchers.eq("Yêu cầu bồi thường KDrive"),body.capture());
        assertTrue(body.getValue().contains("1.500.000 VND"));assertTrue(body.getValue().contains("11/10/2026 20:01"));assertTrue(body.getValue().contains("16/10/2026"));assertTrue(body.getValue().contains("Biên bản thiệt hại TS4"));
        assertEquals(1,jdbc.queryForObject("select count(*) from incident_events where case_id=? and action='CLAIMED' and requested_amount=1500000",Integer.class,id));
    }
    @Test void vietnamTodayBoundaryRejectsDueDateAndMailFailureCanRetry(){
        Map c=assessed("RETURNED");String id=(String)c.get("id");clock.value=Instant.parse("2026-10-15T17:00:00Z");refreshTokens();
        assertEquals(HttpStatus.BAD_REQUEST,claim(c,"2026-10-16").getStatusCode());
        org.mockito.Mockito.doThrow(new RuntimeException("sender unavailable")).doNothing().when(sender).send(org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString());
        assertEquals(HttpStatus.OK,claim(c,"2026-10-17").getStatusCode());c=read(id);assertEquals("CLAIMED",c.get("status"));assertNull(((Map)c.get("claim")).get("emailSentAt"));
        String path="/"+id+"/resend-claim";
        assertEquals(HttpStatus.FORBIDDEN,post(path,userToken,Map.of("version",version(c))).getStatusCode());
        assertEquals(HttpStatus.CONFLICT,post(path,staffDnToken,Map.of("version",version(c)+1)).getStatusCode());
        assertEquals(HttpStatus.OK,post(path,staffDnToken,Map.of("version",version(c))).getStatusCode());c=read(id);assertNotNull(((Map)c.get("claim")).get("emailSentAt"));
        assertEquals(HttpStatus.CONFLICT,post(path,adminToken,Map.of("version",version(c))).getStatusCode());
        org.mockito.Mockito.verify(sender,org.mockito.Mockito.times(2)).send(org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString());
    }
    @Test void paymentAndWaiverRequireRoleEvidenceExactAmountVersionAndCannotBeRewritten(){
        Map c=claimed();String id=(String)c.get("id");
        assertEquals(HttpStatus.FORBIDDEN,settle(c,userToken,"CUSTOMER_PAID",1500000,"Biên lai").getStatusCode());
        assertEquals(HttpStatus.NOT_FOUND,settle(c,staffSgnToken,"CUSTOMER_PAID",1500000,"Biên lai").getStatusCode());
        assertEquals(HttpStatus.FORBIDDEN,settle(c,staffDnToken,"WAIVED",null,"Miễn").getStatusCode());
        for(Object amount:Arrays.asList(null,1499999,1500001,1500000.5))assertEquals(HttpStatus.BAD_REQUEST,settle(c,staffHnToken,"CUSTOMER_PAID",amount,"Biên lai").getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST,settle(c,adminToken,"WAIVED",null,"").getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST,settle(c,staffDnToken,"CUSTOMER_PAID",1500000,"").getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST,post("/"+id+"/claim-payment",staffDnToken,Map.of("next","CUSTOMER_PAID","amount",1500000,"evidence","Biên lai")).getStatusCode());
        var stale=new HashMap(c);stale.put("version",version(c)+1);assertEquals(HttpStatus.CONFLICT,settle(stale,staffDnToken,"CUSTOMER_PAID",1500000,"Biên lai").getStatusCode());
        assertEquals(HttpStatus.CONFLICT,post("/"+id+"/actions",adminToken,Map.of("next","CLOSED","version",version(c),"note","Đóng")).getStatusCode());
        assertEquals(HttpStatus.OK,settle(c,staffHnToken,"CUSTOMER_PAID",1500000,"Biên lai TS4").getStatusCode());c=read(id);
        assertEquals("CUSTOMER_PAID",((Map)c.get("claim")).get("paymentStatus"));assertNotNull(((Map)c.get("claim")).get("settledAt"));
        assertEquals(HttpStatus.CONFLICT,settle(c,adminToken,"WAIVED",null,"Đổi").getStatusCode());
        assertEquals(HttpStatus.CONFLICT,post("/"+id+"/actions",userToken,Map.of("next","DISPUTED","version",version(c),"note","Đổi")).getStatusCode());
        assertEquals(HttpStatus.OK,post("/"+id+"/actions",adminToken,Map.of("next","CLOSED","version",version(c),"note","Đóng sau thu")).getStatusCode());
        assertEquals(1,jdbc.queryForObject("select count(*) from incident_events where case_id=? and action='CUSTOMER_PAID' and note like '%Biên lai TS4%' and requested_amount=1500000",Integer.class,id));
        Map waived=claimed();assertEquals(HttpStatus.OK,settle(waived,adminToken,"WAIVED",null,"Miễn có lý do").getStatusCode());
        Map adminPaid=claimed();assertEquals(HttpStatus.OK,settle(adminPaid,adminToken,"CUSTOMER_PAID",1500000,"Biên lai admin").getStatusCode());
    }
    private ResponseEntity<Map> bookingPost(String suffix,String token,Object body){return restTemplate.exchange("http://localhost:"+port+"/api/v1/bookings"+suffix,HttpMethod.POST,new HttpEntity<>(body,authHeaders(token)),Map.class);}
    @Test void completionBlocksAssessedClaimedDisputedAndPassesAfterPaymentOrWaiver(){
        for(String state:List.of("ASSESSED","CLAIMED","DISPUTED"))for(String settlement:List.of("CUSTOMER_PAID","WAIVED")){
            Map c=assessed("RETURNED");String id=(String)c.get("id"),bid=(String)c.get("bookingId");
            if(!state.equals("ASSESSED")){assertEquals(HttpStatus.OK,claim(c,"2026-10-16").getStatusCode());c=read(id);}
            if(state.equals("DISPUTED")){assertEquals(HttpStatus.OK,post("/"+id+"/actions",userToken,Map.of("next","DISPUTED","version",version(c),"note","Phản hồi")).getStatusCode());c=read(id);}
            var action=Map.of("next","COMPLETED","version",0,"reason","Hoàn tất");
            var denied=bookingPost("/"+bid+"/actions",staffDnToken,action);assertEquals(HttpStatus.CONFLICT,denied.getStatusCode(),denied.toString());assertTrue(denied.getBody().get("message").toString().contains("bồi thường"));
            assertEquals("RETURNED",jdbc.queryForObject("select status from bookings where id=?",String.class,bid));
            assertEquals(HttpStatus.OK,settle(c,adminToken,settlement,1500000,"Căn cứ xử lý").getStatusCode());
            var completed=bookingPost("/"+bid+"/actions",staffDnToken,action);assertEquals(HttpStatus.OK,completed.getStatusCode(),completed.toString());assertEquals("COMPLETED",jdbc.queryForObject("select status from bookings where id=?",String.class,bid));
        }
    }
    private int newBookingSequence;
    private Map<String,Object> newBooking(){
        var fix=createBookingFixture("COMPLETED","hn","hn","hn",true,true);
        // Keep each debt probe independent of the account's other active rentals.
        Instant start=clock.value.plusSeconds(86400L*(1+3*newBookingSequence++));
        return Map.of("vehicleId",fix.vehicleId,"pickupBranchId","hn","returnBranchId","hn","startAt",start.toString(),"endAt",start.plusSeconds(86400).toString(),"expectedTotal",1000000);
    }
    @Test void overdueDebtBlocksOnlyNewBookingsAndClearsAfterPaidOrWaived(){
        var user=new Actor("demo-user","USER","Fixture");
        licenses.save(user,new com.carrental.modules.user.service.LicenseService.View(null,"TS4-SYNTHETIC","VN_2025","B",java.time.LocalDate.of(2030,1,1),false,null,0));
        LicensePhotoFixture.approved(licenses,user);
        for(String settlement:List.of("CUSTOMER_PAID","WAIVED")){
            clock.value=Instant.parse("2026-10-15T12:00:00Z");refreshTokens();Map c=claimed();String id=(String)c.get("id");
            var before=bookingPost("",userToken,newBooking());assertEquals(HttpStatus.CREATED,before.getStatusCode(),before.toString());
            clock.value=Instant.parse("2026-10-16T16:59:59Z");refreshTokens();assertEquals(0,((Number)((Map)profile(userToken).get("debt")).get("count")).intValue());
            clock.value=Instant.parse("2026-10-16T17:00:00Z");refreshTokens();
            var denied=bookingPost("",userToken,newBooking());assertEquals(HttpStatus.CONFLICT,denied.getStatusCode());assertEquals("ACCOUNT_HAS_DEBT",denied.getBody().get("code"));assertTrue(denied.getBody().get("message").toString().contains("1.500.000 VND"));
            Map debt=(Map)profile(userToken).get("debt");assertEquals(1,((Number)debt.get("count")).intValue());assertEquals(1500000,((Number)debt.get("total")).intValue());
            assertEquals("CLAIMED",read(id).get("status"));
            var currentTrip=createBookingFixture("IN_PROGRESS","hn","dn","hn",true,false);
            var returned=bookingPost("/"+currentTrip.bookingId+"/actions",staffDnToken,Map.of("next","RETURNED","version",0,"condition","Nhận xe khi khách còn công nợ"));
            assertEquals(HttpStatus.OK,returned.getStatusCode(),returned.toString());
            assertEquals("RETURNED",jdbc.queryForObject("select status from bookings where id=?",String.class,currentTrip.bookingId));
            assertEquals(HttpStatus.OK,settle(read(id),adminToken,settlement,1500000,"Căn cứ giải quyết").getStatusCode());
            assertEquals(0,((Number)((Map)profile(userToken).get("debt")).get("count")).intValue());
            var after=bookingPost("",userToken,newBooking());assertEquals(HttpStatus.CREATED,after.getStatusCode(),after.toString());
        }
    }
    @Test void companyPaidFineBecomesOverdueCompensationDebt(){
        var fix=createBookingFixture("COMPLETED","hn","dn","dn",true,true);
        var response=post("",adminToken,payload(fix,"2026-10-14"));assertEquals(HttpStatus.OK,response.getStatusCode());String id=(String)response.getBody().get("id");createdIds.add(id);Map c=read(id);
        var paid=post("/"+id+"/fine-payment",adminToken,Map.of("next","COMPANY_PAID","version",version(c),"evidence","Biên lai nộp thay"));assertEquals(HttpStatus.OK,paid.getStatusCode());
        assertEquals(HttpStatus.OK,claim(paid.getBody(),"2026-10-16").getStatusCode());
        clock.value=Instant.parse("2026-10-16T17:00:00Z");refreshTokens();
        assertEquals(1500000,((Number)((Map)profile(userToken).get("debt")).get("total")).intValue());
        var denied=bookingPost("",userToken,newBooking());assertEquals("ACCOUNT_HAS_DEBT",denied.getBody().get("code"));
    }
    @Test void disputedClaimCanBeReassessedWithNewDueDateAndFreshEmail(){
        Map c=claimed();String id=(String)c.get("id");
        assertEquals(HttpStatus.OK,post("/"+id+"/actions",userToken,Map.of("next","DISPUTED","version",version(c),"note","Cần xem lại")).getStatusCode());c=read(id);
        assertEquals(HttpStatus.OK,post("/"+id+"/actions",staffDnToken,Map.of("next","ASSESSED","version",version(c),"assessedDamage",1000000,"thirdPartyCoverage",0,"requestedAmount",1000000,"responsibilityBasis","Căn cứ mới","note","Đánh giá lại")).getStatusCode());c=read(id);
        assertEquals(HttpStatus.BAD_REQUEST,claim(c,null).getStatusCode());
        assertEquals(HttpStatus.OK,claim(c,"2026-10-18").getStatusCode());c=read(id);
        assertEquals(1000000,((Number)c.get("requestedAmount")).intValue());assertEquals("2026-10-18",((Map)c.get("claim")).get("dueDate"));
        org.mockito.Mockito.verify(sender,org.mockito.Mockito.times(2)).send(org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.eq("Yêu cầu bồi thường KDrive"),org.mockito.ArgumentMatchers.anyString());
        assertEquals(2,jdbc.queryForObject("select count(*) from incident_events where case_id=? and action='CLAIMED'",Integer.class,id));
    }

}
