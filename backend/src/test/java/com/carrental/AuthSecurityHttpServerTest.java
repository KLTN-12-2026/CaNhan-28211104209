package com.carrental;

import static org.junit.jupiter.api.Assertions.*;
import com.carrental.security.TokenService;
import com.carrental.security.PasswordPolicy;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.*;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.*;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"app.jwt-secret=auth-security-test-only-at-least-32-bytes","app.seed-enabled=true","app.seed-password=AuthSecurityOnly123!"})
@Import(AuthSecurityHttpServerTest.TimeConfig.class)
class AuthSecurityHttpServerTest {
 static class FixtureClock extends Clock {
  Instant now=Instant.now();public ZoneId getZone(){return ZoneOffset.UTC;}public Clock withZone(ZoneId z){return this;}public Instant instant(){return now;}
 }
 @TestConfiguration static class TimeConfig {@Bean @Primary FixtureClock fixtureClock(){return new FixtureClock();}}
 @DynamicPropertySource static void db(DynamicPropertyRegistry r){
  String url=System.getenv("KDRIVE_TEST_DB_URL");
  if(url!=null&&!url.isBlank())CancelBoundaryTest.verifySafeIsolatedDatabase(url,System.getenv("KDRIVE_TEST_REQUIRED_SCHEMA_PREFIX"),System.getenv("KDRIVE_TEST_FIXTURE_MARKER_TOKEN"),System.getenv("KDRIVE_TEST_DB_USER"),System.getenv("KDRIVE_TEST_DB_PASSWORD"));
  r.add("spring.datasource.url",()->url==null?"jdbc:h2:mem:authsecurity;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1":url);
  r.add("spring.datasource.username",()->url==null?"sa":System.getenv("KDRIVE_TEST_DB_USER"));r.add("spring.datasource.password",()->url==null?"":System.getenv("KDRIVE_TEST_DB_PASSWORD"));
 }
 @Autowired TestRestTemplate http;@Autowired JdbcTemplate jdbc;@Autowired PasswordEncoder encoder;@Autowired FixtureClock clock;
 @BeforeEach void nextWindow(){clock.now=clock.now.plusSeconds(3600);}
 final String password="A safe test password 2026!";
 ResponseEntity<Map> call(HttpMethod method,String path,Object body,String token){HttpHeaders h=new HttpHeaders();h.setContentType(MediaType.APPLICATION_JSON);if(token!=null)h.setBearerAuth(token);return http.exchange("/api/v1"+path,method,new HttpEntity<>(body,h),Map.class);}
 Map register(String email){var r=call(HttpMethod.POST,"/auth/register",Map.of("email",email,"fullName","Fixture name","password",password,"role","ADMIN","status","LOCKED"),null);assertEquals(HttpStatus.CREATED,r.getStatusCode());return r.getBody();}
 String login(String email,String pass){var r=call(HttpMethod.POST,"/auth/login",Map.of("email",email,"password",pass),null);assertEquals(HttpStatus.OK,r.getStatusCode());return (String)r.getBody().get("token");}
 @Test void roleHashNormalizationAndActualTokenRevocation(){
  String email="Review-"+UUID.randomUUID()+"@Example.Test";Map created=register(email);Map profile=(Map)created.get("user");String id=(String)profile.get("id");
  assertEquals("USER",profile.get("role"));assertEquals("ACTIVE",profile.get("status"));assertEquals(email.toLowerCase(Locale.ROOT),profile.get("email"));
  String hash=jdbc.queryForObject("select password_hash from users where id=?",String.class,id);assertNotEquals(password,hash);assertTrue(hash.startsWith("$2a$12$")||hash.startsWith("$2b$12$"));assertTrue(encoder.matches(password,hash));
  assertEquals(HttpStatus.CONFLICT,call(HttpMethod.POST,"/auth/register",Map.of("email",email.toLowerCase(Locale.ROOT),"fullName","Other","password",password),null).getStatusCode());
  String first=(String)created.get("token"),second=login(email,password);String next="Another valid password 2026!";
  assertEquals(HttpStatus.OK,call(HttpMethod.PUT,"/me/password",Map.of("current",password,"next",next),first).getStatusCode());
  for(String token:List.of(first,second))assertEquals(HttpStatus.UNAUTHORIZED,call(HttpMethod.GET,"/auth/me",null,token).getStatusCode());
  assertEquals(HttpStatus.OK,call(HttpMethod.GET,"/auth/me",null,login(email,next)).getStatusCode());assertEquals(1L,jdbc.queryForObject("select token_version from users where id=?",Long.class,id));
 }
 @Test void normalizedEmailLoginThrottleAndWindowRecovery(){
  String email="absent-"+UUID.randomUUID()+"@example.test";
  for(int i=0;i<10;i++)assertEquals(HttpStatus.UNAUTHORIZED,call(HttpMethod.POST,"/auth/login",Map.of("email",i%2==0?email:email.toUpperCase(Locale.ROOT),"password",password),null).getStatusCode());
  assertEquals(HttpStatus.TOO_MANY_REQUESTS,call(HttpMethod.POST,"/auth/login",Map.of("email",email,"password",password),null).getStatusCode());
  clock.now=clock.now.plusSeconds(901);assertEquals(HttpStatus.UNAUTHORIZED,call(HttpMethod.POST,"/auth/login",Map.of("email",email,"password",password),null).getStatusCode());
 }
 @Test void ipLoginAndRegistrationLimitsApplyAcrossEmails(){
  for(int i=0;i<30;i++)assertEquals(HttpStatus.UNAUTHORIZED,call(HttpMethod.POST,"/auth/login",Map.of("email","missing-"+UUID.randomUUID()+"@example.test","password",password),null).getStatusCode());
  assertEquals(HttpStatus.TOO_MANY_REQUESTS,call(HttpMethod.POST,"/auth/login",Map.of("email","other@example.test","password",password),null).getStatusCode());
  for(int i=0;i<10;i++)register("signup-"+UUID.randomUUID()+"@example.test");long before=jdbc.queryForObject("select count(*) from users",Long.class);
  assertEquals(HttpStatus.TOO_MANY_REQUESTS,call(HttpMethod.POST,"/auth/register",Map.of("email","limited@example.test","fullName","Limited","password",password),null).getStatusCode());assertEquals(before,jdbc.queryForObject("select count(*) from users",Long.class));
 }
 @Test void passwordFailuresThrottleWithoutChangingHashOrTokens(){
  Map created=register("password-"+UUID.randomUUID()+"@example.test");String token=(String)created.get("token"),id=(String)((Map)created.get("user")).get("id");
  var before=jdbc.queryForList("select password_hash,token_version,version from users where id=?",id);
  for(int i=0;i<5;i++)assertEquals(HttpStatus.BAD_REQUEST,call(HttpMethod.PUT,"/me/password",Map.of("current","Wrong current 2026!","next","A valid newer password 2026!"),token).getStatusCode());
  assertEquals(HttpStatus.TOO_MANY_REQUESTS,call(HttpMethod.PUT,"/me/password",Map.of("current",password,"next","A valid newer password 2026!"),token).getStatusCode());assertEquals(before,jdbc.queryForList("select password_hash,token_version,version from users where id=?",id));
  clock.now=clock.now.plusSeconds(901);assertEquals(HttpStatus.OK,call(HttpMethod.PUT,"/me/password",Map.of("current",password,"next","A valid newer password 2026!"),token).getStatusCode());
 }
 @Test void commonPolicyRejectsWeakCompositionAndUtf8Overflow(){
  for(String bad:List.of("Aa1!abc","abcdefgh","ABCDEFGH","Abcdefgh","Abcdef12","password1!","Ab1!"+"é".repeat(35)))assertThrows(com.carrental.exception.DomainException.class,()->PasswordPolicy.validate(bad));
  PasswordPolicy.validate("Ax2#bcdE");PasswordPolicy.validate("Ab1!"+"é".repeat(34));
  long before=jdbc.queryForObject("select count(*) from users",Long.class);
  assertEquals(HttpStatus.BAD_REQUEST,call(HttpMethod.POST,"/auth/register",Map.of("email","weak@example.test","fullName","Weak","password","Password1!"),null).getStatusCode());assertEquals(before,jdbc.queryForObject("select count(*) from users",Long.class));
 }
 @Test void phoneValidationPreservesProfileOnRejection(){
  Map created=register("phone-"+UUID.randomUUID()+"@example.test");String token=(String)created.get("token"),id=(String)((Map)created.get("user")).get("id");long version=((Number)((Map)created.get("user")).get("version")).longValue();
  var before=jdbc.queryForList("select full_name,phone,version from users where id=?",id);
  for(String phone:List.of("abc","123","+1234567890123456")){
   assertEquals(HttpStatus.BAD_REQUEST,call(HttpMethod.PUT,"/me/profile",Map.of("fullName","Fixture name","phone",phone,"version",version),token).getStatusCode());assertEquals(before,jdbc.queryForList("select full_name,phone,version from users where id=?",id));
  }
  var updated=call(HttpMethod.PUT,"/me/profile",Map.of("fullName","Fixture name","phone","+84 901-234-567","currentPassword",password,"version",version),token);
  assertEquals(HttpStatus.OK,updated.getStatusCode());assertEquals("+84901234567",updated.getBody().get("phone"));
 }
 // NV2: the phone is what staff call before a handover; a session left open must not be enough to change it.
 Map<String,Object> edit(String name,String phone,String current,long version){var m=new HashMap<String,Object>();m.put("fullName",name);m.put("phone",phone);if(current!=null)m.put("currentPassword",current);m.put("version",version);return m;}
 List<Map<String,Object>> person(String id){return jdbc.queryForList("select full_name,phone,version from users where id=?",id);}
 @Test void phoneChangeNeedsTheCurrentPasswordAndNameAloneDoesNot(){
  Map created=register("nv2-"+UUID.randomUUID()+"@example.test");String token=(String)created.get("token"),id=(String)((Map)created.get("user")).get("id");
  long v=((Number)((Map)created.get("user")).get("version")).longValue();var before=person(id);
  for(String missing:Arrays.asList(null,""," ")){var r=call(HttpMethod.PUT,"/me/profile",edit("Fixture name","0901234567",missing,v),token);assertEquals(HttpStatus.BAD_REQUEST,r.getStatusCode());assertEquals("Nhập mật khẩu hiện tại để đổi số điện thoại.",r.getBody().get("message"));}
  var wrong=call(HttpMethod.PUT,"/me/profile",edit("Other name","0901234567","Wrong current 2026!",v),token);assertEquals(HttpStatus.BAD_REQUEST,wrong.getStatusCode());assertEquals("Mật khẩu hiện tại không đúng.",wrong.getBody().get("message"));
  assertEquals(before,person(id),"a refused change saves nothing, the name included");
  var ok=call(HttpMethod.PUT,"/me/profile",edit("Fixture name","0901234567",password,v),token);assertEquals(HttpStatus.OK,ok.getStatusCode());v=((Number)ok.getBody().get("version")).longValue();
  var renamed=call(HttpMethod.PUT,"/me/profile",edit("Renamed","090 123-4567",null,v),token);assertEquals(HttpStatus.OK,renamed.getStatusCode());assertEquals("Renamed",renamed.getBody().get("fullName"));assertFalse(renamed.getBody().toString().contains(password));
  v=((Number)renamed.getBody().get("version")).longValue();
  assertEquals(HttpStatus.BAD_REQUEST,call(HttpMethod.PUT,"/me/profile",edit("Renamed","",null,v),token).getStatusCode(),"clearing the phone is a change too");
  assertEquals(HttpStatus.CONFLICT,call(HttpMethod.PUT,"/me/profile",edit("Renamed","0901234567",null,v-1),token).getStatusCode());
 }
 @Test void passwordGuessesThroughTheProfileShareThePasswordLimit(){
  Map created=register("nv2-"+UUID.randomUUID()+"@example.test");String token=(String)created.get("token"),id=(String)((Map)created.get("user")).get("id");long v=((Number)((Map)created.get("user")).get("version")).longValue();var before=person(id);
  for(int i=0;i<3;i++)assertEquals(HttpStatus.BAD_REQUEST,call(HttpMethod.PUT,"/me/profile",edit("Fixture name","0901234567","Wrong current 2026!",v),token).getStatusCode());
  for(int i=0;i<2;i++)assertEquals(HttpStatus.BAD_REQUEST,call(HttpMethod.PUT,"/me/password",Map.of("current","Wrong current 2026!","next","A valid newer password 2026!"),token).getStatusCode());
  assertEquals(HttpStatus.TOO_MANY_REQUESTS,call(HttpMethod.PUT,"/me/profile",edit("Fixture name","0901234567",password,v),token).getStatusCode());assertEquals(before,person(id));
  assertEquals(HttpStatus.OK,call(HttpMethod.PUT,"/me/profile",edit("New name","",null,v),token).getStatusCode(),"a name edit does not use the allowance");
 }
 @Test void nameStaysFixedWhileABookingIsUnfinished(){
  Map created=register("nv2-"+UUID.randomUUID()+"@example.test");String token=(String)created.get("token"),id=(String)((Map)created.get("user")).get("id"),booking=UUID.randomUUID().toString();
  long v=((Number)((Map)created.get("user")).get("version")).longValue();var future=java.sql.Timestamp.from(clock.now.plusSeconds(3600));var past=java.sql.Timestamp.from(clock.now.minusSeconds(1));
  jdbc.update("insert into bookings(id,user_id,vehicle_id,pickup_branch_id,return_branch_id,start_at,end_at,created_at,expires_at,status,daily_price,rental_days,rental_total,one_way_fee,total,customer_name,vehicle_name,pickup_name,return_name,policy_version) select ?,?,v.id,v.current_branch_id,v.current_branch_id,?,?,?,?,'PENDING',1,1,1,0,1,'Snapshot name',v.name,'P','R','calendar-2026-10-17' from vehicles v order by v.id limit 1",
   booking,id,java.sql.Timestamp.from(clock.now.plusSeconds(864000)),java.sql.Timestamp.from(clock.now.plusSeconds(950400)),java.sql.Timestamp.from(clock.now),future);
  assertEquals(1,jdbc.queryForObject("select count(*) from bookings where id=?",Integer.class,booking));
  try{
   for(String open:List.of("PENDING","CONFIRMED","IN_PROGRESS","RETURNED")){
    jdbc.update("update bookings set status=? where id=?",open,booking);
    var r=call(HttpMethod.PUT,"/me/profile",edit("Someone else","",null,v),token);assertEquals(HttpStatus.CONFLICT,r.getStatusCode(),open);assertTrue(r.getBody().get("message").toString().contains("chưa kết thúc"),open);
    assertEquals("Fixture name",person(id).getFirst().get("full_name"),open);
   }
   var phoneOnly=call(HttpMethod.PUT,"/me/profile",edit(" Fixture name ","0901234567",password,v),token);assertEquals(HttpStatus.OK,phoneOnly.getStatusCode(),"the phone can still be corrected");v=((Number)phoneOnly.getBody().get("version")).longValue();
   jdbc.update("update bookings set status='PENDING',expires_at=? where id=?",past,booking);
   int n=0;for(String closed:List.of("PENDING","COMPLETED","CANCELLED","REJECTED","EXPIRED")){
    jdbc.update("update bookings set status=? where id=?",closed,booking);
    var r=call(HttpMethod.PUT,"/me/profile",edit("Name "+(++n),"0901234567",null,v),token);assertEquals(HttpStatus.OK,r.getStatusCode(),closed);v=((Number)r.getBody().get("version")).longValue();
   }
   assertEquals("Snapshot name",jdbc.queryForObject("select customer_name from bookings where id=?",String.class,booking));
  }finally{jdbc.update("delete from bookings where id=?",booking);}
 }
}
