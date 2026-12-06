package com.carrental.modules.auth.service;

import com.carrental.modules.user.entity.Account;
import com.carrental.modules.user.service.AccountService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Keeps account creation and initial OTP delivery atomic for the public registration route. */
@Service
public class EmailRegistrationService {
    private final AccountService accounts;
    private final EmailVerificationService verification;

    public EmailRegistrationService(AccountService accounts, EmailVerificationService verification) {
        this.accounts = accounts;
        this.verification = verification;
    }

    @Transactional
    public Account register(String email, String name, String password) {
        Account account = accounts.registerUserPendingVerification(email, name, password);
        verification.issueForNewUser(account);
        return account;
    }
}
