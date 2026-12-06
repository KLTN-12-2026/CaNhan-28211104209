package com.carrental.modules.operation.controller;
import com.carrental.modules.operation.service.IncidentService;
import com.carrental.security.Actor;
import org.springframework.web.bind.annotation.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
@RestController @RequestMapping("/api/v1/incidents") public class IncidentController {
 private final IncidentService service;private final com.carrental.modules.operation.service.CompensationPolicy compensation;
 public IncidentController(IncidentService s,com.carrental.modules.operation.service.CompensationPolicy c){service=s;compensation=c;}
 @GetMapping("/my-claims") public Object myClaims(@AuthenticationPrincipal Actor a){a.require("USER");return java.util.Map.of("claims",service.myClaims(a),"debt",compensation.debt(a.id()));}
 @PostMapping("/{id}/claim-payment") public Object settleClaim(@AuthenticationPrincipal Actor a,@PathVariable String id,@RequestBody IncidentService.ClaimPayment i){return service.settleClaim(a,id,i);}
 @PostMapping("/{id}/resend-claim") public Object resendClaim(@AuthenticationPrincipal Actor a,@PathVariable String id,@RequestBody IncidentService.Version i){return service.resendClaim(a,id,i);}
 @GetMapping("/my-violations") public Object myNotices(@AuthenticationPrincipal Actor a){return service.myNotices(a);}
 @PostMapping("/{id}/fine-payment") public Object payFine(@AuthenticationPrincipal Actor a,@PathVariable String id,@RequestBody IncidentService.FinePayment i){return service.payFine(a,id,i);}
 @PostMapping("/{id}/resend-notice") public Object resendFine(@AuthenticationPrincipal Actor a,@PathVariable String id,@RequestBody IncidentService.Version i){return service.resendFine(a,id,i);}
 @GetMapping public Object list(@AuthenticationPrincipal Actor a,@RequestParam String bookingId){return service.list(a,bookingId);}
 @PostMapping public Object create(@AuthenticationPrincipal Actor a,@RequestBody IncidentService.Input i){return service.create(a,i);}
 @PostMapping("/{id}/actions") public Object update(@AuthenticationPrincipal Actor a,@PathVariable String id,@RequestBody IncidentService.Update i){return service.update(a,id,i);}
 @GetMapping("/{id}/events") public Object events(@AuthenticationPrincipal Actor a,@PathVariable String id){return service.events(a,id);}
}
