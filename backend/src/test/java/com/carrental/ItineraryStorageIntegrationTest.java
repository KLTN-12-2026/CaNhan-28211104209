package com.carrental;

import com.carrental.modules.ai.AiRequestDeadline;
import com.carrental.modules.ai.itinerary.dto.CreateItineraryRequest;
import com.carrental.modules.ai.itinerary.dto.ItineraryPreviewRequest;
import com.carrental.modules.ai.routing.OsrmRoutingClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
    "app.seed-enabled=true",
    "app.seed-password=LocationApiTestOnly123!",
    "app.jwt-secret=storage-http-test-secret-at-least-32-bytes"
})
@AutoConfigureMockMvc
public class ItineraryStorageIntegrationTest {
    private static final String PREVIEW_URL = "/api/v1/ai/itineraries/preview";
    private static final String ITINERARIES_URL = "/api/v1/itineraries";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper json;

    @Autowired
    private JdbcTemplate jdbc;

    @MockBean
    private OsrmRoutingClient osrmRoutingClient;

    private String userToken;
    private String adminToken;
    private String locAId;
    private String locBId;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        String url = System.getenv("KDRIVE_TEST_DB_URL");
        if (url != null && !url.isBlank()) {
            CancelBoundaryTest.verifySafeIsolatedDatabase(
                url,
                System.getenv("KDRIVE_TEST_REQUIRED_SCHEMA_PREFIX"),
                System.getenv("KDRIVE_TEST_FIXTURE_MARKER_TOKEN"),
                System.getenv("KDRIVE_TEST_DB_USER"),
                System.getenv("KDRIVE_TEST_DB_PASSWORD")
            );
            registry.add("spring.datasource.username", () -> System.getenv("KDRIVE_TEST_DB_USER"));
            registry.add("spring.datasource.password", () -> System.getenv("KDRIVE_TEST_DB_PASSWORD"));
        }
        registry.add("spring.datasource.url", () -> url == null
            ? "jdbc:h2:mem:itinerarystorage;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"
            : url);
    }

    @BeforeEach
    void setUp() throws Exception {
        var userLoginRes = mvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("email", "user@example.test", "password", "LocationApiTestOnly123!"))))
            .andExpect(status().isOk())
            .andReturn();
        userToken = json.readTree(userLoginRes.getResponse().getContentAsString()).path("token").asText();

        var adminLoginRes = mvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("email", "admin@example.test", "password", "LocationApiTestOnly123!"))))
            .andExpect(status().isOk())
            .andReturn();
        adminToken = json.readTree(adminLoginRes.getResponse().getContentAsString()).path("token").asText();

        var catRes = mvc.perform(post("/api/v1/admin/location-categories")
                .header("Authorization", "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("name", "Văn hóa Storage " + System.nanoTime()))))
            .andExpect(status().isCreated())
            .andReturn();
        String catId = json.readTree(catRes.getResponse().getContentAsString()).path("id").asText();

        String metaA = """
            {
                "timezone": "Asia/Ho_Chi_Minh",
                "weekly": {
                    "MONDAY": {"state": "INTERVALS", "intervals": [{"start": "07:30", "end": "17:00", "nextDay": false}]},
                    "TUESDAY": {"state": "INTERVALS", "intervals": [{"start": "07:30", "end": "17:00", "nextDay": false}]},
                    "WEDNESDAY": {"state": "INTERVALS", "intervals": [{"start": "07:30", "end": "17:00", "nextDay": false}]},
                    "THURSDAY": {"state": "INTERVALS", "intervals": [{"start": "07:30", "end": "17:00", "nextDay": false}]},
                    "FRIDAY": {"state": "INTERVALS", "intervals": [{"start": "07:30", "end": "17:00", "nextDay": false}]},
                    "SATURDAY": {"state": "INTERVALS", "intervals": [{"start": "07:30", "end": "17:00", "nextDay": false}]},
                    "SUNDAY": {"state": "INTERVALS", "intervals": [{"start": "07:30", "end": "17:00", "nextDay": false}]}
                },
                "exceptions": {},
                "durationMinutes": 60,
                "hoursEvidence": {"url": "https://example.com/a", "verifiedAt": "2026-10-01T00:00:00Z"},
                "durationEvidence": {"url": "https://example.com/a", "verifiedAt": "2026-10-01T00:00:00Z"}
            }
            """;

        String metaB = """
            {
                "timezone": "Asia/Ho_Chi_Minh",
                "weekly": {
                    "MONDAY": {"state": "OPEN_24H", "intervals": []},
                    "TUESDAY": {"state": "OPEN_24H", "intervals": []},
                    "WEDNESDAY": {"state": "OPEN_24H", "intervals": []},
                    "THURSDAY": {"state": "OPEN_24H", "intervals": []},
                    "FRIDAY": {"state": "OPEN_24H", "intervals": []},
                    "SATURDAY": {"state": "OPEN_24H", "intervals": []},
                    "SUNDAY": {"state": "OPEN_24H", "intervals": []}
                },
                "exceptions": {},
                "durationMinutes": 45,
                "hoursEvidence": {"url": "https://example.com/b", "verifiedAt": "2026-10-01T00:00:00Z"},
                "durationEvidence": {"url": "https://example.com/b", "verifiedAt": "2026-10-01T00:00:00Z"}
            }
            """;

        var locRes1 = mvc.perform(post("/api/v1/admin/locations")
                .header("Authorization", "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of(
                    "categoryId", catId,
                    "name", "Bảo tàng Storage Test " + System.nanoTime(),
                    "latitude", 16.0601,
                    "longitude", 108.2235,
                    "status", "ACTIVE",
                    "metadata", json.readTree(metaA)
                ))))
            .andExpect(status().isCreated())
            .andReturn();
        locAId = json.readTree(locRes1.getResponse().getContentAsString()).path("id").asText();

        var locRes2 = mvc.perform(post("/api/v1/admin/locations")
                .header("Authorization", "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of(
                    "categoryId", catId,
                    "name", "Bãi biển Storage Test " + System.nanoTime(),
                    "latitude", 16.0041,
                    "longitude", 108.2638,
                    "status", "ACTIVE",
                    "metadata", json.readTree(metaB)
                ))))
            .andExpect(status().isCreated())
            .andReturn();
        locBId = json.readTree(locRes2.getResponse().getContentAsString()).path("id").asText();
        // G3: the backend picks the best order among all active places. Keep only this test's A and B active so the
        // previewed plan is A -> B whatever earlier tests (or the seed) added to this isolated database.
        jdbc.update("UPDATE locations SET status = 'INACTIVE' WHERE id NOT IN (?, ?)", locAId, locBId);

        var leg = new OsrmRoutingClient.Leg(12000.0, 1080.0);
        when(osrmRoutingClient.route(anyList(), any(AiRequestDeadline.class))).thenReturn(
            new OsrmRoutingClient.Estimate(OsrmRoutingClient.Status.VERIFIED, 12000.0, 1080.0, "OSM Test", List.of(leg))
        );
    }

    @Test
    void branchPreviewHttpContractAndInvalidSelection() throws Exception {
        String branchId = jdbc.queryForObject("select id from branches limit 1", String.class);
        jdbc.update("update branches set status='ACTIVE', latitude=16.05, longitude=108.2 where id=?", branchId);
        var request = new ItineraryPreviewRequest(LocalDate.now().plusDays(3), "08:00", "17:00", locAId,
            null, branchId, true);
        mvc.perform(post(PREVIEW_URL).header("Authorization", "Bearer " + userToken)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(request)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("VALIDATED"))
            .andExpect(jsonPath("$.items[0].arrival").value("08:18"))
            .andExpect(jsonPath("$.totals.totalTravelMinutes").value(18))
            .andExpect(jsonPath("$.branchJourney.totalTravelMinutes").value(54))
            .andExpect(jsonPath("$.branchJourney.totalDistanceKm").value(36))
            .andExpect(jsonPath("$.branchJourney.inbound.branchId").value(branchId));
        jdbc.update("update branches set status='INACTIVE' where id=?", branchId);
        mvc.perform(post(PREVIEW_URL).header("Authorization", "Bearer " + userToken)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(request)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.message").value("Chi nhánh xuất phát không hoạt động."));
        var noBranch = new ItineraryPreviewRequest(LocalDate.now().plusDays(3), "08:00", "17:00", locAId,
            null, null, true);
        mvc.perform(post(PREVIEW_URL).header("Authorization", "Bearer " + userToken)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(noBranch)))
            .andExpect(status().isBadRequest());
    }

    @Test
    void branchPreviewCannotBeSavedAndWritesNothing() throws Exception {
        var before = List.of(jdbc.queryForObject("select count(*) from itineraries", Long.class),
            jdbc.queryForObject("select count(*) from itinerary_days", Long.class),
            jdbc.queryForObject("select count(*) from itinerary_items", Long.class));
        for (boolean stripBranch : List.of(false, true)) {
            var request = new CreateItineraryRequest("Chuyến đi", stripBranch ? "preview-branch:checked" : "checked", LocalDate.now().plusDays(3),
                "08:00", "17:00", locAId, null, List.of(locAId, locBId), stripBranch ? null : "branch-id", false);
            mvc.perform(post(ITINERARIES_URL).header("Authorization", "Bearer " + userToken)
                    .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(request)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Hành trình xuất phát từ chi nhánh hiện chỉ xem trước, chưa lưu được."));
        }
        assertEquals(before, List.of(jdbc.queryForObject("select count(*) from itineraries", Long.class),
            jdbc.queryForObject("select count(*) from itinerary_days", Long.class),
            jdbc.queryForObject("select count(*) from itinerary_items", Long.class)));
        org.mockito.Mockito.verifyNoInteractions(osrmRoutingClient);
    }

    /** ITIN-Q-2: a plan with a lunch break is preview only, whether the flag or only the fingerprint gives it away. */
    @Test
    void lunchPreviewCannotBeSavedAndWritesNothing() throws Exception {
        var before = List.of(jdbc.queryForObject("select count(*) from itineraries", Long.class),
            jdbc.queryForObject("select count(*) from itinerary_days", Long.class),
            jdbc.queryForObject("select count(*) from itinerary_items", Long.class));
        for (boolean stripFlag : List.of(false, true)) {
            var request = new CreateItineraryRequest("Chuyến đi", stripFlag ? "preview-lunch:checked" : "checked", LocalDate.now().plusDays(3),
                "08:00", "17:00", locAId, null, List.of(locAId, locBId), null, false, !stripFlag);
            mvc.perform(post(ITINERARIES_URL).header("Authorization", "Bearer " + userToken)
                    .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(request)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Hành trình có nghỉ trưa hiện chỉ xem trước, chưa lưu được."));
        }
        assertEquals(before, List.of(jdbc.queryForObject("select count(*) from itineraries", Long.class),
            jdbc.queryForObject("select count(*) from itinerary_days", Long.class),
            jdbc.queryForObject("select count(*) from itinerary_items", Long.class)));
        org.mockito.Mockito.verifyNoInteractions(osrmRoutingClient);
    }

    /** ITIN-Q-3A: a plan with a must-visit place saves, keeps the constraint in its criteria and needs it at save. */
    @Test
    void mustVisitPlanSavesWithItsConstraint() throws Exception {
        String tripDate = LocalDate.now().plusDays(3).toString();
        var previewReq = new ItineraryPreviewRequest(LocalDate.parse(tripDate), "08:00", "17:00", locAId, null,
            null, false, false, List.of(locBId), null);
        JsonNode preview = json.readTree(mvc.perform(post(PREVIEW_URL).header("Authorization", "Bearer " + userToken)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(previewReq)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("VALIDATED"))
            .andExpect(jsonPath("$.criteria.mustVisitIds[0]").value(locBId))
            .andReturn().getResponse().getContentAsString());
        String fingerprint = preview.path("fingerprint").asText();
        List<String> order = ordered(preview);
        assertTrue(order.contains(locBId));
        int before = jdbc.queryForObject("SELECT count(*) FROM itineraries", Integer.class);

        var stripped = new CreateItineraryRequest("Phải ghé", fingerprint, LocalDate.parse(tripDate), "08:00", "17:00",
            locAId, null, order, null, false, false, null, null);
        mvc.perform(post(ITINERARIES_URL).header("Authorization", "Bearer " + userToken)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(stripped)))
            .andExpect(status().isConflict());
        assertEquals(before, jdbc.queryForObject("SELECT count(*) FROM itineraries", Integer.class));

        var save = new CreateItineraryRequest("Phải ghé", fingerprint, LocalDate.parse(tripDate), "08:00", "17:00",
            locAId, null, order, null, false, false, List.of(locBId), null);
        String id = json.readTree(mvc.perform(post(ITINERARIES_URL).header("Authorization", "Bearer " + userToken)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(save)))
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString()).path("id").asText();
        String criteria = jdbc.queryForObject("SELECT criteria FROM itineraries WHERE id = ?", String.class, id);
        assertTrue(criteria.contains("\"mustVisitIds\":[\"" + locBId + "\"]"), criteria);
        assertFalse(criteria.contains("excludedIds"), "an empty list is not stored: " + criteria);
        mvc.perform(get(ITINERARIES_URL + "/" + id).header("Authorization", "Bearer " + userToken))
            .andExpect(status().isOk()).andExpect(jsonPath("$.criteria.mustVisitIds[0]").value(locBId));
    }

    @Test
    void saveAndRetrieveItineraryFlow() throws Exception {

        String tripDate = LocalDate.now().plusDays(3).toString();

        // 1. Thực hiện xem trước (Preview)
        ItineraryPreviewRequest previewReq = new ItineraryPreviewRequest(
            LocalDate.parse(tripDate),
            "08:00",
            "17:00",
            locAId,
            null
        );

        var previewRes = mvc.perform(post(PREVIEW_URL)
                .header("Authorization", "Bearer " + userToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(previewReq)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("VALIDATED"))
            .andReturn();

        JsonNode previewNode = json.readTree(previewRes.getResponse().getContentAsString());
        String fingerprint = previewNode.path("fingerprint").asText();
        // G3: the backend chooses the order (the catalog grows across tests); save exactly what the preview showed.
        List<String> order = ordered(previewNode);
        assertEquals(List.of(locAId, locBId), order, "only A and B are active");
        assertEquals("BACKEND_SEARCH", previewNode.path("planSource").asText());
        assertNotNull(fingerprint);
        assertFalse(fingerprint.isBlank());

        // Snapshot counts trước khi lưu
        int beforeItineraries = jdbc.queryForObject("SELECT count(*) FROM itineraries", Integer.class);
        int beforeDays = jdbc.queryForObject("SELECT count(*) FROM itinerary_days", Integer.class);
        int beforeItems = jdbc.queryForObject("SELECT count(*) FROM itinerary_items", Integer.class);

        // 2. Thử gửi fingerprint giả mạo/stale -> Phải bị từ chối 409 Conflict (F02)
        CreateItineraryRequest forgedReq = new CreateItineraryRequest(
            "Hành trình giả mạo",
            "fake-fingerprint-conflict",
            LocalDate.parse(tripDate),
            "08:00",
            "17:00",
            locAId,
            null,
            order
        );
        mvc.perform(post(ITINERARIES_URL)
                .header("Authorization", "Bearer " + userToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(forgedReq)))
            .andExpect(status().isConflict());

        // Đảm bảo không có record nào bị ghi khi lỗi 409
        assertEquals(beforeItineraries, jdbc.queryForObject("SELECT count(*) FROM itineraries", Integer.class));
        assertEquals(beforeDays, jdbc.queryForObject("SELECT count(*) FROM itinerary_days", Integer.class));
        assertEquals(beforeItems, jdbc.queryForObject("SELECT count(*) FROM itinerary_items", Integer.class));

        // 3. Gửi request lưu hợp lệ (F02: gửi orderedLocationIds của preview; backend kiểm lại, không tìm lại thứ tự)
        CreateItineraryRequest saveReq = new CreateItineraryRequest(
            "Chuyến đi Đà Nẵng 1 ngày",
            fingerprint,
            LocalDate.parse(tripDate),
            "08:00",
            "17:00",
            locAId,
            null,
            order
        );
        var saveRes = mvc.perform(post(ITINERARIES_URL)
                .header("Authorization", "Bearer " + userToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(saveReq)))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.id").isNotEmpty())
            .andExpect(jsonPath("$.title").value("Chuyến đi Đà Nẵng 1 ngày"))
            .andExpect(jsonPath("$.items.length()").value(order.size()))
            .andExpect(jsonPath("$.items[0].fullHoursDescription").isNotEmpty())
            .andExpect(jsonPath("$.items[0].osmAttribution").value("© OpenStreetMap contributors; OSRM driving estimate"))
            .andExpect(jsonPath("$.items[0].contractVersion").value("kdrive-itinerary-v1"))
            .andReturn();

        String itineraryId = json.readTree(saveRes.getResponse().getContentAsString()).path("id").asText();

        // Kiểm tra đúng 3 bảng DB được ghi nguyên tử (atomic)
        assertEquals(beforeItineraries + 1, jdbc.queryForObject("SELECT count(*) FROM itineraries", Integer.class));
        assertEquals(beforeDays + 1, jdbc.queryForObject("SELECT count(*) FROM itinerary_days", Integer.class));
        assertEquals(beforeItems + order.size(), jdbc.queryForObject("SELECT count(*) FROM itinerary_items", Integer.class));

        // 4. Lấy danh sách GET /api/v1/itineraries
        mvc.perform(get(ITINERARIES_URL)
                .header("Authorization", "Bearer " + userToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[0].id").value(itineraryId))
            .andExpect(jsonPath("$[0].title").value("Chuyến đi Đà Nẵng 1 ngày"))
            .andExpect(jsonPath("$[0].tripDate").value(tripDate))
            .andExpect(jsonPath("$[0].locationCount").value(2));

        // 5. Xem chi tiết GET /api/v1/itineraries/{id}
        var detailRes = mvc.perform(get(ITINERARIES_URL + "/" + itineraryId)
                .header("Authorization", "Bearer " + userToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.id").value(itineraryId))
            .andExpect(jsonPath("$.title").value("Chuyến đi Đà Nẵng 1 ngày"))
            .andExpect(jsonPath("$.fingerprint").value(fingerprint))
            .andExpect(jsonPath("$.items[0].locationId").value(locAId))
            .andExpect(jsonPath("$.items[0].dwellMinutes").value(60))
            .andExpect(jsonPath("$.items[0].fullHoursDescription").isNotEmpty())
            .andExpect(jsonPath("$.items[0].osmAttribution").isNotEmpty())
            .andExpect(jsonPath("$.items[1].locationId").value(locBId))
            .andExpect(jsonPath("$.items[1].dwellMinutes").value(45))
            .andReturn();

        // Kiểm tra snapshot bất biến chứa metadata đầy đủ (F07)
        String rawSnapshot = jdbc.queryForObject(
            "SELECT snapshot FROM itinerary_items WHERE day_id = (SELECT id FROM itinerary_days WHERE itinerary_id = ?) AND sort_order = 1",
            String.class,
            itineraryId
        );
        assertNotNull(rawSnapshot);
        assertTrue(rawSnapshot.contains("visitMetadata"));
        assertTrue(rawSnapshot.contains("Asia/Ho_Chi_Minh"));

        // 6. Kiểm tra duplicate IDs bị từ chối 400 Bad Request (F02)
        int beforeDupeCheck = jdbc.queryForObject("SELECT count(*) FROM itineraries", Integer.class);
        CreateItineraryRequest dupeReq = new CreateItineraryRequest(
            "Lộ trình trùng ID",
            fingerprint,
            LocalDate.parse(tripDate),
            "08:00",
            "17:00",
            locAId,
            null,
            List.of(locAId, locAId)
        );
        mvc.perform(post(ITINERARIES_URL)
                .header("Authorization", "Bearer " + userToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(dupeReq)))
            .andExpect(status().isBadRequest());
        assertEquals(beforeDupeCheck, jdbc.queryForObject("SELECT count(*) FROM itineraries", Integer.class));

        // 7. Kiểm tra quyền bảo mật: Anonymous bị 401, Admin bị 403 (không truy cập luồng của khách)
        mvc.perform(get(ITINERARIES_URL + "/" + itineraryId))
            .andExpect(status().isUnauthorized());

        mvc.perform(get(ITINERARIES_URL + "/" + itineraryId)
                .header("Authorization", "Bearer " + adminToken))
            .andExpect(status().isForbidden());

        var other = mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("email", "ai4-" + System.nanoTime() + "@example.test",
                "fullName", "Other fixture user", "password", "IsolatedOnly123!"))))
            .andExpect(status().isCreated()).andReturn();
        String otherToken = json.readTree(other.getResponse().getContentAsString()).path("token").asText();
        // EV1: a newly registered account must verify its email before itineraries (403 EMAIL_NOT_VERIFIED);
        // this check is about another owner, so the fixture account is marked verified first.
        mvc.perform(get(ITINERARIES_URL).header("Authorization", "Bearer " + otherToken))
            .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("EMAIL_NOT_VERIFIED"));
        String otherId = json.readTree(other.getResponse().getContentAsString()).path("user").path("id").asText();
        assertEquals(1, jdbc.update("update users set email_verified_at=CURRENT_TIMESTAMP(6) where id=?", otherId));
        mvc.perform(get(ITINERARIES_URL + "/" + itineraryId).header("Authorization", "Bearer " + otherToken))
            .andExpect(status().isNotFound());
        mvc.perform(get(ITINERARIES_URL).header("Authorization", "Bearer " + otherToken))
            .andExpect(jsonPath("$.length()").value(0));

        // Edit authoritative evidence without changing arrival/departure: old preview must still conflict.
        var locationResult = mvc.perform(get("/api/v1/admin/locations/" + locAId)
            .header("Authorization", "Bearer " + adminToken)).andExpect(status().isOk()).andReturn();
        var update = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(locationResult.getResponse().getContentAsString());
        update.put("expectedRevision", update.path("revision").asText());
        ((com.fasterxml.jackson.databind.node.ObjectNode) update.path("metadata").path("hoursEvidence"))
            .put("url", "https://example.com/updated-source");
        update.remove(List.of("id", "revision", "categoryName"));
        mvc.perform(put("/api/v1/admin/locations/" + locAId).header("Authorization", "Bearer " + adminToken)
            .contentType(MediaType.APPLICATION_JSON).content(update.toString())).andExpect(status().isOk());
        mvc.perform(post(ITINERARIES_URL).header("Authorization", "Bearer " + userToken)
            .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(saveReq)))
            .andExpect(status().isConflict());
        assertEquals(beforeItineraries + 1, jdbc.queryForObject("SELECT count(*) FROM itineraries", Integer.class));

        when(osrmRoutingClient.route(anyList(), any(AiRequestDeadline.class))).thenThrow(new IllegalStateException("Provider must not be used to read"));
        var offlineRead = mvc.perform(get(ITINERARIES_URL + "/" + itineraryId)
            .header("Authorization", "Bearer " + userToken)).andExpect(status().isOk()).andReturn();
        assertEquals(json.readTree(detailRes.getResponse().getContentAsString()),
            json.readTree(offlineRead.getResponse().getContentAsString()), "saved snapshot immutable after catalog edit/providers off");
    }

    /** P2-M2.1 (G7.1): OSRM is called with no transaction open, and a provider failure while saving writes nothing. */
    @Test
    void routeIsReverifiedOutsideAnyTransactionAndAProviderFailureLeavesTheDatabaseUnchanged() throws Exception {
        LocalDate date = LocalDate.now(java.time.ZoneId.of("Asia/Ho_Chi_Minh")).plusDays(4);
        var preview = mvc.perform(post(PREVIEW_URL).header("Authorization", "Bearer " + userToken)
            .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(new ItineraryPreviewRequest(date, "08:00", "17:00", locAId, null))))
            .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("VALIDATED")).andReturn();
        JsonNode previewNode = json.readTree(preview.getResponse().getContentAsString());
        String fp = previewNode.path("fingerprint").asText();
        List<String> order = ordered(previewNode);
        var transactionOpenDuringCall = new java.util.concurrent.CopyOnWriteArrayList<Boolean>();
        java.util.function.Supplier<List<Integer>> counts = () -> List.of("itineraries", "itinerary_days", "itinerary_items").stream()
            .map(table -> jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class)).toList();
        var save = new CreateItineraryRequest("Không giữ transaction khi gọi OSRM", fp, date, "08:00", "17:00", locAId, null,
            order);

        // The provider times out (the client reports a timeout as UNAVAILABLE) while the save re-verifies the route.
        when(osrmRoutingClient.route(anyList(), any(AiRequestDeadline.class))).thenAnswer(call -> {
            transactionOpenDuringCall.add(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());
            return new OsrmRoutingClient.Estimate(OsrmRoutingClient.Status.UNAVAILABLE, null, null, "OSM Test", List.of());
        });
        List<Integer> before = counts.get();
        mvc.perform(post(ITINERARIES_URL).header("Authorization", "Bearer " + userToken)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(save)))
            .andExpect(status().isConflict());
        assertEquals(before, counts.get(), "a provider failure while saving leaves no itinerary, day or item");
        assertFalse(transactionOpenDuringCall.isEmpty(), "the save re-verified the route");

        // The provider answers: the save succeeds, and still no transaction was open while OSRM was called.
        var leg = new OsrmRoutingClient.Leg(12000.0, 1080.0);
        when(osrmRoutingClient.route(anyList(), any(AiRequestDeadline.class))).thenAnswer(call -> {
            transactionOpenDuringCall.add(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());
            return new OsrmRoutingClient.Estimate(OsrmRoutingClient.Status.VERIFIED, 12000.0, 1080.0, "OSM Test", List.of(leg));
        });
        mvc.perform(post(ITINERARIES_URL).header("Authorization", "Bearer " + userToken)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(save)))
            .andExpect(status().isCreated());
        List<Integer> after = counts.get();
        assertEquals(List.of(before.get(0) + 1, before.get(1) + 1, before.get(2) + order.size()), after);
        assertTrue(transactionOpenDuringCall.size() >= 2);
        assertEquals(List.of(), transactionOpenDuringCall.stream().filter(open -> open).toList(),
            "no OSRM call happens inside a database transaction");
    }

    /**
     * P2-M2.2 (G7.2): an admin edit that lands while the save is re-verifying the route (after the catalog was read,
     * before the write transaction) is caught inside the write transaction: 409 and no itinerary, day or item.
     */
    @Test
    void aLocationEditedOrDeactivatedWhileSavingIsAConflictAndWritesNothing() throws Exception {
        LocalDate date = LocalDate.now(java.time.ZoneId.of("Asia/Ho_Chi_Minh")).plusDays(5);
        java.util.function.Supplier<List<Integer>> counts = () -> List.of("itineraries", "itinerary_days", "itinerary_items").stream()
            .map(table -> jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class)).toList();
        var leg = new OsrmRoutingClient.Leg(12000.0, 1080.0);
        var verified = new OsrmRoutingClient.Estimate(OsrmRoutingClient.Status.VERIFIED, 12000.0, 1080.0, "OSM Test", List.of(leg));
        String originalName = jdbc.queryForObject("SELECT name FROM locations WHERE id = ?", String.class, locBId);

        // 1. The admin renames stop B while the save is calling OSRM.
        String fp = previewFingerprint(date);
        var editOnce = new java.util.concurrent.atomic.AtomicBoolean(true);
        when(osrmRoutingClient.route(anyList(), any(AiRequestDeadline.class))).thenAnswer(call -> {
            if (editOnce.getAndSet(false)) {
                jdbc.update("UPDATE locations SET name = ? WHERE id = ?", originalName + " (đổi tên)", locBId);
            }
            return verified;
        });
        List<Integer> before = counts.get();
        mvc.perform(post(ITINERARIES_URL).header("Authorization", "Bearer " + userToken)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(saveRequest(fp, date))))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("vừa được cập nhật")));
        assertFalse(editOnce.get(), "the edit happened during the save");
        assertEquals(before, counts.get(), "an edit during the save leaves no itinerary, day or item");

        // 2. The admin deactivates stop B while the save is calling OSRM.
        fp = previewFingerprint(date);
        var deactivateOnce = new java.util.concurrent.atomic.AtomicBoolean(true);
        when(osrmRoutingClient.route(anyList(), any(AiRequestDeadline.class))).thenAnswer(call -> {
            if (deactivateOnce.getAndSet(false)) {
                jdbc.update("UPDATE locations SET status = 'INACTIVE' WHERE id = ?", locBId);
            }
            return verified;
        });
        mvc.perform(post(ITINERARIES_URL).header("Authorization", "Bearer " + userToken)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(saveRequest(fp, date))))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("ngừng hoạt động")));
        assertFalse(deactivateOnce.get());
        assertEquals(before, counts.get(), "a deactivation during the save leaves no itinerary, day or item");

        // 3. Regression: nothing changes during the save, so it is stored.
        jdbc.update("UPDATE locations SET status = 'ACTIVE' WHERE id = ?", locBId);
        fp = previewFingerprint(date);
        when(osrmRoutingClient.route(anyList(), any(AiRequestDeadline.class))).thenReturn(verified);
        mvc.perform(post(ITINERARIES_URL).header("Authorization", "Bearer " + userToken)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(saveRequest(fp, date))))
            .andExpect(status().isCreated());
        assertEquals(List.of(before.get(0) + 1, before.get(1) + 1, before.get(2) + lastPreviewOrder.size()), counts.get());
    }

    private String previewFingerprint(LocalDate date) throws Exception {
        var preview = mvc.perform(post(PREVIEW_URL).header("Authorization", "Bearer " + userToken)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(new ItineraryPreviewRequest(date, "08:00", "17:00", locAId, null))))
            .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("VALIDATED")).andReturn();
        JsonNode node = json.readTree(preview.getResponse().getContentAsString());
        lastPreviewOrder = ordered(node);
        return node.path("fingerprint").asText();
    }

    /** Order of the last {@link #previewFingerprint} call: a save must send what the preview showed. */
    private List<String> lastPreviewOrder;

    private CreateItineraryRequest saveRequest(String fingerprint, LocalDate date) {
        return new CreateItineraryRequest("Địa điểm đổi trong lúc lưu", fingerprint, date, "08:00", "17:00", locAId, null,
            lastPreviewOrder);
    }

    private static List<String> ordered(JsonNode preview) {
        var ids = new java.util.ArrayList<String>();
        preview.path("orderedLocationIds").forEach(n -> ids.add(n.asText()));
        assertTrue(ids.size() >= 2, "a validated preview has at least two stops");
        return List.copyOf(ids);
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named = "KDRIVE_TEST_DB_URL", matches = "jdbc:mysql:.*")
    void nativeMySqlRollbackAfterFirstItemInsert() throws Exception {
        LocalDate date = LocalDate.now(java.time.ZoneId.of("Asia/Ho_Chi_Minh")).plusDays(3);
        var preview = mvc.perform(post(PREVIEW_URL).header("Authorization", "Bearer " + userToken)
            .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(new ItineraryPreviewRequest(date, "08:00", "17:00", locAId, null))))
            .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("VALIDATED")).andReturn();
        JsonNode previewNode = json.readTree(preview.getResponse().getContentAsString());
        String fp = previewNode.path("fingerprint").asText();
        List<String> order = ordered(previewNode);
        List<Integer> before = List.of("itineraries", "itinerary_days", "itinerary_items").stream()
            .map(table -> jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class)).toList();
        jdbc.execute("CREATE TRIGGER ai4_fail_second_item BEFORE INSERT ON itinerary_items FOR EACH ROW BEGIN "
            + "IF NEW.sort_order=2 AND EXISTS(SELECT 1 FROM itinerary_items WHERE day_id=NEW.day_id AND sort_order=1) THEN "
            + "SIGNAL SQLSTATE '23000' SET MESSAGE_TEXT='AI4_AFTER_FIRST_ITEM'; END IF; END");
        try {
            mvc.perform(post(ITINERARIES_URL).header("Authorization", "Bearer " + userToken)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(new CreateItineraryRequest(
                    "Rollback fixture", fp, date, "08:00", "17:00", locAId, null, order))))
                .andExpect(status().isConflict());
            List<Integer> after = List.of("itineraries", "itinerary_days", "itinerary_items").stream()
                .map(table -> jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class)).toList();
            assertEquals(before, after, "rollback must retain no itinerary/day/first item");
        } finally {
            jdbc.execute("DROP TRIGGER ai4_fail_second_item");
        }
    }
}
