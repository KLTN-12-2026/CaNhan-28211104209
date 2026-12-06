package com.carrental.modules.ai.parser;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.carrental.modules.ai.AiDiagnostics;
import com.carrental.modules.ai.AiProviderCapacity;
import com.carrental.modules.ai.GeminiDailyLimit;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The diagnostics sink behind the criteria reader's HTTP adapter (moved from AiDiagnosticsTest by RM-QWEN, 05/12/2026,
 * when the Qwen adapter it used was removed): a provider error never puts the prompt, body, error or key in the log.
 */
class CriteriaDiagnosticsSinkTest {
    @Test
    void actualDiagnosticsSinkNeverRecordsPromptBodyProviderErrorOrTokenSentinels() throws Exception {
        var logger = (Logger) LoggerFactory.getLogger(AiDiagnostics.class);
        var appender = new ListAppender<ILoggingEvent>();
        appender.setContext(logger.getLoggerContext());
        appender.start();
        logger.addAppender(appender);

        var requestBody = new AtomicReference<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                exchange.getResponseHeaders().set("X-Synthetic-Token", "token-sentinel");
                byte[] body = "{\"body\":\"body-sentinel\",\"error\":\"provider-error-sentinel\"}"
                    .getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(503, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        try {
            var diagnostics = new AiDiagnostics();
            var parser = new GeminiCriteriaParser(new ObjectMapper(), "AIza-token-sentinel", "gemini-3.5-flash-lite",
                URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/"), Duration.ofSeconds(2),
                new GeminiDailyLimit(Clock.systemUTC(), 450, 1000), new AiProviderCapacity(), diagnostics);

            assertThrows(com.carrental.exception.DomainException.class, () -> parser.parse("prompt-sentinel"));
            assertTrue(requestBody.get().contains("prompt-sentinel"), "The synthetic prompt must reach the HTTP adapter.");

            String actualLogSink = appender.list.stream()
                .map(ILoggingEvent::getFormattedMessage)
                .reduce("", (left, right) -> left + "\n" + right);
            assertTrue(actualLogSink.contains("cause=PROVIDER_HTTP"));
            for (String sentinel : new String[] {
                    "prompt-sentinel", "body-sentinel", "provider-error-sentinel", "token-sentinel", "AIza-token-sentinel"
            }) {
                assertFalse(actualLogSink.contains(sentinel), "Diagnostics log leaked " + sentinel);
            }
        } finally {
            logger.detachAppender(appender);
            appender.stop();
            server.stop(0);
        }
    }
}
