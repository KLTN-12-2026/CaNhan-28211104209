package com.carrental.modules.auth.service;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.InternetAddress;
import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;

record SmtpEmailOtpSender(JavaMailSender mail, String from, String fromName) implements EmailOtpSender {
    @Override public void send(String recipient, String code) {
        sendText(recipient, "Mã xác minh KDrive", "Mã xác minh của bạn là " + code + ". Mã có hiệu lực trong "
            + EmailVerificationService.OTP_TTL.toMinutes() + " phút.\nNếu bạn không đăng ký, hãy bỏ qua email này.");
    }

    public void sendText(String recipient, String subject, String body) {
        try {
            var message = mail.createMimeMessage();
            var helper = new MimeMessageHelper(message, StandardCharsets.UTF_8.name());
            helper.setFrom(new InternetAddress(from, fromName, StandardCharsets.UTF_8.name()));
            helper.setTo(recipient);
            helper.setSubject(subject);
            helper.setText(body);
            mail.send(message);
        } catch (MessagingException | MailException | UnsupportedEncodingException error) {
            throw new EmailDeliveryException();
        }
    }
}
