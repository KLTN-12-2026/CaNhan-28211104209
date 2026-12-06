package com.carrental;

import com.carrental.modules.booking.service.ReturnPolicy;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.*;

class ReturnPolicyV2Test {
    final ReturnPolicy policy = new ReturnPolicy(new ObjectMapper().findAndRegisterModules());
    final Instant end = Instant.parse("2026-10-28T16:59:59.999999Z");
    @ParameterizedTest
    @CsvSource({"2026-10-27T17:00:00Z,0,0,0,0", "2026-10-28T16:59:59.999999Z,0,0,0,0",
        "2026-10-28T17:00:00Z,1,333333,33333,366666", "2026-10-29T17:00:00Z,2,666666,66667,733333"})
    void calendarBoundariesAndRounding(String now,int days,long rent,long penalty,long total) {
        var view = policy.view(ReturnPolicy.VERSION,policy.snapshot(333333),Instant.parse("2026-10-20T00:00:00Z"));
        assertEquals(110,view.terms().lateRatePercent());
        var a=policy.assess(view,end,Instant.parse(now));
        assertEquals(days,a.lateDays());assertEquals(rent,a.lateRent());assertEquals(penalty,a.latePenalty());
        assertEquals(total,a.lateTotal());assertEquals(total,a.amountVnd());assertEquals(a,policy.assessment(policy.snapshot(a)));
    }
    @Test void originalV1JsonStillUsesOnlyRentAndOldAssessmentStillLoads() {
        String terms="""
            {"dailyPriceVnd":333333,"timeZone":"Asia/Ho_Chi_Minh","lateDayRule":"VIETNAM_CALENDAR_DAYS_AFTER_RETURN_DATE",
             "earlyReturnRule":"KEEP_BOOKED_PRICE_AND_RESERVED_END","text":"Original saved v1 terms"}
            """;
        var a=policy.assess(policy.view(ReturnPolicy.V1,terms,Instant.parse("2026-10-20T00:00:00Z")),end,Instant.parse("2026-10-29T17:00:00Z"));
        assertEquals(666666,a.amountVnd());assertNull(a.lateTotal());assertTrue(a.otherPenalties().isEmpty());
        var old=policy.assessment("{\"amountVnd\":650000,\"lateDays\":1,\"dailyPriceVnd\":650000,\"collectionStatus\":\"UNPAID\"}");
        assertEquals(650000,old.approvedAmount());assertFalse(old.pendingApproval());assertNull(policy.assessment(null));
    }
    @Test void halfUpAndUnsupportedSnapshotAreExplicit() {
        var v=policy.view(ReturnPolicy.VERSION,policy.snapshot(333335),Instant.EPOCH);
        assertEquals(33334,policy.assess(v,end,end.plusSeconds(1)).latePenalty());
        assertThrows(com.carrental.exception.DomainException.class,()->policy.assess(policy.view("unknown",policy.snapshot(1),Instant.EPOCH),end,end));
    }
}
