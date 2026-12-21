package com.carrental;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Opt-in, real MySQL only. Creates new named schemas; never drops/cleans/repairs. */
@EnabledIfEnvironmentVariable(named="KDRIVE_MIGRATION_MYSQL_URL", matches="jdbc:mysql:.*")
class MySqlMigrationTest {
 private final String base=System.getenv("KDRIVE_MIGRATION_MYSQL_URL");
 private final String user=System.getenv("KDRIVE_MIGRATION_MYSQL_USER");
 private final String password=System.getenv("KDRIVE_MIGRATION_MYSQL_PASSWORD");
 @BeforeEach void verifyFixtureBeforeDdl() {
  String fixture=System.getenv("KDRIVE_TEST_DB_URL");
  verifyMigrationTarget(base,fixture,()->CancelBoundaryTest.verifySafeIsolatedDatabase(fixture,
   System.getenv("KDRIVE_TEST_REQUIRED_SCHEMA_PREFIX"),System.getenv("KDRIVE_TEST_FIXTURE_MARKER_TOKEN"),user,password));
 }
 static void verifyMigrationTarget(String adminUrl,String fixtureUrl,Runnable verifyMarker) {
  if(adminUrl==null || fixtureUrl==null || !fixtureUrl.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/[A-Za-z0-9_]+\\?.*"))
   throw new IllegalStateException("[MIGRATION GUARD] Explicit isolated fixture required before DDL");
  var uri=java.net.URI.create(fixtureUrl.substring(5));
  if(uri.getPort()==3306 || uri.getPort()==33385 || !adminUrl.equals(fixtureUrl.replace(uri.getPath()+"?","/mysql?")))
   throw new IllegalStateException("[MIGRATION GUARD] Admin connection must match isolated fixture endpoint");
  verifyMarker.run();
 }
 private JdbcTemplate jdbc(String schema){return new JdbcTemplate(new DriverManagerDataSource(base.replace("/mysql?","/"+schema+"?"),user,password));}
 private Flyway flyway(String schema,String target){var config=Flyway.configure().dataSource(jdbc(schema).getDataSource()).locations("classpath:db/migration").cleanDisabled(true).baselineOnMigrate(false);if(target!=null)config.target(target);return config.load();}
 private List<Map<String,Object>> data(JdbcTemplate j){var result=new ArrayList<Map<String,Object>>();for(String table:j.queryForList("select table_name from information_schema.tables where table_schema=database() and table_name <> 'flyway_schema_history' order by table_name",String.class)){for(var row:j.queryForList("select * from `"+table+"` order by 1")){var copy=new TreeMap<String,Object>(row);copy.put("_table",table);if("users".equals(table))stripEmailVerification(copy);if("incident_cases".equals(table))stripViolationNotice(copy);if("branches".equals(table))stripBranchCoordinates(copy);if("vehicles".equals(table) && copy.containsKey("spec_history"))assertNull(copy.remove("spec_history"),"Legacy spec history");if("vehicles".equals(table) && copy.containsKey("inspection_expires_on")){assertNull(copy.remove("inspection_expires_on"),"Legacy inspection expiry");assertNull(copy.remove("insurance_expires_on"),"Legacy insurance expiry");}if("vehicles".equals(table) && copy.containsKey("transfer_history"))assertNull(copy.remove("transfer_history"),"Legacy transfer history");if("vehicles".equals(table) && copy.containsKey("condition_photos"))assertNull(copy.remove("condition_photos"),"Legacy vehicle condition photos");if("bookings".equals(table) && copy.containsKey("condition_set"))assertNull(copy.remove("condition_set"),"Legacy booking condition set");if("vehicle_handover_records".equals(table) && copy.containsKey("condition_photos"))assertNull(copy.remove("condition_photos"),"Legacy record condition photos");if("bookings".equals(table) && copy.containsKey("vehicle_swap_proposal")){assertNull(copy.remove("vehicle_swap_proposal"),"Legacy swap proposal");assertNull(copy.remove("vehicle_swap_history"),"Legacy swap history");}if("contracts".equals(table) && copy.containsKey("revision")){assertEquals(1,((Number)copy.remove("revision")).intValue(),"Legacy contract revision");assertNull(copy.remove("revision_history"),"Legacy contract revisions");}result.add(copy);}}return result;}
 // EV1 (V17): accounts that existed before V17 keep the defaults (not required, nothing issued), then the columns are left out of the comparison.
 // V18: legacy incidents retain null notice fields; assert each value before comparing the old columns.
 private static void stripViolationNotice(Map<String,Object> row){
  for(String c:List.of("claim_due_date","claim_payment_status","claim_payment_evidence","claim_settled_at","claim_email_sent_at")) if(row.containsKey(c))assertNull(row.remove(c),c);
  if(!row.containsKey("notice_number"))return;
  for(String c:List.of("notice_number","issuing_authority","violation_act","fine_amount","fine_due_date","fine_payment_status","fine_payment_evidence","email_sent_at"))assertNull(row.remove(c),c);
 }
 // TS8 (V20): branches that existed before V20 have no coordinates until an Admin enters them.
 private static void stripBranchCoordinates(Map<String,Object> row){for(String c:List.of("latitude","longitude"))if(row.containsKey(c))assertNull(row.remove(c),c);}
 private static void stripEmailVerification(Map<String,Object> row){if(!row.containsKey("email_verification_required"))return;Object required=row.remove("email_verification_required");assertTrue(Boolean.FALSE.equals(required)||Integer.valueOf(0).equals(required)||Long.valueOf(0).equals(required),"email_verification_required="+required);for(String c:List.of("email_verified_at","email_otp_hash","email_otp_expires_at","email_otp_sent_at"))assertNull(row.remove(c),c);assertEquals(0,((Number)row.remove("email_otp_attempts")).intValue());}
 private List<Map<String,Object>> structure(JdbcTemplate j){var result=new ArrayList<Map<String,Object>>();for(String sql:List.of(
  "select table_name,column_name,column_type,is_nullable,column_default,extra from information_schema.columns where table_schema=database() and table_name <> 'flyway_schema_history' order by table_name,ordinal_position",
  "select table_name,index_name,non_unique,seq_in_index,column_name from information_schema.statistics where table_schema=database() and table_name <> 'flyway_schema_history' order by table_name,index_name,seq_in_index",
  "select table_name,constraint_name,column_name,referenced_table_name,referenced_column_name from information_schema.key_column_usage where table_schema=database() and table_name <> 'flyway_schema_history' order by table_name,constraint_name,ordinal_position",
  "select constraint_name,check_clause from information_schema.check_constraints where constraint_schema=database() order by constraint_name"))result.addAll(j.queryForList(sql));return result;}
 @Test void partialHistoricalV2BlocksRetryWithoutRepair()throws Exception{
  String archive=System.getenv("KDRIVE_HISTORICAL_MIGRATION_DIR");
  org.junit.jupiter.api.Assumptions.assumeTrue(archive!=null,"Historical migration snapshot is required for this probe");
  assertTrue(base.matches("jdbc:mysql://(127\\.0\\.0\\.1|localhost):[0-9]+/mysql\\?.*"));
  String schema="phase5_p_"+UUID.randomUUID().toString().replace("-","");jdbc("mysql").execute("create database `"+schema+"` character set utf8mb4 collate utf8mb4_0900_ai_ci");
  var old=Flyway.configure().dataSource(jdbc(schema).getDataSource()).locations("filesystem:"+Path.of(archive).toAbsolutePath().toString().replace('\\','/')).cleanDisabled(true).target("1").load();old.migrate();
  var j=jdbc(schema);try(var connection=j.getDataSource().getConnection()){ScriptUtils.executeSqlScript(connection,new ClassPathResource("db/fixture/phase5-v1-data.sql"));}
  var oldV2=Flyway.configure().dataSource(j.getDataSource()).locations("filesystem:"+Path.of(archive).toAbsolutePath().toString().replace('\\','/')).cleanDisabled(true).load();
  assertThrows(org.flywaydb.core.api.FlywayException.class,oldV2::migrate);
  assertEquals(1,j.queryForObject("select count(*) from flyway_schema_history where version='2' and success=0",Integer.class));
  assertEquals(6,j.queryForObject("select count(*) from information_schema.columns where table_schema=database() and table_name='incident_events' and column_name in ('previous_status','next_status','assessed_damage','third_party_coverage','requested_amount','responsibility_basis')",Integer.class));
  assertEquals("bigint",j.queryForObject("select data_type from information_schema.columns where table_schema=database() and table_name='reviews' and column_name='vehicle_id'",String.class));
  var before=data(j);assertThrows(org.flywaydb.core.api.FlywayException.class,()->flyway(schema,null).migrate());assertEquals(before,data(j));
  assertEquals("Preserve this review",j.queryForObject("select content from reviews where id='review-audit'",String.class));
  String output=System.getenv("KDRIVE_MIGRATION_ARTIFACT_DIR");if(output!=null)Files.writeString(Path.of(output).resolve("partial-history.txt"),"schema="+schema+"\n"+j.queryForList("select * from flyway_schema_history order by installed_rank")+"\n"+structure(j));
 }
 @Test void freshAndV1UpgradePreserveDataAndMatchSchema()throws Exception{
  assertTrue(base.matches("jdbc:mysql://(127\\.0\\.0\\.1|localhost):[0-9]+/mysql\\?.*"),"Explicit isolated local MySQL admin URL required");
  String suffix=UUID.randomUUID().toString().replace("-","");String fresh="phase5_f_"+suffix,upgrade="phase5_u_"+suffix;
  var admin=jdbc("mysql");assertTrue(admin.queryForObject("select version()",String.class).startsWith("8.4."));
  for(String schema:List.of(fresh,upgrade))admin.execute("create database `"+schema+"` character set utf8mb4 collate utf8mb4_0900_ai_ci");
  var f=flyway(fresh,null);assertEquals(25,f.migrate().migrationsExecuted);f.validate();
  var v1=flyway(upgrade,"1");assertEquals(1,v1.migrate().migrationsExecuted);
  var u=jdbc(upgrade);try(var connection=u.getDataSource().getConnection()){ScriptUtils.executeSqlScript(connection,new ClassPathResource("db/fixture/phase5-v1-data.sql"));}
  var before=data(u);assertFalse(before.isEmpty());
  var v2=flyway(upgrade,null);assertEquals(24,v2.migrate().migrationsExecuted);v2.validate();
  // All original columns/rows must remain exactly equal; only new nullable event fields differ.
  var after=data(u);stripReturnPolicyColumns(after);stripPhotoColumns(after);for(var row:after){if("incident_events".equals(row.get("_table")))for(String c:List.of("previous_status","next_status","assessed_damage","third_party_coverage","requested_amount","responsibility_basis")){assertNull(row.remove(c));}if("vehicles".equals(row.get("_table")))assertNull(row.remove("created_at"));}
  for(var row:after)if("locations".equals(row.get("_table")))assertNull(row.remove("visit_metadata"));
  assertEquals(before,after);
  assertEquals(structure(jdbc(fresh)),structure(u));
  assertEquals(30,u.queryForObject("select count(*) from information_schema.tables where table_schema=database()",Integer.class));
  assertEquals(51,u.queryForObject("select count(*) from information_schema.referential_constraints where constraint_schema=database()",Integer.class));
  assertEquals(0,u.queryForObject("select count(*) from information_schema.columns where table_schema=database() and table_name='reviews' and column_name='vehicle_id'",Integer.class));
  assertEquals("bigint",u.queryForObject("select data_type from information_schema.columns where table_schema=database() and table_name='incident_events' and column_name='requested_amount'",String.class));
  assertEquals(0,v2.migrate().migrationsExecuted);
  for(String schema:List.of(fresh,upgrade))assertEquals(25,jdbc(schema).queryForObject("select count(*) from flyway_schema_history where success=1",Integer.class));
  String output=System.getenv("KDRIVE_MIGRATION_ARTIFACT_DIR");if(output!=null){Path dir=Path.of(output);Files.createDirectories(dir);Files.writeString(dir.resolve("migration-schema.txt"),"fresh="+fresh+"\nupgrade="+upgrade+"\n"+structure(u));Files.writeString(dir.resolve("upgrade-preservation.txt"),"before="+before+"\nafter="+after+"\nequal="+before.equals(after));Files.writeString(dir.resolve("flyway-history.txt"),u.queryForList("select * from flyway_schema_history order by installed_rank").toString());}
 }
 @Test void v2UpgradePreservesVehicleRowsAndAddsUnknownCreationDate(){
  String schema="phase5_v2_"+UUID.randomUUID().toString().replace("-","");
  jdbc("mysql").execute("create database `"+schema+"` character set utf8mb4 collate utf8mb4_0900_ai_ci");
  flyway(schema,"2").migrate();var j=jdbc(schema);
  try(var connection=j.getDataSource().getConnection()){ScriptUtils.executeSqlScript(connection,new ClassPathResource("db/fixture/phase5-v1-data.sql"));}catch(Exception e){throw new RuntimeException(e);}
  var before=data(j);var history=j.queryForList("select version,checksum,success from flyway_schema_history where version in ('1','2') order by version");
  var finalFlyway=flyway(schema,null);assertEquals(23,finalFlyway.migrate().migrationsExecuted);finalFlyway.validate();
  var after=data(j);stripReturnPolicyColumns(after);stripPhotoColumns(after);for(var row:after){if("vehicles".equals(row.get("_table")))assertNull(row.remove("created_at"));if("locations".equals(row.get("_table")))assertNull(row.remove("visit_metadata"));}assertEquals(before,after);
  assertEquals(history,j.queryForList("select version,checksum,success from flyway_schema_history where version in ('1','2') order by version"));
  assertEquals(1,j.queryForObject("select count(*) from flyway_schema_history where version='3' and success=1",Integer.class));
  assertEquals(30,j.queryForObject("select count(*) from information_schema.tables where table_schema=database()",Integer.class));
  assertEquals(51,j.queryForObject("select count(*) from information_schema.referential_constraints where constraint_schema=database()",Integer.class));
 }
 @Test void v3UpgradeKeepsAllRowsAndHistoryAndAddsUnknownVisitMetadata()throws Exception{
  String schema="phase5_v3_"+UUID.randomUUID().toString().replace("-","");
  jdbc("mysql").execute("create database `"+schema+"` character set utf8mb4 collate utf8mb4_0900_ai_ci");
  flyway(schema,"3").migrate();var j=jdbc(schema);
  try(var connection=j.getDataSource().getConnection()){ScriptUtils.executeSqlScript(connection,new ClassPathResource("db/fixture/phase5-v1-data.sql"));}
  j.update("insert into location_categories(id,name) values('legacy-lc','Legacy category')");
  j.update("insert into locations(id,category_id,name,latitude,longitude,status) values('legacy-location','legacy-lc','Legacy location',16.0611,108.2232,'ACTIVE')");
  var before=data(j);var history=j.queryForList("select version,checksum,success from flyway_schema_history order by version");
  var upgrade=flyway(schema,null);assertEquals(22,upgrade.migrate().migrationsExecuted);upgrade.validate();
  var after=data(j);stripReturnPolicyColumns(after);stripPhotoColumns(after);for(var row:after)if("locations".equals(row.get("_table")))assertNull(row.remove("visit_metadata"));
  assertEquals(before,after);assertEquals(history,j.queryForList("select version,checksum,success from flyway_schema_history where version in ('1','2','3') order by version"));
  assertEquals(30,j.queryForObject("select count(*) from information_schema.tables where table_schema=database()",Integer.class));
  assertNull(j.queryForObject("select visit_metadata from locations where id='legacy-location'",String.class));
  assertEquals(0,upgrade.migrate().migrationsExecuted);
 }
 private void stripReturnPolicyColumns(List<Map<String,Object>> rows){stripReturnAssessmentColumns(rows);
  for(var row:rows)if("bookings".equals(row.get("_table")))for(String c:List.of("return_policy_version","return_policy_snapshot","return_policy_accepted_at"))assertNull(row.remove(c));
 }
 private void stripPhotoColumns(List<Map<String,Object>> rows){
  stripDepositColumns(rows);
  for(var row:rows)if("driver_licenses".equals(row.get("_table"))){
   assertEquals("MISSING",row.remove("photo_review_status"));
   for(String column:List.of("front_photo","back_photo","photo_review_reason","photo_reviewed_by","photo_reviewed_at"))assertNull(row.remove(column));
  }
 }
 @Test void v4UpgradePreservesLicenseAndPhysicalVerificationWithoutInventingApproval()throws Exception{
  String schema="phase5_v4_"+UUID.randomUUID().toString().replace("-","");
  jdbc("mysql").execute("create database `"+schema+"` character set utf8mb4 collate utf8mb4_0900_ai_ci");
  flyway(schema,"4").migrate();var j=jdbc(schema);
  try(var connection=j.getDataSource().getConnection()){ScriptUtils.executeSqlScript(connection,new ClassPathResource("db/fixture/phase5-v1-data.sql"));}
  String userId=j.queryForObject("select id from users order by id limit 1",String.class);
  j.update("insert into driver_licenses(id,user_id,license_number,scheme,license_class,expires_on,automatic_only,status,version) values('upgrade-license',?,'SYNTHETIC-UPGRADE','VN_2025','B','2030-12-31',false,'VERIFIED',7)",userId);
  var before=data(j);var history=j.queryForList("select version,checksum,success from flyway_schema_history order by version");
  var upgrade=flyway(schema,null);assertEquals(21,upgrade.migrate().migrationsExecuted);upgrade.validate();
  var after=data(j);stripReturnPolicyColumns(after);stripPhotoColumns(after);assertEquals(before,after);
  assertEquals(history,j.queryForList("select version,checksum,success from flyway_schema_history where version in ('1','2','3','4') order by version"));
  assertEquals(30,j.queryForObject("select count(*) from information_schema.tables where table_schema=database()",Integer.class));
  assertEquals(51,j.queryForObject("select count(*) from information_schema.referential_constraints where constraint_schema=database()",Integer.class));
 }

 private void stripQrColumns(List<Map<String,Object>> rows){
  for(var row:rows)if("bookings".equals(row.get("_table"))){
   for(String column:List.of("deposit_method","deposit_mode","original_hold_until","payment_due_at","review_due_at","reported_at","deposit_receiver_snapshot"))assertNull(row.remove(column));
  }
 }
 private void stripDepositColumns(List<Map<String,Object>> rows){
  stripQrColumns(rows);
  for(var row:rows)if("bookings".equals(row.get("_table"))){
   assertEquals(false,row.remove("deposit_required"));assertEquals(0L,row.remove("deposit_amount"));
   for(String column:List.of("deposit_policy","deposit_approved_at","deposit_approved_by","deposit_license_version","deposit_txn_ref","cancellation_kind"))assertNull(row.remove(column));
  }
 }
 @Test void v5UpgradePreservesAllRowsAndLegacyDepositExemption()throws Exception{
  String schema="phase5_v5_"+UUID.randomUUID().toString().replace("-","");
  jdbc("mysql").execute("create database `"+schema+"` character set utf8mb4 collate utf8mb4_0900_ai_ci");
  flyway(schema,"5").migrate();var j=jdbc(schema);
  try(var connection=j.getDataSource().getConnection()){ScriptUtils.executeSqlScript(connection,new ClassPathResource("db/fixture/phase5-v1-data.sql"));}
  var before=data(j);assertFalse(before.isEmpty());var history=j.queryForList("select version,checksum,success from flyway_schema_history order by version");
  var upgrade=flyway(schema,null);assertEquals(20,upgrade.migrate().migrationsExecuted);upgrade.validate();
  var after=data(j);stripReturnPolicyColumns(after);stripDepositColumns(after);assertEquals(before,after);
  assertEquals(history,j.queryForList("select version,checksum,success from flyway_schema_history where version in ('1','2','3','4','5') order by version"));
  assertEquals(30,j.queryForObject("select count(*) from information_schema.tables where table_schema=database()",Integer.class));
  assertEquals(51,j.queryForObject("select count(*) from information_schema.referential_constraints where constraint_schema=database()",Integer.class));
  assertEquals(0,upgrade.migrate().migrationsExecuted);
 }

 @Test void v6UpgradePreservesPaymentsAndAllowsExcessThenCancellationRefund()throws Exception{
  String schema="phase5_v6_"+UUID.randomUUID().toString().replace("-","");
  jdbc("mysql").execute("create database `"+schema+"` character set utf8mb4 collate utf8mb4_0900_ai_ci");
  flyway(schema,"6").migrate();var j=jdbc(schema);
  try(var connection=j.getDataSource().getConnection()){ScriptUtils.executeSqlScript(connection,new ClassPathResource("db/fixture/phase5-v1-data.sql"));}
  String booking=j.queryForObject("select id from bookings order by id limit 1",String.class);
  j.update("update bookings set deposit_required=true,deposit_amount=300,deposit_policy='sandbox-deposit-30-v1' where id=?",booking);
  j.update("insert into payment_transactions(id,booking_id,amount,status,created_at,expires_at,applied) values('legacy-pay',?,300,'SUCCEEDED',UTC_TIMESTAMP(),UTC_TIMESTAMP(),true)",booking);
  var oldHistory=j.queryForList("select version,checksum,success from flyway_schema_history order by installed_rank");
  var upgrade=flyway(schema,null);assertEquals(19,upgrade.migrate().migrationsExecuted);upgrade.validate();
  assertEquals(oldHistory,j.queryForList("select version,checksum,success from flyway_schema_history where cast(version as unsigned)<=6 order by installed_rank"));
  assertEquals(300,j.queryForObject("select applied_amount from payment_transactions where id='legacy-pay'",Long.class));
  assertEquals("VNPAY_SANDBOX",j.queryForObject("select deposit_method from bookings where id=?",String.class,booking));
  for(int n=1;n<=2;n++) j.update("insert into payment_refunds(id,payment_id,booking_id,amount,status,kind,reason,created_at,business_key) values(?,'legacy-pay',?,100,'REQUESTED',?,'Fixture reason',UTC_TIMESTAMP(),?)","refund-"+n,booking,"KIND"+n,"legacy-pay:KIND"+n);
  assertEquals(2,j.queryForObject("select count(*) from payment_refunds where payment_id='legacy-pay'",Integer.class));
  assertEquals(30,j.queryForObject("select count(*) from information_schema.tables where table_schema=database()",Integer.class));
 }

 private void stripReturnAssessmentColumns(List<Map<String,Object>> rows){stripRentalBalanceColumns(rows);for(var row:rows)if("bookings".equals(row.get("_table")))assertNull(row.remove("return_assessment"));}
 // L4 (V14): every remaining-rent column is added empty on existing bookings.
 // L5 (V15): handover/return records gain empty fuel/odometer readings.
 // L8 (V16): existing contracts gain an empty customer acceptance time.
 private void stripContractAcceptance(List<Map<String,Object>> rows){for(var row:rows)if("contracts".equals(row.get("_table")))assertNull(row.remove("accepted_at"),"accepted_at");}
 private void stripHandoverReadings(List<Map<String,Object>> rows){stripContractAcceptance(rows);for(var row:rows)if("vehicle_handover_records".equals(row.get("_table")))for(String c:List.of("fuel_level","odometer_km"))assertNull(row.remove(c),c);}
 private void stripRentalBalanceColumns(List<Map<String,Object>> rows){stripHandoverReadings(rows);for(var row:rows)if("bookings".equals(row.get("_table")))for(String c:List.of("rental_balance_policy","rental_balance_amount","rental_balance_method","rental_balance_reference","rental_balance_recorded_by","rental_balance_recorded_by_name","rental_balance_recorded_at","rental_balance_key","rental_balance_demo","rental_balance_log"))assertNull(row.remove(c),c);}
 @Test void v9UpgradeAddsOnlyNullableReturnPolicyAndPreservesSnapshotsPaymentsAndHistory()throws Exception{
  String schema="phase5_v9_"+UUID.randomUUID().toString().replace("-","");jdbc("mysql").execute("create database `"+schema+"` character set utf8mb4 collate utf8mb4_0900_ai_ci");
  flyway(schema,"9").migrate();var j=jdbc(schema);
  try(var connection=j.getDataSource().getConnection()){ScriptUtils.executeSqlScript(connection,new ClassPathResource("db/fixture/phase5-v1-data.sql"));}
  String booking=j.queryForObject("select id from bookings order by id limit 1",String.class);
  j.update("insert into payment_transactions(id,booking_id,amount,status,created_at,expires_at,applied,applied_amount) values('v9-preserved',?,300,'SUCCEEDED',UTC_TIMESTAMP(),UTC_TIMESTAMP(),true,300)",booking);
  var before=data(j);var history=j.queryForList("select version,checksum,success from flyway_schema_history order by installed_rank");
  var upgraded=flyway(schema,null);assertEquals(16,upgraded.migrate().migrationsExecuted);upgraded.validate();
  var after=data(j);stripReturnPolicyColumns(after);assertEquals(before,after);
  assertEquals(history,j.queryForList("select version,checksum,success from flyway_schema_history where cast(version as unsigned)<=9 order by installed_rank"));
  assertEquals(30,j.queryForObject("select count(*) from information_schema.tables where table_schema=database()",Integer.class));
  assertEquals(0,upgraded.migrate().migrationsExecuted);
 }


 @Test void v10UpgradePreservesAcceptedPolicyAndAllExistingRows()throws Exception{
  String schema="phase5_v10_"+UUID.randomUUID().toString().replace("-","");jdbc("mysql").execute("create database `"+schema+"` character set utf8mb4 collate utf8mb4_0900_ai_ci");
  flyway(schema,"10").migrate();var j=jdbc(schema);
  try(var connection=j.getDataSource().getConnection()){ScriptUtils.executeSqlScript(connection,new ClassPathResource("db/fixture/phase5-v1-data.sql"));}
  String booking=j.queryForObject("select id from bookings order by id limit 1",String.class);
  String terms=new com.carrental.modules.booking.service.ReturnPolicy(new com.fasterxml.jackson.databind.ObjectMapper()).snapshot(650000);
  j.update("update bookings set return_policy_version='same-branch-return-v1',return_policy_snapshot=?,return_policy_accepted_at='2026-10-23 03:00:00' where id=?",terms,booking);
  j.update("insert into payment_transactions(id,booking_id,amount,status,created_at,expires_at,applied,applied_amount) values('v10-preserved',?,300,'SUCCEEDED',UTC_TIMESTAMP(),UTC_TIMESTAMP(),true,300)",booking);
  var before=data(j);var history=j.queryForList("select version,checksum,success from flyway_schema_history order by installed_rank");
  var upgraded=flyway(schema,null);assertEquals(15,upgraded.migrate().migrationsExecuted);upgraded.validate();
  var after=data(j);stripReturnAssessmentColumns(after);assertEquals(before,after);
  assertEquals(history,j.queryForList("select version,checksum,success from flyway_schema_history where cast(version as unsigned)<=10 order by installed_rank"));
  assertEquals(30,j.queryForObject("select count(*) from information_schema.tables where table_schema=database()",Integer.class));assertEquals(0,upgraded.migrate().migrationsExecuted);
 }
 @Test void v11UpgradePreservesAssessmentAndAddsEmptySettlementLedger()throws Exception{
  String schema="phase5_v11_"+UUID.randomUUID().toString().replace("-","");jdbc("mysql").execute("create database `"+schema+"` character set utf8mb4 collate utf8mb4_0900_ai_ci");
  flyway(schema,"11").migrate();var j=jdbc(schema);
  try(var connection=j.getDataSource().getConnection()){ScriptUtils.executeSqlScript(connection,new ClassPathResource("db/fixture/phase5-v1-data.sql"));}
  j.update("update bookings set return_assessment='{\"amountVnd\":1950000,\"collectionStatus\":\"UNPAID\"}'");
  var before=data(j);var history=j.queryForList("select version,checksum,success from flyway_schema_history order by installed_rank");
  var upgraded=flyway(schema,null);assertEquals(14,upgraded.migrate().migrationsExecuted);upgraded.validate();
  var afterV11=data(j);stripRentalBalanceColumns(afterV11);assertEquals(before,afterV11);assertEquals(history,j.queryForList("select version,checksum,success from flyway_schema_history where cast(version as unsigned)<=11 order by installed_rank"));
  assertEquals(0,j.queryForObject("select count(*) from booking_return_settlements",Integer.class));
  assertEquals(30,j.queryForObject("select count(*) from information_schema.tables where table_schema=database()",Integer.class));
  assertEquals(0,upgraded.migrate().migrationsExecuted);
 }
 @Test void v12UpgradeAddsEmptyCustomerNoteAndPreservesRefundsAndHistory()throws Exception{
  // QR-D4: V13 only adds a nullable customer_note; existing refund rows, internal reasons and history stay unchanged.
  String schema="phase5_v12_"+UUID.randomUUID().toString().replace("-","");jdbc("mysql").execute("create database `"+schema+"` character set utf8mb4 collate utf8mb4_0900_ai_ci");
  flyway(schema,"12").migrate();var j=jdbc(schema);
  try(var connection=j.getDataSource().getConnection()){ScriptUtils.executeSqlScript(connection,new ClassPathResource("db/fixture/phase5-v1-data.sql"));}
  String booking=j.queryForObject("select id from bookings order by id limit 1",String.class);
  j.update("insert into payment_transactions(id,booking_id,amount,status,created_at,expires_at,applied,applied_amount) values('v12-pay',?,300,'SUCCEEDED',UTC_TIMESTAMP(),UTC_TIMESTAMP(),false,0)",booking);
  j.update("insert into payment_refunds(id,payment_id,booking_id,amount,status,kind,reason,created_at,business_key) values('v12-refund','v12-pay',?,100,'APPROVED','LATE_CUSTOMER','Internal reason before V13',UTC_TIMESTAMP(),'v12-pay:LATE_CUSTOMER')",booking);
  var before=data(j);var history=j.queryForList("select version,checksum,success from flyway_schema_history order by installed_rank");
  var upgraded=flyway(schema,null);assertEquals(13,upgraded.migrate().migrationsExecuted);upgraded.validate();
  var after=data(j);stripRentalBalanceColumns(after);for(var row:after)if("payment_refunds".equals(row.get("_table")))assertNull(row.remove("customer_note"),"existing refunds keep an empty customer note");
  assertEquals(before,after);
  assertEquals("Internal reason before V13",j.queryForObject("select reason from payment_refunds where id='v12-refund'",String.class));
  assertEquals("YES",j.queryForObject("select is_nullable from information_schema.columns where table_schema=database() and table_name='payment_refunds' and column_name='customer_note'",String.class));
  assertEquals(500L,j.queryForObject("select character_maximum_length from information_schema.columns where table_schema=database() and table_name='payment_refunds' and column_name='customer_note'",Long.class));
  assertEquals(history,j.queryForList("select version,checksum,success from flyway_schema_history where cast(version as unsigned)<=12 order by installed_rank"));
  assertEquals(30,j.queryForObject("select count(*) from information_schema.tables where table_schema=database()",Integer.class));
  assertEquals(0,upgraded.migrate().migrationsExecuted);
 }
 @Test void v13UpgradeAddsEmptyRentalBalanceAndKeepsBookingsAndHistory()throws Exception{
  // L4: V14 only adds nullable remaining-rent columns and one FK; existing bookings keep the old handover flow (policy NULL).
  String schema="phase5_v13_"+UUID.randomUUID().toString().replace("-","");jdbc("mysql").execute("create database `"+schema+"` character set utf8mb4 collate utf8mb4_0900_ai_ci");
  flyway(schema,"13").migrate();var j=jdbc(schema);
  try(var connection=j.getDataSource().getConnection()){ScriptUtils.executeSqlScript(connection,new ClassPathResource("db/fixture/phase5-v1-data.sql"));}
  var before=data(j);assertFalse(before.isEmpty());var history=j.queryForList("select version,checksum,success from flyway_schema_history order by installed_rank");
  var upgraded=flyway(schema,null);assertEquals(12,upgraded.migrate().migrationsExecuted);upgraded.validate();
  var after=data(j);stripRentalBalanceColumns(after);assertEquals(before,after);
  assertEquals(history,j.queryForList("select version,checksum,success from flyway_schema_history where cast(version as unsigned)<=13 order by installed_rank"));
  assertEquals(0,j.queryForObject("select count(*) from bookings where rental_balance_policy is not null or rental_balance_log is not null",Integer.class));
  assertEquals(30,j.queryForObject("select count(*) from information_schema.tables where table_schema=database()",Integer.class));
  assertEquals(51,j.queryForObject("select count(*) from information_schema.referential_constraints where constraint_schema=database()",Integer.class));
  String booking=j.queryForObject("select id from bookings order by id limit 1",String.class);
  // CHECK: a record without a policy, a transfer without reference, or a zero amount are refused by the database.
  assertThrows(Exception.class,()->j.update("update bookings set rental_balance_amount=100,rental_balance_method='CASH',rental_balance_recorded_by=user_id,rental_balance_recorded_by_name='x',rental_balance_recorded_at=UTC_TIMESTAMP(),rental_balance_key='k',rental_balance_demo=true where id=?",booking));
  j.update("update bookings set rental_balance_policy='rental-balance-v1' where id=?",booking);
  assertThrows(Exception.class,()->j.update("update bookings set rental_balance_amount=100,rental_balance_method='BANK_TRANSFER',rental_balance_recorded_by=user_id,rental_balance_recorded_by_name='x',rental_balance_recorded_at=UTC_TIMESTAMP(),rental_balance_key='k',rental_balance_demo=true where id=?",booking));
  assertThrows(Exception.class,()->j.update("update bookings set rental_balance_amount=0,rental_balance_method='CASH',rental_balance_recorded_by=user_id,rental_balance_recorded_by_name='x',rental_balance_recorded_at=UTC_TIMESTAMP(),rental_balance_key='k',rental_balance_demo=true where id=?",booking));
  assertEquals(1,j.update("update bookings set rental_balance_amount=100,rental_balance_method='CASH',rental_balance_recorded_by=user_id,rental_balance_recorded_by_name='x',rental_balance_recorded_at=UTC_TIMESTAMP(),rental_balance_key='k',rental_balance_demo=true where id=?",booking));
  assertEquals(0,upgraded.migrate().migrationsExecuted);
 }
 @Test void v14UpgradeAddsEmptyHandoverReadingsAndKeepsRecordsAndHistory()throws Exception{
  // L5: V15 only adds nullable fuel/odometer readings with CHECKs; existing handover/return records keep their content.
  String schema="phase5_v14_"+UUID.randomUUID().toString().replace("-","");jdbc("mysql").execute("create database `"+schema+"` character set utf8mb4 collate utf8mb4_0900_ai_ci");
  flyway(schema,"14").migrate();var j=jdbc(schema);
  try(var connection=j.getDataSource().getConnection()){ScriptUtils.executeSqlScript(connection,new ClassPathResource("db/fixture/phase5-v1-data.sql"));}
  String booking=j.queryForObject("select id from bookings order by id limit 1",String.class);String actor=j.queryForObject("select user_id from bookings where id=?",String.class,booking);
  String branch=j.queryForObject("select pickup_branch_id from bookings where id=?",String.class,booking);
  j.update("delete from vehicle_handover_records where booking_id=? and kind='HANDOVER'",booking);
  j.update("insert into vehicle_handover_records(id,booking_id,kind,actor_id,branch_id,occurred_at,condition_note,maintenance) values('v14-handover',?,'HANDOVER',?,?,UTC_TIMESTAMP(),'Before V15',false)",booking,actor,branch);
  var before=data(j);var history=j.queryForList("select version,checksum,success from flyway_schema_history order by installed_rank");
  var upgraded=flyway(schema,null);assertEquals(11,upgraded.migrate().migrationsExecuted);upgraded.validate();
  var after=data(j);stripHandoverReadings(after);assertEquals(before,after);
  assertEquals(history,j.queryForList("select version,checksum,success from flyway_schema_history where cast(version as unsigned)<=14 order by installed_rank"));
  assertEquals(30,j.queryForObject("select count(*) from information_schema.tables where table_schema=database()",Integer.class));
  assertEquals(51,j.queryForObject("select count(*) from information_schema.referential_constraints where constraint_schema=database()",Integer.class));
  for(String bad:List.of("fuel_level=9,odometer_km=1","fuel_level=-1,odometer_km=1","fuel_level=4,odometer_km=-1","fuel_level=4,odometer_km=null","fuel_level=null,odometer_km=10"))
   assertThrows(Exception.class,()->j.update("update vehicle_handover_records set "+bad+" where id='v14-handover'"),bad);
  assertEquals(1,j.update("update vehicle_handover_records set fuel_level=8,odometer_km=0 where id='v14-handover'"));
  assertEquals(0,upgraded.migrate().migrationsExecuted);
 }
 @Test void v15UpgradeAddsEmptyContractAcceptanceAndKeepsContractsAndHistory()throws Exception{
  // L8: V16 only adds a nullable accepted_at on contracts; existing contracts keep their snapshot and terms version.
  String schema="phase5_v15_"+UUID.randomUUID().toString().replace("-","");jdbc("mysql").execute("create database `"+schema+"` character set utf8mb4 collate utf8mb4_0900_ai_ci");
  flyway(schema,"15").migrate();var j=jdbc(schema);
  try(var connection=j.getDataSource().getConnection()){ScriptUtils.executeSqlScript(connection,new ClassPathResource("db/fixture/phase5-v1-data.sql"));}
  String booking=j.queryForObject("select id from bookings order by id limit 1",String.class);
  j.update("delete from contracts where booking_id=?",booking);
  j.update("insert into contracts(id,booking_id,issued_at,snapshot,terms_version) values('v15-contract',?,UTC_TIMESTAMP(),'{\"terms\":\"Before V16\"}','contract-2026-11-12')",booking);
  var before=data(j);var history=j.queryForList("select version,checksum,success from flyway_schema_history order by installed_rank");
  var upgraded=flyway(schema,null);assertEquals(10,upgraded.migrate().migrationsExecuted);upgraded.validate();
  var after=data(j);stripContractAcceptance(after);assertEquals(before,after);
  assertEquals(history,j.queryForList("select version,checksum,success from flyway_schema_history where cast(version as unsigned)<=15 order by installed_rank"));
  assertEquals(30,j.queryForObject("select count(*) from information_schema.tables where table_schema=database()",Integer.class));
  assertEquals(51,j.queryForObject("select count(*) from information_schema.referential_constraints where constraint_schema=database()",Integer.class));
  assertEquals("YES",j.queryForObject("select is_nullable from information_schema.columns where table_schema=database() and table_name='contracts' and column_name='accepted_at'",String.class));
  assertNull(j.queryForObject("select accepted_at from contracts where id='v15-contract'",java.sql.Timestamp.class));
  assertEquals(1,j.update("update contracts set accepted_at=UTC_TIMESTAMP(6) where id='v15-contract'"));
  assertEquals(0,upgraded.migrate().migrationsExecuted);
 }
 @Test void v16UpgradeAddsEmailVerificationColumnsWithoutTouchingAccountsOrHistory()throws Exception{
  // EV1: V17 only adds columns to users; no table/FK, old accounts stay usable (not required to verify), history up to V16 unchanged.
  String schema="phase5_v16_"+UUID.randomUUID().toString().replace("-","");jdbc("mysql").execute("create database `"+schema+"` character set utf8mb4 collate utf8mb4_0900_ai_ci");
  flyway(schema,"16").migrate();var j=jdbc(schema);
  try(var connection=j.getDataSource().getConnection()){ScriptUtils.executeSqlScript(connection,new ClassPathResource("db/fixture/phase5-v1-data.sql"));}
  int users=j.queryForObject("select count(*) from users",Integer.class);assertTrue(users>0);
  var before=data(j);var history=j.queryForList("select version,checksum,success from flyway_schema_history order by installed_rank");
  var upgraded=flyway(schema,null);assertEquals(9,upgraded.migrate().migrationsExecuted);upgraded.validate();
  assertEquals(before,data(j));
  assertEquals(history,j.queryForList("select version,checksum,success from flyway_schema_history where cast(version as unsigned)<=16 order by installed_rank"));
  assertEquals(users,j.queryForObject("select count(*) from users where email_verification_required=false and email_verified_at is null and email_otp_hash is null and email_otp_attempts=0",Integer.class));
  assertEquals(30,j.queryForObject("select count(*) from information_schema.tables where table_schema=database()",Integer.class));
  assertEquals(51,j.queryForObject("select count(*) from information_schema.referential_constraints where constraint_schema=database()",Integer.class));
  assertEquals("NO",j.queryForObject("select is_nullable from information_schema.columns where table_schema=database() and table_name='users' and column_name='email_verification_required'",String.class));
  assertEquals("timestamp",j.queryForObject("select data_type from information_schema.columns where table_schema=database() and table_name='users' and column_name='email_verified_at'",String.class));
  String id=j.queryForObject("select id from users order by id limit 1",String.class);
  assertEquals(1,j.update("update users set email_verification_required=true,email_otp_hash=?,email_otp_expires_at=UTC_TIMESTAMP(6),email_otp_attempts=5,email_otp_sent_at=UTC_TIMESTAMP(6),email_verified_at=UTC_TIMESTAMP(6) where id=?","a".repeat(64),id));
  assertEquals(0,upgraded.migrate().migrationsExecuted);
 }
 @Test void v18UpgradeAddsNullableClaimColumnsAndPreservesIncidentsAndHistory()throws Exception{
  String schema="phase5_v18_"+UUID.randomUUID().toString().replace("-","");jdbc("mysql").execute("create database `"+schema+"` character set utf8mb4 collate utf8mb4_0900_ai_ci");
  flyway(schema,"18").migrate();var j=jdbc(schema);
  try(var connection=j.getDataSource().getConnection()){ScriptUtils.executeSqlScript(connection,new ClassPathResource("db/fixture/phase5-v1-data.sql"));}
  assertTrue(j.queryForObject("select count(*) from incident_cases",Integer.class)>0);
  var before=data(j);var history=j.queryForList("select version,checksum,success from flyway_schema_history order by installed_rank");
  var upgraded=flyway(schema,null);assertEquals(7,upgraded.migrate().migrationsExecuted);upgraded.validate();
  assertEquals(before,data(j));
  assertEquals(history,j.queryForList("select version,checksum,success from flyway_schema_history where cast(version as unsigned)<=18 order by installed_rank"));
  assertEquals(25,j.queryForObject("select count(*) from flyway_schema_history where success=1",Integer.class));
  assertEquals(30,j.queryForObject("select count(*) from information_schema.tables where table_schema=database()",Integer.class));
  assertEquals(51,j.queryForObject("select count(*) from information_schema.referential_constraints where constraint_schema=database()",Integer.class));
  for(String column:List.of("claim_due_date","claim_payment_status","claim_payment_evidence","claim_settled_at","claim_email_sent_at")){
   assertEquals("YES",j.queryForObject("select is_nullable from information_schema.columns where table_schema=database() and table_name='incident_cases' and column_name=?",String.class,column));
   assertEquals(0,j.queryForObject("select count(*) from incident_cases where "+column+" is not null",Integer.class));
  }
  assertEquals(0,upgraded.migrate().migrationsExecuted);
 }
 // TS8 (V20): branch coordinates are added empty, both-or-neither and in range is enforced by MySQL, history is unchanged.
 @Test void v20UpgradeAddsEmptyBranchCoordinatesWithBothOrNeitherCheck()throws Exception{
  String schema="phase5_v20_"+UUID.randomUUID().toString().replace("-","");jdbc("mysql").execute("create database `"+schema+"` character set utf8mb4 collate utf8mb4_0900_ai_ci");
  flyway(schema,"19").migrate();var j=jdbc(schema);
  try(var connection=j.getDataSource().getConnection()){ScriptUtils.executeSqlScript(connection,new ClassPathResource("db/fixture/phase5-v1-data.sql"));}
  int branches=j.queryForObject("select count(*) from branches",Integer.class);assertTrue(branches>0);
  var before=data(j);var history=j.queryForList("select version,checksum,success from flyway_schema_history order by installed_rank");
  var upgraded=flyway(schema,null);assertEquals(6,upgraded.migrate().migrationsExecuted);upgraded.validate();
  assertEquals(before,data(j));
  assertEquals(history,j.queryForList("select version,checksum,success from flyway_schema_history where cast(version as unsigned)<=19 order by installed_rank"));
  assertEquals(branches,j.queryForObject("select count(*) from branches where latitude is null and longitude is null",Integer.class));
  assertEquals(30,j.queryForObject("select count(*) from information_schema.tables where table_schema=database()",Integer.class));
  assertEquals(51,j.queryForObject("select count(*) from information_schema.referential_constraints where constraint_schema=database()",Integer.class));
  for(String c:List.of("latitude","longitude"))assertEquals("decimal(10,7)",j.queryForObject("select column_type from information_schema.columns where table_schema=database() and table_name='branches' and column_name=?",String.class,c));
  String id=j.queryForObject("select id from branches order by id limit 1",String.class);
  assertThrows(org.springframework.dao.DataAccessException.class,()->j.update("update branches set latitude=16.0544 where id=?",id),"one coordinate alone is refused");
  assertThrows(org.springframework.dao.DataAccessException.class,()->j.update("update branches set latitude=91,longitude=108 where id=?",id),"latitude out of range is refused");
  assertEquals(0,j.queryForObject("select count(*) from branches where latitude is not null or longitude is not null",Integer.class));
  assertEquals(1,j.update("update branches set latitude=16.0544000,longitude=108.2022000 where id=?",id));
  assertEquals(0,new java.math.BigDecimal("16.0544000").compareTo(j.queryForObject("select latitude from branches where id=?",java.math.BigDecimal.class,id)));
  assertEquals(0,upgraded.migrate().migrationsExecuted);
 }

}
