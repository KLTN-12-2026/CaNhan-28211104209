package com.carrental.modules.auth.service;

import com.carrental.exception.EmailNotVerifiedException;

import com.carrental.exception.DomainException;
import com.carrental.modules.user.entity.Account;
import com.carrental.modules.user.repository.AccountRepository;
import com.carrental.security.Actor;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class EmailVerificationService implements com.carrental.security.VerifiedEmailGuard {
    static final Duration OTP_TTL = Duration.ofMinutes(10);
    static final Duration RESEND_COOLDOWN = Duration.ofSeconds(60);
    static final int MAX_ATTEMPTS = 5;
    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private static final byte[] DOMAIN = "kdrive-email-otp-v1:".getBytes(StandardCharsets.UTF_8);

    private final AccountRepository accounts;
    private final EmailOtpSender sender;
    private final Clock clock;
    private final byte[] secret;
    private final SecureRandom random = new SecureRandom();

    public EmailVerificationService(AccountRepository accounts, EmailOtpSender sender, Clock clock,
            @Value("${app.email-otp-secret:}") String configuredSecret) {
        this.accounts = accounts;
        this.sender = sender;
        this.clock = clock;
        this.secret = configuredSecret == null ? new byte[0] : configuredSecret.getBytes(StandardCharsets.UTF_8);
        if (secret.length < 32)
            throw new IllegalStateException("EMAIL_OTP_SECRET cần tối thiểu 32 byte khi bật đường đăng ký.");
    }

    public boolean isVerified(Account account) {
        return !account.emailVerificationRequired || account.emailVerifiedAt != null;
    }

    @Override public void requireVerifiedUser(Actor actor) {
        if (!actor.is("USER")) return;
        Account account = accounts.findById(actor.id()).orElseThrow(DomainException::missing);
        if (!isVerified(account)) throw new EmailNotVerifiedException();
    }

    @Transactional(noRollbackFor = EmailDeliveryException.class)
    public void issueForNewUser(Account account) {
        Account locked = accounts.lock(account.id).orElseThrow(DomainException::missing);
        issue(locked, false);
    }

    @Transactional(noRollbackFor = EmailDeliveryException.class)
    public void resend(Actor actor) {
        actor.require("USER");
        Account account = accounts.lock(actor.id()).orElseThrow(DomainException::missing);
        if (isVerified(account)) throw DomainException.conflict("Email đã được xác thực.");
        issue(account, true);
    }

    @Transactional(noRollbackFor = DomainException.class)
    public void verify(Actor actor, String code) {
        actor.require("USER");
        Account account = accounts.lock(actor.id()).orElseThrow(DomainException::missing);
        if (isVerified(account)) return;
        if (code == null || !code.matches("\\d{6}")) throw DomainException.bad("Mã xác thực gồm 6 chữ số.");
        Instant now = clock.instant();
        if (account.emailOtpHash == null || account.emailOtpExpiresAt == null || !account.emailOtpExpiresAt.isAfter(now)) {
            clearOtp(account);
            throw DomainException.bad("Mã xác thực đã hết hạn. Vui lòng gửi lại mã.");
        }
        if (account.emailOtpAttempts >= MAX_ATTEMPTS) {
            clearOtp(account);
            throw DomainException.bad("Mã xác thực không còn hiệu lực. Vui lòng gửi lại mã.");
        }
        if (!MessageDigest.isEqual(account.emailOtpHash.getBytes(StandardCharsets.US_ASCII), hash(account, code).getBytes(StandardCharsets.US_ASCII))) {
            account.emailOtpAttempts++;
            if (account.emailOtpAttempts >= MAX_ATTEMPTS) clearOtp(account);
            throw DomainException.bad("Mã xác thực không đúng.");
        }
        account.emailVerifiedAt = now;
        clearOtp(account);
    }

    private void issue(Account account, boolean enforceCooldown) {
        if (!account.emailVerificationRequired || account.emailVerifiedAt != null)
            throw DomainException.conflict("Email đã được xác thực.");
        Instant now = clock.instant();
        if (enforceCooldown && account.emailOtpSentAt != null && account.emailOtpSentAt.plus(RESEND_COOLDOWN).isAfter(now))
            throw new DomainException(org.springframework.http.HttpStatus.TOO_MANY_REQUESTS, "Vui lòng đợi ít nhất 60 giây trước khi gửi lại mã.");
        String code;
        // A resend must invalidate the previous code even if the random draw repeats it.
        do {
            code = String.format("%06d", random.nextInt(1_000_000));
        } while (hash(account, code).equals(account.emailOtpHash));
        account.emailOtpHash = hash(account, code);
        account.emailOtpExpiresAt = now.plus(OTP_TTL);
        account.emailOtpAttempts = 0;
        account.emailOtpSentAt = now;
        try {
            sender.send(account.email, code);
        } catch (RuntimeException error) {
            clearOtp(account);
            throw new EmailDeliveryException();
        }
    }

    private String hash(Account account, String code) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(secret, HMAC_ALGORITHM));
            mac.update(DOMAIN);
            mac.update(account.id.getBytes(StandardCharsets.UTF_8));
            mac.update((byte) ':');
            mac.update(code.getBytes(StandardCharsets.US_ASCII));
            return HexFormat.of().formatHex(mac.doFinal());
        } catch (Exception error) {
            throw new IllegalStateException("Không thể băm mã xác thực.", error);
        }
    }

    private static void clearOtp(Account account) {
        account.emailOtpHash = null;
        account.emailOtpExpiresAt = null;
        account.emailOtpAttempts = 0;
    }
}
