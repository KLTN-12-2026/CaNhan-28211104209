package com.carrental.modules.booking.service;
import com.carrental.exception.DomainException;
import java.time.Instant;
import java.util.*;
public final class SchedulePolicy {
 public record Slot(String id,String pickup,String destination,Instant start,Instant end,String status,Instant expires,boolean calendar,String userId){
  public Slot(String id,String pickup,String destination,Instant start,Instant end,String status,Instant expires,boolean calendar){this(id,pickup,destination,start,end,status,expires,calendar,null);}
  public Slot(String id,String pickup,String destination,Instant start,Instant end,String status,Instant expires){this(id,pickup,destination,start,end,status,expires,false);}
 }
 public static boolean occupies(Slot s,Instant now){return Set.of("CONFIRMED","IN_PROGRESS").contains(s.status())||("PENDING".equals(s.status())&&s.expires().isAfter(now))||(s.calendar()&&Set.of("RETURNED","COMPLETED").contains(s.status())&&s.end().isAfter(now));}
 public static boolean isOverdue(Slot s, Instant now) {
  Instant deadline = s.calendar()
      ? s.end().atZone(RentalTerms.VIETNAM).toLocalDate().plusDays(1).atStartOfDay(RentalTerms.VIETNAM).toInstant()
      : s.end();
  return "IN_PROGRESS".equals(s.status()) && !now.isBefore(deadline);
 }
 public static void validate(String currentBranch,List<Slot> rows,Instant now){
  validate(currentBranch,rows,now,null);
 }
 // Only customer quote/create supplies the exact newly added slot; legacy callers keep generic errors.
 public static void validate(String currentBranch,List<Slot> rows,Instant now,Slot added){
  var slots=rows.stream().filter(s->occupies(s,now)).sorted(Comparator.comparing(Slot::start)).toList();
  boolean holdOnly=added!=null&&holdOnly(slots,added);
  String position=currentBranch;Slot previous=null;
  for(Slot s:slots){
   if(previous!=null){
    if(previous.end().isAfter(s.start()))throw DomainException.conflict(holdOnly&&(previous==added||s==added)?HOLD_NOTICE:"Xe đã có đơn trùng khoảng thuê.");
    if(isOverdue(previous,now))throw DomainException.conflict("Xe quá hạn chưa trả, chưa thể bảo đảm lịch tiếp theo.");
    if("PENDING".equals(previous.status())&&!previous.pickup().equals(previous.destination()))throw DomainException.conflict("Cần xác nhận chuyến một chiều trước khi nhận đơn phụ thuộc nơi trả của chuyến đó.");
   }
   if(!position.equals(s.pickup()))throw DomainException.conflict("Xe không ở chi nhánh nhận hoặc chuyến này làm sai nơi nhận của đơn kế tiếp.");
   position=s.destination();previous=s;
  }
 }
 static final String HOLD_NOTICE="Xe đang được giữ tạm cho một yêu cầu khác trong thời gian này. Lượt giữ có thể hết hạn trong tối đa 2 giờ; bạn có thể thử lại sau hoặc chọn xe khác.";
 /** True when every booking overlapping the new request is another customer's live hold, so the car may free up once they lapse. */
 private static boolean holdOnly(List<Slot> slots,Slot added){
  if(added.userId()==null)return false;
  var blockers=slots.stream().filter(s->s!=added&&s.start().isBefore(added.end())&&added.start().isBefore(s.end())).toList();
  return !blockers.isEmpty()&&blockers.stream().allMatch(s->"PENDING".equals(s.status())&&s.userId()!=null&&!s.userId().equals(added.userId()));
 }
}
