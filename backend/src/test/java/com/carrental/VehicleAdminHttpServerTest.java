package com.carrental;

import com.carrental.modules.user.service.AccountService;
import com.carrental.modules.vehicle.service.VehicleService;
import com.carrental.security.Actor;
import com.carrental.security.TokenService;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT, properties={
 "app.jwt-secret=vehicle-admin-test-only-secret-at-least-32-bytes", "app.seed-enabled=true",
 "app.seed-password=VehicleAdminTestOnly123!", "spring.jpa.properties.hibernate.type.preferred_instant_jdbc_type=TIMESTAMP"
})
class VehicleAdminHttpServerTest {
 @DynamicPropertySource static void database(DynamicPropertyRegistry r){
  String url=System.getenv("KDRIVE_TEST_DB_URL");
  if(url!=null)CancelBoundaryTest.verifySafeIsolatedDatabase(url,System.getenv("KDRIVE_TEST_REQUIRED_SCHEMA_PREFIX"),System.getenv("KDRIVE_TEST_FIXTURE_MARKER_TOKEN"),System.getenv("KDRIVE_TEST_DB_USER"),System.getenv("KDRIVE_TEST_DB_PASSWORD"));
  r.add("spring.datasource.url",()->url==null?"jdbc:h2:mem:vehicleadmin;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1":url);
  r.add("spring.datasource.username",()->url==null?"sa":System.getenv("KDRIVE_TEST_DB_USER"));
  r.add("spring.datasource.password",()->url==null?"":System.getenv("KDRIVE_TEST_DB_PASSWORD"));
 }
 @Autowired TestRestTemplate http;
 @Autowired JdbcTemplate jdbc;
 @Autowired TokenService tokens;
 @Autowired AccountService accounts;
 @Autowired VehicleService vehicles;
 @Autowired TransactionTemplate tx;
 @Autowired Flyway flyway;
 @org.springframework.test.context.bean.override.mockito.MockitoSpyBean java.time.Clock clock;
 String token(String id){return tokens.issue(accounts.require(id));}
 ResponseEntity<Map> call(HttpMethod method,String path,Object body,String token){
  HttpHeaders headers=new HttpHeaders();headers.setContentType(MediaType.APPLICATION_JSON);if(token!=null)headers.setBearerAuth(token);
  return http.exchange("/api/v1"+path,method,new HttpEntity<>(body,headers),Map.class);
 }
 Map<String,Object> create(){
  var payload=new HashMap<String,Object>();payload.put("name","Vehicle "+UUID.randomUUID());payload.put("plate","T"+UUID.randomUUID().toString().substring(0,12));
  payload.put("brandId","toyota");payload.put("categoryId","sedan");payload.put("homeBranchId","dn");payload.put("seats",5);payload.put("transmission","AUTO");payload.put("dailyPrice",500000);payload.put("status","ACTIVE");payload.put("createdAt","2099-01-01T00:00:00Z");
  var result=call(HttpMethod.POST,"/admin/vehicles",payload,token("demo-admin"));assertEquals(200,result.getStatusCode().value());return result.getBody();
 }
 int delete(Map v,String version,String token){return call(HttpMethod.DELETE,"/admin/vehicles/"+v.get("id")+version,null,token).getStatusCode().value();}
 Map<String,Object> rows(String id){return jdbc.queryForMap("select * from vehicles where id=?",id);}
 void links(String id){jdbc.update("insert into vehicle_images(id,vehicle_id,url,sort_order) values(?,?,?,0)",UUID.randomUUID().toString(),id,"https://example.test/car.jpg");String amenity=UUID.randomUUID().toString();jdbc.update("insert into amenities(id,name) values(?,?)",amenity,"Amenity "+amenity);jdbc.update("insert into vehicle_amenities(vehicle_id,amenity_id) values(?,?)",id,amenity);}
 void booking(String vehicleId,String state){
  jdbc.update("insert into bookings(id,user_id,vehicle_id,pickup_branch_id,return_branch_id,start_at,end_at,created_at,expires_at,status,daily_price,rental_days,rental_total,one_way_fee,total,customer_name,vehicle_name,pickup_name,return_name,policy_version) values (?,'demo-user',?,'dn','dn','2026-10-01 08:00:00','2026-10-02 08:00:00','2026-09-30 08:00:00','2026-09-30 10:00:00',?,100,1,100,0,100,'Historical renter','Historical vehicle','Pickup','Return','vehicle-test')",UUID.randomUUID().toString(),vehicleId,state);
 }
 @Test void creationOrderIsServerOwnedStableAndEditDoesNotMoveVehicle(){
  // Two HTTP requests can share one Windows clock tick; make the non-tie case explicit.
  var firstTime=java.time.Instant.now().plusSeconds(1).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
  org.mockito.Mockito.doReturn(firstTime).when(clock).instant();
  var first=create();
  org.mockito.Mockito.doReturn(firstTime.plusSeconds(1)).when(clock).instant();
  var second=create();String firstId=(String)first.get("id"),secondId=(String)second.get("id");
  org.mockito.Mockito.reset(clock);
  assertEquals(firstTime.toString(),first.get("createdAt"));
  assertEquals(firstTime.plusSeconds(1).toString(),second.get("createdAt"));
  assertNotNull(first.get("createdAt"));assertFalse(first.get("createdAt").toString().startsWith("2099"));
  var list=vehicles.list();assertTrue(index(list,secondId)<index(list,firstId));assertTrue(index(list,firstId)<index(list,"v1"));
  var edit=new HashMap<>(first);edit.put("name","Updated vehicle");edit.put("createdAt","2100-01-01T00:00:00Z");
  var saved=call(HttpMethod.PUT,"/admin/vehicles/"+firstId,edit,token("demo-admin"));assertEquals(200,saved.getStatusCode().value());assertEquals(first.get("createdAt"),saved.getBody().get("createdAt"));
  assertTrue(index(vehicles.list(),secondId)<index(vehicles.list(),firstId));
  jdbc.update("update vehicles set created_at='2026-10-01 00:00:00' where id in (?,?)",firstId,secondId);
  var ties=vehicles.list();assertTrue(index(ties,firstId.compareTo(secondId)>0?firstId:secondId)<index(ties,firstId.compareTo(secondId)>0?secondId:firstId));
 }
 int index(List<VehicleService.View> list,String id){for(int i=0;i<list.size();i++)if(list.get(i).id().equals(id))return i;throw new AssertionError("Missing vehicle "+id);}
 void assertNativeVehicleLockWait()throws InterruptedException{
  if(System.getenv("KDRIVE_TEST_DB_URL")==null)return; // H2 assertions below are separate from native lock proof.
  long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
  String query="select count(*) from performance_schema.data_lock_waits w join performance_schema.data_locks l on w.requesting_engine_lock_id=l.engine_lock_id where l.object_schema=database() and l.object_name='vehicles'";
  while(System.nanoTime()<deadline){if(jdbc.queryForObject(query,Integer.class)>0)return;Thread.sleep(20);}
  fail("MySQL must show the competing vehicle lock request waiting before commit");
 }
 @Test void permissionsVersionAndMissingVehicleDoNotWrite(){
  var v=create();var before=rows((String)v.get("id"));
  assertEquals(401,delete(v,"?version=0",null));for(String id:List.of("demo-user","demo-staff-dn"))assertEquals(403,delete(v,"?version=0",token(id)));
  assertEquals(400,delete(v,"?version=-1",token("demo-admin")));assertEquals(400,delete(v,"",token("demo-admin")));assertEquals(400,delete(v,"?version=abc",token("demo-admin")));assertEquals(409,delete(v,"?version=9",token("demo-admin")));
  assertEquals(before,rows((String)v.get("id")));assertEquals(404,delete(Map.of("id",UUID.randomUUID().toString()),"?version=0",token("demo-admin")));
 }
 @Test void deletesUnusedVehicleAndOnlyItsImageAndAmenityLinks(){
  var v=create();String id=(String)v.get("id");links(id);var retained=jdbc.queryForList("select * from vehicles where id='v1'");int amenityCount=jdbc.queryForObject("select count(*) from amenities",Integer.class);
  assertEquals(204,delete(v,"?version=0",token("demo-admin")));
  for(String table:List.of("vehicles","vehicle_images","vehicle_amenities"))assertEquals(0,jdbc.queryForObject("select count(*) from "+table+" where "+(table.equals("vehicles")?"id":"vehicle_id")+"=?",Integer.class,id));
  assertEquals(amenityCount,jdbc.queryForObject("select count(*) from amenities",Integer.class));assertEquals(retained,jdbc.queryForList("select * from vehicles where id='v1'"));
  assertEquals(404,call(HttpMethod.GET,"/vehicles/"+id,null,null).getStatusCode().value());
 }
 @Test void allBookingHistoryBlocksDeleteAndRestoresLinks(){
  for(String state:List.of("PENDING","CONFIRMED","IN_PROGRESS","RETURNED","COMPLETED","CANCELLED","REJECTED","EXPIRED")){
   var v=create();String id=(String)v.get("id");links(id);booking(id,state);
   var before=rows(id);var images=jdbc.queryForList("select * from vehicle_images where vehicle_id=?",id);var amenities=jdbc.queryForList("select * from vehicle_amenities where vehicle_id=?",id);var bookings=jdbc.queryForList("select * from bookings where vehicle_id=?",id);
   var result=call(HttpMethod.DELETE,"/admin/vehicles/"+id+"?version=0",null,token("demo-admin"));assertEquals(409,result.getStatusCode().value());assertTrue(result.getBody().get("message").toString().contains("Ngừng khai thác"));
   assertEquals(before,rows(id));assertEquals(images,jdbc.queryForList("select * from vehicle_images where vehicle_id=?",id));assertEquals(amenities,jdbc.queryForList("select * from vehicle_amenities where vehicle_id=?",id));assertEquals(bookings,jdbc.queryForList("select * from bookings where vehicle_id=?",id));
  }
 }
 @Test void competingDeleteWaitsForVehicleUpdateAndRejectsStaleVersion()throws Exception{
  var v=create();String id=(String)v.get("id");var executor=Executors.newSingleThreadExecutor();CountDownLatch started=new CountDownLatch(1);java.util.concurrent.atomic.AtomicReference<Future<Integer>> pending=new java.util.concurrent.atomic.AtomicReference<>();
  try{
   tx.executeWithoutResult(ignored->{var locked=vehicles.lock(id);locked.name="Committed update";
    pending.set(executor.submit(()->{started.countDown();return delete(v,"?version=0",token("demo-admin"));}));
    try{assertTrue(started.await(5,TimeUnit.SECONDS));assertNativeVehicleLockWait();assertThrows(TimeoutException.class,()->pending.get().get(300,TimeUnit.MILLISECONDS));}catch(InterruptedException e){Thread.currentThread().interrupt();throw new RuntimeException(e);}
   });
   assertEquals(409,pending.get().get(10,TimeUnit.SECONDS));assertEquals("Committed update",rows(id).get("name"));
  }finally{executor.shutdownNow();assertTrue(executor.awaitTermination(10,TimeUnit.SECONDS));}
 }
 @Test void migrationHistoryMatchesFinalResources(){flyway.validate();assertEquals(List.of("1","2","3","4","5","6","7","8","9","10","11","12","13","14","15","16","17","18","19","20","21","22","23","24","25"),jdbc.queryForList("select version from flyway_schema_history where success=true and version is not null order by installed_rank",String.class));}
 @Test void bookingCommittedWhileVehicleLockedBlocksWaitingDelete()throws Exception{
  var v=create();String id=(String)v.get("id");links(id);var executor=Executors.newSingleThreadExecutor();CountDownLatch started=new CountDownLatch(1);java.util.concurrent.atomic.AtomicReference<Future<Integer>> pending=new java.util.concurrent.atomic.AtomicReference<>();
  try{
   tx.executeWithoutResult(ignored->{vehicles.lock(id);booking(id,"PENDING");
    pending.set(executor.submit(()->{started.countDown();return delete(v,"?version=0",token("demo-admin"));}));
    try{assertTrue(started.await(5,TimeUnit.SECONDS));assertNativeVehicleLockWait();assertThrows(TimeoutException.class,()->pending.get().get(300,TimeUnit.MILLISECONDS));}catch(InterruptedException e){Thread.currentThread().interrupt();throw new RuntimeException(e);}
   });
   assertEquals(409,pending.get().get(10,TimeUnit.SECONDS));assertEquals(1,jdbc.queryForObject("select count(*) from bookings where vehicle_id=?",Integer.class,id));assertEquals(1,jdbc.queryForObject("select count(*) from vehicle_images where vehicle_id=?",Integer.class,id));assertEquals(1,jdbc.queryForObject("select count(*) from vehicle_amenities where vehicle_id=?",Integer.class,id));
  }finally{executor.shutdownNow();assertTrue(executor.awaitTermination(10,TimeUnit.SECONDS));}
 }

 Map<String,Object> correction(Map<String,Object> v){
  var body=new HashMap<String,Object>();for(String key:List.of("plate","brandId","categoryId","seats","transmission"))body.put(key,v.get(key));
  body.put("seats",7);body.put("reason","Đối chiếu giấy đăng ký");body.put("expectedVersion",v.get("version"));return body;
 }
 ResponseEntity<Map> correct(Map<String,Object> v,Map<String,Object> body){return call(HttpMethod.POST,"/admin/vehicles/"+v.get("id")+"/spec-correction",body,token("demo-admin"));}
 @Test void registrationFactsLockedButPriceEditable(){
  var v=create();String id=(String)v.get("id");var before=rows(id);
  for(var entry:Map.of("plate","DIFFERENT","brandId","other","categoryId","other","seats",7,"transmission","MANUAL").entrySet()){
   var edit=new HashMap<>(v);edit.put(entry.getKey(),entry.getValue());edit.put("dailyPrice",600000);
   var result=call(HttpMethod.PUT,"/admin/vehicles/"+id,edit,token("demo-admin"));assertEquals(400,result.getStatusCode().value());assertTrue(result.getBody().get("message").toString().contains("đã khóa"));assertEquals(before,rows(id));
  }
  var edit=new HashMap<>(v);edit.put("dailyPrice",600000);edit.put("plate","  "+v.get("plate").toString().toLowerCase(Locale.ROOT)+"  ");
  assertEquals(200,call(HttpMethod.PUT,"/admin/vehicles/"+id,edit,token("demo-admin")).getStatusCode().value());assertEquals(600000L,((Number)rows(id).get("daily_price")).longValue());
  edit.put("seats",7);assertEquals(409,call(HttpMethod.PUT,"/admin/vehicles/"+id,edit,token("demo-admin")).getStatusCode().value());
 }
 @Test void correctionAppendsPrivateHistoryAndNormalizesPlate(){
  var v=create();String id=(String)v.get("id");var body=correction(v);body.put("plate"," nv1-"+UUID.randomUUID().toString().substring(0,8)+" ");
  var result=correct(v,body);assertEquals(200,result.getStatusCode().value());assertEquals(7,result.getBody().get("seats"));assertEquals(1,((Number)result.getBody().get("version")).intValue());
  assertEquals(body.get("plate").toString().strip().toUpperCase(Locale.ROOT),result.getBody().get("plate"));
  HttpHeaders headers=new HttpHeaders();headers.setBearerAuth(token("demo-admin"));
  var history=http.exchange("/api/v1/admin/vehicles/"+id+"/spec-corrections",HttpMethod.GET,new HttpEntity<>(headers),List.class);
  assertEquals(200,history.getStatusCode().value());assertEquals(1,history.getBody().size());var first=(Map)history.getBody().getFirst();
  assertEquals("demo-admin",first.get("actorId"));assertEquals(accounts.require("demo-admin").fullName,first.get("actorName"));assertEquals(body.get("reason"),first.get("reason"));assertNotNull(first.get("at"));
  assertEquals(5,((Map)first.get("before")).get("seats"));assertEquals(7,((Map)first.get("after")).get("seats"));assertEquals(v.get("plate"),((Map)first.get("before")).get("plate"));
  var second=correction(result.getBody());second.put("seats",9);second.put("reason","Đính chính lần hai");assertEquals(200,correct(v,second).getStatusCode().value());
  var all=http.exchange("/api/v1/admin/vehicles/"+id+"/spec-corrections",HttpMethod.GET,new HttpEntity<>(headers),List.class).getBody();assertEquals(2,all.size());assertEquals(first,all.get(1));assertEquals("Đính chính lần hai",((Map)all.getFirst()).get("reason"));
  var publicView=call(HttpMethod.GET,"/vehicles/"+id,null,null).getBody();assertFalse(publicView.containsKey("specHistory"));assertFalse(publicView.containsKey("spec_history"));assertFalse(publicView.containsKey("reason"));
  assertTrue(rows(id).get("spec_history").toString().contains("Đối chiếu"));
 }
 @Test void correctionValidationPermissionsAndDuplicatePlateDoNotWrite(){
  var v=create();String id=(String)v.get("id"),path="/admin/vehicles/"+id+"/spec-correction";var before=rows(id);
  for(String actor:List.of("demo-staff-dn","demo-user")){
   assertEquals(403,call(HttpMethod.POST,path,correction(v),token(actor)).getStatusCode().value());
   assertEquals(403,call(HttpMethod.GET,path+"s",null,token(actor)).getStatusCode().value());
  }
  for(String key:List.of("plate","brandId","categoryId","seats","transmission","reason","expectedVersion")){
   var body=correction(v);body.remove(key);assertEquals(400,correct(v,body).getStatusCode().value(),key);
  }
  for(var entry:List.of(Map.entry("reason","  "),Map.entry("reason","x".repeat(501)),Map.entry("seats",2.5),Map.entry("expectedVersion",0.5),Map.entry("expectedVersion",-1),Map.entry("seats",1),Map.entry("seats",10),Map.entry("plate"," "),Map.entry("plate","x".repeat(21)),Map.entry("brandId","missing"),Map.entry("categoryId","missing"),Map.entry("transmission","OTHER"))){
   var body=correction(v);body.put(entry.getKey(),entry.getValue());assertEquals(400,correct(v,body).getStatusCode().value(),entry.toString());
  }
  var same=correction(v);same.put("seats",5);same.put("plate"," "+v.get("plate").toString().toLowerCase(Locale.ROOT)+" ");assertEquals(400,correct(v,same).getStatusCode().value());
  var stale=correction(v);stale.put("expectedVersion",99);assertEquals(409,correct(v,stale).getStatusCode().value());
  var other=create();var duplicate=correction(v);duplicate.put("plate",other.get("plate"));var conflict=correct(v,duplicate);assertEquals(409,conflict.getStatusCode().value());assertTrue(conflict.getBody().get("message").toString().contains("Biển số"));
  assertEquals(409,call(HttpMethod.POST,"/admin/vehicles",other,token("demo-admin")).getStatusCode().value());assertEquals(before,rows(id));
 }
 @Test void correctionBookingStatusesAndExpiryBoundary(){
  var now=java.time.Instant.parse("2026-12-20T03:00:00Z");org.mockito.Mockito.doReturn(now).when(clock).instant();
  try{
   for(String status:List.of("CONFIRMED","IN_PROGRESS","RETURNED","PENDING","CANCELLED","REJECTED","COMPLETED","EXPIRED")){
    var v=create();String id=(String)v.get("id");booking(id,status);jdbc.update("update bookings set expires_at=? where vehicle_id=?",java.time.LocalDateTime.ofInstant(now.plusSeconds(60),java.time.ZoneOffset.UTC),id);var before=rows(id);
    boolean blocked=Set.of("CONFIRMED","IN_PROGRESS","RETURNED","PENDING").contains(status);var response=correct(v,correction(v));assertEquals(blocked?409:200,response.getStatusCode().value(),status);
    if(blocked){assertEquals("Xe còn đơn chưa kết thúc nên chưa thể đính chính thông số.",response.getBody().get("message"));assertEquals(before,rows(id));}
   }
   for(long seconds:List.of(-1L,0L)){var v=create();booking((String)v.get("id"),"PENDING");jdbc.update("update bookings set expires_at=? where vehicle_id=?",java.time.LocalDateTime.ofInstant(now.plusSeconds(seconds),java.time.ZoneOffset.UTC),v.get("id"));assertEquals(200,correct(v,correction(v)).getStatusCode().value());}
  }finally{org.mockito.Mockito.reset(clock);}
 }

 @Test void bookingCommittedUnderVehicleLockIsSeenByWaitingCorrection()throws Exception{
  var v=create();String id=(String)v.get("id");var before=rows(id);var executor=Executors.newSingleThreadExecutor();CountDownLatch started=new CountDownLatch(1);
  java.util.concurrent.atomic.AtomicReference<Future<ResponseEntity<Map>>> pending=new java.util.concurrent.atomic.AtomicReference<>();
  try{
   tx.executeWithoutResult(ignored->{vehicles.lock(id);booking(id,"CONFIRMED");
    pending.set(executor.submit(()->{started.countDown();return correct(v,correction(v));}));
    try{assertTrue(started.await(5,TimeUnit.SECONDS));assertNativeVehicleLockWait();assertThrows(TimeoutException.class,()->pending.get().get(300,TimeUnit.MILLISECONDS));}catch(InterruptedException e){Thread.currentThread().interrupt();throw new RuntimeException(e);}
   });
   var result=pending.get().get(10,TimeUnit.SECONDS);assertEquals(409,result.getStatusCode().value());assertEquals("Xe còn đơn chưa kết thúc nên chưa thể đính chính thông số.",result.getBody().get("message"));assertEquals(before,rows(id));
  }finally{executor.shutdownNow();assertTrue(executor.awaitTermination(10,TimeUnit.SECONDS));}
 }

 // NV6 (user decision 21/12/2026): only Admin records a move between branches, only while no booking holds the car's schedule.
 Map<String,Object> transfer(Map<String,Object> v,String to){
  var body=new HashMap<String,Object>();body.put("toBranchId",to);body.put("reason","Cân đối xe giữa chi nhánh");body.put("expectedVersion",v.get("version"));return body;
 }
 ResponseEntity<Map> move(Map<String,Object> v,Map<String,Object> body,String actor){return call(HttpMethod.POST,"/admin/vehicles/"+v.get("id")+"/transfer",body,token(actor));}
 ResponseEntity<List> transfers(String id,String actor){HttpHeaders headers=new HttpHeaders();headers.setBearerAuth(token(actor));return http.exchange("/api/v1/admin/vehicles/"+id+"/transfers",HttpMethod.GET,new HttpEntity<>(headers),List.class);}
 @Test void transferMovesTheCarKeepsHomeAndStatusAndAppendsPrivateHistory(){
  var v=create();String id=(String)v.get("id");jdbc.update("update vehicles set status='MAINTENANCE' where id=?",id);v=call(HttpMethod.GET,"/vehicles/"+id,null,null).getBody();
  var result=move(v,transfer(v,"hn"),"demo-admin");assertEquals(200,result.getStatusCode().value());
  assertEquals("hn",result.getBody().get("currentBranchId"));assertEquals("dn",result.getBody().get("homeBranchId"));assertEquals("MAINTENANCE",result.getBody().get("status"));
  assertEquals(((Number)v.get("version")).longValue()+1,((Number)result.getBody().get("version")).longValue());
  var row=rows(id);assertEquals("hn",row.get("current_branch_id"));assertEquals("dn",row.get("home_branch_id"));
  var history=transfers(id,"demo-admin");assertEquals(200,history.getStatusCode().value());assertEquals(1,history.getBody().size());var first=(Map)history.getBody().getFirst();
  assertEquals("dn",first.get("fromBranchId"));assertEquals("hn",first.get("toBranchId"));assertEquals("demo-admin",first.get("actorId"));assertEquals(accounts.require("demo-admin").fullName,first.get("actorName"));assertEquals("Cân đối xe giữa chi nhánh",first.get("reason"));assertNotNull(first.get("at"));
  var back=transfer(result.getBody(),"dn");back.put("reason","  Trả về chi nhánh nhà  ");assertEquals(200,move(v,back,"demo-admin").getStatusCode().value());
  var all=transfers(id,"demo-admin").getBody();assertEquals(2,all.size());assertEquals(first,all.get(1));assertEquals("Trả về chi nhánh nhà",((Map)all.getFirst()).get("reason"));assertEquals("hn",((Map)all.getFirst()).get("fromBranchId"));
  assertEquals("dn",rows(id).get("current_branch_id"));
  var publicView=call(HttpMethod.GET,"/vehicles/"+id,null,null).getBody();assertFalse(publicView.containsKey("transferHistory"));assertFalse(publicView.containsKey("transfer_history"));
 }
 @Test void transferValidationPermissionsAndClosedBranchDoNotWrite(){
  var v=create();String id=(String)v.get("id"),path="/admin/vehicles/"+id+"/transfer";var before=rows(id);
  for(String actor:List.of("demo-staff-dn","demo-staff-hn","demo-user")){
   assertEquals(403,call(HttpMethod.POST,path,transfer(v,"hn"),token(actor)).getStatusCode().value(),actor);
   assertEquals(403,call(HttpMethod.GET,path+"s",null,token(actor)).getStatusCode().value(),actor);
  }
  assertEquals(401,call(HttpMethod.POST,path,transfer(v,"hn"),null).getStatusCode().value());
  for(String key:List.of("toBranchId","reason","expectedVersion")){var body=transfer(v,"hn");body.remove(key);assertEquals(400,move(v,body,"demo-admin").getStatusCode().value(),key);}
  for(var entry:List.of(Map.entry("reason","  "),Map.entry("reason","x".repeat(501)),Map.entry("expectedVersion",-1),Map.entry("toBranchId"," "))){
   var body=transfer(v,"hn");body.put(entry.getKey(),entry.getValue());assertEquals(400,move(v,body,"demo-admin").getStatusCode().value(),entry.toString());
  }
  var same=move(v,transfer(v,"dn"),"demo-admin");assertEquals(400,same.getStatusCode().value());assertEquals("Xe đang ở chi nhánh này.",same.getBody().get("message"));
  var stale=transfer(v,"hn");stale.put("expectedVersion",99);assertEquals(409,move(v,stale,"demo-admin").getStatusCode().value());
  assertEquals(404,move(v,transfer(v,"missing-branch"),"demo-admin").getStatusCode().value());
  String closed="nv6-"+UUID.randomUUID().toString().substring(0,8);jdbc.update("insert into branches(id,name,address,status,version) values(?,?,?,'INACTIVE',0)",closed,"NV6 "+closed,"Synthetic");
  var refused=move(v,transfer(v,closed),"demo-admin");assertEquals(409,refused.getStatusCode().value());assertEquals("Chi nhánh không hoạt động.",refused.getBody().get("message"));
  assertEquals(404,call(HttpMethod.POST,"/admin/vehicles/missing-car/transfer",transfer(v,"hn"),token("demo-admin")).getStatusCode().value());
  assertEquals(before,rows(id));assertEquals(0,transfers(id,"demo-admin").getBody().size());
 }
 @Test void transferRefusedWhileABookingHoldsTheSchedule(){
  var now=java.time.Instant.parse("2026-12-20T03:00:00Z");org.mockito.Mockito.doReturn(now).when(clock).instant();
  String message="Xe còn đơn đang giữ lịch (đang thuê, đã xác nhận, đang giữ chỗ hoặc còn ngày giữ sau trả sớm) nên chưa thể điều chuyển.";
  try{
   for(String status:List.of("CONFIRMED","IN_PROGRESS","PENDING","RETURNED","CANCELLED","REJECTED","COMPLETED","EXPIRED")){
    var v=create();String id=(String)v.get("id");booking(id,status);jdbc.update("update bookings set expires_at=? where vehicle_id=?",java.time.LocalDateTime.ofInstant(now.plusSeconds(60),java.time.ZoneOffset.UTC),id);var before=rows(id);
    boolean blocked=Set.of("CONFIRMED","IN_PROGRESS","PENDING").contains(status);var response=move(v,transfer(v,"hn"),"demo-admin");assertEquals(blocked?409:200,response.getStatusCode().value(),status);
    if(blocked){assertEquals(message,response.getBody().get("message"));assertEquals(before,rows(id));}
   }
   for(long seconds:List.of(-1L,0L)){var v=create();booking((String)v.get("id"),"PENDING");jdbc.update("update bookings set expires_at=? where vehicle_id=?",java.time.LocalDateTime.ofInstant(now.plusSeconds(seconds),java.time.ZoneOffset.UTC),v.get("id"));assertEquals(200,move(v,transfer(v,"hn"),"demo-admin").getStatusCode().value(),"expired hold "+seconds);}
   // A day-based booking returned early keeps its days until the planned end; the car stays put until then.
   for(var end:List.of(now.plusSeconds(3600),now.minusSeconds(1))){
    var v=create();String id=(String)v.get("id");booking(id,"RETURNED");
    jdbc.update("update bookings set policy_version=?,start_at=?,end_at=? where vehicle_id=?",com.carrental.modules.booking.service.RentalTerms.CALENDAR_POLICY,java.time.LocalDateTime.ofInstant(now.minusSeconds(86400),java.time.ZoneOffset.UTC),java.time.LocalDateTime.ofInstant(end,java.time.ZoneOffset.UTC),id);
    assertEquals(end.isAfter(now)?409:200,move(v,transfer(v,"hn"),"demo-admin").getStatusCode().value(),"returned early, end "+end);
   }
  }finally{org.mockito.Mockito.reset(clock);}
 }
 @Test void bookingCommittedUnderVehicleLockIsSeenByWaitingTransfer()throws Exception{
  var v=create();String id=(String)v.get("id");var before=rows(id);var executor=Executors.newSingleThreadExecutor();CountDownLatch started=new CountDownLatch(1);
  java.util.concurrent.atomic.AtomicReference<Future<ResponseEntity<Map>>> pending=new java.util.concurrent.atomic.AtomicReference<>();
  try{
   tx.executeWithoutResult(ignored->{vehicles.lock(id);booking(id,"CONFIRMED");
    pending.set(executor.submit(()->{started.countDown();return move(v,transfer(v,"hn"),"demo-admin");}));
    try{assertTrue(started.await(5,TimeUnit.SECONDS));assertNativeVehicleLockWait();assertThrows(TimeoutException.class,()->pending.get().get(300,TimeUnit.MILLISECONDS));}catch(InterruptedException e){Thread.currentThread().interrupt();throw new RuntimeException(e);}
   });
   var result=pending.get().get(10,TimeUnit.SECONDS);assertEquals(409,result.getStatusCode().value());assertEquals(before,rows(id));
  }finally{executor.shutdownNow();assertTrue(executor.awaitTermination(10,TimeUnit.SECONDS));}
 }
}
