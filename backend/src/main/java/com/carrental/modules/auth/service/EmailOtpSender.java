package com.carrental.modules.auth.service;

/** Delivers an OTP without exposing it to callers or persistence logs. */
@FunctionalInterface
public interface EmailOtpSender {
    void send(String recipient, String code);
}
