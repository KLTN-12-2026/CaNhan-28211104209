package com.carrental.modules.booking.controller;
import com.carrental.modules.booking.service.BookingService;
import com.carrental.security.Actor;
import org.springframework.web.bind.annotation.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
@RestController @RequestMapping("/api/v1/bookings")
public class BookingController {
 private final BookingService service;
 public BookingController(BookingService s){service=s;}
 @GetMapping public Object list(@AuthenticationPrincipal Actor a){return service.list(a);}
 @PostMapping("/quote") public Object quote(@AuthenticationPrincipal Actor a,@RequestBody BookingService.Input i){return service.quote(a,i);}
 @PostMapping @ResponseStatus(org.springframework.http.HttpStatus.CREATED) public Object create(@AuthenticationPrincipal Actor a,@RequestBody BookingService.Input i){return service.create(a,i);}
 @GetMapping("/{id}") public Object detail(@AuthenticationPrincipal Actor a,@PathVariable String id){return service.detail(a,id);}
 @GetMapping("/{id}/return-preview") public Object returnPreview(@AuthenticationPrincipal Actor a,@PathVariable String id){return service.returnPreview(a,id);}
 @PostMapping("/{id}/other-penalties") public Object proposePenalty(@AuthenticationPrincipal Actor a,@PathVariable String id,@RequestBody BookingService.PenaltyInput input){return service.proposePenalty(a,id,input);}
 @PostMapping("/{id}/other-penalties/{penaltyId}/decision") public Object decidePenalty(@AuthenticationPrincipal Actor a,@PathVariable String id,@PathVariable String penaltyId,@RequestBody BookingService.PenaltyDecision input){return service.decidePenalty(a,id,penaltyId,input);}
 @PostMapping("/{id}/return-settlements") public Object settleReturn(@AuthenticationPrincipal Actor a,@PathVariable String id,@RequestBody com.carrental.modules.booking.service.ReturnSettlementService.Input input){return service.settleReturn(a,id,input);}
 @PostMapping("/{id}/rental-balance") public Object recordRentalBalance(@AuthenticationPrincipal Actor a,@PathVariable String id,@RequestBody com.carrental.modules.booking.service.RentalBalanceService.Input input){return service.recordRentalBalance(a,id,input);}
 @PostMapping("/{id}/rental-balance/refund") public Object refundRentalBalance(@AuthenticationPrincipal Actor a,@PathVariable String id,@RequestBody com.carrental.modules.booking.service.RentalBalanceService.RefundInput input){return service.refundRentalBalance(a,id,input);}
 @PostMapping("/{id}/rental-balance/reverse") public Object reverseRentalBalance(@AuthenticationPrincipal Actor a,@PathVariable String id,@RequestBody com.carrental.modules.booking.service.RentalBalanceService.ReverseInput input){return service.reverseRentalBalance(a,id,input);}
 public record PhotoReview(long version,boolean approve,String reason){}
 @PostMapping("/{id}/license-photo-review") public Object reviewPhotos(@AuthenticationPrincipal Actor a,@PathVariable String id,@RequestBody PhotoReview r){return service.reviewLicensePhotos(a,id,r.version(),r.approve(),r.reason());}
 @GetMapping("/{id}/license-photos/{side}") public org.springframework.http.ResponseEntity<byte[]> photo(@AuthenticationPrincipal Actor a,@PathVariable String id,@PathVariable String side){return com.carrental.modules.user.controller.LicensePhotoController.privateImage(service.licensePhoto(a,id,side));}
}
