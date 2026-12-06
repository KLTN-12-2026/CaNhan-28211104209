package com.carrental.modules.ai;

import com.carrental.modules.ai.routing.OsrmRoutingClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AiProviderCapacityHttpTest {
    private final ObjectMapper json = new ObjectMapper();
    private final AiProviderCapacity capacity = new AiProviderCapacity();
    private final AtomicInteger active = new AtomicInteger();
    private final AtomicInteger maximumActive = new AtomicInteger();
    private final AtomicInteger requestCount = new AtomicInteger();
    private final AtomicInteger nextStatus = new AtomicInteger(200);
    private final AtomicInteger holdsRemaining = new AtomicInteger();
    private final AtomicInteger bodyHoldsRemaining = new AtomicInteger();
    private HttpServer server;
    private ExecutorService serverExecutor;
    private ExecutorService calls;
    private CountDownLatch entered;
    private CountDownLatch release;
    private CountDownLatch handlerFinished;
    private URI endpoint;

    @BeforeEach
    void startServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        serverExecutor = Executors.newCachedThreadPool();
        calls = Executors.newCachedThreadPool();
        handlerFinished = new CountDownLatch(1);
        server.setExecutor(serverExecutor);
        server.createContext("/", exchange -> {
            int current = active.incrementAndGet();
            maximumActive.accumulateAndGet(current, Math::max);
            requestCount.incrementAndGet();
            try (exchange) {
                byte[] requestBody = exchange.getRequestBody().readAllBytes();
                if (holdsRemaining.getAndUpdate(value -> Math.max(0, value - 1)) > 0) {
                    entered.countDown();
                    if (!release.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("Test release latch timed out.");
                    }
                }
                int status = nextStatus.getAndSet(200);
                byte[] response = response(requestBody);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(status, response.length);
                if (bodyHoldsRemaining.getAndUpdate(value -> Math.max(0, value - 1)) > 0) {
                    int firstChunk = Math.min(1, response.length);
                    exchange.getResponseBody().write(response, 0, firstChunk);
                    exchange.getResponseBody().flush();
                    entered.countDown();
                    if (!release.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("Response body release latch timed out.");
                    }
                    if (response.length > firstChunk) {
                        exchange.getResponseBody().write(response, firstChunk, response.length - firstChunk);
                    }
                } else {
                    exchange.getResponseBody().write(response);
                }
            } catch (Exception ignored) {
                exchange.close();
            } finally {
                active.decrementAndGet();
                handlerFinished.countDown();
            }
        });
        server.start();
        endpoint = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
    }

    @AfterEach
    void stopServer() {
        if (release != null) {
            release.countDown();
        }
        if (server != null) {
            server.stop(0);
        }
        if (calls != null) {
            calls.shutdownNow();
        }
        if (serverExecutor != null) {
            serverExecutor.shutdownNow();
        }
    }

    @Test
    void osrmCapacityIsSharedAcrossDistinctClientsAtTheHttpHandler() throws Exception {
        URI osrmBase = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
        var directRouteClient = new OsrmRoutingClient(json, osrmBase, capacity);
        var itineraryClient = new OsrmRoutingClient(json, osrmBase, capacity);
        var fallbackRouteClient = new OsrmRoutingClient(json, osrmBase, capacity);
        entered = new CountDownLatch(2);
        release = new CountDownLatch(1);
        holdsRemaining.set(2);

        Future<OsrmRoutingClient.Estimate> direct = calls.submit(() -> directRouteClient.route(points()));
        Future<OsrmRoutingClient.Estimate> itinerary = calls.submit(() -> itineraryClient.route(points()));
        assertTrue(entered.await(3, TimeUnit.SECONDS), "Two outbound HTTP calls should reach the controlled handler.");

        var rejected = assertThrows(
            AiProviderCapacity.CapacityExceededException.class,
            () -> fallbackRouteClient.route(points())
        );
        assertEquals(AiProviderCapacity.Provider.OSRM, rejected.provider());
        assertEquals(2, requestCount.get());
        assertEquals(2, maximumActive.get());

        release.countDown();
        assertEquals(OsrmRoutingClient.Status.VERIFIED, direct.get(3, TimeUnit.SECONDS).status());
        assertEquals(OsrmRoutingClient.Status.VERIFIED, itinerary.get(3, TimeUnit.SECONDS).status());
        assertEquals(2, maximumActive.get());
        assertEquals(OsrmRoutingClient.Status.VERIFIED, fallbackRouteClient.route(points()).status());
    }

    @Test
    void spentItineraryBudgetPreventsTheFollowingOsrmDispatch() throws Exception {
        AtomicLong ticker = new AtomicLong(100);
        var deadline = AiRequestDeadline.withTicker(Duration.ofSeconds(60), ticker::get);
        var diagnostics = new AiDiagnostics();
        var osrm = new OsrmRoutingClient(
            json,
            URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/"),
            capacity,
            diagnostics
        );

        assertEquals(OsrmRoutingClient.Status.VERIFIED, osrm.route(points(), deadline).status());
        assertEquals(1, requestCount.get());
        ticker.addAndGet(Duration.ofSeconds(60).toNanos());

        assertEquals(OsrmRoutingClient.Status.UNAVAILABLE, osrm.route(points(), deadline).status());
        assertEquals(1, requestCount.get(), "An expired itinerary budget must not dispatch another OSRM leg.");
        assertTrue(diagnostics.snapshot().stream().anyMatch(event -> event.cause() == AiDiagnostics.Cause.DEADLINE));
    }

    private byte[] response(byte[] requestBody) throws Exception {
        if (requestBody.length == 0) {
            return json.writeValueAsBytes(java.util.Map.of(
                "code", "Ok",
                "routes", List.of(java.util.Map.of(
                    "distance", 1000,
                    "duration", 300,
                    "legs", List.of(java.util.Map.of("distance", 1000, "duration", 300))
                ))
            ));
        }
        throw new IllegalStateException("Unknown test provider request.");
    }

    private static List<OsrmRoutingClient.Point> points() {
        return List.of(new OsrmRoutingClient.Point(16.05, 108.2), new OsrmRoutingClient.Point(16.06, 108.21));
    }
}
