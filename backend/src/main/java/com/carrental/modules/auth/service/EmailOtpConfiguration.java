package com.carrental.modules.auth.service;

import java.util.Arrays;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.mail.javamail.JavaMailSenderImpl;

@Configuration(proxyBeanMethods = false)
class EmailOtpConfiguration {
    @Bean
    com.carrental.common.mail.TextEmailSender textEmailSender(EmailOtpSender sender) {
        if (sender instanceof SmtpEmailOtpSender smtp) return smtp::sendText;
        return (recipient, subject, body) -> org.slf4j.LoggerFactory.getLogger("ViolationMail")
            .info("Notification delivery simulated in dev-log mode");
    }

    @Bean
    EmailOtpSender emailOtpSender(Environment env) {
        return switch (env.getProperty("app.mail.mode", "").strip()) {
            case "dev-log" -> {
                if (Arrays.stream(env.getActiveProfiles()).anyMatch(profile ->
                    "prod".equalsIgnoreCase(profile) || "production".equalsIgnoreCase(profile)))
                    throw new IllegalStateException("MAIL_MODE=dev-log không được phép trong profile production.");
                yield new DevLogEmailOtpSender();
            }
            case "smtp" -> {
                String username = env.getProperty("app.mail.username", "");
                String password = env.getProperty("app.mail.password", "");
                if (username.isBlank() || password.isBlank())
                    throw new IllegalStateException("MAIL_MODE=smtp cần MAIL_USERNAME và MAIL_PASSWORD.");
                var mail = new JavaMailSenderImpl();
                mail.setHost(env.getProperty("app.mail.host", "smtp.gmail.com"));
                mail.setPort(env.getProperty("app.mail.port", Integer.class, 587));
                mail.setUsername(username);
                mail.setPassword(password);
                var properties = mail.getJavaMailProperties();
                properties.setProperty("mail.smtp.auth", "true");
                properties.setProperty("mail.smtp.starttls.enable", "true");
                properties.setProperty("mail.smtp.starttls.required", "true");
                properties.setProperty("mail.smtp.ssl.checkserveridentity", "true");
                for (String key : new String[]{"connectiontimeout", "timeout", "writetimeout"})
                    properties.setProperty("mail.smtp." + key, "10000");
                yield new SmtpEmailOtpSender(mail, username, env.getProperty("app.mail.from-name", "KDrive"));
            }
            default -> throw new IllegalStateException("MAIL_MODE phải được đặt tường minh là dev-log hoặc smtp.");
        };
    }
}
