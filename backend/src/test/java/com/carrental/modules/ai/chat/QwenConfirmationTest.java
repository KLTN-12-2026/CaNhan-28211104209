package com.carrental.modules.ai.chat;

import static org.junit.jupiter.api.Assertions.*;

import com.carrental.modules.ai.AiDiagnostics;
import com.carrental.modules.ai.AiProviderCapacity;
import com.carrental.modules.ai.AiRequestDeadline;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** RT-P1-CONFIRM3: the local Qwen second look tells a valid "khong" from a provider that gave no usable verdict. */
class QwenConfirmationTest {
    static final ObjectMapper JSON = new ObjectMapper();
    static final String YES = "{\"y_chinh\":\"cọc\",\"kq\":\"co\"}", NO = "{\"y_chinh\":\"cọc\",\"kq\":\"khong\"}";
    HttpServer stub;
    final AtomicInteger status = new AtomicInteger(200), calls = new AtomicInteger();
    final AtomicReference<String> content = new AtomicReference<>(YES);
    final AiProviderCapacity capacity = new AiProviderCapacity();
    QwenChatModel model;

    @BeforeEach void start() throws Exception {
        stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/api/chat", exchange -> {
            calls.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            byte[] bytes = JSON.writeValueAsBytes(Map.of("model", "qwen3:4b", "done", true,
                "message", Map.of("role", "assistant", "content", content.get())));
            exchange.sendResponseHeaders(status.get(), bytes.length);
            try (var out = exchange.getResponseBody()) { out.write(bytes); }
        });
        stub.start();
        model = new QwenChatModel(JSON, URI.create("http://127.0.0.1:" + stub.getAddress().getPort() + "/api/chat"),
            Duration.ofSeconds(5), "qwen3:4b", capacity, new AiDiagnostics());
    }

    @AfterEach void stop() { stub.stop(0); }

    Confirmation ask() { return model.confirmation("Cọc bao nhiêu?", "Cọc 30%.", AiRequestDeadline.start()); }

    @Test void yesNoHttpFailureAndWrongShape() {
        assertEquals(Confirmation.CONFIRMED, ask());
        assertTrue(model.confirms("Cọc bao nhiêu?", "Cọc 30%.", AiRequestDeadline.start()));
        content.set(NO);
        assertEquals(Confirmation.REJECTED, ask());
        assertFalse(model.confirms("Cọc bao nhiêu?", "Cọc 30%.", AiRequestDeadline.start()));
        content.set(YES);
        status.set(500);
        assertEquals(Confirmation.unavailable(AiDiagnostics.Cause.PROVIDER_HTTP), ask());
        assertFalse(model.confirms("Cọc bao nhiêu?", "Cọc 30%.", AiRequestDeadline.start()), "no verdict is still not confirmed");
        status.set(200);
        content.set("{\"y_chinh\":\"cọc\",\"kq\":\"có lẽ\"}");
        assertEquals(Confirmation.unavailable(AiDiagnostics.Cause.SCHEMA_INVALID), ask(), "a verdict outside co/khong");
        content.set("không phải JSON");
        assertEquals(Confirmation.unavailable(AiDiagnostics.Cause.SCHEMA_INVALID), ask());
        // The declared schema, as Gemini checks it: a verdict without y_chinh or with an extra field is no verdict.
        for (String wrong : new String[] {"{\"kq\":\"khong\"}", "{\"kq\":\"co\"}",
                "{\"y_chinh\":\"cọc\",\"kq\":\"khong\",\"them\":true}", "{\"y_chinh\":1,\"kq\":\"co\"}",
                "{\"y_chinh\":\"" + "x".repeat(61) + "\",\"kq\":\"co\"}", "[\"co\"]"}) {
            content.set(wrong);
            assertEquals(Confirmation.unavailable(AiDiagnostics.Cause.SCHEMA_INVALID), ask(), wrong);
        }
    }

    @Test void anInterruptedSecondLookIsUnavailableAndKeepsTheInterruptFlag() {
        Thread.currentThread().interrupt();
        try {
            assertEquals(Confirmation.unavailable(AiDiagnostics.Cause.INTERRUPTED), ask());
            assertTrue(Thread.currentThread().isInterrupted(), "the interrupt is not swallowed");
        } finally {
            Thread.interrupted();
        }
    }

    @Test void busyProviderAndSpentBudgetAreUnavailableWithoutACall() throws Exception {
        try (var held = capacity.acquire(AiProviderCapacity.Provider.QWEN)) {
            assertEquals(Confirmation.unavailable(AiDiagnostics.Cause.CAPACITY), ask());
        }
        var tick = new java.util.concurrent.atomic.AtomicLong();
        var spent = AiRequestDeadline.withTicker(Duration.ofSeconds(1), tick::get);
        tick.set(Duration.ofSeconds(2).toNanos());
        assertEquals(Confirmation.unavailable(AiDiagnostics.Cause.DEADLINE),
            model.confirmation("Cọc bao nhiêu?", "Cọc 30%.", spent));
        assertEquals(0, calls.get());
    }

    @Test void onlyUnavailableCarriesACause() {
        assertThrows(IllegalArgumentException.class, () -> new Confirmation(Confirmation.Outcome.REJECTED, AiDiagnostics.Cause.QUOTA));
        assertThrows(IllegalArgumentException.class, () -> new Confirmation(Confirmation.Outcome.UNAVAILABLE, null));
        assertEquals(AiDiagnostics.Cause.UNKNOWN, Confirmation.unavailable(null).cause());
        assertEquals("REJECTED", Confirmation.REJECTED.label());
    }
}
