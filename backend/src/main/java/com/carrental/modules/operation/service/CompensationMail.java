package com.carrental.modules.operation.service;
import com.carrental.common.mail.TextEmailSender;
import com.carrental.modules.operation.repository.IncidentCaseRepository;
import com.carrental.modules.booking.service.BookingService;
import com.carrental.modules.user.service.AccountService;
import com.carrental.security.Actor;
import java.time.Clock;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionalEventListener;
@Service
public class CompensationMail {
 public record Requested(String caseId, Actor actor) {}
 private final IncidentCaseRepository cases;
 private final BookingService bookings;
 private final AccountService accounts;
 private final TextEmailSender sender;
 private final Clock clock;
 public CompensationMail(IncidentCaseRepository cases, BookingService bookings, AccountService accounts, TextEmailSender sender, Clock clock){
  this.cases=cases;this.bookings=bookings;this.accounts=accounts;this.sender=sender;this.clock=clock;
 }
 @TransactionalEventListener
 @Transactional(propagation=Propagation.REQUIRES_NEW)
 public void deliver(Requested event){
  var c=cases.lock(event.caseId()).orElseThrow();
  if(c.claimEmailSentAt!=null||!"CLAIMED".equals(c.status)||c.claimPaymentStatus!=null||c.claimDueDate==null)return;
  var b=bookings.require(event.actor(),c.bookingId);
  var recipient=accounts.profile(b.userId).email();
  try{
   sender.send(recipient,"Yêu cầu bồi thường KDrive", "Yêu cầu bồi thường cho đơn: "+b.id+"; xe: "+b.vehicleName
    +"\nThời điểm sự cố: "+MailDisplay.time(c.occurredAt)+"\nSố tiền: "+MailDisplay.money(c.requestedAmount)
    +"\nCăn cứ: "+c.responsibilityBasis+"\nHạn trả: "+MailDisplay.date(c.claimDueDate)
    +"\nXem Yêu cầu bồi thường trong hồ sơ cá nhân KDrive. Không tự trừ cọc.");
  }catch(RuntimeException failure){
   org.slf4j.LoggerFactory.getLogger(getClass()).warn("Compensation notification delivery failed; retry available");return;
  }
  c.claimEmailSentAt=clock.instant();cases.flush();
 }
}
