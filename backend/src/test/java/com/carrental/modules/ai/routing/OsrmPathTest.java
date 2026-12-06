package com.carrental.modules.ai.routing;

import static org.junit.jupiter.api.Assertions.*;

import com.carrental.modules.ai.AiRequestDeadline;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** TS8: the route line comes from OSRM GeoJSON (lon,lat) and a malformed line is never accepted. */
class OsrmPathTest {
    private HttpServer server;
    private final AtomicReference<String> query = new AtomicReference<>();

    private OsrmRoutingClient client(String body) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            query.set(exchange.getRequestURI().toString());
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        return new OsrmRoutingClient(new ObjectMapper(), URI.create("http://127.0.0.1:" + server.getAddress().getPort()));
    }

    @AfterEach void stop() { if (server != null) server.stop(0); }

    private static final List<OsrmRoutingClient.Point> AB = List.of(new OsrmRoutingClient.Point(16.0544, 108.2022), new OsrmRoutingClient.Point(16.4637, 107.5909));

    @Test void geometryIsRequestedAndReadAsLatitudeLongitude() throws Exception {
        var c = client("""
            {"code":"Ok","routes":[{"distance":95000.5,"duration":7200.0,
             "legs":[{"distance":95000.5,"duration":7200.0}],
             "geometry":{"type":"LineString","coordinates":[[108.2022,16.0544],[108.0,16.2],[107.5909,16.4637]]}}]}
            """);
        var traced = c.routeWithPath(AB, AiRequestDeadline.start(Duration.ofSeconds(5)));
        assertEquals(OsrmRoutingClient.Status.VERIFIED, traced.estimate().status());
        assertEquals(95000.5, traced.estimate().distanceMeters());
        assertEquals(3, traced.path().size());
        assertEquals(16.2, traced.path().get(1).latitude());
        assertEquals(108.0, traced.path().get(1).longitude());
        assertTrue(query.get().contains("overview=simplified&geometries=geojson"), query.get());
    }

    @Test void plainRouteStillAsksForNoGeometry() throws Exception {
        var c = client("""
            {"code":"Ok","routes":[{"distance":10.0,"duration":2.0,"legs":[{"distance":10.0,"duration":2.0}]}]}
            """);
        var estimate = c.route(AB, AiRequestDeadline.start(Duration.ofSeconds(5)));
        assertEquals(OsrmRoutingClient.Status.VERIFIED, estimate.status());
        assertTrue(query.get().contains("overview=false"), query.get());
        assertFalse(query.get().contains("geojson"));
    }

    @Test void missingOrBrokenGeometryIsUnavailableNotGuessed() throws Exception {
        var c = client("""
            {"code":"Ok","routes":[{"distance":10.0,"duration":2.0,"legs":[{"distance":10.0,"duration":2.0}]}]}
            """);
        var traced = c.routeWithPath(AB, AiRequestDeadline.start(Duration.ofSeconds(5)));
        assertEquals(OsrmRoutingClient.Status.UNAVAILABLE, traced.estimate().status());
        assertTrue(traced.path().isEmpty());
        assertNull(traced.estimate().distanceMeters());
        stop();
        var broken = client("""
            {"code":"Ok","routes":[{"distance":10.0,"duration":2.0,"legs":[{"distance":10.0,"duration":2.0}],
             "geometry":{"type":"LineString","coordinates":[[108.2,16.0],[999,16.1]]}}]}
            """);
        assertEquals(OsrmRoutingClient.Status.UNAVAILABLE, broken.routeWithPath(AB, AiRequestDeadline.start(Duration.ofSeconds(5))).estimate().status());
    }

    @Test void noRouteKeepsItsStatus() throws Exception {
        var c = client("{\"code\":\"NoRoute\",\"routes\":[]}");
        var traced = c.routeWithPath(AB, AiRequestDeadline.start(Duration.ofSeconds(5)));
        assertEquals(OsrmRoutingClient.Status.NO_ROUTE, traced.estimate().status());
        assertTrue(traced.path().isEmpty());
    }

    @Test void corridorGeometryMeasuresOffAndAlongTheLine() {
        var line = List.of(new OsrmRoutingClient.Point(16.0, 108.0), new OsrmRoutingClient.Point(16.0, 108.1));
        double[] onLine = TripRouteService.offAndAlong(new OsrmRoutingClient.Point(16.0, 108.05), line);
        assertEquals(0, onLine[0], 0.001);
        assertEquals(5.35, onLine[1], 0.05);
        double[] north = TripRouteService.offAndAlong(new OsrmRoutingClient.Point(16.03, 108.05), line);
        assertEquals(3.32, north[0], 0.05);
        assertEquals(TripRouteService.haversineKm(new OsrmRoutingClient.Point(16.0, 108.0), new OsrmRoutingClient.Point(16.0, 108.1)), 10.70, 0.05);
    }
}
