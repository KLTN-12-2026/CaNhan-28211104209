package com.carrental;

import com.carrental.modules.user.service.*;
import com.carrental.modules.booking.service.BookingService;
import com.carrental.modules.payment.repository.PaymentRepository;
import com.carrental.modules.payment.service.*;
import com.carrental.modules.operation.service.DepositWorkflow;
import com.carrental.security.*;
import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.*;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.*;
import org.springframework.test.web.servlet.MockMvc;
import java.time.*;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/** QR DEMO HTTP tests - internal signed-protocol proof, not live merchant acceptance. */
@SpringBootTest(properties={"app.jwt-secret=qr-demo-test-only-secret-at-least-32-bytes", "app.seed-enabled=true", "app.seed-password=QRDemoTestOnly123!", "app.deposit-enabled=true", "app.deposit-method=DEMO_QR_MANUAL", "app.payment-reconcile-ms=86400000", "spring.jpa.properties.hibernate.type.preferred_instant_jdbc_type=TIMESTAMP"})
@AutoConfigureMockMvc
@Import(QrDemoHttpTest.TimeConfig.class)
class QrDemoHttpTest {
    static final Path ROOT;
    static {try{ROOT=Files.createTempDirectory("qr-demo-synthetic-photos-");}catch(Exception e){throw new IllegalStateException(e);}}
    @DynamicPropertySource static void database(DynamicPropertyRegistry r){
        String url=System.getenv("KDRIVE_TEST_DB_URL");
        if(url!=null)CancelBoundaryTest.verifySafeIsolatedDatabase(url,System.getenv("KDRIVE_TEST_REQUIRED_SCHEMA_PREFIX"),System.getenv("KDRIVE_TEST_FIXTURE_MARKER_TOKEN"),System.getenv("KDRIVE_TEST_DB_USER"),System.getenv("KDRIVE_TEST_DB_PASSWORD"));
        r.add("spring.datasource.url",()->url==null?"jdbc:h2:mem:qr-demo;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1":url);
        r.add("spring.datasource.username",()->url==null?"sa":System.getenv("KDRIVE_TEST_DB_USER"));r.add("spring.datasource.password",()->url==null?"":System.getenv("KDRIVE_TEST_DB_PASSWORD"));r.add("app.license-photo-directory",()->ROOT.toString());
    }
    static class FixtureClock extends Clock {Instant value=Instant.parse("2026-10-23T03:00:00Z");public ZoneId getZone(){return ZoneOffset.UTC;}public Clock withZone(ZoneId z){return this;}public Instant instant(){return value;}}
    @TestConfiguration static class TimeConfig {@Bean @Primary FixtureClock qrDemoClock(){return new FixtureClock();}}
    @Autowired MockMvc mvc;@Autowired ObjectMapper json;@Autowired JdbcTemplate jdbc;@Autowired FixtureClock clock;
    @Autowired LicenseService licenses;@Autowired BookingService bookings;@Autowired PaymentService payments;@Autowired DepositWorkflow workflow;@Autowired PaymentRepository repo;
    @org.springframework.boot.test.mock.mockito.SpyBean VnpayGateway gateway;
    @Autowired TokenService tokens;@Autowired AccountService accounts;
    @Autowired com.carrental.modules.operation.service.RentalWorkflow rental;
    @Autowired org.springframework.transaction.support.TransactionTemplate tx;
    final Actor user=new Actor("demo-user","USER","Synthetic"),staff=new Actor("demo-staff-dn","STAFF","Synthetic"),admin=new Actor("demo-admin","ADMIN","Synthetic");
    @org.springframework.boot.test.mock.mockito.SpyBean com.carrental.modules.contract.service.ContractService contracts;
    @BeforeEach void setup(){
        org.mockito.Mockito.reset(contracts);
        CancelBoundaryTest.verifySafeIsolatedDatabase(jdbc);
        for(String t:List.of("payment_events","payment_refunds","payment_transactions","reviews","incident_events","incident_cases","vehicle_handover_records","invoice_items","invoices","contracts","booking_status_history","bookings"))jdbc.update("delete from "+t);
        jdbc.update("update vehicles set current_branch_id='dn',status='ACTIVE' where id='v1'");clock.value=Instant.parse("2026-10-23T03:00:00Z");
        var old=licenses.mine(user);licenses.save(user,new LicenseService.View(null,"SYNTHETIC-QR-DEMO-NOT-REAL","VN_2025","B",LocalDate.of(2035,12,31),false,"PENDING",old==null?0:old.version()));LicensePhotoFixture.approved(licenses,user);
    }
    BookingService.View create(){return bookings.create(user,new BookingService.Input("v1","dn","dn",null,null,1300000L,LocalDate.of(2026,10,26),LocalDate.of(2026,10,28)));}
    BookingService.View current(String id){return bookings.view(bookings.require(user,id));}
    BookingService.View approve(){var b=create();return (BookingService.View)workflow.approve(staff,b.id(),b.version());}
    org.springframework.mock.web.MockHttpServletResponse post(Actor actor,String url,Object body)throws Exception {
        return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1"+url).header("Authorization","Bearer "+tokens.issue(accounts.require(actor.id()))).contentType("application/json").content(json.writeValueAsString(body))).andReturn().getResponse();
    }
    org.springframework.mock.web.MockHttpServletResponse get(Actor actor,String url)throws Exception {
        return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/v1"+url).header("Authorization","Bearer "+tokens.issue(accounts.require(actor.id())))).andReturn().getResponse();
    }
    Map<String,Object> input(String id,String ref,long amount,Instant time){return new LinkedHashMap<>(Map.of("transactionRef",ref,"amountVnd",amount,"transferTime",time.toString(),"transferNote",BookingService.requestCode(id),"sourceAccount","DEMO-PAYER","idempotencyKey","key-"+ref,"expectedVersion",current(id).version(),"verified",true));}
    void verify(String id,String ref,long amount)throws Exception {
        var response=post(staff,"/bookings/"+id+"/deposit/verify",input(id,ref,amount,clock.instant()));
        assertEquals(200,response.getStatus(),response.getContentAsString());
    }
    void report(String id)throws Exception {assertEquals(200,post(user,"/bookings/"+id+"/deposit/report",Map.of("idempotencyKey","report-"+id)).getStatus());}
    long count(String table,String id){return jdbc.queryForObject("select count(*) from "+table+" where booking_id=?",Long.class,id);}
    private JsonNode qrRead(Actor actor, String id, String endpoint) throws Exception {
        var response=get(actor,endpoint); assertEquals(200,response.getStatus(),response.getContentAsString());
        var data=json.readTree(response.getContentAsString());
        if(endpoint.equals("/bookings")) {
            for(var row:data) if(id.equals(row.path("id").asText())) return row.path("qrReconciliation");
            fail("Booking absent from authorized list");
        }
        return endpoint.endsWith("/deposit") ? data.path("qrReconciliation") : data.path("booking").path("qrReconciliation");
    }
    private List<Object> qrSnapshot() {
        return List.of(jdbc.queryForList("select * from bookings order by id"),jdbc.queryForList("select * from payment_transactions order by id"),
                jdbc.queryForList("select * from payment_refunds order by id"),jdbc.queryForList("select * from payment_events order by id"),
                jdbc.queryForList("select * from contracts order by id"),jdbc.queryForList("select * from booking_status_history order by id"));
    }
    @Test void reconciliationGetConsistentPrivateAndReadOnly() throws Exception {
        var b=approve(); report(b.id()); verify(b.id(),"READ-PARTIAL",100000);
        var before=qrSnapshot(); JsonNode expected=null;
        for(var actor:List.of(user,staff,admin)) for(var endpoint:List.of("/bookings","/bookings/"+b.id(),"/bookings/"+b.id()+"/deposit")) {
            var summary=qrRead(actor,b.id(),endpoint); assertFalse(summary.isMissingNode());
            if(expected==null) expected=summary; else assertEquals(expected,summary);
            assertEquals("RECEIVED_INCOMPLETE",summary.path("stage").asText());
            assertEquals(100000,summary.path("receivedAmount").asLong());assertEquals(290000,summary.path("shortfallAmount").asLong());
            assertFalse(summary.has("sourceAccount"));assertFalse(summary.has("transactionRef"));assertFalse(summary.has("actorId"));
        }
        assertEquals(before,qrSnapshot());
        assertNull(current(b.id()).qrReconciliation()); // Mutation/internal View remains unchanged.
    }
    @Test void reconciliationGetPreservesPermissionsAndDoesNotQueryUnauthorizedProjection() throws Exception {
        var b=approve();var wrong=new Actor("demo-staff-hn","STAFF","Other");
        jdbc.update("insert into users(id,email,password_hash,full_name,role,status,token_version,version) select 'qr-other-user','qr-other@example.test',password_hash,'Other fixture','USER','ACTIVE',0,0 from users where id='demo-user' and not exists(select 1 from users where id='qr-other-user')");
        var other=new Actor("qr-other-user","USER","Other");var before=qrSnapshot();
        for(var actor:List.of(wrong,other)) {
            for(var endpoint:List.of("/bookings/"+b.id(),"/bookings/"+b.id()+"/deposit")) assertEquals(404,get(actor,endpoint).getStatus());
            assertEquals(0,json.readTree(get(actor,"/bookings").getContentAsString()).size());
        }
        assertEquals(401,mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/v1/bookings/"+b.id())).andReturn().getResponse().getStatus());
        assertEquals(before,qrSnapshot());
    }
    @Test void reconciliationProjectionMapsRefundPresenceAndRetryWithoutChangingOldTotals() throws Exception {
        var b=approve();verify(b.id(),"READ-REFUND",100000);var payment=repo.forBooking(b.id()).getFirst();
        var refund=json.valueToTree(payments.createManualRefund(admin,payment.id(),100000,"Fixture refund"));
        payments.decide(admin,refund.path("id").asText(),refund.path("version").asLong(),0,"Decline fixture refund");
        repo.event(b.id(),payment.id(),"DEPOSIT_RETRY","Private diagnostic",admin.id(),clock.instant(),null);
        var response=json.readTree(get(user,"/bookings/"+b.id()+"/deposit").getContentAsString());
        assertEquals(100000,response.path("deposit").path("receivedAmount").asLong());
        assertEquals(290000,response.path("deposit").path("missingAmount").asLong());
        var summary=response.path("qrReconciliation");assertEquals(0,summary.path("eligibleAmount").asLong());assertEquals(390000,summary.path("shortfallAmount").asLong());
        assertEquals("NONE",summary.path("processingIssue").asText());
        assertFalse(summary.toString().contains("Private diagnostic"));
    }
    @Test void reconciliationOmittedForNonQrAndSharedClockAcrossList() throws Exception {
        var b=approve();var other=bookings.create(user,new BookingService.Input("v1","dn","dn",null,null,1300000L,LocalDate.of(2026,11,2),LocalDate.of(2026,11,4)));
        var rows=json.readTree(get(user,"/bookings").getContentAsString());assertEquals(2,rows.size());
        assertEquals(rows.get(0).path("qrReconciliation").path("checkedAt"),rows.get(1).path("qrReconciliation").path("checkedAt"));
        for(String update:List.of("deposit_required=false","deposit_required=true,deposit_method='VNPAY_SANDBOX'")) {
            jdbc.update("update bookings set "+update+" where id=?",other.id());
            for(String endpoint:List.of("/bookings","/bookings/"+other.id(),"/bookings/"+other.id()+"/deposit"))
                assertTrue(qrRead(user,other.id(),endpoint).isMissingNode());
        }
        assertFalse(qrRead(user,b.id(),"/bookings").isMissingNode());
    }
    @Test void authenticatedFullFlowAndOneContract()throws Exception {
        var b=approve();assertEquals("DEMO_QR_MANUAL",b.deposit().method());assertEquals(390000,b.deposit().amount());
        var payload=get(user,"/bookings/"+b.id()+"/deposit/qr-payload");assertEquals(200,payload.getStatus());
        assertEquals("KDRIVE_DEMO|"+BookingService.requestCode(b.id())+"|390000",json.readTree(payload.getContentAsString()).path("payload").asText());
        report(b.id());verify(b.id(),"A",390000);verify(b.id(),"A",390000);
        assertEquals("CONFIRMED",current(b.id()).status());assertEquals(390000,current(b.id()).deposit().appliedAmount());assertEquals(1,count("contracts",b.id()));assertEquals(1,count("payment_transactions",b.id()));
    }
    /** L7: a deposit contract uses the numbered terms, states the deposit and the remaining rent, and follows the booking's own policy. */
    @Test void depositContractStatesTheDepositRemainingRentAndTheBookingsOwnCancellationRules()throws Exception {
        var b=approve();verify(b.id(),"A",390000);assertEquals("CONFIRMED",current(b.id()).status());
        var row=json.readTree(get(user,"/bookings/"+b.id()+"/contract").getContentAsString()).get(0);
        assertEquals("contract-2026-11-12",row.path("terms_version").asText());
        var s=json.readTree(row.path("snapshot").asText());
        assertEquals(com.carrental.modules.booking.service.DepositPolicy.QR_VERSION,s.at("/deposit/policy").asText());
        assertEquals(390000,s.path("depositAmount").asLong());assertEquals(910000,s.path("remainingRent").asLong());
        var pay=s.at("/articles/1/clauses").toString();var cancel=s.at("/articles/2/clauses").toString();
        assertTrue(pay.contains("390.000 đ")&&pay.contains("910.000 đ"),pay);
        assertTrue(cancel.contains("Hủy dưới 24 giờ trước mốc nhận (liên hệ nhân viên chi nhánh nhận): hoàn toàn bộ cọc.")&&cancel.contains("cọc giữ chỗ không được hoàn"),cancel);
        assertFalse(cancel.contains("0–100%"),cancel);

        setup();var legacy=approve();legacyPolicy(legacy.id());verify(legacy.id(),"B",390000);
        var old=json.readTree(json.readTree(get(user,"/bookings/"+legacy.id()+"/contract").getContentAsString()).get(0).path("snapshot").asText());
        assertTrue(old.at("/articles/2/clauses").toString().contains("quản trị viên quyết định mức hoàn 0–100%"));
        assertEquals(com.carrental.modules.booking.service.DepositPolicy.QR_VERSION_V1,old.at("/deposit/policy").asText());
    }
    @Test void partialReceiptsAccumulateWithoutDoubleAllocation()throws Exception {
        var b=approve();verify(b.id(),"A",200000);assertEquals("PENDING",current(b.id()).status());assertEquals(190000,current(b.id()).deposit().missingAmount());
        verify(b.id(),"B",190000);assertEquals("CONFIRMED",current(b.id()).status());assertEquals(390000,current(b.id()).deposit().appliedAmount());assertEquals(1,count("contracts",b.id()));
    }
    org.springframework.mock.web.MockHttpServletResponse adminSearch(Actor actor,String q)throws Exception {
        return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/v1/admin/payments").param("q",q).header("Authorization","Bearer "+tokens.issue(accounts.require(actor.id())))).andReturn().getResponse();
    }
    java.util.Set<String> refs(JsonNode rows){var out=new java.util.TreeSet<String>();rows.forEach(r->out.add(r.path("providerTransaction").asText()));return out;}
    @Test void adminServerSearchReachesBeyondRecentHistoryWithLiteralWildcards()throws Exception {
        // D2: an old receipt pushed out of the 200 most recent rows stays findable by server-side prefix search.
        var b=approve();verify(b.id(),"OLD-REF_1",500000);var old=repo.forBooking(b.id()).getFirst();
        Instant base=clock.instant().plusSeconds(60);
        for(int i=0;i<205;i++) jdbc.update("insert into payment_transactions(id,booking_id,amount,status,created_at,expires_at,provider_transaction,applied,version) values(?,?,?,?,?,?,?,false,0)",
            String.format("bulk%028d",i),b.id(),1000,"FAILED",java.sql.Timestamp.from(base.plusSeconds(i)),java.sql.Timestamp.from(base.plusSeconds(i)),"BULK-"+i);
        var recent=json.readTree(get(admin,"/admin/payments").getContentAsString());
        assertEquals(200,recent.get("payments").size());assertFalse(refs(recent.get("payments")).contains("OLD-REF_1"));assertFalse(recent.has("search"),"no query keeps the old response");
        for(String q:List.of("old-ref_","OLD-REF","  Old-Ref_1  ")) {
            var r=adminSearch(admin,q);assertEquals(200,r.getStatus(),q);var found=json.readTree(r.getContentAsString());
            assertEquals(java.util.Set.of("OLD-REF_1"),refs(found.get("payments")),q);
            assertTrue(java.util.stream.StreamSupport.stream(found.get("refunds").spliterator(),false).anyMatch(x->x.get("paymentId").asText().equals(old.id())&&x.get("kind").asText().equals("EXCESS")),"refunds of the matched receipt are included: "+q);
            assertEquals(q.strip(),found.get("search").get("query").asText());assertFalse(found.get("search").get("truncated").asBoolean());
            assertEquals(0,found.get("refundableAmounts").get(old.id()).asLong());
            assertTrue(found.get("refundPayments").size()>=1);
        }
        for(String literal:List.of("old-re_","old-ref%","%%%","!!!","___")) {
            var r=adminSearch(admin,literal);assertEquals(200,r.getStatus(),literal);
            assertEquals(0,json.readTree(r.getContentAsString()).get("payments").size(),"wildcard must be literal: "+literal);
        }
        var byBooking=json.readTree(adminSearch(admin,b.id().substring(0,8)).getContentAsString());
        assertEquals(200,byBooking.get("payments").size());assertTrue(byBooking.get("search").get("truncated").asBoolean(),"capped results are flagged");
        assertEquals(400,adminSearch(admin,"ab").getStatus());assertEquals(400,adminSearch(admin,"x".repeat(65)).getStatus());
        var blank=json.readTree(adminSearch(admin,"   ").getContentAsString());assertFalse(blank.has("search"));assertEquals(200,blank.get("payments").size());
        for(Actor other:List.of(user,staff)) assertEquals(403,adminSearch(other,"old-ref").getStatus(),other.role());
        assertEquals(206,count("payment_transactions",b.id()),"search is read-only");
    }
    /** Confirmed booking cancelled by Admin as a late customer cancellation (within 24h of the pickup day). */
    /** L6: bookings created before policy v2 keep the Admin 0–100% decision; the legacy tests pin the saved v1 policy. */
    void legacyPolicy(String id){assertEquals(1,jdbc.update("update bookings set deposit_policy=? where id=?",com.carrental.modules.booking.service.DepositPolicy.QR_VERSION_V1,id));}
    BookingService.View lateCustomerCancelled(String ref)throws Exception {
        var b=approve();legacyPolicy(b.id());verify(b.id(),ref,390000);assertEquals("CONFIRMED",current(b.id()).status());
        clock.value=Instant.parse("2026-10-25T05:00:00Z"); // 12h before the start of the pickup day (Vietnam)
        var c=current(b.id());rental.apply(admin,b.id(),new BookingService.Action("CANCELLED",c.version(),"Synthetic late cancellation",null,false,false,"LATE_CUSTOMER"));
        assertEquals("CANCELLED",current(b.id()).status());
        var pending=repo.refunds(b.id());assertEquals(1,pending.size());assertEquals("REQUESTED",pending.getFirst().status());assertEquals("LATE_CUSTOMER",pending.getFirst().kind());
        return current(b.id());
    }
    @Test void lateReceiptOnCancelledBookingNeverOverridesThePendingAdminDecisionOnEarlierMoney()throws Exception {
        // D3-pre: a receipt recorded after a late cancellation must not auto-approve a full refund of the earlier receipt.
        var b=lateCustomerCancelled("EARLY-A");var earlier=repo.forBooking(b.id()).getFirst();
        clock.value=clock.value.plusSeconds(600);
        var late=input(b.id(),"AFTER-B",100000,clock.instant().minusSeconds(60));
        assertEquals(200,post(staff,"/bookings/"+b.id()+"/deposit/verify",late).getStatus());
        var forEarlier=repo.refunds(b.id()).stream().filter(r->r.paymentId().equals(earlier.id())).toList();
        assertEquals(1,forEarlier.size(),"earlier receipt keeps only its pending Admin decision");
        assertEquals("REQUESTED",forEarlier.getFirst().status());assertEquals("LATE_CUSTOMER",forEarlier.getFirst().kind());
        assertEquals(0,repo.reserved(earlier.id(),null),"no automatic reservation on the earlier receipt");
        var newer=repo.forBooking(b.id()).stream().filter(p->"AFTER-B".equals(p.providerTransaction())).findFirst().orElseThrow();
        var forNewer=repo.refunds(b.id()).stream().filter(r->r.paymentId().equals(newer.id())).toList();
        assertEquals(1,forNewer.size());assertEquals("APPROVED",forNewer.getFirst().status());assertEquals(100000,forNewer.getFirst().amount());
        assertEquals("CANCELLED",current(b.id()).status());assertEquals(1,count("contracts",b.id()));
    }
    Instant closedAt(String id){return jdbc.queryForObject("select max(occurred_at) from booking_status_history where booking_id=? and next_status in ('CANCELLED','REJECTED')",java.sql.Timestamp.class,id).toInstant();}
    PaymentRepository.Refund refundOf(String bookingId,String ref){
        var p=repo.forBooking(bookingId).stream().filter(x->ref.equals(x.providerTransaction())).findFirst().orElseThrow();
        var rs=repo.refunds(bookingId).stream().filter(r->r.paymentId().equals(p.id())).toList();assertEquals(1,rs.size(),ref);return rs.getFirst();
    }
    void lateReceipt(String id,String ref,long amount,Instant transfer)throws Exception {
        assertEquals(200,post(staff,"/bookings/"+id+"/deposit/verify",input(id,ref,amount,transfer)).getStatus(),ref);
    }
    @Test void receiptAfterLateCancellationFollowsTransferTimeAgainstTheClosure()throws Exception {
        // D3 phương án 2: before closure -> cancellation policy (LATE_CUSTOMER: Admin decides); at/after closure -> full refund.
        var b=lateCustomerCancelled("EARLY-A");Instant closed=closedAt(b.id());var approved=b.deposit().approvedAt();
        clock.value=closed.plusSeconds(3600);
        lateReceipt(b.id(),"BEFORE-1",120000,closed.minusSeconds(1));
        lateReceipt(b.id(),"AT-2",80000,closed);
        lateReceipt(b.id(),"AFTER-3",50000,closed.plusSeconds(1));
        assertTrue(closed.minusSeconds(1).isAfter(approved),"fixture transfer time is after approval");
        var before=refundOf(b.id(),"BEFORE-1");assertEquals("REQUESTED",before.status());assertEquals("LATE_CUSTOMER",before.kind());assertEquals(120000,before.amount());
        var at=refundOf(b.id(),"AT-2");assertEquals("APPROVED",at.status());assertEquals("UNAPPLIED",at.kind());assertEquals(80000,at.amount());
        var after=refundOf(b.id(),"AFTER-3");assertEquals("APPROVED",after.status());assertEquals("UNAPPLIED",after.kind());assertEquals(50000,after.amount());
        var earlier=refundOf(b.id(),"EARLY-A");assertEquals("REQUESTED",earlier.status());assertEquals("LATE_CUSTOMER",earlier.kind());
        // Admin keeps the 0-100% decision on money transferred before the closure.
        payments.decide(admin,before.id(),before.version(),60000,"Synthetic 50% decision");
        assertEquals("APPROVED",repo.refund(before.id()).status());assertEquals(60000,repo.refund(before.id()).amount());
        assertEquals("CANCELLED",current(b.id()).status());assertEquals(1,count("contracts",b.id()));
        for(var p:repo.forBooking(b.id())) if(!"EARLY-A".equals(p.providerTransaction())) assertEquals(0,p.appliedAmount(),"late money is never applied");
    }
    @Test void receiptAfterEarlyCancellationOrRejectionIsRefundedInFullUnderTheBookingPolicy()throws Exception {
        // EARLY_USER: before closure -> full refund under the early-cancellation policy; after -> full UNAPPLIED.
        var b=approve();var approved=b.deposit().approvedAt();clock.value=approved.plusSeconds(300);
        var c=current(b.id());rental.apply(user,b.id(),new BookingService.Action("CANCELLED",c.version(),"Synthetic early cancellation",null,false,false,null));
        assertEquals("CANCELLED",current(b.id()).status());Instant closed=closedAt(b.id());clock.value=closed.plusSeconds(600);
        lateReceipt(b.id(),"E-BEFORE",100000,closed.minusSeconds(60));lateReceipt(b.id(),"E-AFTER",70000,closed.plusSeconds(60));
        var eb=refundOf(b.id(),"E-BEFORE");assertEquals("APPROVED",eb.status());assertEquals("EARLY_USER",eb.kind());assertEquals(100000,eb.amount());
        var ea=refundOf(b.id(),"E-AFTER");assertEquals("APPROVED",ea.status());assertEquals("UNAPPLIED",ea.kind());assertEquals(70000,ea.amount());
        // REJECTED by the pickup branch (BUSINESS): before -> BUSINESS full; after -> UNAPPLIED full.
        clock.value=Instant.parse("2026-10-23T03:00:00Z");
        var r=bookings.create(user,new BookingService.Input("v1","dn","dn",null,null,1300000L,LocalDate.of(2026,10,29),LocalDate.of(2026,10,31)));
        r=(BookingService.View)workflow.approve(staff,r.id(),r.version());clock.value=r.deposit().approvedAt().plusSeconds(300);
        rental.apply(staff,r.id(),new BookingService.Action("REJECTED",current(r.id()).version(),"Synthetic rejection",null,false,false,null));
        assertEquals("REJECTED",current(r.id()).status());Instant rejected=closedAt(r.id());clock.value=rejected.plusSeconds(600);
        lateReceipt(r.id(),"R-BEFORE",90000,rejected.minusSeconds(60));lateReceipt(r.id(),"R-AFTER",40000,rejected);
        var rb=refundOf(r.id(),"R-BEFORE");assertEquals("APPROVED",rb.status());assertEquals("BUSINESS",rb.kind());assertEquals(90000,rb.amount());
        var ra=refundOf(r.id(),"R-AFTER");assertEquals("APPROVED",ra.status());assertEquals("UNAPPLIED",ra.kind());assertEquals(40000,ra.amount());
        assertEquals(0,count("contracts",r.id()));assertEquals("REJECTED",current(r.id()).status());
    }
    @Test void customerSeesOnlyTheAdminCustomerNoteNeverTheInternalReason()throws Exception {
        // QR-D4 (phương án C): reason stays internal; customerNote is the only decision text the owner receives.
        var b=lateCustomerCancelled("D4-A");var pending=repo.refunds(b.id()).getFirst();assertNull(pending.customerNote(),"automatic refunds carry no customer note");
        var bad=new LinkedHashMap<String,Object>(Map.of("expectedVersion",pending.version(),"amount",100000,"reason","Internal: customer called late","customerNote","x".repeat(501)));
        assertEquals(400,post(admin,"/admin/refunds/"+pending.id()+"/decide",bad).getStatus());assertEquals("REQUESTED",repo.refund(pending.id()).status());
        var ok=new LinkedHashMap<String,Object>(Map.of("expectedVersion",pending.version(),"amount",195000,"reason","Internal: customer called late, policy 50%","customerNote","  Hoàn 50% theo chính sách hủy sát giờ.  "));
        assertEquals(200,post(admin,"/admin/refunds/"+pending.id()+"/decide",ok).getStatus());
        var decided=repo.refund(pending.id());assertEquals("Hoàn 50% theo chính sách hủy sát giờ.",decided.customerNote());assertEquals("Internal: customer called late, policy 50%",decided.reason());
        var customer=json.readTree(get(user,"/bookings/"+b.id()+"/deposit").getContentAsString()).get("refunds").get(0);
        assertEquals("Hoàn 50% theo chính sách hủy sát giờ.",customer.get("customerNote").asText());assertFalse(customer.has("reason"));
        assertFalse(customer.toString().contains("Internal"),"internal reason never reaches the customer");
        for(Actor operator:List.of(staff,admin)) {
            var row=json.readTree(get(operator,"/bookings/"+b.id()+"/deposit").getContentAsString()).get("refunds").get(0);
            assertEquals("Internal: customer called late, policy 50%",row.get("reason").asText());assertEquals("Hoàn 50% theo chính sách hủy sát giờ.",row.get("customerNote").asText());
        }
        // Manual request: blank note is stored as no note; decision may add one.
        var c=approve();verify(c.id(),"D4-M",200000);var pay=repo.forBooking(c.id()).getFirst();
        var created=json.readTree(post(admin,"/admin/refunds/create-manual",new LinkedHashMap<String,Object>(Map.of("paymentId",pay.id(),"amount",50000,"reason","Internal manual","customerNote","   "))).getContentAsString());
        assertTrue(created.get("customerNote").isNull());
        var withNote=post(admin,"/admin/refunds/create-manual",new LinkedHashMap<String,Object>(Map.of("paymentId",pay.id(),"amount",50000,"reason","Internal manual","customerNote","Ghi chú cho khách"))).getStatus();
        assertEquals(409,withNote,"one manual request per receipt is unchanged");
        assertEquals(403,post(staff,"/admin/refunds/"+created.get("id").asText()+"/decide",new LinkedHashMap<String,Object>(Map.of("expectedVersion",0,"amount",0,"reason","x","customerNote","y"))).getStatus());
    }
    @Test void depositLedgerIsRoleScopedForTheCustomer()throws Exception {
        // D1: same booking, same data; the owner gets no internal identities, idempotency keys or internal event log.
        var b=approve();verify(b.id(),"A",200000);
        var created=(PaymentRepository.Refund)payments.createManualRefund(admin,repo.forBooking(b.id()).getFirst().id(),50000,"Synthetic manual request");
        payments.decide(admin,created.id(),created.version(),50000,"Synthetic decision");
        var customer=json.readTree(get(user,"/bookings/"+b.id()+"/deposit").getContentAsString());
        assertFalse(customer.has("events"),"USER must not receive the internal event log");
        var pay=customer.get("payments").get(0);
        for(String hidden:List.of("verifierId","idempotencyKey","version","applied","expiresAt","providerPayDate")) assertFalse(pay.has(hidden),"USER payment exposes "+hidden);
        for(String kept:List.of("id","amount","status","appliedAmount","providerTransaction","transferTime","transferNote","sourceAccount","verifiedAt")) assertTrue(pay.has(kept),"USER payment misses "+kept);
        assertEquals(200000,pay.get("amount").asLong());assertEquals(0,pay.get("appliedAmount").asLong());assertEquals("A",pay.get("providerTransaction").asText());
        var refund=customer.get("refunds").get(0);
        for(String hidden:List.of("approvedBy","requestDate","version","reason")) assertFalse(refund.has(hidden),"USER refund exposes "+hidden);
        for(String kept:List.of("id","amount","status","kind","customerNote","approvedAt")) assertTrue(refund.has(kept),"USER refund misses "+kept);
        assertEquals(50000,refund.get("amount").asLong());assertEquals("MANUAL_EXCESS",refund.get("kind").asText());assertEquals("APPROVED",refund.get("status").asText());
        assertFalse(customer.toString().contains(staff.id()),"USER ledger leaks the verifier id");
        assertFalse(customer.toString().contains(admin.id()),"USER ledger leaks the approver id");
        assertFalse(customer.toString().contains("key-A"),"USER ledger leaks the idempotency key");
        assertTrue(customer.has("qrReconciliation"));assertTrue(customer.has("deposit"));
        for(Actor operator:List.of(staff,admin)) {
            var full=json.readTree(get(operator,"/bookings/"+b.id()+"/deposit").getContentAsString());
            assertTrue(full.get("events").size()>0,operator.role()+" keeps events");
            assertEquals(staff.id(),full.get("payments").get(0).get("verifierId").asText());
            assertEquals("key-A",full.get("payments").get(0).get("idempotencyKey").asText());
            assertEquals(admin.id(),full.get("refunds").get(0).get("approvedBy").asText());
        }
    }
    @Test void excessRefundThenEarlyCancellationNeverExceedsReceived()throws Exception {
        var b=approve();verify(b.id(),"A",500000);var p=repo.forBooking(b.id()).getFirst();assertEquals(390000,p.appliedAmount());assertEquals(110000,current(b.id()).deposit().excessAmount());
        var r=repo.refundForPayment(p.id()).orElseThrow();assertEquals(110000,r.amount());payments.processManualRefund(admin,r.id());
        var processing=repo.refund(r.id());payments.completeManualRefund(admin,r.id(),"DEMO-PAYER","REF1",clock.instant(),processing.version());
        var c=current(b.id());rental.apply(user,b.id(),new BookingService.Action("CANCELLED",c.version(),"Early test",null,false,false));
        assertEquals(500000,repo.reserved(p.id(),null));assertEquals(2,repo.refunds(b.id()).size());
    }
    @Test void extraReceiptsOnAConfirmedBookingNeverRefundEarlierMoneyTwice()throws Exception {
        // B1/NV9: settling an extra receipt rescans every receipt; each receipt must still keep exactly one refund.
        var b=approve();verify(b.id(),"NV9-A",500000);assertEquals("CONFIRMED",current(b.id()).status());
        var first=refundOf(b.id(),"NV9-A");assertEquals(110000,first.amount());assertEquals("EXCESS",first.kind());
        verify(b.id(),"NV9-B",70000);
        payments.processManualRefund(admin,first.id());var processing=repo.refund(first.id());
        payments.completeManualRefund(admin,first.id(),"DEMO-PAYER","NV9-DONE",clock.instant(),processing.version());
        verify(b.id(),"NV9-C",30000);workflow.settleQr(b.id(),null);
        assertEquals(110000,refundOf(b.id(),"NV9-A").amount());assertEquals("SUCCEEDED",refundOf(b.id(),"NV9-A").status());
        assertEquals(70000,refundOf(b.id(),"NV9-B").amount());assertEquals(30000,refundOf(b.id(),"NV9-C").amount());
        assertEquals(3,repo.refunds(b.id()).size());assertEquals(390000,current(b.id()).deposit().appliedAmount());assertEquals(1,count("contracts",b.id()));
    }
    @Test void automaticRefundNextToAPendingManualRequestNeverExceedsTheReceipt()throws Exception {
        // B1/NV9: a manual request still waiting does not reserve money, so confirmation refunds the whole unused receipt;
        // the waiting request can then only be declined.
        var b=approve();verify(b.id(),"NV9-PART",100000);var part=repo.forBooking(b.id()).getFirst();
        assertEquals(200,post(admin,"/admin/refunds/create-manual",Map.of("paymentId",part.id(),"amount",50000,"reason","Synthetic pending")).getStatus());
        verify(b.id(),"NV9-FULL",390000);assertEquals("CONFIRMED",current(b.id()).status());
        verify(b.id(),"NV9-EXTRA",20000);
        var all=repo.refunds(b.id()).stream().filter(r->r.paymentId().equals(part.id())).toList();assertEquals(2,all.size());
        var waiting=all.stream().filter(r->"REQUESTED".equals(r.status())).findFirst().orElseThrow();
        assertEquals(100000,repo.reserved(part.id(),null));
        assertEquals(400,post(admin,"/admin/refunds/"+waiting.id()+"/decide",Map.of("expectedVersion",waiting.version(),"amount",1,"reason","Synthetic over")).getStatus());
        assertEquals(200,post(admin,"/admin/refunds/"+waiting.id()+"/decide",Map.of("expectedVersion",waiting.version(),"amount",0,"reason","Synthetic covered")).getStatus());
        assertEquals(100000,repo.reserved(part.id(),null));assertEquals("DECLINED",repo.refund(waiting.id()).status());
    }
    @Test void partialExpiryRefundsActualReceivedNotMissingBalance()throws Exception {
        var b=approve();verify(b.id(),"A",200000);clock.value=b.deposit().reviewDueAt();workflow.settleQr(b.id(),null);
        assertEquals("EXPIRED",current(b.id()).status());assertEquals(200000,repo.refunds(b.id()).getFirst().amount());assertEquals(0,count("contracts",b.id()));
    }
    @Test void transferAtPaymentDeadlineIsLateEvenWithReviewExtension()throws Exception {
        var b=approve();report(b.id());clock.value=b.deposit().paymentDueAt();verify(b.id(),"A",390000);
        assertEquals("PENDING",current(b.id()).status());assertEquals(0,current(b.id()).deposit().appliedAmount());assertEquals(390000,repo.refunds(b.id()).getFirst().amount());
    }
    @Test void timelyReceiptVerifiedDuringReviewSucceeds()throws Exception {
        var b=approve();report(b.id());var request=input(b.id(),"A",390000,clock.instant());clock.value=b.deposit().paymentDueAt().plusSeconds(1);
        assertEquals(200,post(staff,"/bookings/"+b.id()+"/deposit/verify",request).getStatus());assertEquals("CONFIRMED",current(b.id()).status());
    }
    @Test void reviewDeadlineDoesNotReclaimSlot()throws Exception {
        var b=approve();report(b.id());var request=input(b.id(),"A",390000,clock.instant());clock.value=current(b.id()).deposit().reviewDueAt();
        assertEquals(200,post(staff,"/bookings/"+b.id()+"/deposit/verify",request).getStatus());assertEquals("EXPIRED",current(b.id()).status());assertEquals(390000,repo.refunds(b.id()).getFirst().amount());
    }
    @Test void repeatedReportsAndApprovalNeverExtendDeadline()throws Exception {
        var b=approve();report(b.id());var first=current(b.id());report(b.id());clock.value=clock.value.plusSeconds(30);
        workflow.approve(staff,b.id(),current(b.id()).version());assertEquals(first.expiresAt(),current(b.id()).expiresAt());assertEquals(1,jdbc.queryForObject("select count(*) from payment_events where booking_id=? and kind='TRANSFER_REPORTED'",Integer.class,b.id()));
    }
    @Test void reportAtDeadlineRejectedAndDoesNotChangeHold()throws Exception {
        var b=approve();clock.value=b.deposit().paymentDueAt();assertEquals(409,post(user,"/bookings/"+b.id()+"/deposit/report",Map.of()).getStatus());assertNull(current(b.id()).deposit().reportedAt());
    }
    @Test void invalidLicenseKeepsReceiptAndQueuesRefund()throws Exception {
        var b=approve();var l=licenses.mine(user);licenses.save(user,new LicenseService.View(null,"SYNTHETIC-CHANGED","VN_2025","B",l.expiresOn(),false,"PENDING",l.version()));
        verify(b.id(),"A",390000);assertEquals(1,count("payment_transactions",b.id()));assertEquals("PENDING",current(b.id()).status());assertEquals(390000,repo.refunds(b.id()).getFirst().amount());assertEquals(0,count("contracts",b.id()));
    }
    @Autowired PaymentSettings paymentSettings;
    @Test void disabledNewDepositsKeepExistingQrReadsAndSettlement() throws Exception {
        var b=approve();
        Object previous=org.springframework.test.util.ReflectionTestUtils.getField(bookings,"depositEnabled");
        boolean enabled=paymentSettings.enabled;
        try {
            // Simulate restart with the creation flag disabled; keep the persisted QR snapshot.
            org.springframework.test.util.ReflectionTestUtils.setField(bookings,"depositEnabled",false);
            org.springframework.test.util.ReflectionTestUtils.setField(paymentSettings,"enabled",false);
            assertFalse(paymentSettings.acceptingNew());
            var quote=bookings.quote(user,new BookingService.Input("v1","dn","dn",null,null,1300000L,LocalDate.of(2026,11,5),LocalDate.of(2026,11,7)));
            assertFalse(quote.deposit().required());
            var before=qrSnapshot();
            for(var endpoint:List.of("/bookings","/bookings/"+b.id(),"/bookings/"+b.id()+"/deposit"))
                assertEquals("AWAITING_TRANSFER",qrRead(user,b.id(),endpoint).path("stage").asText());
            assertEquals(before,qrSnapshot());
            var response=get(user,"/bookings/"+b.id()+"/deposit");assertEquals(200,response.getStatus());
            assertFalse(json.readTree(response.getContentAsString()).path("acceptingNew").asBoolean(true));
            report(b.id());verify(b.id(),"FLAG-OFF-OLD-QR",390000);
            assertEquals("CONFIRMED",current(b.id()).status());assertEquals(1,count("contracts",b.id()));
            assertEquals("APPLIED",qrRead(user,b.id(),"/bookings/"+b.id()).path("stage").asText());
        } finally {
            org.springframework.test.util.ReflectionTestUtils.setField(bookings,"depositEnabled",previous);
            org.springframework.test.util.ReflectionTestUtils.setField(paymentSettings,"enabled",enabled);
        }
    }
    @Test void contractFailureRetainsMoneyAndRecoveryIssuesOnce()throws Exception {
        var b=approve();org.mockito.Mockito.doThrow(new IllegalStateException("Synthetic contract failure")).when(contracts).issueDeposit(org.mockito.ArgumentMatchers.any());
        verify(b.id(),"A",390000);assertEquals(1,count("payment_transactions",b.id()));assertEquals("PENDING",current(b.id()).status());assertEquals(0,current(b.id()).deposit().appliedAmount());assertEquals(0,count("contracts",b.id()));
        var before=qrSnapshot();
        for(var endpoint:List.of("/bookings","/bookings/"+b.id(),"/bookings/"+b.id()+"/deposit")) {
            var summary=qrRead(staff,b.id(),endpoint);
            assertEquals("AWAITING_APPLICATION",summary.path("stage").asText());
            assertEquals("RETRY_REQUIRED",summary.path("processingIssue").asText());
            assertEquals(390000,summary.path("receivedAmount").asLong());
        }
        assertEquals(before,qrSnapshot());
        org.mockito.Mockito.doCallRealMethod().when(contracts).issueDeposit(org.mockito.ArgumentMatchers.any());workflow.settleQr(b.id(),repo.forBooking(b.id()).getFirst().id());assertEquals("CONFIRMED",current(b.id()).status());assertEquals(1,count("contracts",b.id()));
        workflow.settleQr(b.id(),repo.forBooking(b.id()).getFirst().id());
        var summary=qrRead(user,b.id(),"/bookings/"+b.id()+"/deposit");
        assertEquals("APPLIED",summary.path("stage").asText());assertEquals("NONE",summary.path("processingIssue").asText());
        assertEquals(1,count("contracts",b.id()));assertEquals(1,count("payment_transactions",b.id()));
    }
    @Test void wrongActorBranchMemoAndMalformedReceiptRejected()throws Exception {
        var b=approve();var req=input(b.id(),"A",390000,clock.instant());
        assertEquals(403,post(user,"/bookings/"+b.id()+"/deposit/verify",req).getStatus());assertEquals(403,post(admin,"/bookings/"+b.id()+"/deposit/verify",req).getStatus());
        req.put("transferNote","WRONG");assertEquals(400,post(staff,"/bookings/"+b.id()+"/deposit/verify",req).getStatus());req.put("transferTime",null);assertEquals(400,post(staff,"/bookings/"+b.id()+"/deposit/verify",req).getStatus());assertEquals(0,count("payment_transactions",b.id()));
    }
    @Test void idempotencyRejectsChangedPayloadAndDuplicateBankReference()throws Exception {
        var b=approve();verify(b.id(),"A",100000);var req=input(b.id(),"A",200000,clock.instant());assertEquals(409,post(staff,"/bookings/"+b.id()+"/deposit/verify",req).getStatus());req.put("idempotencyKey","new-key");assertEquals(409,post(staff,"/bookings/"+b.id()+"/deposit/verify",req).getStatus());assertEquals(1,count("payment_transactions",b.id()));
        var other=bookings.create(user,new BookingService.Input("v1","dn","dn",null,null,1300000L,LocalDate.of(2026,11,2),LocalDate.of(2026,11,4)));
        workflow.approve(staff,other.id(),other.version());
        var otherReceipt=input(other.id(),"A",100000,clock.instant());otherReceipt.put("idempotencyKey","other-booking-key");
        assertEquals(409,post(staff,"/bookings/"+other.id()+"/deposit/verify",otherReceipt).getStatus());
        assertEquals(0,count("payment_transactions",other.id()));assertEquals(100000,current(b.id()).deposit().receivedAmount());
    }
    @Test void receiptValidationRejectsMalformedAndNonIntegerAmounts()throws Exception {
        var b=approve();String endpoint="/bookings/"+b.id()+"/deposit/verify";
        for(var invalid:List.of(
            Map.entry("transactionRef", " "), Map.entry("transactionRef", "X".repeat(31)),
            Map.entry("sourceAccount", " "), Map.entry("sourceAccount", "X".repeat(101)),
            Map.entry("idempotencyKey", " "), Map.entry("idempotencyKey", "X".repeat(65)),
            Map.entry("verified", false), Map.entry("amountVnd", 0), Map.entry("amountVnd", -1),
            Map.entry("amountVnd", new java.math.BigDecimal("1.5")),
            Map.entry("amountVnd", "100000"),
            Map.entry("amountVnd", new java.math.BigInteger("9223372036854775808")),
            Map.entry("transferTime", clock.instant().plusSeconds(1).toString()),
            Map.entry("transferTime", clock.instant().minusSeconds(1).toString()))) {
            var req=input(b.id(),"VALIDATION",100000,clock.instant());req.put(invalid.getKey(),invalid.getValue());
            assertEquals(400,post(staff,endpoint,req).getStatus(),invalid.getKey()+" invalid: "+invalid.getValue());
            assertEquals(0,count("payment_transactions",b.id()));assertEquals(0,count("contracts",b.id()));
        }
    }
    @Test void exactReplayWithOldVersionKeepsSingleReceiptAndSummaryCorrelation()throws Exception {
        var b=approve();var first=input(b.id(),"PARTIAL",100000,clock.instant());
        assertEquals(200,post(staff,"/bookings/"+b.id()+"/deposit/verify",first).getStatus());
        assertEquals(200,post(staff,"/bookings/"+b.id()+"/deposit/verify",first).getStatus());
        assertEquals(1,count("payment_transactions",b.id()));assertEquals(0,count("contracts",b.id()));
        var last=input(b.id(),"FULL",290000,clock.instant());
        var response=post(staff,"/bookings/"+b.id()+"/deposit/verify",last);assertEquals(200,response.getStatus());
        var body=json.readTree(response.getContentAsString());assertEquals(b.id(),body.get("id").asText());assertFalse(body.has("booking"));assertFalse(body.has("payments"));
        assertEquals(200,post(staff,"/bookings/"+b.id()+"/deposit/verify",last).getStatus());
        assertEquals(2,count("payment_transactions",b.id()));assertEquals(1,count("contracts",b.id()));
        assertEquals(2,jdbc.queryForObject("select count(*) from payment_events where booking_id=? and kind='PAYMENT_RECEIVED'",Integer.class,b.id()));
        var summary=get(staff,"/bookings/"+b.id()+"/deposit");assertEquals(200,summary.getStatus());
        var entries=json.readTree(summary.getContentAsString()).get("payments");assertEquals(2,entries.size());
        assertTrue(java.util.stream.StreamSupport.stream(entries.spliterator(),false).anyMatch(p->p.get("providerTransaction").asText().equals("FULL")&&p.get("idempotencyKey").asText().equals("key-FULL")&&p.get("amount").asLong()==290000));
        assertEquals(390000,current(b.id()).deposit().appliedAmount());
    }
    @Test void ledgerReadAndStaleReceiptRespectOwnerAndPickupRights()throws Exception {
        var b=approve();String endpoint="/bookings/"+b.id()+"/deposit";
        assertEquals(200,get(user,endpoint).getStatus());assertEquals(200,get(staff,endpoint).getStatus());assertEquals(200,get(admin,endpoint).getStatus());
        assertEquals(404,get(new Actor("demo-staff-hn","STAFF","Wrong branch"),endpoint).getStatus());
        jdbc.update("insert into users(id,email,password_hash,full_name,role,status,token_version,version) select 'qr-other-user','qr-other@example.test',password_hash,'Other fixture','USER','ACTIVE',0,0 from users where id='demo-user' and not exists(select 1 from users where id='qr-other-user')");
        assertEquals(404,get(new Actor("qr-other-user","USER","Other fixture"),endpoint).getStatus());
        var req=input(b.id(),"STALE",100000,clock.instant());req.put("expectedVersion",-1);
        assertEquals(409,post(staff,endpoint+"/verify",req).getStatus());assertEquals(0,count("payment_transactions",b.id()));
    }
    @Test void adminHistoryIncludesSettledReceiptsAndReservedRefundBalance()throws Exception {
        var b=approve();verify(b.id(),"HISTORY-FULL",390000);
        var history=json.readTree(get(admin,"/admin/payments").getContentAsString());
        assertEquals(1,history.get("payments").size());assertEquals(0,history.get("unresolved").size());
        String applied=history.get("payments").get(0).get("id").asText();
        assertEquals(0,history.get("refundableAmounts").get(applied).asLong());assertEquals(200,history.get("historyLimit").asInt());
        assertEquals(403,get(user,"/admin/payments").getStatus());assertEquals(403,get(staff,"/admin/payments").getStatus());
        var other=bookings.create(user,new BookingService.Input("v1","dn","dn",null,null,1300000L,LocalDate.of(2026,11,2),LocalDate.of(2026,11,4)));
        workflow.approve(staff,other.id(),other.version());verify(other.id(),"HISTORY-PARTIAL",100000);
        String payment=repo.forBooking(other.id()).getFirst().id();
        var created=post(admin,"/admin/refunds/create-manual",Map.of("paymentId",payment,"amount",25000,"reason","Synthetic G3 partial refund"));assertEquals(200,created.getStatus());
        String refund=json.readTree(created.getContentAsString()).get("id").asText();
        assertEquals(200,post(admin,"/admin/refunds/"+refund+"/decide",Map.of("expectedVersion",0,"amount",20000,"reason","Synthetic G3 reviewed")).getStatus());
        var reserved=json.readTree(get(admin,"/admin/payments").getContentAsString());assertEquals(80000,reserved.get("refundableAmounts").get(payment).asLong());
        assertEquals(1,reserved.get("refundPayments").size());assertEquals("DEMO-PAYER",reserved.get("refundPayments").get(0).get("sourceAccount").asText());
        assertEquals("PENDING",current(other.id()).status());assertEquals(0,count("contracts",other.id()));
    }
    @Test void manualRefundLifecycleRejectsInvalidDataAndChangedReplay()throws Exception {
        var b=approve();verify(b.id(),"G3-PARTIAL",100000);var payment=repo.forBooking(b.id()).getFirst();
        var create=Map.of("paymentId",payment.id(),"amount",50000,"reason","Synthetic G3 request");
        assertEquals(403,post(user,"/admin/refunds/create-manual",create).getStatus());assertEquals(403,post(staff,"/admin/refunds/create-manual",create).getStatus());
        var response=post(admin,"/admin/refunds/create-manual",create);assertEquals(200,response.getStatus());
        String id=json.readTree(response.getContentAsString()).get("id").asText(),base="/admin/refunds/"+id;
        assertEquals(409,post(admin,base+"/process-manual",Map.of()).getStatus());
        var missingAmount=new LinkedHashMap<String,Object>(Map.of("expectedVersion",0,"reason","Synthetic missing amount"));
        assertEquals(400,post(admin,base+"/decide",missingAmount).getStatus());
        missingAmount.put("amount",null);assertEquals(400,post(admin,base+"/decide",missingAmount).getStatus());
        assertEquals("REQUESTED",repo.refund(id).status());
        for(Object amount:List.of(new java.math.BigDecimal("1.5"),"10000",-1,100001)) {
            assertEquals(400,post(admin,base+"/decide",Map.of("expectedVersion",0,"amount",amount,"reason","Synthetic invalid")).getStatus());
            assertEquals("REQUESTED",repo.refund(id).status());
        }
        assertEquals(409,post(admin,base+"/decide",Map.of("expectedVersion",99,"amount",40000,"reason","Synthetic stale")).getStatus());
        assertEquals(200,post(admin,base+"/decide",Map.of("expectedVersion",0,"amount",40000,"reason","Synthetic approved")).getStatus());
        assertEquals("APPROVED",repo.refund(id).status());assertNull(repo.refund(id).providerTransaction());
        assertEquals(200,post(admin,base+"/process-manual",Map.of()).getStatus());var processing=repo.refund(id);assertEquals("PROCESSING",processing.status());
        var completion=new LinkedHashMap<String,Object>(Map.of("recipientAccount","DEMO-PAYER","reference","G3-REFUND","transferTime",clock.instant().toString(),"expectedVersion",processing.version()));
        assertEquals(403,post(user,base+"/complete-manual",completion).getStatus());assertEquals(403,post(staff,base+"/complete-manual",completion).getStatus());
        completion.put("recipientAccount","WRONG");assertEquals(400,post(admin,base+"/complete-manual",completion).getStatus());completion.put("recipientAccount","DEMO-PAYER");
        completion.put("transferTime",clock.instant().plusSeconds(1).toString());assertEquals(400,post(admin,base+"/complete-manual",completion).getStatus());completion.put("transferTime",clock.instant().toString());
        assertEquals(200,post(admin,base+"/complete-manual",completion).getStatus());assertEquals("SUCCEEDED",repo.refund(id).status());
        assertEquals(200,post(admin,base+"/complete-manual",completion).getStatus());
        for(var change:List.of(Map.entry("recipientAccount","WRONG"),Map.entry("reference","OTHER"),Map.entry("transferTime",clock.instant().minusSeconds(1).toString()))) {
            var changed=new LinkedHashMap<>(completion);changed.put(change.getKey(),change.getValue());assertEquals(409,post(admin,base+"/complete-manual",changed).getStatus());
        }
        assertEquals(1,count("payment_refunds",b.id()));assertEquals(1,jdbc.queryForObject("select count(*) from payment_events where booking_id=? and kind='REFUND_SUCCEEDED'",Integer.class,b.id()));
        assertEquals(400,post(admin,"/admin/refunds/create-manual",Map.of("paymentId",payment.id(),"amount",60001,"reason","Synthetic over reserved")).getStatus());
        assertEquals(40000,repo.reserved(payment.id(),null));assertEquals("PENDING",current(b.id()).status());assertEquals(0,count("contracts",b.id()));
    }
    @Test void refundZeroDecisionAndOldReceiptContextRemainAuditable()throws Exception {
        var b=approve();verify(b.id(),"G3-OLD",100000);var payment=repo.forBooking(b.id()).getFirst();
        var response=post(admin,"/admin/refunds/create-manual",Map.of("paymentId",payment.id(),"amount",10000,"reason","Synthetic zero decision"));
        String id=json.readTree(response.getContentAsString()).get("id").asText();
        assertEquals(400,post(admin,"/admin/refunds/"+id+"/decide",Map.of("expectedVersion",0,"amount",0,"reason"," ")).getStatus());
        assertEquals(200,post(admin,"/admin/refunds/"+id+"/decide",Map.of("expectedVersion",0,"amount",0,"reason","Synthetic no refund")).getStatus());
        assertEquals("DECLINED",repo.refund(id).status());assertEquals(0,repo.reserved(payment.id(),null));
        assertEquals(409,post(admin,"/admin/refunds/"+id+"/process-manual",Map.of()).getStatus());
        jdbc.update("update payment_transactions set created_at=? where id=?",java.sql.Timestamp.from(clock.instant().minusSeconds(86400)),payment.id());
        for(int n=0;n<201;n++)repo.createPayment("g3-history-"+n,b.id(),1,clock.instant(),clock.instant().plusSeconds(60));
        var history=json.readTree(get(admin,"/admin/payments").getContentAsString());assertEquals(200,history.get("payments").size());
        assertTrue(java.util.stream.StreamSupport.stream(history.get("payments").spliterator(),false).noneMatch(p->p.get("id").asText().equals(payment.id())));
        assertEquals(payment.id(),history.get("refundPayments").get(0).get("id").asText());assertEquals("DEMO-PAYER",history.get("refundPayments").get(0).get("sourceAccount").asText());
    }
    @Test void refundRequiresSeparateVerifiedCompletion()throws Exception {
        var b=approve();verify(b.id(),"A",500000);var r=repo.refunds(b.id()).getFirst();payments.processManualRefund(admin,r.id());var processing=repo.refund(r.id());assertEquals("PROCESSING",processing.status());
        assertThrows(com.carrental.exception.DomainException.class,()->payments.completeManualRefund(admin,r.id(),"WRONG","REF",clock.instant(),processing.version()));
        payments.completeManualRefund(admin,r.id(),"DEMO-PAYER","REF",clock.instant(),processing.version());assertEquals("SUCCEEDED",repo.refund(r.id()).status());payments.completeManualRefund(admin,r.id(),"DEMO-PAYER","REF",clock.instant(),processing.version());
    }
    /*
     * QR-PROBE R3: the PNG content is read with PURE_BARCODE (QrGeneratorRegressionTest explains why: the default ZXing
     * detector misses ~0.7-0.8% of machine-generated codes, so a random booking id made the old test flaky). Camera
     * scanning is NOT VERIFIED. The expected payload is built from literals, not from the production helpers.
     */
    @Test void qrPngContent()throws Exception {
        var b=approve();var response=get(user,"/bookings/"+b.id()+"/deposit/qr");
        assertEquals(200,response.getStatus());
        assertEquals("image/png",response.getContentType());
        byte[] png=response.getContentAsByteArray();
        var image=javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(png));
        assertNotNull(image);assertEquals(300,image.getWidth());assertEquals(300,image.getHeight());
        // 390000 = 30% deposit of the 1,300,000 total quoted by create(); requestCode has a known-answer test.
        String expected="KDRIVE_DEMO|"+BookingService.requestCode(b.id())+"|"+390000;
        assertEquals(expected,QrGeneratorRegressionTest.pureDecode(png));
        assertEquals(BookingService.requestCode(b.id()),QrGenerator.parseRequestCode(expected));
        assertEquals(390000L,QrGenerator.parseAmount(expected));
        assertArrayEquals(QrGenerator.generatePng(expected,300),png);
        String sha=java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(png));
        var out=Path.of("target","qr-probe-r3");Files.createDirectories(out);Files.write(out.resolve("http-qr.png"),png);
        System.out.println("qr_png bookingId="+b.id()+" bytes="+png.length+" sha256="+sha);
    }
    @Test void qrPngAccess()throws Exception {
        var b=approve();String url="/bookings/"+b.id()+"/deposit/qr";
        jdbc.update("insert into users(id,email,password_hash,full_name,role,status,token_version,version) select 'qr-other-user','qr-other@example.test',password_hash,'Other fixture','USER','ACTIVE',0,0 from users where id='demo-user' and not exists(select 1 from users where id='qr-other-user')");
        assertEquals(200,get(user,url).getStatus());
        assertEquals(200,get(staff,url).getStatus());
        assertEquals(200,get(admin,url).getStatus());
        assertEquals(404,get(new Actor("qr-other-user","USER","Other"),url).getStatus());
        assertEquals(404,get(new Actor("demo-staff-hn","STAFF","Other"),url).getStatus());
    }
    @Test void qrPngUnauthorized()throws Exception {
        var b=approve();
        assertEquals(401,mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/v1/bookings/"+b.id()+"/deposit/qr")).andReturn().getResponse().getStatus());
    }
    @Test void qrPngRequiresApprovedDeposit()throws Exception {
        var b=create();var response=get(user,"/bookings/"+b.id()+"/deposit/qr");
        assertEquals(409,response.getStatus());
        assertTrue(response.getContentAsString(java.nio.charset.StandardCharsets.UTF_8).contains("Đơn chưa được duyệt hồ sơ."),response.getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
    }
    @Test void twoStaffReceiptsAreSerializedAndOnlyOneContract()throws Exception {
        var b=approve();var request1=new BookingService.VerifyInput("A",390000,clock.instant(),BookingService.requestCode(b.id()),"DEMO-PAYER","A",b.version(),true);
        var request2=new BookingService.VerifyInput("B",390000,clock.instant(),BookingService.requestCode(b.id()),"DEMO-PAYER","B",b.version(),true);
        var pool=java.util.concurrent.Executors.newFixedThreadPool(2);var start=new java.util.concurrent.CountDownLatch(1);
        try {var futures=List.of(request1,request2).stream().map(r->pool.submit(()->{start.await();try{workflow.verifyQrDeposit(staff,b.id(),r);}catch(com.carrental.exception.DomainException e){assertEquals(409,e.status.value());}return true;})).toList();start.countDown();for(var f:futures)assertTrue(f.get(20,java.util.concurrent.TimeUnit.SECONDS));}
        finally {pool.shutdownNow();assertTrue(pool.awaitTermination(5,java.util.concurrent.TimeUnit.SECONDS));}
        assertEquals(1,count("contracts",b.id()));assertEquals(390000,current(b.id()).deposit().appliedAmount());
        long received=repo.forBooking(b.id()).stream().mapToLong(PaymentRepository.Payment::amount).sum();assertEquals(received-390000,repo.refunds(b.id()).stream().mapToLong(PaymentRepository.Refund::amount).sum());
    }
    @Test void cancellationRacingQrReceiptKeepsMoneyAndScheduleConsistent()throws Exception {
        var b=approve();var input=new BookingService.VerifyInput("RACE",390000,clock.instant(),BookingService.requestCode(b.id()),"DEMO-PAYER","RACE",b.version(),true);
        var pool=java.util.concurrent.Executors.newFixedThreadPool(2);var start=new java.util.concurrent.CountDownLatch(1);
        try {
            var money=pool.submit(()->{start.await();try{workflow.verifyQrDeposit(staff,b.id(),input);}catch(com.carrental.exception.DomainException e){assertEquals(409,e.status.value());}return true;});
            var cancel=pool.submit(()->{start.await();try{rental.apply(user,b.id(),new BookingService.Action("CANCELLED",b.version(),"QR fixture cancellation",null,false,false));}catch(com.carrental.exception.DomainException e){assertEquals(409,e.status.value());}return true;});
            start.countDown();assertTrue(money.get(20,java.util.concurrent.TimeUnit.SECONDS));assertTrue(cancel.get(20,java.util.concurrent.TimeUnit.SECONDS));
        }finally{pool.shutdownNow();assertTrue(pool.awaitTermination(5,java.util.concurrent.TimeUnit.SECONDS));}
        var result=current(b.id());assertTrue(Set.of("CANCELLED","CONFIRMED").contains(result.status()));
        if("CANCELLED".equals(result.status())) {assertEquals(0,count("contracts",b.id()));for(var p:repo.forBooking(b.id()))assertEquals(p.amount(),repo.reserved(p.id(),null));}
        else assertEquals(1,count("contracts",b.id()));
    }
    @Test void wrongPickupAndNoShowAfterDeliveryAreRejected()throws Exception {
        var b=approve();var wrong=new Actor("demo-staff-hn","STAFF","Other");assertEquals(403,post(wrong,"/bookings/"+b.id()+"/deposit/verify",input(b.id(),"A",390000,clock.instant())).getStatus());
        verify(b.id(),"A",390000);clock.value=Instant.parse("2026-10-26T03:00:00Z");
        rental.apply(staff,b.id(),TestActions.handover(current(b.id()).version(),null,"Fixture handover",true,false));
        clock.value=Instant.parse("2026-10-27T03:00:00Z");assertThrows(com.carrental.exception.DomainException.class,()->workflow.noShow(staff,b.id(),current(b.id()).version(),true,true,true,"Must not cancel delivered car"));assertEquals("IN_PROGRESS",current(b.id()).status());
    }
    @Test void noShowRefundRemainsAdminDecisionIncludingZeroOnLegacyPolicy()throws Exception {
        var b=approve();legacyPolicy(b.id());verify(b.id(),"A",390000);clock.value=Instant.parse("2026-10-27T03:00:00Z");workflow.noShow(staff,b.id(),current(b.id()).version(),true,true,true,"Contacted, not delivered");
        var refund=repo.refunds(b.id()).getFirst();assertEquals("REQUESTED",refund.status());payments.decide(admin,refund.id(),refund.version(),0,"Admin decision, no refund");assertEquals("DECLINED",repo.refund(refund.id()).status());
    }


    // L6: policy v2 for new QR bookings — late customer cancellation refunded in full, no-show keeps the applied deposit, Q6 business cancel.
    @Test void newQrBookingsSavePolicyV2AndALateCustomerCancellationIsRefundedInFullWithoutAdmin()throws Exception {
        var b=approve();assertEquals(com.carrental.modules.booking.service.DepositPolicy.QR_VERSION,b.deposit().policy());assertEquals("demo-qr-manual-30-v2",b.deposit().policy());
        verify(b.id(),"V2-LATE",390000);assertEquals("CONFIRMED",current(b.id()).status());
        clock.value=Instant.parse("2026-10-25T05:00:00Z"); // 12h before the pickup day (Vietnam)
        rental.apply(admin,b.id(),new BookingService.Action("CANCELLED",current(b.id()).version(),"Synthetic late cancellation",null,false,false,"LATE_CUSTOMER"));
        var refund=repo.refunds(b.id()).getFirst();
        assertEquals(1,repo.refunds(b.id()).size());assertEquals("APPROVED",refund.status());assertEquals("LATE_CUSTOMER",refund.kind());assertEquals(390000,refund.amount());
        var decide=new LinkedHashMap<String,Object>(Map.of("expectedVersion",refund.version(),"amount",0,"reason","Must not override the fixed policy"));
        assertEquals(409,post(admin,"/admin/refunds/"+refund.id()+"/decide",decide).getStatus(),"nothing left for an Admin decision");
        assertEquals("APPROVED",repo.refund(refund.id()).status());assertEquals(390000,repo.refund(refund.id()).amount());
        // A receipt transferred before the closure but recorded afterwards is refunded in full as well.
        Instant closed=closedAt(b.id());clock.value=closed.plusSeconds(600);
        lateReceipt(b.id(),"V2-BEFORE",50000,closed.minusSeconds(60));
        var before=refundOf(b.id(),"V2-BEFORE");assertEquals("APPROVED",before.status());assertEquals("LATE_CUSTOMER",before.kind());assertEquals(50000,before.amount());
    }
    @Test void noShowUnderPolicyV2KeepsTheAppliedDepositRefundsMoneyBeyondItAndTellsTheCustomer()throws Exception {
        var b=approve();verify(b.id(),"V2-NOSHOW",500000); // 390000 applied, 110000 excess
        assertEquals("CONFIRMED",current(b.id()).status());
        var excess=repo.refunds(b.id());assertEquals(1,excess.size());assertEquals("EXCESS",excess.getFirst().kind());assertEquals(110000,excess.getFirst().amount());
        clock.value=Instant.parse("2026-10-27T03:00:00Z");workflow.noShow(staff,b.id(),current(b.id()).version(),true,true,true,"Contacted, not delivered");
        assertEquals("CANCELLED",current(b.id()).status());
        var noShow=repo.refunds(b.id()).stream().filter(r->"NO_SHOW".equals(r.kind())).toList();
        assertEquals(1,noShow.size());assertEquals("DECLINED",noShow.getFirst().status());assertEquals(0,noShow.getFirst().amount());
        assertTrue(noShow.getFirst().customerNote().contains("không đến nhận xe"),noShow.getFirst().customerNote());
        var payment=repo.forBooking(b.id()).getFirst();
        assertEquals(110000,repo.reserved(payment.id(),null),"only the excess is refunded; the applied 390000 stays");
        assertTrue(repo.refunds(b.id()).stream().noneMatch(r->"REQUESTED".equals(r.status())),"no Admin decision is queued");
        var decide=new LinkedHashMap<String,Object>(Map.of("expectedVersion",noShow.getFirst().version(),"amount",390000,"reason","Must not refund a v2 no-show"));
        assertEquals(409,post(admin,"/admin/refunds/"+noShow.getFirst().id()+"/decide",decide).getStatus());
        assertEquals("DECLINED",repo.refund(noShow.getFirst().id()).status());
        var customer=json.readTree(get(user,"/bookings/"+b.id()+"/deposit").getContentAsString()).get("refunds");
        JsonNode declined=null;for(var r:customer) if("NO_SHOW".equals(r.path("kind").asText())) declined=r;
        assertNotNull(declined);assertEquals("DECLINED",declined.get("status").asText());assertFalse(declined.has("reason"),"internal reason stays internal");
        assertTrue(declined.get("customerNote").asText().contains("cọc giữ chỗ không được hoàn"));
        // Money transferred before the no-show but recorded afterwards was never applied, so it is refunded in full.
        Instant closed=closedAt(b.id());clock.value=closed.plusSeconds(600);
        lateReceipt(b.id(),"V2-NS-BEFORE",70000,closed.minusSeconds(60));
        var late=refundOf(b.id(),"V2-NS-BEFORE");assertEquals("APPROVED",late.status());assertEquals("UNAPPLIED",late.kind());assertEquals(70000,late.amount());
        // Running the cancellation policy again does not add records.
        int before=repo.refunds(b.id()).size();
        tx.executeWithoutResult(s->payments.cancellation(current(b.id())));
        assertEquals(before,repo.refunds(b.id()).size());
    }
    @Test void businessCancellationOfAConfirmedDepositBookingNeedsTheContactAndRefundsInFull()throws Exception {
        var b=approve();verify(b.id(),"V2-BIZ",390000);var c=current(b.id());
        var body=new LinkedHashMap<String,Object>(Map.of("next","CANCELLED","version",c.version(),"reason","Synthetic: xe hỏng","cancellationKind","BUSINESS"));
        assertEquals(400,post(staff,"/bookings/"+b.id()+"/actions",body).getStatus(),"contact must be confirmed");
        assertEquals("CONFIRMED",current(b.id()).status());assertTrue(repo.refunds(b.id()).isEmpty());
        body.put("customerContacted",true);
        var ok=post(staff,"/bookings/"+b.id()+"/actions",body);assertEquals(200,ok.getStatus(),ok.getContentAsString());
        assertEquals("CANCELLED",current(b.id()).status());
        var refund=repo.refunds(b.id()).getFirst();assertEquals("APPROVED",refund.status());assertEquals("BUSINESS",refund.kind());assertEquals(390000,refund.amount());
    }

    @Test void overlappingLegacyBookingPreventsQrConfirmationAndPreservesReceipt() throws Exception {
        var b=approve();
        jdbc.update("insert into bookings(id,user_id,vehicle_id,customer_name,vehicle_name,pickup_branch_id,return_branch_id,pickup_name,return_name,start_at,end_at,expires_at,daily_price,rental_days,rental_total,one_way_fee,total,status,policy_version,created_at,version) "
            + "select 'qr-overlap-legacy',user_id,'v3',customer_name,vehicle_name,pickup_branch_id,return_branch_id,pickup_name,return_name,start_at,end_at,expires_at,daily_price,rental_days,rental_total,one_way_fee,total,'CONFIRMED',policy_version,created_at,0 from bookings where id=?",b.id());
        verify(b.id(),"OVERLAP-RECEIPT",390000);
        assertEquals("PENDING",current(b.id()).status());
        assertEquals(0,count("contracts",b.id()));
        assertEquals(1,count("payment_transactions",b.id()));
        assertEquals("SUCCEEDED",repo.forBooking(b.id()).getFirst().status());
        assertEquals(0,repo.forBooking(b.id()).getFirst().appliedAmount());
        assertEquals(390000,repo.refunds(b.id()).stream().mapToLong(r -> r.amount()).sum());
    }

}
