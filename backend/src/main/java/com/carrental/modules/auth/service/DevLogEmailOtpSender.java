package com.carrental.modules.auth.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class DevLogEmailOtpSender implements EmailOtpSender {
    private static final Logger LOGGER = LoggerFactory.getLogger(DevLogEmailOtpSender.class);
    @Override public void send(String recipient, String code) {
        LOGGER.warn("OTP email chỉ thử nghiệm (dev-log), recipient={} code={}", mask(recipient), code);
    }

    private static String mask(String recipient) {
        if (recipient == null || recipient.isBlank()) return "***";
        int at = recipient.indexOf('@');
        if (at <= 0) return "***";
        return recipient.charAt(0) + "***" + recipient.substring(at);
    }
}
