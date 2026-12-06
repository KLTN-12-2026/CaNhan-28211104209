package com.carrental.modules.auth.service;

import java.util.Arrays;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

@Component
public class DevLogEmailOtpSender implements EmailOtpSender {
    private static final Logger LOGGER = LoggerFactory.getLogger(DevLogEmailOtpSender.class);
    private final String mode;
    private final Environment environment;

    public DevLogEmailOtpSender(@Value("${app.mail.mode:}") String mode, Environment environment) {
        this.mode = mode == null ? "" : mode.strip();
        this.environment = environment;
        if (!"dev-log".equals(this.mode) && !"smtp".equals(this.mode))
            throw new IllegalStateException("MAIL_MODE phải được đặt tường minh là dev-log hoặc smtp.");
        if ("smtp".equals(this.mode))
            throw new IllegalStateException("MAIL_MODE=smtp chưa hỗ trợ trong lượt này; hãy dùng MAIL_MODE=dev-log.");
        if (Arrays.stream(environment.getActiveProfiles()).anyMatch(p -> "prod".equalsIgnoreCase(p) || "production".equalsIgnoreCase(p)))
            throw new IllegalStateException("MAIL_MODE=dev-log không được phép trong profile production.");
    }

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
