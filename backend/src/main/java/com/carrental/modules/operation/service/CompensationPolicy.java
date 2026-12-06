package com.carrental.modules.operation.service;

import com.carrental.security.Actor;
import com.carrental.security.CompensationGuard;
import com.carrental.exception.AccountDebtException;
import com.carrental.exception.DomainException;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.ZoneId;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class CompensationPolicy implements CompensationGuard {
    private final JdbcTemplate jdbc;
    private final Clock clock;
    public CompensationPolicy(JdbcTemplate jdbc, Clock clock) { this.jdbc=jdbc; this.clock=clock; }
    public record Debt(long count, BigDecimal total) {}
    public Debt debt(String userId) {
        var row=jdbc.queryForMap("select count(*) as n,coalesce(sum(c.requested_amount),0) as total from incident_cases c join bookings b on b.id=c.booking_id where b.user_id=? and c.status='CLAIMED' and c.requested_amount>0 and c.claim_due_date<? and c.claim_payment_status is null",userId,clock.instant().atZone(ZoneId.of("Asia/Ho_Chi_Minh")).toLocalDate());
        return new Debt(((Number)row.get("n")).longValue(),new BigDecimal(row.get("total").toString()));
    }
    public void requireNoOverdueDebt(Actor actor) {
        if (!actor.is("USER")) return;
        var debt=debt(actor.id());
        if (debt.count()>0) throw new AccountDebtException("Tài khoản có "+debt.count()+" khoản bồi thường quá hạn, tổng "+MailDisplay.money(debt.total())+". Cần trả hoặc được miễn trước khi đặt đơn mới.");
    }
    public void requireSettledBooking(String bookingId) {
        if (jdbc.queryForObject("select count(*) from incident_cases where booking_id=? and requested_amount>0 and status in ('ASSESSED','CLAIMED','DISPUTED') and claim_payment_status is null",Long.class,bookingId)>0)
            throw DomainException.conflict("Còn khoản yêu cầu bồi thường chưa trả hoặc miễn. Chưa thể hoàn tất đơn.");
    }
}
