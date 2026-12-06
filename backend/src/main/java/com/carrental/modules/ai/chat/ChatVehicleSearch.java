package com.carrental.modules.ai.chat;

import com.carrental.exception.DomainException;
import com.carrental.modules.ai.parser.CriteriaExtractionService;
import com.carrental.modules.ai.parser.CriteriaParser;
import com.carrental.modules.ai.parser.CriteriaResolver;
import com.carrental.modules.ai.recommendation.RecommendationModels;
import com.carrental.modules.ai.recommendation.RecommendationService;
import com.carrental.modules.booking.service.RentalBranchCatalog;
import com.carrental.modules.booking.service.RentalTerms;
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
                          Integer passengers, Long budgetVndTotal, String transmission, String askedField, String budgetPeriod) {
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
                || passengers != null || budgetVndTotal != null;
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

    public ChatVehicleSearch(RentalBranchCatalog branches, RecommendationService recommendations) {
        this(branches, recommendations, Clock.systemUTC());
    }

    /** TS1-CHATDATE: today on the Vietnam calendar, the day "hôm nay" and "ngày mai" are read from. */
    public LocalDate today() { return LocalDate.now(clock.withZone(RentalTerms.VIETNAM)); }

    @Autowired
    public ChatVehicleSearch(RentalBranchCatalog branches, RecommendationService recommendations, Clock clock) {
        this.branches = branches;
        this.resolver = new CriteriaResolver(branches);
        this.recommendations = recommendations;
        this.clock = clock;
    }

    /** R7: the ACTIVE branches, read once per chat request and passed to every step below. */
    public List<RentalBranchCatalog.Item> activeBranches() { return branches.active(); }

    /** Branch names the message mentions and the gearbox it states: all the model may fill in. */
    public QwenChatModel.SearchHints hints(String message, List<RentalBranchCatalog.Item> active) {
        return new QwenChatModel.SearchHints(resolver.mentioned(message, active).names(), CriteriaResolver.statedTransmission(message));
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
        return budgetOnly(message) || (CriteriaResolver.asksForVehicles(message) || CriteriaResolver.wantsVehicle(message)
                || CriteriaResolver.asksWhichVehicles(message)) // N5: "Có xe nào đi 2 người cuối tuần sau không?"
            && (resolver.statesCriterion(message, active) || CriteriaResolver.chatBudget(message) != null);
    }

    private static boolean budgetOnly(String message) {
        return CriteriaResolver.chatBudget(message) != null && ChatService.fold(message).matches(
            "(?:(?:(?:toi|minh|em) co|(?:tong )?ngan sach(?: la)?)\\s+)?[0-9]+(?:[.,][0-9]+)?\\s*"
                + "(?:trieu|nghin|dong|vnd)(?:\\s*(?:moi ngay|mot ngay|/\\s*ngay))?");
    }

    /** P4-M4.4-F3: the model's criteria, with the full dates written in the message when the model gave none. */
    public static QwenChatModel.Criteria withTextDates(QwenChatModel.Criteria drafted, String message) {
        var c = drafted == null ? new QwenChatModel.Criteria(null, null, null, null, null, null, null, List.of()) : drafted;
        var dates = CriteriaResolver.fullDates(message);
        if (dates.size() == 1 && !dates.get(0).equals(c.pickupDate()) && CriteriaResolver.speaksOfPickup(message)
            && !CriteriaResolver.speaksOfReturn(message)) {
            // FT1: one written day said for the pickup ("nhận ở Đà Nẵng ngày 01/03/2027") is the pickup day, whatever
            // the model made of it; a return day the text does not write is dropped later anyway.
            return new QwenChatModel.Criteria(dates.get(0), null, c.pickupBranchName(), c.returnBranchName(),
                c.passengers(), c.budgetVndTotal(), c.transmission(), List.of());
        }
        if (c.pickupDate() != null || c.returnDate() != null) {
            // N2: the smaller model reads 06/12/2026 as 2026-06-12; two written days replace days that are not written.
            if (dates.size() != 2 || dates.contains(c.pickupDate()) || dates.contains(c.returnDate())
                || dates.get(0).compareTo(dates.get(1)) >= 0) return c;
        }
        if (dates.isEmpty() || dates.size() > 2) return c;
        return new QwenChatModel.Criteria(dates.get(0), dates.size() == 2 ? dates.get(1) : null, c.pickupBranchName(),
            c.returnBranchName(), c.passengers(), c.budgetVndTotal(), c.transmission(), List.of());
    }

    /**
     * K3 (Q4): the criteria the client sent, re-checked, to return with a reply that is not part of the search (an
     * answer, a refusal, a question back), so the search goes on afterwards. Null when nothing usable is left.
     */
    public Session kept(Session session, List<RentalBranchCatalog.Item> active) {
        if (session == null) return null;
        var s = sanitize(session, ids(active));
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
    public QwenChatModel.Criteria answerToAskedField(String message, Session session, List<RentalBranchCatalog.Item> active) {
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
        var drafted = new QwenChatModel.Criteria(start, end, pickupName, returnName,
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
    public QwenChatModel.Criteria revisionInSearch(String message, Session session, List<RentalBranchCatalog.Item> active) {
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
        var drafted = new QwenChatModel.Criteria(start, end, pickupName, returnName,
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
    private CriteriaExtractionService.Draft resolve(String message, QwenChatModel.Criteria c, Session base,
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

    public Result run(Actor actor, String message, QwenChatModel.Criteria drafted, Session session,
                      List<RentalBranchCatalog.Item> active) {
        var base = sanitize(session, ids(active));
        var c = drafted == null ? new QwenChatModel.Criteria(null, null, null, null, null, null, null, List.of()) : drafted;
        var resolved = resolve(message, c, base, active);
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
            pickupBranch = resolver.barePlace(message, active);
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
        var merged = new Session(pickupDate, returnDate, pickupBranch, returnBranch, passengers, budget, transmission, null, budgetPeriod);

        var missing = new ArrayList<String>();
        if (pickupDate == null) missing.add("pickupDate");
        if (returnDate == null) missing.add("returnDate");
        if (pickupBranch == null) missing.add("pickupBranchId");
        if (!missing.isEmpty()) {
            var asking = new Session(pickupDate, returnDate, pickupBranch, returnBranch, passengers, budget, transmission, missing.get(0), budgetPeriod);
            String ask = question(missing, active);
            String problem = missing.get(0).endsWith("Date") ? dateProblem(message, today) : null;
            if (problem != null) ask = problem + ask;
            else if (pastPickup != null)
                ask = "Ngày nhận " + LocalDate.parse(pastPickup).format(VN_DATE) + " đã qua; ngày nhận xe phải từ hôm nay ("
                    + today.format(VN_DATE) + ") trở đi. " + ask;
            if (budget != null && problem == null && pastPickup == null) {
                try {
                    var prices = recommendations.chatCatalog(actor, budget, "DAILY".equals(budgetPeriod), passengers);
                    var cards = prices.stream().map(v -> new Card(v.vehicleId(), v.vehicleName(), v.seats(), v.transmission(),
                        1, v.dailyPrice(), 0, v.dailyPrice(), List.of("CATALOG_PRICE"), v.dailyPrice(), v.affordableDays())).toList();
                    String intro = cards.isEmpty() ? "Chưa có mẫu xe đang hoạt động đủ chỗ với giá/ngày trong ngân sách này. "
                        : "Giá tham khảo của các mẫu xe đang hoạt động; " + ("DAILY".equals(budgetPeriod)
                            ? "lọc theo ngân sách mỗi ngày. " : "số ngày ước tính làm tròn xuống, chỉ tính tiền thuê. ");
                    return new Result("SEARCH_VEHICLES", intro + "Chưa kiểm tra lịch trống, chưa gồm phí tuyến. " + ask,
                        asking, List.copyOf(missing), cards);
                } catch (DomainException e) {
                    if (e.status.value() != 503) throw e;
                    ask = "Tìm xe trong trò chuyện hiện chưa được bật. Bạn dùng trang Tìm xe nhé. " + ask;
                }
            }
            return new Result("ASK_MISSING", ask, asking, List.copyOf(missing), List.of());
        }

        var request = new RecommendationModels.Request("chat-" + UUID.randomUUID(), new RecommendationModels.Criteria(
            LocalDate.parse(pickupDate), LocalDate.parse(returnDate), pickupBranch, returnBranch, passengers, budget,
            new RecommendationModels.Preferences(transmission, List.of())));
        RecommendationModels.Response found;
        try {
            found = recommendations.recommendChat(actor, request, "DAILY".equals(budgetPeriod));
        } catch (DomainException e) {
            if (e.status.value() == 400)
                return new Result("ASK_MISSING", e.getMessage() + " Bạn kiểm tra lại ngày nhận, ngày trả và chi nhánh giúp mình nhé.",
                    merged, List.of(), List.of());
            if (e.status.value() == 503)
                return new Result("SEARCH_VEHICLES", "Tìm xe trong trò chuyện hiện chưa được bật. Bạn dùng trang Tìm xe nhé.",
                    merged, List.of(), List.of());
            throw e;
        }
        if (!"OK".equals(found.status()) || found.results().isEmpty())
            return new Result("SEARCH_VEHICLES", String.join(" ", found.warnings()), merged, List.of(), List.of());
        var cards = found.results().stream().limit(MAX_CARDS).map(i -> new Card(i.vehicleId(), i.vehicleName(), i.seats(),
            i.transmission(), i.rentalDays(), i.rentalTotal(), i.oneWayFee(), i.total(), i.reasonCodes())).toList();
        String reply = "Mình tìm được " + cards.size() + " xe phù hợp cho chuyến từ " + LocalDate.parse(pickupDate).format(VN_DATE)
            + " đến " + LocalDate.parse(returnDate).format(VN_DATE) + " (" + cards.get(0).rentalDays() + " ngày). "
            + "Tổng tiền đã gồm phí tuyến; kết quả chưa giữ chỗ, giá và lịch được kiểm tra lại khi bạn đặt.";
        return new Result("SEARCH_VEHICLES", reply, merged, List.of(), cards);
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
                ? null : "DAILY".equals(s.budgetPeriod()) ? "DAILY" : "TOTAL");
    }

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
