package com.carrental.modules.ai.chat;

import com.carrental.exception.DomainException;
import com.carrental.modules.ai.parser.CriteriaExtractionService;
import com.carrental.modules.ai.parser.CriteriaParser;
import com.carrental.modules.ai.parser.CriteriaResolver;
import com.carrental.modules.ai.recommendation.RecommendationModels;
import com.carrental.modules.ai.recommendation.RecommendationService;
import com.carrental.modules.booking.service.RentalBranchCatalog;
import com.carrental.modules.booking.service.RentalTerms;
import com.carrental.modules.booking.service.VehicleSearchService;
import com.carrental.security.Actor;
import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Vehicle search inside the chat. The model's criteria draft for the current message is re-checked against
 * the customer's own text (same rules as the criteria parser), merged with the criteria the client sends back
 * from earlier turns, and only then passed to the rule-based recommendation. Missing required information is
 * asked together with backend wording; prices and vehicles come only from backend facts. Nothing is
 * booked or stored.
 */
@Component
public class ChatVehicleSearch {
    public static final int MAX_CARDS = 3;
    static final List<String> REQUIRED = List.of("pickupDate", "returnDate", "pickupBranchId");
    private static final DateTimeFormatter VN_DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    /**
     * Criteria carried between turns by the client. Untrusted: every value is re-validated. {@code askedField} is
     * the required field the last backend question asked for (null when nothing was asked).
     */
    public record Session(String pickupDate, String returnDate, String pickupBranchId, String returnBranchId,
                          Integer passengers, Long budgetVndTotal, String transmission, String askedField, String budgetPeriod,
                          String vehicleModel,
                          @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                          List<String> qualityTags) {
        /** P8: {@code qualityTags} are the approved quality wishes read so far (ChatQualityWishes.TAGS), null when none. */
        public Session(String pickupDate, String returnDate, String pickupBranchId, String returnBranchId,
                       Integer passengers, Long budgetVndTotal, String transmission, String askedField, String budgetPeriod,
                       String vehicleModel) {
            this(pickupDate, returnDate, pickupBranchId, returnBranchId, passengers, budgetVndTotal, transmission, askedField,
                budgetPeriod, vehicleModel, null);
        }
        Session withQualityTags(List<String> tags) {
            return new Session(pickupDate, returnDate, pickupBranchId, returnBranchId, passengers, budgetVndTotal, transmission,
                askedField, budgetPeriod, vehicleModel, tags == null || tags.isEmpty() ? null : List.copyOf(tags));
        }
        /** RT-CHAT-MODEL-SEATS: {@code vehicleModel} is the model asked for, as the backend named it; re-read every turn. */
        public Session(String pickupDate, String returnDate, String pickupBranchId, String returnBranchId,
                       Integer passengers, Long budgetVndTotal, String transmission, String askedField, String budgetPeriod) {
            this(pickupDate, returnDate, pickupBranchId, returnBranchId, passengers, budgetVndTotal, transmission, askedField,
                budgetPeriod, null);
        }
        public Session(String pickupDate, String returnDate, String pickupBranchId, String returnBranchId,
                       Integer passengers, Long budgetVndTotal, String transmission, String askedField) {
            this(pickupDate, returnDate, pickupBranchId, returnBranchId, passengers, budgetVndTotal, transmission, askedField, null);
        }
        public Session(String pickupDate, String returnDate, String pickupBranchId, String returnBranchId,
                       Integer passengers, Long budgetVndTotal, String transmission) {
            this(pickupDate, returnDate, pickupBranchId, returnBranchId, passengers, budgetVndTotal, transmission, null);
        }

        boolean active() {
            return pickupDate != null || returnDate != null || pickupBranchId != null || returnBranchId != null
                || passengers != null || budgetVndTotal != null || vehicleModel != null;
        }
    }

    public record Card(String vehicleId, String vehicleName, int seats, String transmission, int rentalDays,
                       long rentalTotal, long oneWayFee, long total, List<String> reasonCodes,
                       Long dailyPrice, Long affordableDays) {
        public Card(String vehicleId, String vehicleName, int seats, String transmission, int rentalDays,
                    long rentalTotal, long oneWayFee, long total, List<String> reasonCodes) {
            this(vehicleId, vehicleName, seats, transmission, rentalDays, rentalTotal, oneWayFee, total, reasonCodes, null, null);
        }
    }

    public record Result(String intent, String reply, Session criteria, List<String> missing, List<Card> cards) {}

    private final RentalBranchCatalog branches;
    private final CriteriaResolver resolver;
    private final RecommendationService recommendations;
    private final Clock clock;
    /** RT-CHAT-MODEL-SEATS: the active catalog, read for model names; never the search itself. */
    private final java.util.function.Supplier<List<RecommendationService.CatalogModel>> models;

    public ChatVehicleSearch(RentalBranchCatalog branches, RecommendationService recommendations) {
        this(branches, recommendations, Clock.systemUTC());
    }

    /** TS1-CHATDATE: today on the Vietnam calendar, the day "hôm nay" and "ngày mai" are read from. */
    public LocalDate today() { return LocalDate.now(clock.withZone(RentalTerms.VIETNAM)); }
    /** C-ITIN-CHAT: the Vietnam wall-clock time, for a same-day sightseeing window. */
    public java.time.LocalTime timeNow() { return java.time.LocalTime.now(clock.withZone(RentalTerms.VIETNAM)); }

    /** Without a catalog no model of KDrive is recognised; models outside it still are (tests of other routes). */
    public ChatVehicleSearch(RentalBranchCatalog branches, RecommendationService recommendations, Clock clock) {
        this(branches, recommendations, clock, List::of);
    }

    @Autowired
    public ChatVehicleSearch(RentalBranchCatalog branches, RecommendationService recommendations, Clock clock,
                             VehicleSearchService vehicles) {
        this(branches, recommendations, clock, () -> RecommendationService.catalogModels(vehicles.activeCatalog()));
    }

    ChatVehicleSearch(RentalBranchCatalog branches, RecommendationService recommendations, Clock clock,
                      java.util.function.Supplier<List<RecommendationService.CatalogModel>> models) {
        this.branches = branches;
        this.resolver = new CriteriaResolver(branches);
        this.recommendations = recommendations;
        this.clock = clock;
        this.models = models;
    }

    /** R7: the ACTIVE branches, read once per chat request and passed to every step below. */
    public List<RentalBranchCatalog.Item> activeBranches() { return branches.active(); }

    /** Branch names the message mentions and the gearbox it states: all the model may fill in. */
    public ChatContract.SearchHints hints(String message, List<RentalBranchCatalog.Item> active) {
        return new ChatContract.SearchHints(resolver.mentioned(message, active).names(), CriteriaResolver.statedTransmission(message));
    }

    /**
     * R3 (REVIEW #5): the model may only start or continue a vehicle search when the customer asks for one, states
     * at least one criterion the backend can read itself, or a search is already under way.
     */
    public boolean searchRequested(String message, Session session, List<RentalBranchCatalog.Item> active) {
        // CHAT-ROUTING K4: a yes/no question about a service (L5) or stopping the search (L7) is never a search turn,
        // whatever date it carries or search is under way.
        // L10: nor is a question about the weather ("Thời tiết Đà Nẵng ngày 25/12/2026 thế nào?").
        // RT-CHAT-PURPOSE: nor is a question about parking one's own car ("có chỗ gửi ô tô riêng ở chi nhánh
        // Hà Nội không?"), even when the model labels it a search and it names a branch.
        // RT-CHAT-MODEL-SEATS: "Có Xpander không?" reads like a yes/no service question but asks for the car.
        if (asksForModelOrGroup(message)) return true;
        if (CriteriaResolver.asksAboutService(message) || CriteriaResolver.stopsSearch(message)
            || CriteriaResolver.offTopic(message) || CriteriaResolver.aboutParkingOwnCar(message)) return false;
        return CriteriaResolver.asksForVehicles(message) || resolver.statesCriterion(message, active) || budgetOnly(message)
            || (session != null && sanitize(session, ids(active)).active());
    }

    /**
     * P4-M4.4-F3: the backend itself reads a vehicle search in the message (an explicit request, or "xe" with a date,
     * branch, party size or budget), whatever label the model gave it.
     */
    public boolean plainSearchRequest(String message, List<RentalBranchCatalog.Item> active) {
        // ACC-ALL A2: "Có cho thuê xe theo giờ không?" names no criterion; the model's answer to it stands.
        return budgetOnly(message) || asksForModelOrGroup(message)
            || (CriteriaResolver.asksForVehicles(message) || CriteriaResolver.wantsVehicle(message)
                || CriteriaResolver.asksWhichVehicles(message)) // N5: "Có xe nào đi 2 người cuối tuần sau không?"
            && (resolver.statesCriterion(message, active) || CriteriaResolver.chatBudget(message) != null);
    }

    /**
     * RT-CHAT-MODEL-SEATS: "Có Xpander không?", "thuê xe Kia Morning", or a vehicle request for a group too large for
     * one car ("thuê xe cho 12 người") is a search, not a question the knowledge base answers with "no information".
     * "Xpander có ghế trẻ em không?" names a model without asking for it and stays a question.
     */
    boolean asksForModelOrGroup(String message) {
        if (CriteriaResolver.stopsSearch(message) || CriteriaResolver.offTopic(message)
            || CriteriaResolver.aboutParkingOwnCar(message)) return false;
        boolean wants = CriteriaResolver.asksForVehicles(message) || CriteriaResolver.wantsVehicle(message)
            || CriteriaResolver.asksWhichVehicles(message);
        var model = ChatVehicleModels.asked(message, models.get());
        if (model != null && (wants || ChatVehicleModels.requested(message, model))) return true;
        return wants && CriteriaResolver.statedLargeGroup(message) != null;
    }

    private static boolean budgetOnly(String message) {
        return CriteriaResolver.chatBudget(message) != null && ChatService.fold(message).matches(
            "(?:(?:(?:toi|minh|em) co|(?:tong )?ngan sach(?: la)?)\\s+)?(?:[0-9]{1,3}\\s*tr[0-9]{1,3}|[0-9]+(?:[.,][0-9]+)?\\s*"
                + "(?:trieu|nghin|dong|vnd|k|tr))(?:\\s*(?:moi ngay|mot ngay|/\\s*ngay))?");
    }

    /** Model-failure draft: only explicit text; a lone branch is pickup unless the message speaks of return. */
    public ChatContract.Criteria ruleDraft(String message, List<RentalBranchCatalog.Item> active) {
        var names = resolver.mentioned(message, active).names();
        String pickup = names.size() == 1 && !CriteriaResolver.speaksOfReturn(message) ? names.get(0) : null;
        return withTextDates(new ChatContract.Criteria(null, null, pickup, null,
            CriteriaResolver.statedPassengers(message, false), CriteriaResolver.chatBudget(message),
            CriteriaResolver.statedTransmission(message), List.of()), message);
    }

    /** P4-M4.4-F3: the model's criteria, with the full dates written in the message when the model gave none. */
    public static ChatContract.Criteria withTextDates(ChatContract.Criteria drafted, String message) {
        var c = drafted == null ? new ChatContract.Criteria(null, null, null, null, null, null, null, List.of()) : drafted;
        var dates = CriteriaResolver.fullDates(message);
        if (dates.size() == 1 && !dates.get(0).equals(c.pickupDate()) && CriteriaResolver.speaksOfPickup(message)
            && !CriteriaResolver.speaksOfReturn(message)) {
            // FT1: one written day said for the pickup ("nhận ở Đà Nẵng ngày 01/03/2027") is the pickup day, whatever
            // the model made of it; a return day the text does not write is dropped later anyway.
            return new ChatContract.Criteria(dates.get(0), null, c.pickupBranchName(), c.returnBranchName(),
                c.passengers(), c.budgetVndTotal(), c.transmission(), List.of(), c.quality());
        }
        if (dates.size() == 2 && dates.get(0).compareTo(dates.get(1)) < 0 && misplaced(c, dates.get(0), dates.get(1))) {
            // P4-DAY-RANGE: two written days in order ("từ 10 đến 14/01/2027") are the pickup and the return; a model
            // that took the second as the pickup or the first as the return is corrected by the text.
            return new ChatContract.Criteria(dates.get(0), dates.get(1), c.pickupBranchName(), c.returnBranchName(),
                c.passengers(), c.budgetVndTotal(), c.transmission(), List.of(), c.quality());
        }
        if (c.pickupDate() != null || c.returnDate() != null) {
            // N2: the smaller model reads 06/12/2026 as 2026-06-12; two written days replace days that are not written.
            if (dates.size() != 2 || dates.contains(c.pickupDate()) || dates.contains(c.returnDate())
                || dates.get(0).compareTo(dates.get(1)) >= 0) return c;
        }
        if (dates.isEmpty() || dates.size() > 2) return c;
        return new ChatContract.Criteria(dates.get(0), dates.size() == 2 ? dates.get(1) : null, c.pickupBranchName(),
            c.returnBranchName(), c.passengers(), c.budgetVndTotal(), c.transmission(), List.of(), c.quality());
    }

    private static boolean misplaced(ChatContract.Criteria c, String first, String second) {
        String pickup = c.pickupDate(), ret = c.returnDate();
        return second.equals(pickup) || first.equals(ret); // a model that kept one day in place is left as it is (N2)
    }

    /**
     * K3 (Q4): the criteria the client sent, re-checked, to return with a reply that is not part of the search (an
     * answer, a refusal, a question back), so the search goes on afterwards. Null when nothing usable is left.
     */
    public Session kept(Session session, List<RentalBranchCatalog.Item> active) {
        if (session == null) return null;
        var s = withReadModel(sanitize(session, ids(active)));
        return s.active() ? s : null;
    }

    /**
     * K3 (L4): the search is under way only because of the earlier criteria, and this message is a question that
     * neither asks for a vehicle nor states a criterion ("cọc giữ chỗ tính thế nào?"); it is not a search turn.
     */
    public boolean questionDuringSearch(String message, List<RentalBranchCatalog.Item> active) {
        return CriteriaResolver.asksAQuestion(message) && !CriteriaResolver.asksForVehicles(message)
            && !CriteriaResolver.wantsVehicle(message) && !resolver.statesCriterion(message, active);
    }

    /** CHAT-ROUTING K4-L7: the reply that ends a search; the empty criteria tell the client to drop its own. */
    static final Session STOPPED = new Session(null, null, null, null, null, null, null, null);
    static final String STOPPED_REPLY = "Mình đã dừng tìm xe và bỏ các tiêu chí đã ghi. Khi cần, bạn cứ nhắn ngày, "
        + "chi nhánh và số người để tìm lại; nếu muốn hỏi thể lệ, bạn gửi câu hỏi nhé.";
    static final String STOPPED_REPLY_WITH_OPTIONS = "Mình đã dừng tìm xe và bỏ các tiêu chí đã ghi. Khi cần, bạn cứ nhắn "
        + "ngày, chi nhánh và số người để tìm lại; nếu muốn hỏi thể lệ, bạn chọn một mục dưới đây hoặc gửi câu hỏi nhé.";

    /** "Xe tôi đặt hôm qua…": a question about the customer's own booking, which the assistant cannot read. */
    public boolean asksAboutOwnBooking(String message) { return CriteriaResolver.asksAboutOwnBooking(message); }

    /** FT1: the message asks whether a one-way route is allowed (see CriteriaResolver#asksAboutRoute). */
    public boolean asksAboutRoute(String message, List<RentalBranchCatalog.Item> active) {
        return resolver.asksAboutRoute(message, active);
    }

    /**
     * D2 (REVIEW #8): when the backend asked for one field and the message answers it in a way the backend reads
     * itself (a full date, a branch name, "4 người", "3 triệu"), the criteria for this turn without any model call.
     * Null when the message does not answer the asked field that way.
     */
    public ChatContract.Criteria answerToAskedField(String message, Session session, List<RentalBranchCatalog.Item> active) {
        if (session == null) return null;
        var base = sanitize(session, ids(active));
        String asked = base.askedField();
        if (asked == null) return null;
        // CHAT-ROUTING L10 (Q8): only a plain answer skips the model; a question, a negation or another topic with a
        // date ("Thời tiết Đà Nẵng ngày 25/12/2026 thế nào?") goes to the model like any message.
        if (!CriteriaResolver.plainAnswer(message)) return null;
        var dates = CriteriaResolver.fullDates(message);
        // L10: one date the message ties to the other day ("khởi hành 29/11/2026" while the return day is asked).
        if (dates.size() == 1 && ("returnDate".equals(asked) && CriteriaResolver.mentionsPickup(message)
                || "pickupDate".equals(asked) && CriteriaResolver.mentionsReturn(message))) return null;
        String start = null, end = null;
        if (dates.size() >= 2) { start = dates.get(0); end = dates.get(1); }
        else if (dates.size() == 1) {
            if ("returnDate".equals(asked)) end = dates.get(0);
            else if ("pickupDate".equals(asked)) start = dates.get(0);
        }
        var names = resolver.mentioned(message, active).names();
        String pickupName = null, returnName = null;
        if (names.size() == 1) {
            // N5: "Trả ngày 14/05/2027 ở chi nhánh Đà Nẵng" while the return day is asked also gives the return branch;
            // a branch said for one end only belongs to that end; with neither end named it answers the field asked, and
            // with both ends named it is not guessed (the message goes to the model).
            boolean p = CriteriaResolver.speaksOfPickup(message), r = CriteriaResolver.speaksOfReturn(message);
            if (p && !r || !p && !r && "pickupBranchId".equals(asked)) pickupName = names.get(0);
            if (r && !p || !p && !r && "returnBranchId".equals(asked)) returnName = names.get(0);
        }
        var drafted = new ChatContract.Criteria(start, end, pickupName, returnName,
            CriteriaResolver.statedPassengersOrSeats(message, "passengers".equals(asked)),
            CriteriaResolver.chatBudget(message), null, List.of());
        var draft = resolve(message, drafted, base, active);
        boolean answered = switch (asked) {
            case "pickupDate" -> draft.pickupDate() != null;
            case "returnDate" -> draft.returnDate() != null;
            case "pickupBranchId" -> draft.pickupBranchId() != null;
            case "returnBranchId" -> draft.returnBranchId() != null;
            case "passengers" -> draft.passengers() != null;
            default -> draft.budgetVndTotal() != null;
        };
        return answered ? drafted : null;
    }

    /**
     * CHAT-ROUTING L13: inside a search, a message that only revises the trip ("Đổi ngày nhận sang 02/12/2026 nhé")
     * gives these criteria, read from the text alone, so the search goes on when the model refused it. Null when there
     * is no search under way, the message is not a plain revision (a question, a negation, another topic, a stop) or
     * it states nothing the backend can place: a single day or branch with no pickup or return word is not guessed.
     */
    public ChatContract.Criteria revisionInSearch(String message, Session session, List<RentalBranchCatalog.Item> active) {
        if (session == null) return null;
        var base = sanitize(session, ids(active));
        if (!base.active() || !CriteriaResolver.plainAnswer(message) || CriteriaResolver.stopsSearch(message)) return null;
        boolean pickup = CriteriaResolver.speaksOfPickup(message), back = CriteriaResolver.speaksOfReturn(message);
        var dates = CriteriaResolver.fullDates(message);
        String start = null, end = null;
        if (dates.size() == 2) { start = dates.get(0); end = dates.get(1); }
        else if (dates.size() == 1 && pickup != back) {
            if (pickup) start = dates.get(0);
            else end = dates.get(0);
        }
        var names = resolver.mentioned(message, active).names();
        String pickupName = null, returnName = null;
        if (names.size() == 1) {
            if (pickup) pickupName = names.get(0);
            if (back) returnName = names.get(0);
        }
        var drafted = new ChatContract.Criteria(start, end, pickupName, returnName,
            CriteriaResolver.statedPassengers(message, false), CriteriaResolver.chatBudget(message), null, List.of());
        var d = resolve(message, drafted, base, active);
        boolean placed = d.pickupDate() != null || d.returnDate() != null || d.pickupBranchId() != null
            || d.returnBranchId() != null || d.passengers() != null || d.budgetVndTotal() != null;
        return placed ? drafted : null;
    }

    private static List<String> ids(List<RentalBranchCatalog.Item> active) {
        return active.stream().map(RentalBranchCatalog.Item::id).toList();
    }

    /** This turn's values that the customer's own text supports (dates and branches as the parser checks them). */
    private CriteriaExtractionService.Draft resolve(String message, ChatContract.Criteria c, Session base,
                                                     List<RentalBranchCatalog.Item> active) {
        var extraction = new CriteriaParser.Extraction("NEEDS_CLARIFICATION", c.pickupDate(), c.returnDate(),
            c.pickupBranchName(), c.returnBranchName(), c.passengers(), c.budgetVndTotal(), c.transmission(),
            c.unresolvedFields(), List.of());
        var r = resolver.resolve(message, extraction, resolver.mentioned(message, active)).draft();
        String asked = base == null ? null : base.askedField();
        // D8 (REVIEW #6): party size and budget only when the text states them; a model guess is asked again.
        // One plain amount counts as a trip budget; explicit daily wording is kept separately in the session.
        return new CriteriaExtractionService.Draft(r.pickupDate(), r.returnDate(), r.pickupBranchId(), r.returnBranchId(),
            CriteriaResolver.statedPassengersOrSeats(message, "passengers".equals(asked)),
            CriteriaResolver.chatBudget(message), r.transmission());
    }

    /** The session with its model re-read as a message; a value that names no model is dropped, never repeated. */
    private Session withReadModel(Session s) {
        if (s.vehicleModel() == null) return s;
        var read = ChatVehicleModels.asked(s.vehicleModel(), models.get());
        String model = read == null ? null : read.display();
        return new Session(s.pickupDate(), s.returnDate(), s.pickupBranchId(), s.returnBranchId(), s.passengers(),
            s.budgetVndTotal(), s.transmission(), s.askedField(), s.budgetPeriod(), model, s.qualityTags());
    }

    /**
     * P8: the approved amenity names Admin has created; null when the catalog cannot be read here (unit tests), and
     * then every approved tag is taken as available.
     */
    @Autowired(required = false) private com.carrental.modules.vehicle.service.VehicleCatalogService amenityCatalog;
    void amenityCatalog(com.carrental.modules.vehicle.service.VehicleCatalogService catalog) { this.amenityCatalog = catalog; }

    /**
     * P8: quality wishes ride along with the search: the approved tags read so far are kept in the session and put the
     * cars carrying them first; nothing is hidden for lacking a tag. The reply says what was and was not sorted by.
     */
    public Result run(Actor actor, String message, ChatContract.Criteria drafted, Session session,
                      List<RentalBranchCatalog.Item> active) {
        // P8-MODEL: the model's reading of this message, checked in ChatContract, with the rules for what it left out.
        var wishes = ChatQualityWishes.combine(ChatQualityWishes.read(message), drafted == null ? null : drafted.quality());
        var tags = ChatQualityWishes.merged(sanitize(session, ids(active)).qualityTags(), wishes.tags(), wishes.declined());
        var known = knownTags(tags);
        var r = search(actor, message, drafted, session, active, known);
        var criteria = r.criteria() == null ? null : r.criteria().withQualityTags(tags);
        String note = qualityNote(r, tags, known, wishes);
        var dropped = wishes.declined().stream().filter(d -> sanitize(session, ids(active)).qualityTags() != null
            && sanitize(session, ids(active)).qualityTags().contains(d)).toList();
        if (!dropped.isEmpty()) note = ("Mình đã bỏ ưu tiên " + quoted(dropped) + ". " + note).strip();
        return new Result(r.intent(), note.isEmpty() ? r.reply() : r.reply() + " " + note, criteria, r.missing(), r.cards());
    }

    private List<String> knownTags(List<String> tags) {
        if (tags.isEmpty() || amenityCatalog == null) return tags;
        var names = amenityCatalog.publicCatalog().amenities().stream().map(a -> a.name()).toList();
        return tags.stream().filter(names::contains).toList();
    }

    static String qualityNote(Result r, List<String> tags, List<String> known, ChatQualityWishes.Read wishes) {
        var parts = new ArrayList<String>();
        boolean searched = "SEARCH_VEHICLES".equals(r.intent()) && !r.cards().isEmpty()
            && r.cards().stream().noneMatch(c -> c.reasonCodes().contains("CATALOG_PRICE"));
        if (!known.isEmpty() && (searched || wishes.any())) {
            String names = quoted(known);
            if (!searched) parts.add("Mình ghi nhận mong muốn " + names + "; khi tìm theo lịch, xe có nhãn này được xếp trước.");
            else if (r.cards().stream().anyMatch(c -> c.reasonCodes().stream().anyMatch(code -> code.startsWith(QUALITY_CODE))))
                parts.add("Xe có nhãn " + names + " được xếp trước; xe chưa có nhãn vẫn hiện để bạn so sánh.");
            else parts.add("Chưa xe nào trong kết quả có nhãn " + names + "; mình vẫn hiện các xe hợp lịch.");
        }
        var missingTags = tags.stream().filter(t -> !known.contains(t)).toList();
        if (!missingTags.isEmpty() && (searched || wishes.any()))
            parts.add("Hệ thống chưa có dữ liệu nhãn " + quoted(missingTags) + " nên chưa ưu tiên được theo ý này.");
        if (!wishes.unsupported().isEmpty())
            parts.add("Mình chưa lọc được theo: " + String.join("; ", wishes.unsupported()) + ".");
        return String.join(" ", parts);
    }

    /** P8: the reason code of a car carrying a wished tag, followed by the tag name. */
    static final String QUALITY_CODE = "QUALITY_MATCH:";

    private static String quoted(List<String> names) {
        return String.join(", ", names.stream().map(n -> "\"" + n + "\"").toList());
    }

    private Result search(Actor actor, String message, ChatContract.Criteria drafted, Session session,
                          List<RentalBranchCatalog.Item> active, List<String> qualityTags) {
        var base = withReadModel(sanitize(session, ids(active)));
        var c = drafted == null ? new ChatContract.Criteria(null, null, null, null, null, null, null, List.of()) : drafted;
        var resolved = resolve(message, c, base, active);
        // RT-CHAT-MODEL-SEATS: the model asked for this turn, else the one asked earlier (re-read, never trusted as sent).
        var catalog = models.get();
        var askedNow = ChatVehicleModels.asked(message, catalog);
        var model = askedNow != null ? askedNow
            : ChatVehicleModels.anyModel(message) ? null : ChatVehicleModels.asked(base.vehicleModel(), catalog);
        // CHAT-ROUTING L12: the model leaving a field undecided clears an earlier value only when the customer's text
        // speaks of that field this turn; "Mình đổi ngày nhận sang 28/11/2026 nhé" keeps the party size already given.
        boolean named = !resolver.mentioned(message, active).names().isEmpty();
        var undecided = c.unresolvedFields().stream()
            .filter(f -> CriteriaResolver.touches(message, f, named)).toList();

        String pickupDate = pick(resolved.pickupDate(), base.pickupDate(), undecided.contains("pickupDate"));
        String returnDate = pick(resolved.returnDate(), base.returnDate(), undecided.contains("returnDate"));
        String pickupBranch = pick(resolved.pickupBranchId(), base.pickupBranchId(), undecided.contains("pickupBranchName"));
        String returnBranch = pick(resolved.returnBranchId(), base.returnBranchId(), undecided.contains("returnBranchName"));
        // L15: "thuê xe ở đà nẵng ngày 22/12/2026" names one branch with no end; the model may leave both ends empty.
        // With no branch yet in the search, the backend takes it as pickup; return defaults there below.
        if (pickupBranch == null && returnBranch == null && base.pickupBranchId() == null && base.returnBranchId() == null)
            // P8: wish phrases ("chạy êm không xóc") are not a negation of the place.
            pickupBranch = resolver.barePlace(ChatQualityWishes.withoutWishes(message), active);
        Integer passengers = pick(resolved.passengers(), base.passengers(), undecided.contains("passengers"));
        Long budget = pick(resolved.budgetVndTotal(), base.budgetVndTotal(), undecided.contains("budgetVndTotal"));
        // REVIEW #7: "loại số nào cũng được" drops an earlier preference; not mentioning the gearbox keeps it.
        String transmission = switch (CriteriaResolver.transmissionChange(message)) {
            case "AUTO" -> "AUTO";
            case "MANUAL" -> "MANUAL";
            case "CLEAR" -> null;
            default -> base.transmission();
        };
        // P4-M4.4: a pickup day before today (Vietnam) is refused at once, not after every other question is answered.
        LocalDate today = LocalDate.now(clock.withZone(RentalTerms.VIETNAM));
        String pastPickup = null;
        // P4-M4.4-F3: the model may leave out a past day the customer wrote; the backend reads it from the text.
        var written = CriteriaResolver.fullDates(message);
        if (pickupDate == null && !written.isEmpty() && LocalDate.parse(written.get(0)).isBefore(today))
            pastPickup = written.get(0);
        if (pickupDate != null && LocalDate.parse(pickupDate).isBefore(today)) {
            pastPickup = pickupDate;
            pickupDate = null;
            if (returnDate != null && !LocalDate.parse(returnDate).isAfter(today)) returnDate = null;
        }
        if (pickupDate != null && returnDate != null && !LocalDate.parse(returnDate).isAfter(LocalDate.parse(pickupDate)))
            returnDate = null;
        if (returnBranch == null) returnBranch = pickupBranch;
        String budgetPeriod = budget == null ? null : resolved.budgetVndTotal() != null
            ? (CriteriaResolver.chatDailyBudget(message) ? "DAILY" : "TOTAL") : base.budgetPeriod();
        String modelName = model == null ? null : model.display();
        var merged = new Session(pickupDate, returnDate, pickupBranch, returnBranch, passengers, budget, transmission, null,
            budgetPeriod, modelName);
        // A party larger than one search may hold ("nhóm 12 người") is read for this turn only, to count the cars it takes.
        Integer large = passengers == null ? CriteriaResolver.statedLargeGroup(message) : null;
        int party = passengers != null ? passengers : large != null ? large : 0;

        var missing = new ArrayList<String>();
        if (pickupDate == null) missing.add("pickupDate");
        if (returnDate == null) missing.add("returnDate");
        if (pickupBranch == null) missing.add("pickupBranchId");
        if (!missing.isEmpty()) {
            var asking = new Session(pickupDate, returnDate, pickupBranch, returnBranch, passengers, budget, transmission,
                missing.get(0), budgetPeriod, modelName);
            String ask = question(missing, active);
            String problem = missing.get(0).endsWith("Date") ? dateProblem(message, today) : null;
            if (problem == null && pastPickup == null) ask = catalogLead(model, party, passengers, catalog) + ask;
            if (problem != null) ask = problem + ask;
            else if (pastPickup != null)
                ask = "Ngày nhận " + LocalDate.parse(pastPickup).format(VN_DATE) + " đã qua; ngày nhận xe phải từ hôm nay ("
                    + today.format(VN_DATE) + ") trở đi. " + ask;
            if (budget != null && problem == null && pastPickup == null) {
                try {
                    var prices = recommendations.chatCatalog(actor, budget, "DAILY".equals(budgetPeriod), passengers,
                        pickupBranch);
                    var cards = prices.stream().map(v -> new Card(v.vehicleId(), v.vehicleName(), v.seats(), v.transmission(),
                        1, v.dailyPrice(), 0, v.dailyPrice(), List.of("CATALOG_PRICE"), v.dailyPrice(), v.affordableDays())).toList();
                    // DEMO-W5: the cards are the cars now at the pickup branch, and the reply names that branch.
                    String branchId = pickupBranch;
                    String at = branchId == null ? "" : active.stream().filter(b -> b.id().equals(branchId))
                        .map(b -> " đang ở " + b.name()).findFirst().orElse("");
                    String intro = cards.isEmpty() ? "Chưa có mẫu xe đang hoạt động" + at + " đủ chỗ với giá/ngày trong ngân sách này. "
                        : "Giá tham khảo của các mẫu xe đang hoạt động" + at + "; " + ("DAILY".equals(budgetPeriod)
                            ? "lọc theo ngân sách mỗi ngày. " : "số ngày ước tính làm tròn xuống, chỉ tính tiền thuê. ");
                    return new Result("SEARCH_VEHICLES", intro + "Chưa kiểm tra lịch trống, chưa gồm phí tuyến. " + ask,
                        asking, List.copyOf(missing), cards);
                } catch (DomainException e) {
                    if (e.status.value() != 503) throw e;
                    ask = "Tìm xe trong trò chuyện hiện chưa được bật. Bạn dùng trang Tìm xe nhé. " + ask;
                }
            }
            var modelCards = problem == null && pastPickup == null ? modelCards(model, passengers, catalog) : List.<Card>of();
            if (pickupDate != null && problem == null && pastPickup == null && modelCards.isEmpty()) {
                var day = dayAvailability(actor, LocalDate.parse(pickupDate), returnDate == null ? null : LocalDate.parse(returnDate),
                    pickupBranch, passengers, transmission, active);
                if (day != null) return new Result("ASK_MISSING", day.text() + ask, asking, List.copyOf(missing), day.cards());
            }
            return new Result("ASK_MISSING", ask, asking, List.copyOf(missing), modelCards);
        }

        var request = new RecommendationModels.Request("chat-" + UUID.randomUUID(), new RecommendationModels.Criteria(
            LocalDate.parse(pickupDate), LocalDate.parse(returnDate), pickupBranch, returnBranch, passengers, budget,
            new RecommendationModels.Preferences(transmission, List.of())));
        RecommendationModels.Response found;
        try {
            // P8: with no quality wish the search is exactly the one before P8.
            String preferred = model != null && model.inCatalog() ? model.catalogName() : null;
            found = !qualityTags.isEmpty()
                ? recommendations.recommendChat(actor, request, "DAILY".equals(budgetPeriod), preferred, qualityTags)
                : preferred != null
                ? recommendations.recommendChat(actor, request, "DAILY".equals(budgetPeriod), preferred)
                : recommendations.recommendChat(actor, request, "DAILY".equals(budgetPeriod));
        } catch (DomainException e) {
            if (e.status.value() == 400)
                return new Result("ASK_MISSING", e.getMessage() + " Bạn kiểm tra lại ngày nhận, ngày trả và chi nhánh giúp mình nhé.",
                    merged, List.of(), List.of());
            if (e.status.value() == 503)
                return new Result("SEARCH_VEHICLES", "Tìm xe trong trò chuyện hiện chưa được bật. Bạn dùng trang Tìm xe nhé.",
                    merged, List.of(), List.of());
            throw e;
        }
        boolean daily = "DAILY".equals(budgetPeriod);
        boolean noCarFits = !"OK".equals(found.status()) || found.results().isEmpty()
            || party > 0 && found.results().stream().noneMatch(i -> i.seats() >= party);
        if (noCarFits && party > 0) {
            var group = group(actor, request, party, budget, daily, transmission);
            if (group != null) return new Result("SEARCH_VEHICLES", outsideLead(model) + group.text(), merged, List.of(), group.cards());
        }
        if (!"OK".equals(found.status()) || found.results().isEmpty())
            return new Result("SEARCH_VEHICLES", outsideLead(model) + String.join(" ", found.warnings()), merged, List.of(), List.of());
        var results = ordered(found.results(), model, catalog);
        var cards = results.stream().limit(MAX_CARDS).map(i -> new Card(i.vehicleId(), i.vehicleName(), i.seats(),
            i.transmission(), i.rentalDays(), i.rentalTotal(), i.oneWayFee(), i.total(), matchCodes(i, model))).toList();
        String reply = resultLead(model, cards) + "Mình tìm được " + cards.size() + " xe phù hợp cho chuyến từ "
            + LocalDate.parse(pickupDate).format(VN_DATE)
            + " đến " + LocalDate.parse(returnDate).format(VN_DATE) + " (" + cards.get(0).rentalDays() + " ngày). "
            + "Tổng tiền đã gồm phí tuyến; kết quả chưa giữ chỗ, giá và lịch được kiểm tra lại khi bạn đặt.";
        return new Result("SEARCH_VEHICLES", reply, merged, List.of(), cards);
    }

    /** One rule of the rental: each account holds one active booking at a time, so a group books one car per person. */
    static final String ONE_CAR_PER_ACCOUNT = " Mỗi xe do một người trong nhóm tự đặt bằng tài khoản và giấy phép lái xe "
        + "của mình, vì mỗi tài khoản chỉ đặt được một xe trong cùng thời gian; tiền thuê tính riêng cho từng xe.";

    private record Group(String text, List<Card> cards) {}

    /**
     * RT-CHAT-DAY-FREE (owner 04/12/2026): with only the pickup day known, the cars free that day are shown at once, at
     * every active branch (or the pickup branch when given), for a one-day rental returned to the same branch. The whole
     * trip is still checked once the return day and pickup branch are known. Null when the search cannot run or finds none.
     * C-CHAT-TRIP-ENDS (owner 15/12/2026): with the return day already known (checked after the pickup day), the cars are
     * those free for the whole span, still assumed returned to the branch they leave from, and the reply says so; that
     * assumption is never put in the session. With no pickup branch the reply gives the count at each branch and shows no
     * car card, so a card never leads the customer to a car at a branch they did not choose.
     */
    private Group dayAvailability(Actor actor, LocalDate day, LocalDate returnDay, String pickupBranch, Integer passengers,
                                  String transmission, List<RentalBranchCatalog.Item> active) {
        LocalDate until = returnDay == null ? day.plusDays(1) : returnDay;
        var counts = new LinkedHashMap<String, Integer>();
        var found = new ArrayList<RecommendationModels.Item>();
        try {
            for (var branch : active) {
                if (pickupBranch != null && !pickupBranch.equals(branch.id())) continue;
                var request = new RecommendationModels.Request("chat-day-" + UUID.randomUUID(), new RecommendationModels.Criteria(
                    day, until, branch.id(), branch.id(), passengers, null,
                    new RecommendationModels.Preferences(transmission, List.of())));
                var free = recommendations.chatAvailable(actor, request);
                if (!free.isEmpty()) counts.put(branch.name(), free.size());
                found.addAll(free);
            }
        } catch (DomainException e) {
            return null;
        }
        String date = day.format(VN_DATE);
        // Nothing free is not announced here: the full search with the return day and branch gives the reason.
        if (found.isEmpty()) return null;
        String party = passengers == null ? "" : " đủ chỗ cho " + passengers + " người";
        String where = String.join(", ", counts.entrySet().stream().map(e -> e.getKey() + " " + e.getValue() + " xe").toList());
        String text = returnDay == null
            ? "Ngày " + date + " còn " + found.size() + " xe trống" + party + " (tính thuê 1 ngày, nhận và trả cùng chi nhánh): "
                + where + ". Giá và lịch cho cả chuyến được kiểm lại khi có ngày trả và chi nhánh nhận. "
            : "Từ " + date + " đến " + returnDay.format(VN_DATE) + " (" + java.time.temporal.ChronoUnit.DAYS.between(day, returnDay)
                + " ngày) còn " + found.size() + " xe trống cả chuyến" + party + " nếu nhận và trả cùng một chi nhánh: " + where
                + ". Giá, lịch và phí tuyến được kiểm lại khi có chi nhánh nhận và chi nhánh trả. ";
        if (pickupBranch == null) return new Group(text, List.of());
        var cards = found.stream().sorted(Comparator.comparingLong(RecommendationModels.Item::rentalTotal)
                .thenComparing(RecommendationModels.Item::vehicleId)).limit(MAX_CARDS)
            .map(i -> new Card(i.vehicleId(), i.vehicleName(), i.seats(), i.transmission(), i.rentalDays(), i.rentalTotal(),
                i.oneWayFee(), i.total(), List.of("DAY_AVAILABLE"))).toList();
        return new Group(text, cards);
    }

    /**
     * RT-CHAT-MODEL-SEATS (B, owner 04/12/2026): no free car seats the whole party. The largest free cars are taken until
     * the group fits, and the reply says how many cars of that size the group can rent; nothing is booked. Null when no car
     * is free for the trip (the search's own reason is given) or one car already fits.
     */
    private Group group(Actor actor, RecommendationModels.Request request, int party, Long budget, boolean daily,
                        String transmission) {
        var free = recommendations.chatAvailable(actor, request);
        if (free.isEmpty() || free.get(0).seats() >= party) return null;
        // The budget is per car: only cars within it are combined, so an affordable plan is not hidden by a dearer one.
        var pool = free.stream().filter(i -> budget == null
            || (daily ? i.rentalTotal() <= budget * (long) i.rentalDays() : i.rentalTotal() <= budget)).toList();
        if (pool.isEmpty()) return new Group("Không có xe nào đủ chỗ cho cả nhóm " + party + " người trong một xe, và các xe "
            + "còn trống cho chuyến này đều vượt ngân sách mỗi xe.", List.of());
        var picked = new ArrayList<RecommendationModels.Item>();
        int room = 0;
        for (var item : pool) {
            if (room >= party) break;
            picked.add(item);
            room += item.seats();
        }
        int largest = pool.get(0).seats();
        String within = budget == null ? "" : " trong ngân sách mỗi xe";
        String text = "Không có xe nào đủ chỗ cho cả nhóm " + party + " người trong một xe.";
        if (room < party) {
            text += " Các xe còn trống" + within + " cho chuyến này có tổng " + room + " chỗ, chưa đủ cho cả nhóm.";
        } else if (picked.stream().allMatch(i -> i.seats() == largest)) {
            text += " Với loại xe " + largest + " chỗ còn trống" + within + " ("
                + String.join(", ", picked.stream().map(RecommendationModels.Item::vehicleName).distinct().toList())
                + "), nhóm có thể thuê " + picked.size() + " xe." + ONE_CAR_PER_ACCOUNT;
        } else {
            text += " Nhóm có thể thuê " + picked.size() + " xe còn trống" + within + ": " + String.join(", ", picked.stream()
                .map(i -> i.vehicleName() + " (" + i.seats() + " chỗ)").toList()) + "." + ONE_CAR_PER_ACCOUNT;
        }
        text += " Kết quả chưa giữ chỗ, giá và lịch được kiểm tra lại khi đặt.";
        if (room < party) return new Group(text, List.of());
        var cards = picked.stream().limit(MAX_CARDS).map(i -> {
                var codes = new ArrayList<String>(List.of("GROUP_OPTION"));
                if (budget != null) codes.add(daily ? "WITHIN_DAILY_BUDGET" : "WITHIN_TOTAL_BUDGET");
                if (i.transmission().equals(transmission)) codes.add("TRANSMISSION_MATCH");
                return new Card(i.vehicleId(), i.vehicleName(), i.seats(), i.transmission(), i.rentalDays(),
                    i.rentalTotal(), i.oneWayFee(), i.total(), List.copyOf(codes));
            }).toList();
        return new Group(text, cards);
    }

    /** The search results with the model asked for first, then the same category, then the nearest daily price. */
    static List<RecommendationModels.Item> ordered(List<RecommendationModels.Item> items, ChatVehicleModels.Asked model,
                                                   List<RecommendationService.CatalogModel> catalog) {
        if (model == null || !model.inCatalog()) return items;
        var byId = new HashMap<String, RecommendationService.CatalogModel>();
        catalog.forEach(m -> byId.put(m.vehicleId(), m));
        var target = catalog.stream().filter(m -> m.name().equals(model.catalogName()))
            .min(Comparator.comparingLong(RecommendationService.CatalogModel::dailyPrice)).orElse(null);
        if (target == null) return items;
        var sorted = new ArrayList<>(items);
        // NEWFEATURES F3: after the model asked for, cars carrying more wished quality tags (P8) come first.
        sorted.sort(Comparator.<RecommendationModels.Item>comparingInt(i -> i.vehicleName().equals(target.name()) ? 0 : 1)
            .thenComparingLong(i -> -i.reasonCodes().stream().filter(c -> c.startsWith(QUALITY_CODE)).count())
            .thenComparingInt(i -> byId.containsKey(i.vehicleId())
                && Objects.equals(byId.get(i.vehicleId()).categoryId(), target.categoryId()) ? 0 : 1)
            .thenComparingLong(i -> byId.containsKey(i.vehicleId())
                ? Math.abs(byId.get(i.vehicleId()).dailyPrice() - target.dailyPrice()) : Long.MAX_VALUE));
        return sorted;
    }

    private static List<String> matchCodes(RecommendationModels.Item item, ChatVehicleModels.Asked model) {
        if (model == null || !model.inCatalog() || !item.vehicleName().equals(model.catalogName())) return item.reasonCodes();
        var codes = new ArrayList<>(item.reasonCodes());
        codes.add("MODEL_MATCH");
        return List.copyOf(codes);
    }

    /**
     * RT-CHAT-MODEL-CARDS (owner 04/12/2026): before the trip is known, the cars of the model asked for (or, for a model
     * KDrive does not have, the models listed in the reply) are shown as catalog cards so the customer can open them on
     * the website. Catalog price only: no calendar is checked and no route fee is added.
     */
    static List<Card> modelCards(ChatVehicleModels.Asked model, Integer passengers,
                                 List<RecommendationService.CatalogModel> catalog) {
        if (model == null) return List.of();
        var chosen = new ArrayList<RecommendationService.CatalogModel>();
        String code;
        if (model.inCatalog()) {
            code = "MODEL_MATCH";
            catalog.stream().filter(m -> m.name().equals(model.catalogName()))
                .sorted(Comparator.comparingLong(RecommendationService.CatalogModel::dailyPrice)).forEach(chosen::add);
        } else {
            code = "SIMILAR_MODEL";
            var seen = new HashSet<String>();
            catalog.stream().filter(m -> passengers == null || m.seats() >= passengers)
                .sorted(Comparator.comparingInt(RecommendationService.CatalogModel::seats)
                    .thenComparing(RecommendationService.CatalogModel::name)
                    .thenComparingLong(RecommendationService.CatalogModel::dailyPrice))
                .filter(m -> seen.add(m.name())).forEach(chosen::add);
        }
        return chosen.stream().limit(MAX_CARDS).map(m -> new Card(m.vehicleId(), m.name(), m.seats(), m.transmission(), 1,
            m.dailyPrice(), 0, m.dailyPrice(), List.of("CATALOG_PRICE", code), m.dailyPrice(), null)).toList();
    }

    private static String outsideLead(ChatVehicleModels.Asked model) {
        return model != null && !model.inCatalog() ? "KDrive hiện chưa có mẫu " + model.display() + ". " : "";
    }

    private static String resultLead(ChatVehicleModels.Asked model, List<Card> cards) {
        if (model == null) return "";
        if (!model.inCatalog()) return outsideLead(model) + "Dưới đây là các xe đang có còn trống cho chuyến của bạn. ";
        if (cards.get(0).vehicleName().equals(model.catalogName())) return "Mẫu " + model.display() + " còn trống cho chuyến này. ";
        return "Mẫu " + model.display() + " không có trong kết quả cho chuyến này (đã có lịch hoặc không khớp tiêu chí); "
            + "mình gợi ý xe cùng loại hoặc giá gần nhất còn trống. ";
    }

    /**
     * Before the trip is known: what the catalog says about the model asked for, or the largest car for a large party. No
     * calendar is checked here, and a model outside the catalog is only named, never described.
     */
    static String catalogLead(ChatVehicleModels.Asked model, int party, Integer passengers,
                              List<RecommendationService.CatalogModel> catalog) {
        var lead = new StringBuilder();
        if (model != null && model.inCatalog()) {
            catalog.stream().filter(m -> m.name().equals(model.catalogName()))
                .min(Comparator.comparingLong(RecommendationService.CatalogModel::dailyPrice))
                .ifPresent(m -> lead.append("KDrive có mẫu ").append(m.name()).append(" (").append(m.seats()).append(" chỗ, ")
                    .append(RecommendationService.money(m.dailyPrice())).append("/ngày); lịch trống được kiểm khi có đủ ngày và chi nhánh. "));
        } else if (model != null) {
            var names = new LinkedHashMap<String, Integer>();
            catalog.stream().filter(m -> passengers == null || m.seats() >= passengers)
                .sorted(Comparator.comparingInt(RecommendationService.CatalogModel::seats).thenComparing(RecommendationService.CatalogModel::name))
                .forEach(m -> names.putIfAbsent(m.name(), m.seats()));
            lead.append(outsideLead(model));
            if (!names.isEmpty()) lead.append("Các mẫu đang có").append(passengers == null ? "" : " đủ chỗ cho " + passengers + " người")
                .append(": ").append(String.join(", ", names.entrySet().stream().limit(6)
                    .map(e -> e.getKey() + " (" + e.getValue() + " chỗ)").toList())).append(". ");
        }
        var largest = catalog.stream().max(Comparator.comparingInt(RecommendationService.CatalogModel::seats)
            .thenComparing(Comparator.comparingLong(RecommendationService.CatalogModel::dailyPrice).reversed()));
        if (party > 0 && largest.isPresent() && largest.get().seats() < party) {
            int seats = largest.get().seats();
            lead.append("Xe nhiều chỗ nhất của KDrive là ").append(largest.get().name()).append(" (").append(seats)
                .append(" chỗ); nếu thuê loại xe ").append(seats).append(" chỗ này, nhóm ").append(party).append(" người cần ")
                .append((party + seats - 1) / seats).append(" xe.").append(ONE_CAR_PER_ACCOUNT).append(" ");
        }
        return lead.toString();
    }

    /**
     * P4-M4.4-F2: why a date the customer wrote could not be read, or null. A day that is not on the calendar is never
     * moved to a nearby one. TS1-CHATYEAR: a coming day without a year was already read as this year; one that has
     * passed this year is not moved to next year without the customer confirming it.
     */
    static String dateProblem(String message, LocalDate today) {
        if (CriteriaResolver.hasInvalidFullDate(message)) return "Ngày bạn ghi không có trên lịch. ";
        var passed = CriteriaResolver.pastDayWithoutYear(message, today);
        if (passed != null) {
            String next = passed.plusYears(1).format(VN_DATE);
            return "Ngày " + passed.format(java.time.format.DateTimeFormatter.ofPattern("dd/MM")) + " năm nay đã qua. Bạn muốn ngày "
                + next + " phải không? Nếu đúng, bạn ghi đủ ngày/tháng/năm, ví dụ " + next + ". ";
        }
        if (CriteriaResolver.hasDateWithoutYear(message)) return "Ngày bạn ghi chưa có năm. ";
        return null;
    }

    /**
     * P4-M4.4-F2: the backend asked for a date and the message tries to give one it cannot read (no year, or not on
     * the calendar). The chat then stays in the search and explains, without a model call.
     */
    public boolean unreadDateAnswer(String message, Session session, List<RentalBranchCatalog.Item> active) {
        if (session == null) return false;
        String asked = sanitize(session, ids(active)).askedField();
        return ("pickupDate".equals(asked) || "returnDate".equals(asked)) && dateProblem(message, today()) != null;
    }

    private static <T> T pick(T current, T earlier, boolean undecidedNow) {
        if (current != null) return current;
        return undecidedNow ? null : earlier;
    }

    /** Drops anything the client sent that is not a valid, currently usable value. */
    static Session sanitize(Session s, List<String> activeIds) {
        if (s == null) return new Session(null, null, null, null, null, null, null, null);
        String start = date(s.pickupDate()), end = date(s.returnDate());
        return new Session(start, end,
            activeIds.contains(s.pickupBranchId()) ? s.pickupBranchId() : null,
            activeIds.contains(s.returnBranchId()) ? s.returnBranchId() : null,
            s.passengers() != null && s.passengers() >= 1 && s.passengers() <= 9 ? s.passengers() : null,
            s.budgetVndTotal() != null && s.budgetVndTotal() >= 0 && s.budgetVndTotal() <= 9007199254740991L ? s.budgetVndTotal() : null,
            "AUTO".equals(s.transmission()) || "MANUAL".equals(s.transmission()) ? s.transmission() : null,
            s.askedField() != null && List.of("pickupDate", "returnDate", "pickupBranchId", "returnBranchId", "passengers", "budgetVndTotal").contains(s.askedField()) ? s.askedField() : null,
            s.budgetVndTotal() == null || s.budgetVndTotal() < 0 || s.budgetVndTotal() > 9007199254740991L
                ? null : "DAILY".equals(s.budgetPeriod()) ? "DAILY" : "TOTAL",
            s.vehicleModel() != null && s.vehicleModel().matches("[\\p{L}\\p{N} .-]{2,60}") ? s.vehicleModel() : null,
            s.qualityTags() == null ? null : nullIfEmpty(ChatQualityWishes.merged(s.qualityTags(), List.of())));
    }

    private static List<String> nullIfEmpty(List<String> list) { return list.isEmpty() ? null : list; }

    private static String date(String value) {
        if (value == null || value.length() != 10) return null;
        try { return LocalDate.parse(value).toString(); } catch (DateTimeParseException e) { return null; }
    }

    static String question(String field, List<RentalBranchCatalog.Item> active) {
        return question(List.of(field), active);
    }

    static String question(List<String> fields, List<RentalBranchCatalog.Item> active) {
        var labels = fields.stream().map(f -> switch (f) {
            case "pickupDate" -> "ngày nhận xe";
            case "returnDate" -> "ngày trả xe";
            default -> "chi nhánh nhận xe";
        }).toList();
        String suffix = fields.stream().anyMatch(f -> f.endsWith("Date"))
            ? " Vui lòng ghi đủ ngày/tháng/năm; ngày trả sau ngày nhận." : "";
        if (fields.contains("pickupBranchId")) suffix += " Chi nhánh đang hoạt động: "
            + String.join(", ", active.stream().map(RentalBranchCatalog.Item::name).toList()) + ".";
        return "Bạn cho mình " + String.join(", ", labels) + " để kiểm tra lịch trống nhé?" + suffix;
    }
}
