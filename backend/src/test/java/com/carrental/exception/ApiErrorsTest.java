package com.carrental.exception;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

@ExtendWith(OutputCaptureExtension.class)
class ApiErrorsTest {
    private static final String SENTINEL = "private-value-sentinel";

    @RestController
    static class FailingController {
        @GetMapping("/npe") Object npe() { throw new NullPointerException(SENTINEL); }
        @GetMapping("/iae") Object iae() { throw new IllegalArgumentException(SENTINEL); }
        @GetMapping("/integrity") Object integrity() { throw new DataIntegrityViolationException("Duplicate entry '" + SENTINEL + "'"); }
        @GetMapping("/domain") Object domain() { throw DomainException.conflict("Xe đã có đơn trùng khoảng thuê."); }
        @GetMapping("/overlap") Object overlap() { throw new ActiveBookingOverlapException("Bạn đã có đơn còn hiệu lực trùng thời gian thuê (mã b-1, 26/10/2026 đến 28/10/2026)."); }
        @PostMapping("/json") Object json(@RequestBody Map<String, Object> body) { return body; }
        // ERR-R02 (P4-M4.3): exceptions nothing else maps, and Spring's own ones that must keep their answers.
        @GetMapping("/checked/{id}") Object checked(@PathVariable String id) throws Exception {
            var e = new java.io.IOException(SENTINEL, new IllegalStateException(SENTINEL + "-cause"));
            e.addSuppressed(new IllegalArgumentException(SENTINEL + "-suppressed"));
            throw e;
        }
        @GetMapping("/state") Object state() { throw new IllegalStateException(SENTINEL); }
        @GetMapping("/status") Object status() { throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT, "Đã thay đổi"); }
        @GetMapping("/annotated") Object annotated() { throw new Gone(); }
        @GetMapping("/wrapped") Object wrapped() { throw new RuntimeException(SENTINEL, new Gone()); }
        @GetMapping("/param") Object param(@RequestParam int page) { return page; }
        @GetMapping(value = "/text", produces = MediaType.TEXT_PLAIN_VALUE) String text() { return "ok"; }
    }

    @ResponseStatus(org.springframework.http.HttpStatus.GONE)
    static class Gone extends RuntimeException {}

    private final ObjectMapper json = new ObjectMapper();
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new FailingController()).setControllerAdvice(new ApiErrors()).build();
    }

    private JsonNode body(String content) throws Exception { return json.readTree(content); }

    @Test
    void nullPointerIsReportedAsServerErrorWithReferenceAndLoggedStackTrace(CapturedOutput output) throws Exception {
        var response = mvc.perform(get("/npe")).andReturn().getResponse();

        assertEquals(500, response.getStatus());
        var document = body(response.getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
        String reference = document.path("reference").asText();
        assertTrue(reference.matches("[0-9a-f]{8}"), reference);
        assertTrue(document.path("message").asText().contains(reference));
        assertFalse(response.getContentAsString().contains(SENTINEL), "internal exception text must not reach the client");

        String log = output.getOut() + output.getErr();
        assertTrue(log.contains("api_server_error status=500 reference=" + reference + " type=java.lang.NullPointerException method=GET route=/npe"), log);
        assertTrue(log.contains("FailingController.npe"), "stack trace must point at the failing frame");
        assertFalse(log.contains(SENTINEL), "ERR-R02: the exception text is not logged either");
    }

    @Test
    void eachServerErrorGetsItsOwnReference() throws Exception {
        String first = body(mvc.perform(get("/npe")).andReturn().getResponse().getContentAsString()).path("reference").asText();
        String second = body(mvc.perform(get("/npe")).andReturn().getResponse().getContentAsString()).path("reference").asText();
        assertNotEquals(first, second);
    }

    @Test
    void illegalArgumentStaysClientErrorAndLogsOnlyItsType(CapturedOutput output) throws Exception {
        var response = mvc.perform(get("/iae")).andReturn().getResponse();

        assertEquals(400, response.getStatus());
        assertEquals("Định dạng dữ liệu không hợp lệ.", body(response.getContentAsString(java.nio.charset.StandardCharsets.UTF_8)).path("message").asText());
        String log = output.getOut() + output.getErr();
        assertTrue(log.contains("api_rejected status=400 type=java.lang.IllegalArgumentException method=GET path=/iae"), log);
        assertFalse(log.contains(SENTINEL), "exception text may echo request values and must not be logged");
        assertFalse(log.contains("api_server_error"));
    }

    @Test
    void malformedJsonStaysClientError() throws Exception {
        var response = mvc.perform(post("/json").contentType(MediaType.APPLICATION_JSON).content("{not-json")).andReturn().getResponse();

        assertEquals(400, response.getStatus());
        assertEquals("Định dạng dữ liệu không hợp lệ.", body(response.getContentAsString(java.nio.charset.StandardCharsets.UTF_8)).path("message").asText());
    }

    @Test
    void integrityViolationStaysConflictWithoutLoggingRowValues(CapturedOutput output) throws Exception {
        var response = mvc.perform(get("/integrity")).andReturn().getResponse();

        assertEquals(409, response.getStatus());
        String log = output.getOut() + output.getErr();
        assertTrue(log.contains("api_rejected status=409 type=org.springframework.dao.DataIntegrityViolationException"), log);
        assertFalse(log.contains(SENTINEL));
    }

    @Test
    void domainExceptionKeepsItsStatusAndMessage(CapturedOutput output) throws Exception {
        var response = mvc.perform(get("/domain")).andReturn().getResponse();

        assertEquals(409, response.getStatus());
        assertEquals("Xe đã có đơn trùng khoảng thuê.", body(response.getContentAsString(java.nio.charset.StandardCharsets.UTF_8)).path("message").asText());
        assertFalse((output.getOut() + output.getErr()).contains("api_server_error"));
    }

    @Test
    void activeBookingOverlapReturns409WithCodeAndMessage(CapturedOutput output) throws Exception {
        var response = mvc.perform(get("/overlap")).andReturn().getResponse();

        assertEquals(409, response.getStatus());
        var document = body(response.getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
        assertEquals("ACTIVE_BOOKING_OVERLAP", document.path("code").asText());
        assertEquals("Bạn đã có đơn còn hiệu lực trùng thời gian thuê (mã b-1, 26/10/2026 đến 28/10/2026).", document.path("message").asText());
        assertFalse((output.getOut() + output.getErr()).contains("api_server_error"));
    }

    @Test
    void errR02UnmappedExceptionsAre500WithAReferenceAndAMessageFreeStack(CapturedOutput output) throws Exception {
        for (String path : java.util.List.of("/checked/abc-123", "/state")) {
            var response = mvc.perform(get(path)).andReturn().getResponse();
            assertEquals(500, response.getStatus(), path);
            String content = response.getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
            var document = body(content);
            String reference = document.path("reference").asText();
            assertTrue(reference.matches("[0-9a-f]{8}"), path);
            assertEquals("Lỗi hệ thống. Vui lòng thử lại; nếu lặp lại, báo mã " + reference + ".", document.path("message").asText());
            assertFalse(content.contains(SENTINEL), path);
            String log = output.getOut() + output.getErr();
            assertEquals(1, log.split("reference=" + reference, -1).length - 1, "one log line per error: " + path);
        }
        String log = output.getOut() + output.getErr();
        assertTrue(log.contains("type=java.io.IOException method=GET route=/checked/{id}"), "the route pattern, not the id: " + log);
        assertFalse(log.contains("abc-123"), "the path value is not logged");
        assertTrue(log.contains("FailingController.checked"), "the failing frame is logged");
        assertTrue(log.contains("Caused by: java.lang.IllegalStateException"), "the cause type is logged");
        assertTrue(log.contains("Suppressed: java.lang.IllegalArgumentException"), "suppressed types are logged");
        assertTrue(log.contains("type=java.lang.IllegalStateException method=GET route=/state"), log);
        assertFalse(log.contains(SENTINEL), "no message, cause message or suppressed message in the log");
    }

    @Test
    void errR02SpringAnswersKeepTheirStatus(CapturedOutput output) throws Exception {
        assertEquals(409, mvc.perform(get("/status")).andReturn().getResponse().getStatus(), "ResponseStatusException");
        assertEquals(410, mvc.perform(get("/annotated")).andReturn().getResponse().getStatus(), "@ResponseStatus");
        assertEquals(410, mvc.perform(get("/wrapped")).andReturn().getResponse().getStatus(), "@ResponseStatus as the cause");
        assertEquals(400, mvc.perform(get("/param")).andReturn().getResponse().getStatus(), "missing parameter");
        assertEquals(400, mvc.perform(get("/param").param("page", "x")).andReturn().getResponse().getStatus(), "type mismatch keeps its handler");
        assertEquals(415, mvc.perform(post("/json").contentType(MediaType.TEXT_PLAIN).content("x")).andReturn().getResponse().getStatus());
        assertEquals(406, mvc.perform(get("/text").accept(MediaType.IMAGE_PNG)).andReturn().getResponse().getStatus());
        assertEquals(405, mvc.perform(post("/state")).andReturn().getResponse().getStatus());
        assertFalse((output.getOut() + output.getErr()).contains("api_server_error"), "none of these is a server error");
    }

    @Test
    void errR02HandledBySpringLooksThroughTheCauseChain() {
        assertTrue(ApiErrors.handledBySpring(new RuntimeException(new RuntimeException(new Gone()))));
        assertTrue(ApiErrors.handledBySpring(new org.springframework.security.access.AccessDeniedException("x")));
        assertFalse(ApiErrors.handledBySpring(new IllegalStateException("x")));
        var loop = new RuntimeException("a"); var other = new RuntimeException("b", loop); loop.initCause(other);
        assertFalse(ApiErrors.handledBySpring(loop), "a cause cycle ends");
    }
}
