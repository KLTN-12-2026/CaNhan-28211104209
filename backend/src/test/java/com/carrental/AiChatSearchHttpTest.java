package com.carrental;

import static com.carrental.AssistantReviewQuoteFlowSupport.DN;
import static org.junit.jupiter.api.Assertions.*;

import com.carrental.modules.ai.AiDiagnostics;
import com.carrental.modules.ai.AiProviderCapacity;
import com.carrental.modules.ai.chat.QwenChatModel;
import com.carrental.modules.ai.recommendation.RecommendationModels;
import com.carrental.modules.ai.recommendation.RecommendationService;
import com.carrental.modules.user.service.AccountService;
import com.carrental.modules.user.service.LicenseService;
import com.carrental.security.Actor;
import com.carrental.security.TokenService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.*;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * C3.1 vehicle search in the chat over HTTP: a scripted model (loopback Ollama stub) drafts criteria; the
 * backend re-checks them against the customer's text, merges the criteria the client carries, asks one
 * grouped missing required fields and searches with backend facts. Not evidence of model quality.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
    "app.jwt-secret=ai-chat-search-test-secret-at-least-32-bytes",
    "app.ai-recommendation-enabled=true", "app.qwen-parser-enabled=false", "app.ai-criteria-provider=qwen",
    "app.seed-enabled=true", "app.seed-password=AiChatSearchOnly123!",
    // One renter sends many messages across these scenarios; AiChatHttpTest covers the allowance.
    "app.ai-daily-limit=1000",
    "spring.jpa.properties.hibernate.type.preferred_instant_jdbc_type=TIMESTAMP"
})
@Import(AiChatSearchHttpTest.Config.class)
class AiChatSearchHttpTest {
    static final Instant NOW = Instant.parse("2026-10-20T08:00:00Z");
    static final ObjectMapper JSON = new ObjectMapper();
    static final Map<String, String> SCRIPT = new ConcurrentHashMap<>();
    static final List<JsonNode> PROVIDER_REQUESTS = new CopyOnWriteArrayList<>();
    static HttpServer stub;

    @TestConfiguration static class Config {
        @Bean @Primary Clock searchClock() { return Clock.fixed(NOW, ZoneOffset.UTC); }
        @Bean QwenChatModel scriptedQwenChat(ObjectMapper mapper, AiProviderCapacity capacity, AiDiagnostics diagnostics) throws Exception {
            stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            stub.createContext("/api/chat", exchange -> {
                var request = mapper.readTree(exchange.getRequestBody().readAllBytes());
                PROVIDER_REQUESTS.add(request);
                var messages = request.path("messages");
                String content = SCRIPT.get(messages.get(messages.size() - 1).path("content").asText());
                byte[] reply = content == null ? new byte[0] : mapper.writeValueAsBytes(Map.of(
                    "model", "qwen3:8b", "done", true, "done_reason", "stop",
                    "message", Map.of("role", "assistant", "content", content)));
                exchange.sendResponseHeaders(content == null ? 500 : 200, content == null ? -1 : reply.length);
                try (var out = exchange.getResponseBody()) { out.write(reply); }
            });
            stub.start();
            return new QwenChatModel(mapper, URI.create("http://127.0.0.1:" + stub.getAddress().getPort() + "/api/chat"),
                Duration.ofSeconds(10), "qwen3:8b", capacity, diagnostics);
        }
    }
    @AfterAll static void stopStub() { if (stub != null) stub.stop(0); }

    @DynamicPropertySource static void database(DynamicPropertyRegistry r) { AssistantReviewQuoteFlowSupport.database(r, "ai_chat_search"); }

    @Autowired TestRestTemplate http;
    @Autowired JdbcTemplate jdbc;
    @Autowired TokenService tokens;
    @Autowired AccountService accounts;
    @Autowired LicenseService licenses;
    @Autowired RecommendationService recommendations;
    final Actor user = new Actor("demo-user", "USER", "Flow fixture");
    AssistantReviewQuoteFlowSupport flow;

    @BeforeEach void setup() {
        flow = new AssistantReviewQuoteFlowSupport(http, jdbc, tokens, accounts);
        flow.resetFixture(licenses, user);
        PROVIDER_REQUESTS.clear();
        SCRIPT.clear();
    }

    /** Script the model's search draft for exactly this customer message. */
    static void draft(String message, String intent, String pickupDate, String returnDate, String pickupBranch, String returnBranch,
                      Integer passengers, Long budget, String transmission, String... unresolved) throws Exception {
        var c = new LinkedHashMap<String, Object>();
        c.put("pickupDate", pickupDate);
        c.put("returnDate", returnDate);
        c.put("pickupBranchName", pickupBranch);
        c.put("returnBranchName", returnBranch);
        c.put("passengers", passengers);
        c.put("budgetVndTotal", budget);
        c.put("transmission", transmission);
        c.put("unresolvedFields", List.of(unresolved));
        SCRIPT.put(message, JSON.writeValueAsString(Map.of("intent", intent, "reply", "Model text the backend replaces 9.999.999đ", "criteria", c)));
    }

    ResponseEntity<JsonNode> chat(String message, JsonNode criteria) {
        var body = JSON.createObjectNode().put("message", message);
        if (criteria != null && !criteria.isNull()) body.set("criteria", criteria);
        return http.exchange("/api/v1/ai/chat", HttpMethod.POST, new HttpEntity<>(body, flow.headers("demo-user")), JsonNode.class);
    }

    @Test void ts7GroupedQuestionsNameExactlyTheMissingRequiredFields() throws Exception {
        String message = "Tìm xe";
        draft(message, "ASK_MISSING", null, null, null, null, null, null, null);
        for (int known = 0; known < 3; known++) {
            var carried = JSON.createObjectNode();
            if (known >= 1) carried.put("pickupDate", "2026-10-22");
            if (known >= 2) carried.put("returnDate", "2026-10-26");
            var r = chat(message, carried).getBody();
            assertEquals(List.of("pickupDate", "returnDate", "pickupBranchId").subList(known, 3), texts(r.path("missing")));
            String answer = r.path("reply").asText();
            assertEquals(1, answer.chars().filter(c -> c == '?').count(), answer);
            assertTrue(answer.contains("chi nhánh nhận xe"));
            if (known == 0) assertTrue(answer.contains("ngày nhận xe"));
            if (known <= 1) assertTrue(answer.contains("ngày trả xe"));
            assertFalse(answer.contains("ngân sách"));
            assertFalse(answer.contains("bao nhiêu người"));
        }
    }

    private JsonNode searchWithWrongModelLabel(String extra) throws Exception {
        String message = "Tìm xe nhận tại " + DN + " từ 22/10/2026 đến 26/10/2026" + extra;
        SCRIPT.put(message, JSON.writeValueAsString(Map.of("intent", "OUT_OF_SCOPE", "reply", "NGOAI_LE", "citations", List.of())));
        var result = chat(message, null);
        assertEquals(200, result.getStatusCode().value(), result.toString());
        assertEquals("SEARCH_VEHICLES", result.getBody().path("intent").asText());
        return result.getBody();
    }

    @Test void ts7BudgetCatalogUsesDatabasePricesEvenWhenModelMislabels() throws Exception {
        jdbc.update("update vehicles set status='INACTIVE' where id='v2'");
        String message = "Tôi có 3 triệu, gợi ý xe";
        SCRIPT.put(message, JSON.writeValueAsString(Map.of("intent", "OUT_OF_SCOPE", "reply", "NGOAI_LE", "citations", List.of())));
        var before = flow.baseline();
        var r = chat(message, null).getBody();
        assertEquals("SEARCH_VEHICLES", r.path("intent").asText(), r.toString());
        assertEquals("TOTAL", r.path("criteria").path("budgetPeriod").asText());
        assertEquals(2, r.path("cards").size());
        assertEquals("v1", r.path("cards").get(0).path("vehicleId").asText());
        assertEquals(650000, r.path("cards").get(0).path("dailyPrice").asLong());
        assertEquals(4, r.path("cards").get(0).path("affordableDays").asLong());
        assertEquals(5, r.path("cards").get(1).path("affordableDays").asLong());
        assertTrue(r.path("reply").asText().contains("Chưa kiểm tra lịch trống"));
        assertEquals(3, r.path("missing").size());
        flow.assertUnchangedSince(before);
    }

    @Test void ts7BareBudgetAlsoReturnsCatalogDespiteWrongModelLabel() throws Exception {
        for (String message : List.of("3 triệu", "Tôi có 3 triệu", "1 triệu mỗi ngày")) {
            SCRIPT.put(message, JSON.writeValueAsString(Map.of("intent", "OUT_OF_SCOPE", "reply", "NGOAI_LE", "citations", List.of())));
            var r = chat(message, null).getBody();
            assertEquals("SEARCH_VEHICLES", r.path("intent").asText(), r.toString());
            assertTrue(r.path("cards").size() > 0);
            assertTrue(r.path("reply").asText().contains("Chưa kiểm tra lịch trống"));
        }
    }

    @Test void ts7TotalAndDailyBudgetFilterAndRankClosestRentalCost() throws Exception {
        var total = searchWithWrongModelLabel(", 3 triệu");
        assertEquals("TOTAL", total.path("criteria").path("budgetPeriod").asText());
        assertEquals("v1", total.path("cards").get(0).path("vehicleId").asText());
        assertEquals(2600000, total.path("cards").get(0).path("rentalTotal").asLong());
        assertEquals("v3", total.path("cards").get(1).path("vehicleId").asText());
        for (String marker : List.of("mỗi ngày", "/ngày", "một ngày")) {
            var daily = searchWithWrongModelLabel(", 1 triệu " + marker);
            assertEquals("DAILY", daily.path("criteria").path("budgetPeriod").asText());
            assertEquals(2, daily.path("cards").size(), daily.toString());
            assertEquals("v1", daily.path("cards").get(0).path("vehicleId").asText());
        }
        var tooLow = searchWithWrongModelLabel(", 1 triệu");
        assertEquals(0, tooLow.path("cards").size());
        assertTrue(tooLow.path("reply").asText().contains("2.400.000 đ"));
    }

    @Test void ts7DailyBudgetSurvivesFollowUpAndNewUnqualifiedAmountBecomesTotal() throws Exception {
        String message = "Tôi có 1 triệu mỗi ngày, gợi ý xe";
        SCRIPT.put(message, JSON.writeValueAsString(Map.of("intent", "OUT_OF_SCOPE", "reply", "NGOAI_LE", "citations", List.of())));
        var first = chat(message, null).getBody();
        assertEquals("DAILY", first.path("criteria").path("budgetPeriod").asText());
        String dates = "Nhận tại " + DN + " từ 22/10/2026 đến 26/10/2026";
        var next = chat(dates, first.path("criteria")).getBody();
        assertEquals("DAILY", next.path("criteria").path("budgetPeriod").asText(), next.toString());
        assertEquals(2, next.path("cards").size());
        String edit = "Đổi ngân sách thành 1 triệu";
        draft(edit, "SEARCH_VEHICLES", null, null, null, null, null, null, null);
        var total = chat(edit, next.path("criteria")).getBody();
        assertEquals("TOTAL", total.path("criteria").path("budgetPeriod").asText());
        assertEquals(0, total.path("cards").size());
    }

    @Test void ts7ClosedSameBranchAndInactiveCatalogNeverInventAlternatives() throws Exception {
        jdbc.update("update branch_routes set enabled=false where pickup_branch_id='dn'");
        var closed = searchWithWrongModelLabel("");
        assertTrue(closed.path("reply").asText().startsWith("Tuyến nhận → trả chưa mở."), closed.toString());
        assertTrue(closed.path("reply").asText().contains("Chưa tìm được phương án thay thế"));
        jdbc.update("update vehicles set status='INACTIVE'");
        String message = "3 triệu, gợi ý xe";
        SCRIPT.put(message, JSON.writeValueAsString(Map.of("intent", "OUT_OF_SCOPE", "reply", "NGOAI_LE", "citations", List.of())));
        var empty = chat(message, null).getBody();
        assertEquals(0, empty.path("cards").size());
        assertTrue(empty.path("reply").asText().startsWith("Chưa có mẫu xe đang hoạt động"), empty.toString());
    }

    @Test void ts7NoAvailabilityAndNoSeatsHaveDifferentGroundedReasons() throws Exception {
        jdbc.update("update vehicles set current_branch_id='hn'");
        var empty = searchWithWrongModelLabel("");
        assertEquals(0, empty.path("cards").size());
        assertTrue(empty.path("reply").asText().startsWith("Không có xe trống trong khoảng ngày tại chi nhánh nhận."));
        jdbc.update("update vehicles set current_branch_id='dn' where id='v1'");
        var small = searchWithWrongModelLabel(", 9 người");
        assertEquals(0, small.path("cards").size());
        // RT-CHAT-MODEL-SEATS (B): the free cars together seat fewer than the group, so no plan is offered.
        assertTrue(small.path("reply").asText().startsWith("Không có xe nào đủ chỗ cho cả nhóm 9 người trong một xe. Các xe "
            + "còn trống cho chuyến này có tổng 5 chỗ, chưa đủ cho cả nhóm."), small.toString());
    }

    /** RT-CHAT-MODEL-SEATS: grounded in the database, a group too large for one car is shown the free cars that seat it. */
    @Test void aGroupLargerThanOneCarGetsATwoCarPlanFromFreeCars() throws Exception {
        jdbc.update("update vehicles set current_branch_id='hn'");
        jdbc.update("update vehicles set current_branch_id='dn' where id in ('v1','v2')");
        var group = searchWithWrongModelLabel(", 9 người");
        String reply = group.path("reply").asText();
        assertTrue(reply.startsWith("Không có xe nào đủ chỗ cho cả nhóm 9 người trong một xe. Nhóm có thể thuê 2 xe còn trống: "
            + "Mitsubishi Xpander (7 chỗ), Toyota Vios (5 chỗ). Mỗi xe do một người trong nhóm tự đặt bằng tài khoản"), group.toString());
        assertEquals(2, group.path("cards").size());
        assertEquals("v2", group.path("cards").get(0).path("vehicleId").asText());
        for (var card : group.path("cards")) {
            assertTrue(card.path("reasonCodes").toString().contains("GROUP_OPTION"), card.toString());
            assertEquals(card.path("rentalTotal").asLong() + card.path("oneWayFee").asLong(), card.path("total").asLong());
        }
        assertEquals(9, group.path("criteria").path("passengers").asInt());
    }

    /** RT-CHAT-MODEL-SEATS (A): the model asked for comes first from the database search, and is carried in criteria. */
    @Test void theModelAskedForComesFirstFromTheDatabaseSearch() throws Exception {
        jdbc.update("update vehicles set current_branch_id='dn'");
        var found = searchWithWrongModelLabel(", muốn thuê Xpander");
        assertEquals("v2", found.path("cards").get(0).path("vehicleId").asText(), found.toString());
        assertTrue(found.path("cards").get(0).path("reasonCodes").toString().contains("MODEL_MATCH"));
        assertTrue(found.path("reply").asText().startsWith("Mẫu Mitsubishi Xpander còn trống cho chuyến này."), found.toString());
        assertEquals("Mitsubishi Xpander", found.path("criteria").path("vehicleModel").asText());
    }

    @Test void ts7ClosedRouteProvidesCheckedSameBranchAlternative() throws Exception {
        jdbc.update("update branch_routes set enabled=false where pickup_branch_id='dn' and return_branch_id='hn'");
        String message = "Tìm xe nhận tại " + DN + " ngày 22/10/2026, trả tại Hà Nội · mẫu ngày 26/10/2026";
        draft(message, "SEARCH_VEHICLES", "2026-10-22", "2026-10-26", DN, "Hà Nội · mẫu", null, null, null);
        var r = chat(message, null).getBody();
        assertEquals("SEARCH_VEHICLES", r.path("intent").asText(), r.toString());
        assertEquals(0, r.path("cards").size());
        assertTrue(r.path("reply").asText().startsWith("Tuyến nhận → trả chưa mở."));
        assertTrue(r.path("reply").asText().contains("nhận và trả tại chi nhánh nhận"));
        assertTrue(r.path("reply").asText().contains("2.400.000 đ") || r.path("reply").asText().contains("2.600.000 đ"));
    }

    @Test void askOneMissingFieldThenSearchWithCarriedCriteriaAndNeverWriteRecords() throws Exception {
        var before = flow.baseline();
        String first = "Tôi muốn thuê xe số tự động, nhận tại " + DN + " ngày 22/10/2026.";
        draft(first, "ASK_MISSING", "2026-10-22", null, DN, null, null, null, "AUTO");
        var asked = chat(first, null).getBody();
        assertEquals("ASK_MISSING", asked.path("intent").asText());
        assertEquals(List.of("returnDate"), texts(asked.path("missing")));
        assertTrue(asked.path("reply").asText().contains("ngày trả xe"), asked.path("reply").asText());
        assertFalse(asked.path("reply").asText().contains("9.999.999"), "model wording is never shown in a search turn");
        assertEquals("2026-10-22", asked.path("criteria").path("pickupDate").asText());
        assertEquals("dn", asked.path("criteria").path("pickupBranchId").asText());
        assertEquals("AUTO", asked.path("criteria").path("transmission").asText());
        // RT-CHAT-DAY-FREE (owner 04/12/2026): with the pickup day known, the cars free that day come with the question.
        assertTrue(asked.path("reply").asText().startsWith("Ngày 22/10/2026 còn "), asked.path("reply").asText());
        assertTrue(asked.path("cards").size() > 0);
        for (var card : asked.path("cards")) {
            assertEquals(List.of("DAY_AVAILABLE"), texts(card.path("reasonCodes")));
            assertEquals(1, card.path("rentalDays").asInt(), "a one-day rental at the pickup branch");
            assertEquals(0, card.path("oneWayFee").asLong());
        }
        assertEquals(1, PROVIDER_REQUESTS.size());
        var schema = PROVIDER_REQUESTS.get(0).path("format").path("oneOf").get(1).path("properties").path("criteria").path("properties");
        assertEquals(List.of(DN), texts(schema.path("pickupBranchName").path("enum")).stream().filter(Objects::nonNull).toList());

        String second = "Trả tại " + DN + " ngày 26/10/2026, đi 4 người, tổng ngân sách 3 triệu.";
        draft(second, "SEARCH_VEHICLES", null, "2026-10-26", null, DN, 4, 3_000_000L, null);
        var found = chat(second, asked.path("criteria")).getBody();
        // R3 / D2 (deliberate change): the second message answers the asked return date in a form the backend reads
        // itself, so it is handled without a model call (before R3 this was a second call).
        assertEquals(1, PROVIDER_REQUESTS.size(), "the follow-up that answers the asked field needs no model");
        assertEquals("SEARCH_VEHICLES", found.path("intent").asText());
        assertEquals(0, found.path("missing").size());
        var criteria = found.path("criteria");
        assertEquals("2026-10-22", criteria.path("pickupDate").asText(), "carried from the first turn");
        assertEquals("2026-10-26", criteria.path("returnDate").asText());
        assertEquals("dn", criteria.path("returnBranchId").asText());
        assertEquals(4, criteria.path("passengers").asInt());
        assertEquals(3_000_000L, criteria.path("budgetVndTotal").asLong());
        var expected = recommendations.recommendChat(user, new RecommendationModels.Request("expected", new RecommendationModels.Criteria(
            LocalDate.parse("2026-10-22"), LocalDate.parse("2026-10-26"), "dn", "dn", 4, 3_000_000L,
            new RecommendationModels.Preferences("AUTO", List.of()))), false);
        assertEquals("OK", expected.status());
        var cards = found.path("cards");
        assertEquals(Math.min(3, expected.results().size()), cards.size());
        for (int i = 0; i < cards.size(); i++) {
            var want = expected.results().get(i);
            assertEquals(want.vehicleId(), cards.get(i).path("vehicleId").asText());
            assertEquals(want.total(), cards.get(i).path("total").asLong(), "total comes from the backend, fee included");
            assertEquals(want.oneWayFee(), cards.get(i).path("oneWayFee").asLong());
            assertTrue(cards.get(i).path("total").asLong() <= 3_000_000L);
        }
        assertTrue(found.path("reply").asText().contains("22/10/2026"));
        assertFalse(found.path("reply").asText().contains("9.999.999"));
        flow.assertUnchangedSince(before);
    }

    @Test void theCustomersEditWinsAndAnUnaffordableBudgetGivesNoCards() throws Exception {
        var carried = (ObjectNode) JSON.readTree("{\"pickupDate\":\"2026-10-22\",\"returnDate\":\"2026-10-26\",\"pickupBranchId\":\"dn\","
            + "\"returnBranchId\":\"hn\",\"passengers\":4,\"budgetVndTotal\":5000000,\"transmission\":null}");
        String edit = "Đổi ngân sách thành tổng 1 triệu thôi.";
        draft(edit, "SEARCH_VEHICLES", null, null, null, null, null, 1_000_000L, null);
        var r = chat(edit, carried).getBody();
        assertEquals(1_000_000L, r.path("criteria").path("budgetVndTotal").asLong());
        assertEquals("hn", r.path("criteria").path("returnBranchId").asText());
        assertEquals(0, r.path("cards").size());
        assertTrue(r.path("reply").asText().startsWith("Có xe trống đủ chỗ nhưng vượt ngân sách"), r.path("reply").asText());
        assertTrue(r.path("reply").asText().contains("2.400.000 đ"));

        String undecided = "Mình chưa chắc đi mấy người.";
        draft(undecided, "ASK_MISSING", null, null, null, null, null, null, null, "passengers");
        var cleared = chat(undecided, carried).getBody();
        assertTrue(cleared.path("criteria").path("passengers").isNull(), "a field the customer now leaves open is asked again");
        assertEquals(List.of(), texts(cleared.path("missing")), "TS7: optional people may be cleared without blocking search");
    }

    @Test void valuesTheTextDoesNotSupportAndForgedCarriedCriteriaAreDropped() throws Exception {
        String noYear = "Nhận xe ngày 12/10, trả ngày 16/10, 4 người, 3 triệu.";
        // TS1-CHATYEAR: days of this year that have passed (today is 20/10/2026) keep no year; a coming day would be read
        // as this year. The model invents years and a branch the text never names.
        draft(noYear, "SEARCH_VEHICLES", "2026-10-12", "2026-10-16", DN, DN, 4, 3_000_000L, "MANUAL");
        var r = chat(noYear, null).getBody();
        assertEquals("ASK_MISSING", r.path("intent").asText());
        assertTrue(r.path("criteria").path("pickupDate").isNull());
        assertTrue(r.path("criteria").path("returnDate").isNull());
        assertTrue(r.path("criteria").path("pickupBranchId").isNull());
        assertTrue(r.path("criteria").path("transmission").isNull(), "a gearbox the text does not state is not taken");
        assertEquals(List.of("pickupDate", "returnDate", "pickupBranchId"), texts(r.path("missing")));
        assertTrue(r.path("reply").asText().contains("ghi đủ ngày/tháng/năm"));
        assertTrue(r.path("reply").asText().startsWith("Ngày 12/10 năm nay đã qua. Bạn muốn ngày 12/10/2027 phải không?"), r.path("reply").asText());

        var forged = (ObjectNode) JSON.readTree("{\"pickupDate\":\"2026-13-01\",\"returnDate\":\"2026-10-26\",\"pickupBranchId\":\"zz\","
            + "\"returnBranchId\":\"' or 1=1\",\"passengers\":99,\"budgetVndTotal\":-5,\"transmission\":\"ROCKET\"}");
        String more = "Tôi cần xe.";
        draft(more, "ASK_MISSING", null, null, null, null, null, null, null);
        var cleaned = chat(more, forged).getBody().path("criteria");
        assertTrue(cleaned.path("pickupDate").isNull());
        assertEquals("2026-10-26", cleaned.path("returnDate").asText(), "a valid carried value is kept");
        assertTrue(cleaned.path("pickupBranchId").isNull());
        assertTrue(cleaned.path("returnBranchId").isNull());
        assertTrue(cleaned.path("passengers").isNull());
        assertTrue(cleaned.path("budgetVndTotal").isNull());
        assertTrue(cleaned.path("transmission").isNull());
        assertEquals(400, chat(more, JSON.readTree("{\"passengers\":\"bốn\"}")).getStatusCode().value());
    }

    /** R3 (REVIEW #5): the model choosing a search is not enough; FAQs and own-booking questions are not searched. */
    @Test void questionsThatAreNotSearchesAreNotSearched() throws Exception {
        String seat = "Xe có sẵn ghế cho trẻ em không?";
        draft(seat, "ASK_MISSING", null, null, null, null, null, null, null);
        var a = chat(seat, null).getBody();
        assertEquals("ANSWER", a.path("intent").asText());
        assertEquals("Mình chưa có thông tin về câu hỏi này. Bạn có thể hỏi chi nhánh hoặc gọi hotline 10008888 (số mẫu dùng cho bản demo).",
            a.path("reply").asText());
        assertTrue(a.path("criteria").isNull(), "no search session was started");
        String own = "Chiếc xe tôi đặt hôm qua đang ở trạng thái nào?";
        draft(own, "ASK_MISSING", null, null, null, null, null, null, null);
        var b = chat(own, null).getBody();
        assertEquals("OUT_OF_SCOPE", b.path("intent").asText());
        assertTrue(b.path("reply").asText().startsWith("Mình không xem được đơn thuê của bạn"), b.path("reply").asText());
        String start = "Mình muốn tìm một chiếc xe để đi chơi.";
        draft(start, "ASK_MISSING", null, null, null, null, null, null, null);
        var c = chat(start, null).getBody();
        assertEquals("ASK_MISSING", c.path("intent").asText(), "an explicit request still starts a search");
        assertEquals("pickupDate", c.path("criteria").path("askedField").asText());
    }

    /** TS7 retains D8's rejection of model guesses; these optional fields no longer block searching. */
    @Test void modelGuessesForPeopleAndBudgetAreDroppedWithoutBlockingSearch() throws Exception {
        String m = "Tìm xe nhận và trả tại " + DN + " từ 22/10/2026 đến 26/10/2026.";
        draft(m, "SEARCH_VEHICLES", "2026-10-22", "2026-10-26", DN, DN, 4, 3_000_000L, null);
        var r = chat(m, null).getBody();
        assertEquals("SEARCH_VEHICLES", r.path("intent").asText());
        assertTrue(r.path("criteria").path("passengers").isNull());
        assertTrue(r.path("criteria").path("budgetVndTotal").isNull());
        assertEquals(List.of(), texts(r.path("missing")));
        assertTrue(r.path("criteria").path("askedField").isNull());
        assertTrue(r.path("cards").size() > 0, "TS7: unsupported optional guesses are dropped, but search proceeds");
    }

    /** R3 (REVIEW #7): "any gearbox is fine" drops an earlier AUTO preference. */
    @Test void anyGearboxClearsAnEarlierPreference() throws Exception {
        String first = "Tìm xe số tự động nhận và trả tại " + DN + " từ 22/10/2026 đến 26/10/2026, 4 người, tổng ngân sách 3 triệu.";
        draft(first, "SEARCH_VEHICLES", "2026-10-22", "2026-10-26", DN, DN, 4, 3_000_000L, "AUTO");
        var a = chat(first, null).getBody();
        assertEquals("AUTO", a.path("criteria").path("transmission").asText());
        String any = "Loại số nào cũng được.";
        draft(any, "SEARCH_VEHICLES", null, null, null, null, null, null, null);
        var b = chat(any, a.path("criteria")).getBody();
        assertEquals("SEARCH_VEHICLES", b.path("intent").asText());
        assertTrue(b.path("criteria").path("transmission").isNull(), b.path("criteria").toString());
        assertEquals(4, b.path("criteria").path("passengers").asInt(), "the rest of the trip is kept");
    }

    /** R3 / D2: an askedField the client invents is dropped, so the turn goes to the model as usual. */
    @Test void aForgedAskedFieldIsIgnored() throws Exception {
        var forged = (ObjectNode) JSON.readTree("{\"pickupBranchId\":\"dn\",\"askedField\":\"weather\"}");
        String m = "4 người";
        draft(m, "ASK_MISSING", null, null, null, null, 4, null, null);
        var r = chat(m, forged).getBody();
        assertEquals(1, PROVIDER_REQUESTS.size(), "not a recognised question to answer without the model");
        assertEquals(4, r.path("criteria").path("passengers").asInt());
    }

    static List<String> texts(JsonNode array) {
        var out = new ArrayList<String>();
        array.forEach(n -> out.add(n.isNull() ? null : n.asText()));
        return out;
    }
}
