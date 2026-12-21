package com.carrental;

import java.util.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.junit.jupiter.api.Assertions.*;

class VehicleSpecMigrationTest {
    @Test void v20UpgradeKeepsVehicleAndHistoryAndAddsOnlyNullableText() {
        var source = new DriverManagerDataSource("jdbc:h2:mem:nv1migration;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        var old = Flyway.configure().dataSource(source).target("20").cleanDisabled(true).baselineOnMigrate(false).load();
        assertEquals(20, old.migrate().migrationsExecuted);
        var jdbc = new JdbcTemplate(source);
        jdbc.update("insert into vehicle_brands(id,name) values('nv1-brand','Brand')");
        jdbc.update("insert into vehicle_categories(id,name) values('nv1-category','Category')");
        jdbc.update("insert into branches(id,name,address,status) values('nv1-branch','Branch','Address','ACTIVE')");
        jdbc.update("insert into vehicles(id,name,plate,brand_id,category_id,home_branch_id,current_branch_id,seats,transmission,daily_price,status,version) values('nv1','Original','NV1','nv1-brand','nv1-category','nv1-branch','nv1-branch',5,'AUTO',500000,'ACTIVE',3)");
        var before = jdbc.queryForMap("select * from vehicles where id='nv1'");
        var history = jdbc.queryForList("select version,checksum,success from flyway_schema_history order by installed_rank");
        var tables = jdbc.queryForList("select table_name from information_schema.tables where table_schema='public' order by table_name", String.class);
        var upgrade = Flyway.configure().dataSource(source).target("21").cleanDisabled(true).baselineOnMigrate(false).load();
        assertEquals(1, upgrade.migrate().migrationsExecuted); upgrade.validate();
        var after = new HashMap<>(jdbc.queryForMap("select * from vehicles where id='nv1'"));
        assertTrue(after.containsKey("spec_history")); assertNull(after.remove("spec_history")); assertEquals(before, after);
        assertEquals(history, jdbc.queryForList("select version,checksum,success from flyway_schema_history where version is null or version <> '21' order by installed_rank"));
        assertEquals(tables, jdbc.queryForList("select table_name from information_schema.tables where table_schema='public' order by table_name", String.class));
        assertEquals(21, jdbc.queryForObject("select count(*) from flyway_schema_history where success=true and version is not null", Integer.class));
        assertEquals(0, upgrade.migrate().migrationsExecuted);
    }
}
