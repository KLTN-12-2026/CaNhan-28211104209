package com.carrental.modules.auth.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.carrental.modules.user.repository.AccountRepository;
import java.time.Clock;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

class EmailVerificationConfigurationTest {
    @Configuration(proxyBeanMethods = false)
    @Import({EmailOtpConfiguration.class, EmailVerificationService.class})
    static class Config {
        @Bean AccountRepository accounts() { return mock(AccountRepository.class); }
        @Bean Clock clock() { return Clock.systemUTC(); }
    }

    private ApplicationContextRunner context() {
        return new ApplicationContextRunner().withUserConfiguration(Config.class)
            .withPropertyValues("app.email-otp-secret=configuration-test-only-at-least-32-bytes");
    }

    @Test void missingMailModeFailsContextStartup() {
        context().withPropertyValues("app.mail.mode=").run(ctx -> {
            assertNotNull(ctx.getStartupFailure());
            assertTrue(rootCause(ctx.getStartupFailure()).getMessage().contains("MAIL_MODE"));
        });
    }

    @Test void smtpRequiresBothCredentials() {
        for (String key : new String[]{"username", "password"}) {
            context().withPropertyValues("app.mail.mode=smtp", "app.mail.username=", "app.mail.password=",
                "app.mail." + key + "=fixture-value").run(ctx -> {
                    String message = rootCause(ctx.getStartupFailure()).getMessage();
                    assertTrue(message.contains("MAIL_USERNAME và MAIL_PASSWORD"));
                    assertFalse(message.contains("fixture-value"));
                });
        }
    }

    @Test void unknownModeFailsAtStartup() {
        context().withPropertyValues("app.mail.mode=other").run(ctx ->
            assertTrue(rootCause(ctx.getStartupFailure()).getMessage().contains("MAIL_MODE")));
    }
    @Test void missingOrShortSecretFailsContextStartup() {
        for (String secret : new String[]{"", "x".repeat(31)}) {
            context().withPropertyValues("app.mail.mode=dev-log", "app.email-otp-secret=" + secret).run(ctx -> {
                assertNotNull(ctx.getStartupFailure());
                assertTrue(rootCause(ctx.getStartupFailure()).getMessage().contains("EMAIL_OTP_SECRET"));
            });
        }
    }

    @Test void productionProfilesRejectDevLogBeforeAnyOtpCanBeLogged() {
        for (String profile : new String[]{"prod", "production"}) {
            context().withInitializer(ctx -> ctx.getEnvironment().setActiveProfiles(profile))
                .withPropertyValues("app.mail.mode=dev-log").run(ctx -> {
                    assertNotNull(ctx.getStartupFailure());
                    assertTrue(rootCause(ctx.getStartupFailure()).getMessage().contains("profile production"));
                });
        }
    }

    @Test void explicitDevLogStartsAndMasksRecipientInWarning() {
        context().withPropertyValues("app.mail.mode=dev-log").run(ctx -> {
            assertNull(ctx.getStartupFailure());
            Logger logger = (Logger) LoggerFactory.getLogger(DevLogEmailOtpSender.class);
            var events = new ListAppender<ILoggingEvent>();
            events.start();
            boolean additive = logger.isAdditive();
            logger.setAdditive(false);
            logger.addAppender(events);
            try {
                ctx.getBean(EmailOtpSender.class).send("unique-recipient@example.test", "123456");
                assertEquals(1, events.list.size());
                var event = events.list.getFirst();
                assertEquals("WARN", event.getLevel().toString());
                assertTrue(event.getFormattedMessage().contains("chỉ thử nghiệm"));
                assertTrue(event.getFormattedMessage().contains("u***@example.test"));
                assertTrue(event.getFormattedMessage().contains("123456"));
                assertFalse(event.getFormattedMessage().contains("unique-recipient"));
            } finally {
                logger.detachAppender(events);
                logger.setAdditive(additive);
                events.stop();
            }
        });
    }

    private Throwable rootCause(Throwable failure) {
        while (failure.getCause() != null) failure = failure.getCause();
        return failure;
    }
}
