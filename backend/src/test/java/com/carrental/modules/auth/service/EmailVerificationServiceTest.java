package com.carrental.modules.auth.service;

import com.carrental.exception.EmailNotVerifiedException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.carrental.exception.DomainException;
import com.carrental.modules.user.entity.Account;
import com.carrental.modules.user.repository.AccountRepository;
import com.carrental.security.Actor;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class EmailVerificationServiceTest {
    private final AccountRepository accounts = mock(AccountRepository.class);
    private final List<String> delivered = new ArrayList<>();
    private Account account;
    private EmailVerificationService service;

    @BeforeEach void setUp() {
        account = new Account();
        account.id = "pending-user";
        account.email = "pending@example.test";
        account.role = "USER";
        account.emailVerificationRequired = true;
        when(accounts.lock(account.id)).thenReturn(Optional.of(account));
        when(accounts.findById(account.id)).thenReturn(Optional.of(account));
        service = new EmailVerificationService(accounts, (recipient, code) -> delivered.add(code),
            Clock.fixed(Instant.parse("2026-11-26T00:00:00Z"), ZoneOffset.UTC),
            "test-email-otp-secret-that-is-at-least-32-bytes");
    }

    @Test void issuedOtpVerifiesOnceAndCannotBeReused() {
        service.issueForNewUser(account);
        assertEquals(1, delivered.size());
        assertTrue(delivered.getFirst().matches("\\d{6}"));
        assertNotEquals(delivered.getFirst(), account.emailOtpHash);

        service.verify(new Actor(account.id, "USER", "Pending"), delivered.getFirst());

        assertNotNull(account.emailVerifiedAt);
        assertNull(account.emailOtpHash);
        assertDoesNotThrow(() -> service.requireVerifiedUser(new Actor(account.id, "USER", "Pending")));
        assertDoesNotThrow(() -> service.verify(new Actor(account.id, "USER", "Pending"), delivered.getFirst()));
    }

    @Test void wrongCodeInvalidatesAfterFiveAttempts() {
        service.issueForNewUser(account);
        String wrongCode = delivered.getFirst().equals("000000") ? "999999" : "000000";
        for (int count = 0; count < 5; count++) {
            assertThrows(DomainException.class, () -> service.verify(new Actor(account.id, "USER", "Pending"), wrongCode));
        }
        assertNull(account.emailOtpHash);
        assertThrows(EmailNotVerifiedException.class,
            () -> service.requireVerifiedUser(new Actor(account.id, "USER", "Pending")));
    }

    @Test void resendIsThrottledAndDeliveryFailureLeavesNoUsableOtp() {
        service.issueForNewUser(account);
        assertThrows(DomainException.class, () -> service.resend(new Actor(account.id, "USER", "Pending")));

        EmailVerificationService failing = new EmailVerificationService(accounts, (recipient, code) -> { throw new IllegalStateException("down"); },
            Clock.fixed(Instant.parse("2026-11-26T00:02:00Z"), ZoneOffset.UTC),
            "test-email-otp-secret-that-is-at-least-32-bytes");
        assertThrows(EmailDeliveryException.class, () -> failing.resend(new Actor(account.id, "USER", "Pending")));
        assertNull(account.emailOtpHash);
        assertNull(account.emailOtpExpiresAt);
    }
}
