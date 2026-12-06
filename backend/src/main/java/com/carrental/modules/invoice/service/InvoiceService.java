package com.carrental.modules.invoice.service;
import com.carrental.modules.booking.entity.Booking;
import org.springframework.stereotype.Service;
import org.springframework.jdbc.core.JdbcTemplate;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
@Service public class InvoiceService {
 @org.springframework.beans.factory.annotation.Autowired private com.carrental.modules.booking.service.ReturnPolicy returnPolicy;
 @org.springframework.beans.factory.annotation.Autowired private com.carrental.modules.booking.service.ReturnSettlementService settlements;
 private final JdbcTemplate jdbc;private final ObjectMapper json;private final java.time.Clock clock;
 public InvoiceService(JdbcTemplate j,ObjectMapper m,java.time.Clock c){jdbc=j;json=m;clock=c;}
 public record Report(long count,String totalVnd){}
 public Report report(java.time.Instant from,java.time.Instant to){
  return jdbc.queryForObject("select count(*) as amount,coalesce(sum(total),0) as total_vnd from invoices where issued_at>=? and issued_at<?",
   (rs,row)->new Report(rs.getLong("amount"),rs.getBigDecimal("total_vnd").toBigIntegerExact().toString()),java.sql.Timestamp.from(from),java.sql.Timestamp.from(to));
 }
 public void issue(Booking b){
  String id=UUID.randomUUID().toString();
  var assessment=returnPolicy.assessment(b.returnAssessment);
  var settlement=settlements.summary(b.id,assessment);
  if(assessment!=null && assessment.pendingApproval()) throw com.carrental.exception.DomainException.conflict("Còn khoản phạt khác chờ Admin duyệt.");
  if(settlement!=null && settlement.outstandingAmount()>0) throw com.carrental.exception.DomainException.conflict("Khoản vượt hạn chưa được xử lý đủ.");
  long total=settlement==null?b.total:Math.addExact(b.total,Math.subtractExact(settlement.originalAmount(),settlement.waivedAmount()));
  var snapshot=new LinkedHashMap<String,Object>(Map.of("customer",b.customerName,"vehicle",b.vehicleName,"pickup",b.pickupName,"return",b.returnName,"startAt",b.startAt,"endAt",b.endAt,"note","Tiền thuê và phí tuyến theo báo giá. Không xác nhận đã thanh toán; cọc, phụ phí hoặc sự cố theo hồ sơ riêng."));
  snapshot.put("policyVersion",b.policyVersion);snapshot.put("rentalDays",b.rentalDays);
  if(b.rentalBalancePolicy!=null){
   // L4: copy the remaining-rent record; it is a manual DEMO record, the invoice still does not prove payment.
   if(b.rentalBalanceAmount==null && b.total-(b.depositRequired?Math.min(b.depositAmount,b.total):0)>0)
    throw com.carrental.exception.DomainException.conflict("Phần tiền thuê còn lại chưa được ghi nhận.");
   var balance=new LinkedHashMap<String,Object>();balance.put("policy",b.rentalBalancePolicy);
   if(b.rentalBalanceAmount!=null){balance.put("amount",b.rentalBalanceAmount);balance.put("method",b.rentalBalanceMethod);
    balance.put("reference",b.rentalBalanceReference);balance.put("recordedAt",b.rentalBalanceRecordedAt);balance.put("demo",b.rentalBalanceDemo);}
   balance.put("note","Ghi nhận thủ công phần tiền thuê còn lại (mô phỏng); không chứng minh đã nhận tiền thật.");
   snapshot.put("rentalBalance",balance);
  }
  if(settlement!=null){snapshot.put("returnAssessment",assessment);snapshot.put("returnSettlement",settlement);snapshot.put("note","Thu khoản vượt hạn không xác nhận toàn bộ tiền thuê đã thanh toán. Cọc giữ chỗ theo hồ sơ riêng.");}
  try{jdbc.update("insert into invoices(id,booking_id,issued_at,total,snapshot) values(?,?,?,?,?)",id,b.id,java.sql.Timestamp.from(clock.instant()),total,json.writeValueAsString(snapshot));}
  catch(com.fasterxml.jackson.core.JsonProcessingException e){throw new IllegalStateException(e);}
  item(id,"Tiền thuê xe",b.rentalDays,b.dailyPrice,b.rentalTotal);item(id,"Phí tuyến nhận/trả",1,b.oneWayFee,b.oneWayFee);
  if(settlement!=null && settlement.originalAmount()>0) {
   long waiver=settlement.waivedAmount();
   if(assessment.lateTotal()!=null) {
    waiver=netItem(id,"Tiền thuê ngày trễ",assessment.lateRent(),waiver);
    waiver=netItem(id,"Phạt trả muộn 10%",assessment.latePenalty(),waiver);
   } else waiver=netItem(id,"Khoản vượt hạn sau miễn/giảm",assessment.amountVnd(),waiver);
   for(var penalty:assessment.otherPenalties()) if("APPROVED".equals(penalty.status())) {
    String label="Phạt khác (đã duyệt): "+penalty.reason();
    waiver=netItem(id,label.length()>200?label.substring(0,197)+"...":label,penalty.amountVnd(),waiver);
   }
  }
 }
 // Invoice rows store net nonnegative amounts; full reasons and gross values remain in the snapshot.
 private long netItem(String id,String name,long gross,long waiver){long used=Math.min(gross,waiver);item(id,name,1,gross-used,gross-used);return waiver-used;}
 private void item(String id,String name,int qty,long price,long amount){jdbc.update("insert into invoice_items(id,invoice_id,name,quantity,unit_price,amount) values(?,?,?,?,?,?)",UUID.randomUUID().toString(),id,name,qty,price,amount);}
 public Object get(String bookingId){
  var rows=jdbc.queryForList("select id,issued_at,total,snapshot from invoices where booking_id=?",bookingId);
  for(var row:rows)row.put("items",jdbc.queryForList("select name,quantity,unit_price,amount from invoice_items where invoice_id=?",row.get("id")));
  return rows;
 }
}
