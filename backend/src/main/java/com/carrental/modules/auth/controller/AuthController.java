package com.carrental.modules.auth.controller;
import com.carrental.modules.user.service.AccountService;
import com.carrental.modules.auth.service.EmailVerificationService;
import com.carrental.modules.auth.service.EmailRegistrationService;
import com.carrental.security.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import java.util.Map;
import java.util.Locale;
import jakarta.servlet.http.HttpServletRequest;
@RestController @RequestMapping("/api/v1/auth")
public class AuthController {
 private final AccountService accounts;private final TokenService tokens;private final AuthRequestLimiter limiter;private final EmailVerificationService verification;private final EmailRegistrationService registration;
 public AuthController(AccountService accounts,TokenService tokens,AuthRequestLimiter limiter,EmailVerificationService verification,EmailRegistrationService registration){this.accounts=accounts;this.tokens=tokens;this.limiter=limiter;this.verification=verification;this.registration=registration;}
 public record Login(@NotBlank @Email @Size(max=254) String email,@NotBlank @Size(max=72) String password){}
 public record Register(@NotBlank @Email @Size(max=254) String email,@NotBlank @Size(max=100) String fullName,@NotBlank @Size(min=8,max=72) String password){}
 @PostMapping("/register") @ResponseStatus(org.springframework.http.HttpStatus.CREATED)
 public Object register(@Valid @RequestBody Register r,HttpServletRequest request){limiter.check("register-ip",request.getRemoteAddr(),10);limiter.check("register-email",r.email().strip().toLowerCase(Locale.ROOT),5);var a=registration.register(r.email(),r.fullName(),r.password());return Map.of("token",tokens.issue(a),"user",accounts.view(a));}
 @PostMapping("/login") public Object login(@Valid @RequestBody Login r,HttpServletRequest request){limiter.check("login-ip",request.getRemoteAddr(),30);limiter.check("login-email",r.email().strip().toLowerCase(Locale.ROOT),10);var a=accounts.authenticate(r.email(),r.password());return Map.of("token",tokens.issue(a),"user",accounts.view(a));}
 @GetMapping("/me") public Object me(@AuthenticationPrincipal Actor actor){return accounts.profile(actor.id());}
 @PostMapping("/email/verify") public Object verify(@AuthenticationPrincipal Actor actor,@Valid @RequestBody Verify r){verification.verify(actor,r.code());return accounts.profile(actor.id());}
 @PostMapping("/email/resend") @ResponseStatus(org.springframework.http.HttpStatus.NO_CONTENT)
 public void resend(@AuthenticationPrincipal Actor actor,HttpServletRequest request){
  var profile=accounts.profile(actor.id());limiter.check("email-resend-account",profile.id(),5);limiter.check("email-resend-ip",request.getRemoteAddr(),10);verification.resend(actor);
 }
 public record Verify(@NotBlank @Pattern(regexp="\\d{6}") String code){}
 @PostMapping("/logout") @ResponseStatus(org.springframework.http.HttpStatus.NO_CONTENT)
 public void logout(@AuthenticationPrincipal Actor actor){accounts.revoke(actor.id());}
}
