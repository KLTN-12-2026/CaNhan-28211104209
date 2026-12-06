package com.carrental.modules.auth.service;

import com.icegreen.greenmail.util.GreenMail;
import com.icegreen.greenmail.util.ServerSetup;
import jakarta.mail.Message;
import jakarta.mail.internet.InternetAddress;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mock.env.MockEnvironment;
import static org.junit.jupiter.api.Assertions.*;

@ExtendWith(OutputCaptureExtension.class)
class SmtpEmailOtpSenderTest {
    @Test void deliversOneVietnameseMessageAndHidesAuthenticationErrors(CapturedOutput output) throws Exception {
        var server = new GreenMail(new ServerSetup[]{
            new ServerSetup(0, "127.0.0.1", "smtp"), new ServerSetup(0, "127.0.0.1", "smtps")
        });
        String from = "sender@example.test";
        String recipient = "customer@example.test";
        String password = "fixture-password";
        String code = "983716";
        server.setUser(from, from, password);
        server.setUser(recipient, recipient, "recipient-password");
        server.start();
        try {
            var env = new MockEnvironment().withProperty("app.mail.mode", "smtp")
                .withProperty("app.mail.host", "127.0.0.1")
                .withProperty("app.mail.port", String.valueOf(server.getSmtp().getPort()))
                .withProperty("app.mail.username", from).withProperty("app.mail.password", password);
            var sender = (SmtpEmailOtpSender) new EmailOtpConfiguration().emailOtpSender(env);
            var mail = (JavaMailSenderImpl) sender.mail();
            var props = mail.getJavaMailProperties();
            assertEquals("true", props.getProperty("mail.smtp.starttls.required"));
            assertEquals("true", props.getProperty("mail.smtp.ssl.checkserveridentity"));
            // GreenMail offers plaintext SMTP and implicit TLS, without a STARTTLS upgrade.
            assertThrows(EmailDeliveryException.class, () -> sender.send(recipient, code));
            assertEquals(0, server.getReceivedMessages().length);
            mail.setPort(server.getSmtps().getPort());
            props.setProperty("mail.smtp.ssl.enable", "true");
            // Trust the loopback fixture certificate in this test session only.
            props.setProperty("mail.smtp.ssl.trust", "127.0.0.1");
            props.setProperty("mail.smtp.ssl.checkserveridentity", "false");
            sender.send(recipient, code);
            var messages = server.getReceivedMessages();
            assertEquals(1, messages.length);
            var message = messages[0];
            assertEquals(recipient, ((InternetAddress) message.getRecipients(Message.RecipientType.TO)[0]).getAddress());
            assertEquals("KDrive", ((InternetAddress) message.getFrom()[0]).getPersonal());
            assertEquals("Mã xác minh KDrive", message.getSubject());
            String body = message.getContent().toString();
            assertTrue(body.contains(code));
            assertTrue(body.contains("10 phút"));
            assertTrue(body.contains("Nếu bạn không đăng ký, hãy bỏ qua email này"));
            mail.setPassword("invalid-fixture-password");
            var failure = assertThrows(EmailDeliveryException.class, () -> sender.send(recipient, code));
            assertNull(failure.getCause());
            assertEquals("Không thể gửi mã xác thực. Vui lòng thử gửi lại.", failure.getMessage());
            assertEquals(1, server.getReceivedMessages().length);
            assertFalse(output.getAll().contains(code));
            assertFalse(output.getAll().contains(password));
        } finally {
            server.stop();
        }
    }
}
