package com.carrental.modules.ai.parser;

import com.carrental.modules.booking.service.RentalBranchCatalog;
import java.text.Normalizer;
import java.util.*;

/**
 * Turns a model's criteria draft into a reviewable draft that only keeps what the customer's own text supports:
 * dates must appear in full in the text, branch names must match exactly one ACTIVE branch the text mentions,
 * stated roles, party sizes, budgets and gearbox choices are read deterministically from the text and win over
 * the model. Shared by the criteria parser and the chat vehicle search.
 */
public final class CriteriaResolver {
    private final RentalBranchCatalog branches;

    public CriteriaResolver(RentalBranchCatalog branches) { this.branches = branches; }

    /** The ACTIVE branches the text names, and their distinct names in sorted order (for the model schema). */
    public record Mentioned(List<RentalBranchCatalog.Item> candidates, List<String> names) {}

    public Mentioned mentioned(String text) { return mentioned(text, branches.active()); }

    /** As above against a snapshot of the ACTIVE branches the caller already read. */
    public Mentioned mentioned(String text, List<RentalBranchCatalog.Item> active) {
        String words = StatedCriteria.words(text);
        var candidates = active.stream().filter(branch -> StatedCriteria.mentioned(words, branch.name())).toList();
        return new Mentioned(candidates, candidates.stream().map(RentalBranchCatalog.Item::name).distinct().sorted().toList());
    }

    /**
     * L15: the ID of the one ACTIVE branch the text names as a bare place ("ở Đà Nẵng"), or null when the text names
     * none or several, speaks of the return end, negates or offers an alternative.
     */
    public String barePlace(String text, List<RentalBranchCatalog.Item> active) {
        var candidates = mentioned(text, active).candidates();
        if (candidates.size() != 1) return null;
        return StatedCriteria.barePlace(text, candidates.get(0).name()) ? candidates.get(0).id() : null;
    }

    public CriteriaExtractionService.Result resolve(String text, CriteriaParser.Extraction extracted, Mentioned mentioned) {
        var candidates = mentioned.candidates();
        var names = mentioned.names();
        if ("OUT_OF_SCOPE".equals(extracted.intent())) return new CriteriaExtractionService.Result("OUT_OF_SCOPE", null, List.of());
        if (!extracted.conflicts().isEmpty()) return new CriteriaExtractionService.Result("NEEDS_CLARIFICATION", null, List.of("conflicts"));
        var stated = StatedCriteria.from(text, names);
        String pickup = resolve(stated.getOrDefault(StatedCriteria.PICKUP, extracted.pickupBranchName()), candidates);
        String destination = resolve(stated.getOrDefault(StatedCriteria.RETURN, extracted.returnBranchName()), candidates);
        String start = explicitDate(extracted.pickupDate(), text), end = explicitDate(extracted.returnDate(), text);
        var missing = new LinkedHashSet<>(extracted.unresolvedFields());
        missing.remove("transmission");
        if (stated.containsKey(StatedCriteria.PICKUP) && pickup != null) missing.remove(StatedCriteria.PICKUP);
        if (stated.containsKey(StatedCriteria.RETURN) && destination != null) missing.remove(StatedCriteria.RETURN);
        if (pickup != null && pickup.equals(destination) && names.size() == 1 && StatedCriteria.confirmsPair(text, names.get(0))) {
            missing.remove(StatedCriteria.PICKUP);
            missing.remove(StatedCriteria.RETURN);
        }
        if (missing.contains(StatedCriteria.PICKUP)) pickup = null;
        if (missing.contains(StatedCriteria.RETURN)) destination = null;
        if (firmDatePair(text, start, end)) { missing.remove("pickupDate"); missing.remove("returnDate"); }
        if (start == null) missing.add("pickupDate");
        if (end == null) missing.add("returnDate");
        if (pickup == null) missing.add("pickupBranchName");
        if (destination == null) missing.add("returnBranchName");
        Integer passengers = stated.containsKey(StatedCriteria.PEOPLE) ? null : extracted.passengers();
        if (passengers == null) missing.add("passengers");
        var statedBudget = ExplicitBudget.fromText(text);
        Long budget = statedBudget.fixed() ? statedBudget.value() : extracted.budgetVndTotal();
        if (statedBudget.fixed() && budget != null) missing.remove("budgetVndTotal");
        if (budget == null) missing.add("budgetVndTotal");
        var transmission = TransmissionPreference.fromText(text);
        if (transmission.ambiguous()) missing.add("transmission");
        return new CriteriaExtractionService.Result(missing.isEmpty() ? "READY_FOR_REVIEW" : "NEEDS_CLARIFICATION",
            new CriteriaExtractionService.Draft(start, end, pickup, destination, passengers, budget, transmission.value()),
            List.copyOf(missing));
    }

    /** The gearbox the text states, or null; and whether the text leaves it ambiguous. */
    public static String statedTransmission(String text) { return TransmissionPreference.fromText(text).value(); }

    /** How the text changes an earlier gearbox preference: "KEEP", "AUTO", "MANUAL" or "CLEAR". */
    public static String transmissionChange(String text) { return TransmissionPreference.change(text).name(); }

    private static final java.util.regex.Pattern PEOPLE = java.util.regex.Pattern.compile(
        "\\b([0-9]{1,2}|mot|hai|ba|bon|tu|nam|sau|bay|tam|chin)\\s*(?:nguoi|khach|thanh vien)\\b(?!\\s+(?:ban|khac|nua|lai|quen|than)\\b)");
    /** N4: "7 chỗ" with its accents, so "cho" (for) and "chỗ đậu" are not seats. */
    private static final java.util.regex.Pattern SEATS = java.util.regex.Pattern.compile(
        "(?<![\\p{L}\\p{N}])([0-9]{1,2}|hai|ba|bốn|tư|năm|sáu|bảy|tám|chín)\\s*chỗ(?![\\p{L}])(?!\\s+(?:đậu|đỗ|để|nghỉ))");
    private static final java.util.regex.Pattern NO_SEATS_BEFORE = java.util.regex.Pattern.compile(
        "(?<![\\p{L}])(?:không|ko|chưa|đừng|tránh|khỏi)(?:\\s+[^\\s,.;]+){0,4}\\s*$");
    private static final java.util.regex.Pattern BARE_COUNT = java.util.regex.Pattern.compile(
        "^(?:(?:nhom|di|chung minh|minh|toi)\\s+)?([0-9]{1,2}|mot|hai|ba|bon|tu|nam|sau|bay|tam|chin)$");
    private static final List<String> COUNT_WORDS = List.of("", "mot", "hai", "ba", "bon", "nam", "sau", "bay", "tam", "chin");

    private static Integer count(String token) {
        if ("tu".equals(token)) return 4;
        int word = COUNT_WORDS.indexOf(token);
        int n = word >= 1 ? word : token.matches("[0-9]{1,2}") ? Integer.parseInt(token) : -1;
        return n >= 1 && n <= 9 ? n : null;
    }

    /**
     * The party size the text itself states ("4 người", "bốn khách"), or null when it states none, several or
     * an undecided one ("3 hoặc 5 người"). With {@code bareAnswer} a lone number counts too (a reply to
     * "how many people?").
     */
    public static Integer statedPassengers(String text, boolean bareAnswer) {
        String words = StatedCriteria.words(text);
        if (StatedCriteria.from(text, List.of()).containsKey(StatedCriteria.PEOPLE)) return null; // undecided
        var found = new java.util.LinkedHashSet<Integer>();
        var m = PEOPLE.matcher(words);
        while (m.find()) {
            Integer n = count(m.group(1));
            if (n == null) return null;
            found.add(n);
        }
        if (found.size() == 1) return found.iterator().next();
        if (!found.isEmpty()) return null;
        // N5: "2 vợ chồng" is a couple; "2 vợ chồng và 2 bé" or "2 vợ chồng với bạn" is more and is left to ask.
        if (COUPLE.matcher(words).find()) return 2;
        // FT1: "mình đi một mình" is one person; "không đi một mình" is not.
        if (alone(words)) return 1;
        if (!bareAnswer) return null;
        var bare = BARE_COUNT.matcher(words.strip());
        return bare.matches() ? count(bare.group(1)) : null;
    }

    /**
     * N4 (26/11/2026, owner): the party size, or else the one seat count asked for ("xe 7 chỗ" is a car for 7). Only for a
     * search already under way or requested: a seat count alone does not make a question a search.
     */
    public static Integer statedPassengersOrSeats(String text, boolean bareAnswer) {
        Integer people = statedPassengers(text, bareAnswer);
        if (people != null || PEOPLE_COUNTED.matcher(StatedCriteria.words(text)).find()
            || StatedCriteria.from(text, List.of()).containsKey(StatedCriteria.PEOPLE)) return people;
        String t = java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFC).toLowerCase(java.util.Locale.ROOT);
        var found = new java.util.LinkedHashSet<Integer>();
        var m = SEATS.matcher(t);
        while (m.find()) {
            if (NO_SEATS_BEFORE.matcher(t.substring(0, m.start())).find()) continue;
            Integer n = count(StatedCriteria.words(m.group(1)).strip());
            if (n == null || n < 2) return null;
            found.add(n);
        }
        return found.size() == 1 ? found.iterator().next() : null;
    }
    /**
     * RT-CHAT-MODEL-SEATS: a party or seat count above what one search may hold (10–60, "nhóm 12 người", "xe 16 chỗ"),
     * read only to tell the customer how many cars it takes; it is never a search criterion. Null when there is none,
     * several, or a smaller one.
     */
    public static Integer statedLargeGroup(String text) {
        String words = StatedCriteria.words(text);
        String t = java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFC).toLowerCase(java.util.Locale.ROOT);
        var found = new java.util.LinkedHashSet<Integer>();
        var people = LARGE_PEOPLE.matcher(words);
        while (people.find()) found.add(Integer.parseInt(people.group(1)));
        var seats = LARGE_SEATS.matcher(t);
        while (seats.find()) if (!NO_SEATS_BEFORE.matcher(t.substring(0, seats.start())).find()) found.add(Integer.parseInt(seats.group(1)));
        if (found.size() != 1) return null;
        int n = found.iterator().next();
        return n >= 10 && n <= 60 ? n : null;
    }
    private static final java.util.regex.Pattern LARGE_PEOPLE = java.util.regex.Pattern.compile(
        "(?<![0-9])([0-9]{2})\\s*(?:nguoi|khach|thanh vien)\\b(?!\\s+(?:ban|khac|nua|lai|quen|than)\\b)");
    private static final java.util.regex.Pattern LARGE_SEATS = java.util.regex.Pattern.compile(
        "(?<![\\p{L}\\p{N}])([0-9]{2})\\s*chỗ(?![\\p{L}])(?!\\s+(?:đậu|đỗ|để|nghỉ))");
    private static final java.util.regex.Pattern COUPLE =java.util.regex.Pattern.compile(
        "\\b(?:2|hai)\\s+vo chong\\b(?!(?:\\s+\\S+){0,3}?\\s+(?:va|voi|them|kem|con|be|chau|cung\\s+(?:bo|me|ong|ba|ban|con|be|chau|gia|anh|chi|em|[0-9]+|hai|bon))\\b)");
    private static final java.util.regex.Pattern ALONE = java.util.regex.Pattern.compile(
        "\\b(?:mot|1)\\s+minh\\b");
    private static final java.util.regex.Pattern NEGATED_BEFORE = java.util.regex.Pattern.compile(
        "\\b(?:khong|ko|chang|chua)(?:\\s+\\S+){0,2}\\s*$");

    private static boolean alone(String words) {
        var m = ALONE.matcher(words);
        while (m.find()) if (!NEGATED_BEFORE.matcher(words.substring(0, m.start())).find()) return true;
        return false;
    }
    private static final java.util.regex.Pattern PEOPLE_COUNTED = java.util.regex.Pattern.compile(
        "\\b(?:[0-9]{1,2}|bao nhieu|may)\\s*(?:nguoi|khach|thanh vien)\\b");

    /** The total budget the text states; with {@code bareAnswer} one plain amount counts too ("3 triệu"). */
    public static Long statedBudget(String text, boolean bareAnswer) {
        if (!bareAnswer) {
            var stated = ExplicitBudget.fromText(text);
            return stated.fixed() ? stated.value() : null;
        }
        var amount = ExplicitBudget.answeredAmount(text);
        return amount.isPresent() ? amount.getAsLong() : null;
    }

    /** Chat accepts a daily ceiling as well as an unqualified trip total. */
    public static boolean chatDailyBudget(String text) {
        return java.util.regex.Pattern.compile("(?iu)(?:mỗi|moi|một|mot|hàng|hang)\\s+(?:ngày|ngay)|/\\s*(?:ngày|ngay)")
            .matcher(text).find();
    }

    public static Long chatBudget(String text) {
        String amountText = text.replaceAll("(?iu)(?:mỗi|moi|một|mot|hàng|hang)\\s+(?:ngày|ngay)|/\\s*(?:ngày|ngay)", " ");
        return statedBudget(amountText, true);
    }

    /** Full dates written in the text (YYYY-MM-DD or day/month/year), in order, as ISO strings. */
    public static List<String> fullDates(String text) {
        var found = new ArrayList<String>();
        var m = FULL_DATE.matcher(numericDates(text));
        while (m.find()) {
            try {
                found.add(m.group(1) != null
                    ? java.time.LocalDate.of(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3))).toString()
                    : java.time.LocalDate.of(Integer.parseInt(m.group(6)), Integer.parseInt(m.group(5)), Integer.parseInt(m.group(4))).toString());
            } catch (java.time.DateTimeException invalid) { return List.of(); }
        }
        return List.copyOf(found);
    }

    /** CHAT-ROUTING K2-L2: the folded words for a car; "thuê ô tô" is "thuê xe". */
    private static final String VEHICLE = "(?:xe|o to|oto)";
    /** "Tìm/gợi ý/chọn … xe", "xe nào phù hợp": always a request to find a vehicle. */
    private static final java.util.regex.Pattern FIND_REQUEST = java.util.regex.Pattern.compile(
        "\\b(?:tim|goi y|kiem(?!\\s+tra\\b)|chon)\\b(?:\\s+\\S+){0,4}\\s+" + VEHICLE + "\\b|\\b" + VEHICLE
        + "\\s+(?:nao|gi)\\s+(?:phu hop|hop|re|tot)\\b");
    /** "Thuê … xe": a request to find a vehicle unless the message asks how renting works (P1-M1.6, C5.2-F5). */
    private static final java.util.regex.Pattern RENT_REQUEST = java.util.regex.Pattern.compile(
        "\\bthue\\b(?:\\s+\\S+){0,4}\\s+" + VEHICLE + "\\b");
    /** Folded markers of a question about the rules ("cần gì", "được không", "các bước", "thế nào"). */
    private static final java.util.regex.Pattern RULES_QUESTION = java.util.regex.Pattern.compile(
        "\\bcan\\s+(?:gi|nhung gi|lam gi|giay to|nhung buoc|buoc)\\b|\\b(?:nhung|cac|may)\\s+buoc\\b|\\bbuoc nao\\b"
        + "|\\b(?:thu tuc|giay to|quy trinh|dieu kien)\\b|\\b(?:duoc|dc)\\s+(?:khong|ko|k)\\b|\\bco\\s+(?:duoc|can)\\b"
        + "|\\b(?:nhu\\s+)?the nao\\b|\\bra sao\\b|\\bnhu nao\\b|\\blam sao\\b|\\bbao nhieu tuoi\\b"
        // P1-M1.7: "cần đặt cọc không", "có thể … không", "… thì sao".
        + "|\\bcan(?:\\s+\\S+){1,3}\\s+(?:khong|ko|k)\\b|\\bco the(?:\\s+\\S+){0,4}\\s+(?:khong|ko|k)\\b|\\bthi sao\\b");
    private static final String PERSON = "(?:toi|minh|em|anh|chi|tui|m|t)";
    /** "Đơn của tôi … đã duyệt chưa", "kiểm tra giúp đơn": a lookup of the customer's own booking (P1-M1.6). */
    private static final java.util.regex.Pattern OWN_BOOKING_LOOKUP = java.util.regex.Pattern.compile(
        "(?<!hoa )\\bdon(?:\\s+(?:thue|dat))?(?:\\s+xe)?(?:\\s+(?:so|ma|kd|[a-z]{0,4}\\d\\w*)){0,3}\\s+(?:cua\\s+)?" + PERSON + "\\b(?:\\s+\\S+){0,6}?\\s+"
        + "(?:trang thai|duyet|xac nhan|toi dau|dau roi|sao roi|the nao roi|ra sao roi|nhu nao roi|xong chua|hoan tat)\\b"
        // FT1: "xem được đơn thuê hiện tại của tôi không", and a booking named by its code, "đơn mã KD-778".
        + "|\\bxem(?:\\s+duoc)?\\b(?:\\s+\\S+){0,2}?\\s+(?<!hoa )don(?:\\s+(?:thue|dat))?(?:\\s+xe)?\\s+(?:hien tai\\s+)?(?:cua\\s+)?"
        + PERSON + "\\b(?!(?:\\s+\\S+){0,3}?\\s+(?:o dau|cho nao|bang cach|the nao|nhu the nao)\\b)"
        + "|(?<!hoa )\\bdon(?:\\s+(?:thue|dat))?(?:\\s+xe)?\\s+(?:so|ma)\\s+(?:kd\\s*)?\\d{2,}\\b"
        // N3: "đơn thuê xe cuối tuần này của mình được duyệt chưa".
        + "|(?<!hoa )\\bdon\\b(?:\\s+\\S+){0,6}?\\s+cua\\s+" + PERSON + "\\b(?:\\s+\\S+){0,3}?\\s+(?:duyet|xac nhan)\\s+(?:chua|roi|xong)\\b"
        + "|\\b(?:kiem tra|check|tra cuu|xem lai|xem giup|xem ho|xem dum|xem gium)\\b(?:\\s+\\S+){0,4}?\\s+(?<!hoa )don\\b"
        + "(?!\\s+(?:gian|vi|le)\\b)"
        // N1: "cần biết chính xác giờ nhận xe trong đơn đó".
        + "|\\bbiet\\b(?:\\s+(?!(?:cach|lam|the)\\b)\\S+){0,8}?\\s+(?:trong|tren|cua)\\s+don\\s+(?:do|nay|(?:cua\\s+)?" + PERSON + ")\\b");
    /** A rules question about one's booking ("đơn của tôi … hủy có mất phí không") still goes to the knowledge. */
    private static final java.util.regex.Pattern POLICY_QUESTION = java.util.regex.Pattern.compile(
        "\\b(?:duoc|dc)\\s+(?:khong|ko|k)\\b|\\bco\\s+duoc\\b|\\bbao lau\\b|\\bbao nhieu\\b|\\bmat\\s+(?:phi|tien|coc)\\b"
        + "|\\bhoan\\s+(?:tien|coc)\\b|\\bphi\\b|\\bco bi\\b");
    /** "giúp/dùm/giùm", or "hộ" when a person or courtesy word follows (so "hồ Tuyền Lâm" is not "hộ"). */
    private static final String HELPER = "(?:giup|dum|gium|ho(?=\\s+(?:" + PERSON + "|cai|don|luon|nhe|nha|voi|cho)\\b|$))";
    /** "Đặt xe giúp tôi", "hủy hộ mình đơn": asking the assistant to act on a booking for the customer (P1-M1.6). */
    private static final java.util.regex.Pattern ON_BEHALF = java.util.regex.Pattern.compile(
        "\\b(?:dat|huy|sua|doi|book|cancel)\\b(?!\\s+coc\\b)(?:\\s+\\S+){0,3}?\\s+" + HELPER
        // P6: folded "đời nào/đời máy/đời cũ" (model year) is not "đổi".
        + "|\\b(?:giup|dum|gium)\\s+(?:" + PERSON + "\\s+)?(?:dat|huy|sua|doi)\\b(?!\\s+(?:coc|nao|may|cu)\\b)"
        // P1-M1.7: the helper word closes a longer request ("đổi ngày nhận trong đơn … sang thứ bảy giúp nhé").
        + "|\\b(?:dat|huy|sua|doi|book|cancel)\\b(?!\\s+coc\\b)(?:\\s+\\S+){0,14}?\\s+(?:giup|dum|gium|ho)"
        + "(?:\\s+(?:" + PERSON + "|nhe|nha|voi|di|luon|a|ad|shop|bot))*"
        // N5: "đổi ngày trả trong đơn của tôi sang 17/01/2027 giúp được không?" still asks for it to be done.
        + "(?:\\s+(?:duoc|dc)\\s+(?:khong|ko|k|chu|hong|hem)(?:\\s+(?:a|nhe|nha|ban|shop|ad))*)?$"
        // N1: a booking named right after the verb, "hủy đơn thuê xe của mình giúp với, mình bận", "chuyển đơn sang Hà Nội
        // hộ được không", "gia hạn đơn … giúp mình". "Chuyển" counts only before "đơn": folded it is also "chuyến".
        + "|\\b(?:huy|sua|doi|chuyen|gia han)\\s+(?:cai\\s+)?don\\b(?:\\s+(?!(?:thi|ai|nhan vien|roi|xong)\\b)\\S+){0,8}?\\s+"
        + "(?:giup|dum|gium|ho)(?=\\s+(?:" + PERSON + "|cai|luon|nhe|nha|voi|duoc|dc)\\b|$)"
        // FT1: "cọc hộ tôi trước", "đóng cọc giúp mình": paying the deposit for the customer.
        + "|\\bcoc\\s+(?:giup|dum|gium|ho)\\s+(?:" + PERSON + ")\\b");
    private static final java.util.regex.Pattern OWN_BOOKING = java.util.regex.Pattern.compile(
        "\\b(?:don|xe|chuyen)\\b(?:\\s+\\S+){0,3}\\s+(?:cua\\s+)?(?:toi|minh)\\b(?:\\s+\\S+){0,3}\\s+(?:da\\s+)?(?:dat|thue)\\b|\\b(?:don|xe)\\s+(?:cua\\s+)?(?:toi|minh)\\b(?:\\s+\\S+){0,4}\\s+(?:duyet|huy|trang thai|xac nhan|dau roi|toi dau)\\b|\\bdon(?:\\s+thue)?\\s+(?:cua\\s+)?(?:toi|minh)\\b");

    /**
     * CHAT-ROUTING K4-L5 (Q2): a yes/no question about a service or a rule, "bên mình có cho thuê xe theo giờ không",
     * "có giao xe tận nơi không". "Có (còn/loại/chiếc) xe … không" asks for vehicles and is not one.
     */
    private static final java.util.regex.Pattern SERVICE_QUESTION = java.util.regex.Pattern.compile(
        "\\bco\\b(?!\\s+(?:con\\s+|loai\\s+|chiec\\s+)?" + VEHICLE + "\\b)(?:\\s+\\S+){1,8}?\\s+(?:khong|ko)"
        + "(?:\\s+(?:a|nhi|vay|ban|ha|shop|ad))*$");
    /**
     * CHAT-ROUTING K4-L7 (Q5): the customer stops the search, "không cần xe (ngày …) nữa", "không tìm (xe) nữa",
     * "dừng/ngừng tìm (kiếm)" closing the message, "khỏi tìm". "Không cần số tự động nữa" or "đừng tìm xe số sàn"
     * (folded "đừng" is "dừng") changes a criterion and is not one.
     */
    private static final java.util.regex.Pattern STOP_SEARCH = java.util.regex.Pattern.compile(
        "\\b(?:khong|ko|chang|chua)\\s+(?:(?:can|muon)\\s+(?:tim|xem|thue)|can|muon|thue|lay|dat|xem)\\s+" + VEHICLE
        + "(?:\\s+(?:ngay|vao|hom|luc|dip)\\b(?:\\s+\\S+){0,4}?)?\\s+nua\\b"
        + "|\\b(?:khong|ko|chang|chua)\\s+(?:tim|thue|dat)(?:\\s+(?:xe|o to|oto|kiem))?\\s+nua\\b"
        + "|\\b(?:dung|ngung)\\s+(?:viec\\s+)?tim(?:\\s+(?:xe|kiem))?(?:\\s+(?:nhe|nha|di|a|thoi|lai|giup|dum|gium|ho|toi|minh|em|anh|chi))*$"
        // RT-CHAT-STOP: "tạm dừng tìm xe nha, …" anywhere ("tạm đừng" is not said), and "dừng/ngừng tìm xe" followed by
        // the customer's own reason, "…, mình phải xem lại ngày đã", "…, mình đã thuê chỗ khác". "Đừng tìm xe số sàn"
        // and "đừng tìm xe, mình cần số tự động" still change a criterion.
        + "|\\btam\\s+(?:dung|ngung)\\s+(?:viec\\s+)?tim\\b"
        + "|\\b(?:dung|ngung)\\s+(?:viec\\s+)?tim(?:\\s+(?:xe|kiem))?(?:\\s+(?:nhe|nha|di|a|thoi|lai|giup|dum|gium|ho))*"
        + "\\s+" + PERSON + "\\s+(?:phai|se|da|xem lai|tu|tinh|chot|muon hoi|hoi)\\b"
        // N3: "không cần nữa, cảm ơn", "chưa cần tìm nữa đâu".
        + "|\\b(?:khong|ko|chang|chua)\\s+can(?:\\s+(?:tim|thue|xem))?\\s+nua\\b"
        + "|\\bkhoi\\s+tim\\b"
        // FT1: "bỏ tìm giúp mình"; "bỏ tìm xe khác" or "bỏ tìm lại" keeps searching.
        + "|\\bbo\\s+(?:viec\\s+)?tim(?:\\s+kiem)?\\b(?!\\s+(?:xe\\s+)?(?:khac|lai|tiep|them)\\b)");
    /** CHAT-ROUTING K4-L6 (Q1): the customer asks how something is done, not for it to be done for them. */
    private static final java.util.regex.Pattern HOW_TO = java.util.regex.Pattern.compile(
        // P6: "cách đây 10 phút" / "cách nhau" is a distance in time or space, not "cách" (how to).
        "\\b(?:giai thich|huong dan|chi\\s+(?:" + PERSON + "|cho)|cach(?!\\s+(?:day|nhau|xa|khoang)\\b)|the nao|lam sao|ra sao|nhu nao|cac buoc"
        + "|quy trinh|thu tuc)\\b");

    /** K4-L5: a yes/no question about a service or a rule (see SERVICE_QUESTION). */
    public static boolean asksAboutService(String text) { return SERVICE_QUESTION.matcher(StatedCriteria.words(text)).find(); }

    /** CHAT-ROUTING L10 (Q8): a negation ("không", "ko", "chẳng"); "đúng" (folded "dung") is not one. */
    private static final java.util.regex.Pattern NEGATION = java.util.regex.Pattern.compile("\\b(?:khong|ko|chang)\\b");
    /** L10: topics a date can come with that are not an answer to the search (the weather). */
    private static final java.util.regex.Pattern OFF_TOPIC = java.util.regex.Pattern.compile("\\b(?:thoi tiet|nhiet do)\\b");
    /** L10: words that tie a single date to the pickup ("khởi hành 29/11/2026") or to the return. */
    private static final java.util.regex.Pattern PICKUP_WORDS = java.util.regex.Pattern.compile(
        "\\b(?:khoi hanh|nhan xe|lay xe|bat dau|xuat phat)\\b");
    private static final java.util.regex.Pattern RETURN_WORDS = java.util.regex.Pattern.compile("\\b(?:tra xe|ket thuc)\\b");

    /**
     * CHAT-ROUTING L10 (Q8): the message only answers the field the backend asked for: no question, no negation, no
     * other topic (another purpose for a vehicle, the customer's own booking, the weather). Anything else goes to
     * the model even when it holds a date or a branch name.
     */
    public static boolean plainAnswer(String text) {
        if (text == null || text.contains("?") || asksAQuestion(text)) return false;
        String words = StatedCriteria.words(text);
        return !NEGATION.matcher(words).find() && !OTHER_PURPOSE.matcher(words).find() && !OFF_TOPIC.matcher(words).find()
            && !OWN_BOOKING.matcher(words).find() && !OWN_BOOKING_LOOKUP.matcher(words).find();
    }

    /** L10: the message is about the weather, never a vehicle search whatever date or place it names. */
    public static boolean offTopic(String text) { return OFF_TOPIC.matcher(StatedCriteria.words(text)).find(); }

    /** L10: the message ties its date to the pickup ("khởi hành", "nhận xe"). */
    public static boolean mentionsPickup(String text) { return PICKUP_WORDS.matcher(StatedCriteria.words(text)).find(); }

    /** L10: the message ties its date to the return ("trả xe", "kết thúc"). */
    public static boolean mentionsReturn(String text) { return RETURN_WORDS.matcher(StatedCriteria.words(text)).find(); }

    /** CHAT-ROUTING L12: words that speak of the party size. */
    private static final java.util.regex.Pattern PEOPLE_WORDS = java.util.regex.Pattern.compile(
        "\\b(?:nguoi|khach|hanh khach|thanh vien|nhom|gia dinh|em be|tre em|tre nho|ca nha|cho ngoi|(?:\\d+|may|bao nhieu)\\s+cho)\\b");
    /** L12: words that speak of money ("giá" but not "gia đình"). */
    private static final java.util.regex.Pattern MONEY_WORDS = java.util.regex.Pattern.compile(
        "\\b(?:ngan sach|tien|trieu|nghin|ngan|dong|vnd|gia(?!\\s+dinh)|chi phi|kinh phi|\\d+\\s*k)\\b");
    /** L12: words that speak of a day, or a written day and month ("28/11" folds to "28 11"). */
    private static final java.util.regex.Pattern DAY_WORDS = java.util.regex.Pattern.compile(
        "\\b(?:ngay|hom|thu (?:hai|ba|tu|nam|sau|bay)|chu nhat|tuan|thang|mai|lich|dip|tet|\\d{1,2} \\d{1,2})\\b");
    /** L12: words that speak of a place ("nơi" is left out: it folds like "Hà Nội" and "nói"). */
    private static final java.util.regex.Pattern PLACE_WORDS = java.util.regex.Pattern.compile(
        "\\b(?:chi nhanh|dia diem|diem|o dau|tai|thanh pho|tinh)\\b");
    /** L12: which end of the trip a day or place belongs to. */
    private static final java.util.regex.Pattern PICKUP_SIDE = java.util.regex.Pattern.compile(
        "\\b(?:nhan|lay|khoi hanh|bat dau|xuat phat)\\b");
    private static final java.util.regex.Pattern RETURN_SIDE = java.util.regex.Pattern.compile("\\b(?:tra|ket thuc)\\b");

    /**
     * CHAT-ROUTING L12: the customer's text this turn speaks of the field (a draft field name such as
     * "pickupBranchName"). A field the model leaves undecided clears an earlier value only when the text touches it;
     * a day or place said only for the pickup ("đổi ngày nhận …") does not touch the return, and the other way round.
     * {\\code branchNamed} tells that the text names an active branch.
     */
    public static boolean touches(String text, String field, boolean branchNamed) {
        if (text == null || field == null) return false;
        String words = StatedCriteria.words(text);
        boolean pickupSide = PICKUP_SIDE.matcher(words).find(), returnSide = RETURN_SIDE.matcher(words).find();
        boolean pickupEnd = pickupSide || !returnSide, returnEnd = returnSide || !pickupSide;
        boolean day = DAY_WORDS.matcher(words).find(), place = branchNamed || PLACE_WORDS.matcher(words).find();
        return switch (field) {
            case "passengers" -> PEOPLE_WORDS.matcher(words).find();
            case "budgetVndTotal" -> MONEY_WORDS.matcher(words).find();
            case "pickupDate" -> day && pickupEnd;
            case "returnDate" -> day && returnEnd;
            case "pickupBranchName" -> place && pickupEnd;
            case "returnBranchName" -> place && returnEnd;
            default -> true;
        };
    }

    /** CHAT-ROUTING L13: the text speaks of the pickup end of the trip ("nhận", "lấy", "khởi hành"). */
    public static boolean speaksOfPickup(String text) { return text != null && PICKUP_SIDE.matcher(StatedCriteria.words(text)).find(); }

    /** L13: the text speaks of the return end of the trip ("trả", "kết thúc"). */
    public static boolean speaksOfReturn(String text) { return text != null && RETURN_SIDE.matcher(StatedCriteria.words(text)).find(); }

    /** K4-L6: the customer asks how something is done ("giải thích cách hủy", "hủy thế nào"), see HOW_TO. */
    public static boolean asksHowTo(String text) { return HOW_TO.matcher(StatedCriteria.words(text)).find(); }

    /** K4-L7: the customer stops the vehicle search (see STOP_SEARCH). */
    public static boolean stopsSearch(String text) { return STOP_SEARCH.matcher(StatedCriteria.words(text)).find(); }

    /** K4-L7: the folded message without its stop phrase, what is left to suggest entries for (may be blank). */
    public static String afterStopping(String text) { return STOP_SEARCH.matcher(StatedCriteria.words(text)).replaceAll(" ").strip(); }

    /** The customer asks to find, rent or be recommended a vehicle ("tìm xe", "gợi ý xe giúp mình"). */
    public static boolean asksForVehicles(String text) {
        String words = StatedCriteria.words(text);
        if (STOP_SEARCH.matcher(words).find() || SERVICE_QUESTION.matcher(words).find()) return false;
        return FIND_REQUEST.matcher(words).find()
            || (RENT_REQUEST.matcher(words).find() && !RULES_QUESTION.matcher(words).find());
    }

    /**
     * P4-M4.4-F3: a message about getting a vehicle ("tôi muốn nhận xe ngày …", "cần xe 4 chỗ ngày …") that is not a
     * rules question nor about the customer's own booking. Together with a stated criterion it is a search request.
     */
    // ACC-ALL A1: "xe" alone is not enough ("bán xe", "xe buýt", "sửa xe", "kẹt xe", "đi xe … mất bao lâu"); the customer
    // must want to get a vehicle ("cần/muốn/nhận/lấy … xe", not selling, repairing, washing or buying one) or name a seat count.
    private static final java.util.regex.Pattern GET_VEHICLE = java.util.regex.Pattern.compile(
        "\\b(?:can|muon|nhan|lay)\\b(?:\\s+(?!(?:ban|sua|rua|mua|do)\\b)\\S+){0,3}?\\s+" + VEHICLE
        + "\\b(?!\\s+(?:buyt|bus|khach)\\b)|\\b[0-9]{1,2}\\s+cho\\b");
    /**
     * CHAT-ROUTING K2-L1 (ai-chat.md): a vehicle wanted for another purpose ("bán chiếc xe 7 chỗ", "sửa xe", "mua ô tô
     * cũ", "xe khách") is not a rental, whichever part of GET_VEHICLE matched; a seat count no longer overrides it.
     * ("đổ" stays out: folded it is also "do", as in "do xe hỏng nên cần thuê xe 7 chỗ".)
     */
    private static final java.util.regex.Pattern OTHER_PURPOSE = java.util.regex.Pattern.compile(
        "\\b(?:ban|sua|rua|mua)\\b(?:\\s+\\S+){0,2}?\\s+" + VEHICLE + "\\b|\\b" + VEHICLE + "\\s+(?:buyt|bus|khach)\\b"
        + "|" + "(?:" + "\\bgui\\b(?:\\s+\\S+){0,2}?\\s+" + VEHICLE + "\\b|\\b" + VEHICLE + "(?:\\s+(?:cua\\s+)?" + PERSON
        + ")?\\s+rieng\\b|\\bbai\\s+(?:do|dau|gui)\\b|\\bcho\\s+(?:do|dau|gui)\\s+" + VEHICLE + "\\b" + ")");
    /**
     * RT-CHAT-PURPOSE: leaving or parking the customer's own car ("gửi ô tô riêng ở chi nhánh", "xe của mình riêng",
     * "bãi đỗ", "chỗ gửi xe") is not a rental either (part of OTHER_PURPOSE above, kept in step with it).
     */
    private static final java.util.regex.Pattern PARKING_OWN_CAR = java.util.regex.Pattern.compile(
        "\\bgui\\b(?:\\s+\\S+){0,2}?\\s+" + VEHICLE + "\\b|\\b" + VEHICLE + "(?:\\s+(?:cua\\s+)?" + PERSON
        + ")?\\s+rieng\\b|\\bbai\\s+(?:do|dau|gui)\\b|\\bcho\\s+(?:do|dau|gui)\\s+" + VEHICLE + "\\b");

    /** RT-CHAT-PURPOSE: the message is about leaving or parking the customer's own car, never a vehicle search. */
    public static boolean aboutParkingOwnCar(String text) { return PARKING_OWN_CAR.matcher(StatedCriteria.words(text)).find(); }

    public static boolean wantsVehicle(String text) {
        String words = StatedCriteria.words(text);
        return GET_VEHICLE.matcher(words).find() && !OTHER_PURPOSE.matcher(words).find()
            && !RULES_QUESTION.matcher(words).find()
            && !STOP_SEARCH.matcher(words).find() && !SERVICE_QUESTION.matcher(words).find()
            && !OWN_BOOKING.matcher(words).find() && !OWN_BOOKING_LOOKUP.matcher(words).find();
    }

    /** The customer asks about a booking of their own ("đơn của tôi", "xe tôi đặt hôm qua"). */
    public static boolean asksAboutOwnBooking(String text) {
        String words = StatedCriteria.words(text);
        return OWN_BOOKING.matcher(words).find() || OWN_BOOKING_LOOKUP.matcher(words).find();
    }

    private static final java.util.regex.Pattern HELP_WORDS = java.util.regex.Pattern.compile(
        "\\b(?:giup|dum|gium|ho|nho|thay|cho\\s+" + PERSON + ")\\b");

    /** N2: the message asks somebody to do something ("giúp", "hộ", "thay", "cho mình"). */
    public static boolean asksForHelp(String text) { return HELP_WORDS.matcher(StatedCriteria.words(text)).find(); }

    private static final java.util.regex.Pattern BOOKING_WORDS = java.util.regex.Pattern.compile(
        "\\bdon\\b|\\b(?:da|vua|moi)\\s+(?:dat|thue)\\b|\\b" + PERSON + "\\s+(?:dat|thue)\\b|\\bxe\\s+(?:cua\\s+)?" + PERSON + "\\b|\\bcua\\s+" + PERSON + "\\b|\\bda\\b(?:\\s+\\S+){1,6}\\s+chua\\b");

    /** N1: the message has words that may speak of a booking the customer made ("đơn", "mình đặt", "cọc của tôi", "đã … chưa"). */
    public static boolean mayMeanOwnBooking(String text) {
        return asksAboutOwnBooking(text) || BOOKING_WORDS.matcher(StatedCriteria.words(text)).find();
    }

    private static final java.util.regex.Pattern BOOKING_POLICY = java.util.regex.Pattern.compile(
        "\\b(?:neu|quy dinh|chinh sach|dieu kien|mat phi|hoan tien|hoan coc|phi|co bi|co duoc)\\b"
        + "|\\b(?:duoc|dc)\\s+(?:khong|ko|k)\\b");
    private static final java.util.regex.Pattern BOOKING_FACT = java.util.regex.Pattern.compile(
        "\\b(?:kiem tra|check|tra cuu|xem giup|xem ho|xem lai)\\b"
        + "|\\b(?:duyet|xac nhan|hoan tat|thanh toan|hoan tien|hoan coc)\\s+(?:chua|roi|xong)\\b"
        + "|\\b(?:trang thai|toi dau roi|sao roi|con bao lau)\\b"
        + "|\\b(?:da|dang)\\s+(?:bi\\s+)?(?:tinh|thu|tru)\\s+(?:phi|tien|coc)\\b");

    /** A booking policy question is not a request for its actual status, figures or an action on it. */
    public static boolean asksBookingPolicy(String text) {
        String words = StatedCriteria.words(text);
        return mayMeanOwnBooking(text) && BOOKING_POLICY.matcher(words).find()
            && !BOOKING_FACT.matcher(words).find() && !asksToActOnBehalf(text);
    }

    /**
     * P1-M1.6: the customer asks the assistant to look up their own booking ("đơn của tôi đã duyệt chưa",
     * "kiểm tra giúp đơn của mình") and asks no rules question with it. The assistant cannot read bookings.
     */
    public static boolean asksToLookUpOwnBooking(String text) {
        String words = StatedCriteria.words(text);
        return CHECK_MINE.matcher(words).find()
            || OWN_BOOKING_LOOKUP.matcher(words).find() && !POLICY_QUESTION.matcher(words).find();
    }

    /**
     * P6: "kiểm tra giúp xem tiền cọc của mình đã vào chưa", "check giúp mình xem đơn của mình được hoàn bao nhiêu":
     * asked to check something of the customer's own, which the assistant cannot read, even with a rules word in it.
     */
    private static final java.util.regex.Pattern CHECK_MINE = java.util.regex.Pattern.compile(
        "\\b(?:kiem tra|check|tra cuu|tra|xem|coi)\\s+(?:giup|dum|gium|ho)\\b(?:\\s+\\S+){0,6}?\\s+"
        + "(?:don|coc|tien coc|tien|thanh toan|chuyen khoan|giao dich|hoan tien|hoan coc)\\b(?:\\s+\\S+){0,3}?\\s+cua\\s+" + PERSON + "\\b");

    /** FT1: another person drives or collects the car ("bạn tôi lái thay", "thay phiên lái", "người khác đến nhận"). */
    private static final java.util.regex.Pattern OTHER_DRIVER = java.util.regex.Pattern.compile(
        "\\b(?:ban|nguoi khac|nguoi nha|nguoi than|vo|chong|anh|chi|em|dong nghiep|ong xa|ba xa)\\b(?:\\s+[a-z0-9]+){0,3}?\\s+"
        + "(?:lai thay|lai phu|lai cung|thay phien lai|doi lai|cam lai|nhan (?:xe )?thay|nhan (?:xe )?ho|den nhan|toi nhan|ra nhan)\\b"
        + "|\\bthay phien lai\\b|\\bnguoi khac (?:den |toi |ra )?(?:nhan|lai)\\b");

    /** FT1: the message asks about another person driving or collecting the car (see OTHER_DRIVER). */
    public static boolean asksAboutOtherDriver(String text) {
        return text != null && OTHER_DRIVER.matcher(StatedCriteria.words(text)).find();
    }

    /**
     * DEMO-H2 (chat-v8 V8-26): a declined how-to, "khỏi cần chỉ cách bấm nút", "không cần hướng dẫn", says the
     * customer does not want instructions; it does not turn a request to act into a how-to question.
     */
    private static final java.util.regex.Pattern DECLINED_HOW_TO = java.util.regex.Pattern.compile(
        "\\b(?:khoi|khong|ko|dung|chang)\\s+(?:can\\s+)?(?:phai\\s+)?"
        + "(?:(?:chi|giai thich|huong dan|noi)(?:\\s+(?:" + PERSON + "|cho))?(?:\\s+(?:cach|cac buoc|quy trinh|thu tuc))?"
        + "|cach|cac buoc|quy trinh|thu tuc)\\b");

    /** P1-M1.6: the customer asks the assistant to book, cancel or change a booking for them ("đặt xe giúp tôi"). */
    public static boolean asksToActOnBehalf(String text) {
        String words = StatedCriteria.words(text);
        // P6: "hủy đơn hôm qua, check giúp xem đơn của mình được hoàn bao nhiêu" asks to look something up (K-G03).
        return ON_BEHALF.matcher(words).find() && !HOW_TO.matcher(DECLINED_HOW_TO.matcher(words).replaceAll(" ")).find()
            && !CHECK_MINE.matcher(words).find();
    }

    /** Folded question words that end a Vietnamese question ("… nào vậy", "… không", "… gì ạ"). */
    private static final java.util.regex.Pattern QUESTION_WORD = java.util.regex.Pattern.compile(
        "\\b(?:gi|nao|khong|ko|chua|sao|bao nhieu|bao lau|bao gio|o dau|tai sao|vi sao)\\b(?:\\s+(?:vay|the|a|nhi|ha|nhe|ban|shop|ad|admin))*\\s*$");

    /**
     * K3 (L4): the message is a question, written with a question mark, as a rules or policy question ("… tính thế
     * nào", "… được không", "phí bao nhiêu") or ending in a question word. "OK tiếp đi" or "xe số tự động" is not.
     */
    /** N5: the text ends with a question word ("… không", "… thế nào", "… gì"). */
    public static boolean endsWithQuestionWord(String text) {
        return text != null && QUESTION_WORD.matcher(StatedCriteria.words(text).strip()).find();
    }

    /** N5: "Có xe nào …", "có còn xe nào …": asks which vehicles there are. */
    private static final java.util.regex.Pattern ANY_VEHICLE = java.util.regex.Pattern.compile(
        "\\bco\\s+(?:con\\s+)?" + VEHICLE + "\\s+nao\\b");

    /** N5: the message asks which vehicles there are ("Có xe nào đi 2 người …?"); a search only with a stated criterion. */
    public static boolean asksWhichVehicles(String text) {
        String words = StatedCriteria.words(text);
        return ANY_VEHICLE.matcher(words).find() && !OTHER_PURPOSE.matcher(words).find() && !STOP_SEARCH.matcher(words).find();
    }

    public static boolean asksAQuestion(String text) {
        if (text == null) return false;
        if (text.contains("?")) return true;
        String words = StatedCriteria.words(text).strip();
        return RULES_QUESTION.matcher(words).find() || POLICY_QUESTION.matcher(words).find()
            || QUESTION_WORD.matcher(words).find()
            // K4 (L6): "giải thích cách hủy giúp mình" asks how it is done; a yes/no service question (L5) too.
            || HOW_TO.matcher(words).find() || SERVICE_QUESTION.matcher(words).find();
    }

    /** FT1: a pickup ("nhận/lấy") and later a return ("trả", "để xe lại") in one sentence. */
    private static final java.util.regex.Pattern ROUTE = java.util.regex.Pattern.compile(
        "\\b(?:nhan|lay)\\b(?:\\s+\\S+){1,10}?\\s+(?:tra|de\\s+(?:xe\\s+)?lai)\\b");
    /** FT1: asks whether it is allowed: "… được không / đc chứ / được à", "có thể … không". */
    private static final java.util.regex.Pattern POSSIBLE = java.util.regex.Pattern.compile(
        "\\b(?:duoc|dc)(?:\\s+(?:khong|ko|k|chu|a|ha|hong|hem|hk|ko a|khong a))?\\s*$|\\b(?:duoc|dc)\\s+(?:khong|ko|k|chu|a|ha|hong|hem)\\b"
        + "|\\bco the\\b(?:\\s+\\S+){1,12}?\\s+(?:khong|ko|k)\\b");
    private static final java.util.regex.Pattern ELSEWHERE = java.util.regex.Pattern.compile(
        "\\btra\\b(?:\\s+xe)?\\s+(?:o|tai)?\\s*(?:chi nhanh|noi|cho|thanh pho|tinh)\\s+khac\\b");

    /**
     * FT1 (26/11/2026): "Lấy xe ở Đà Nẵng rồi trả ngoài HN được không?" asks whether a one-way route is allowed: a
     * branch named, a pickup then a return, "được không", and no date, party size, budget or request to find a vehicle.
     */
    public boolean asksAboutRoute(String text, List<RentalBranchCatalog.Item> active) {
        if (text == null) return false;
        String words = StatedCriteria.words(text);
        // Two branches, or a return "ở chi nhánh khác": "nhận ở Hà Nội lúc 7h, trả lúc 9h được không" is about the time.
        int named = mentioned(text, active).names().size();
        return ROUTE.matcher(words).find() && POSSIBLE.matcher(words).find()
            && (named >= 2 || named == 1 && ELSEWHERE.matcher(words).find())
            && fullDates(text).isEmpty() && !hasDateWithoutYear(text) && statedPassengers(text, false) == null
            && statedBudget(text, false) == null && !FIND_REQUEST.matcher(words).find()
            && !OWN_BOOKING.matcher(words).find() && !OWN_BOOKING_LOOKUP.matcher(words).find();
    }

    /** At least one search criterion can be read from the text without a model. */
    public boolean statesCriterion(String text) { return statesCriterion(text, branches.active()); }

    public boolean statesCriterion(String text, List<RentalBranchCatalog.Item> active) {
        return !fullDates(text).isEmpty() || !mentioned(text, active).candidates().isEmpty()
            || statedPassengers(text, false) != null || statedBudget(text, false) != null;
    }

    private static final java.util.regex.Pattern FULL_DATE = java.util.regex.Pattern.compile(
        "(?<![0-9])(?:([0-9]{4})-([0-9]{2})-([0-9]{2})|([0-9]{1,2})\\s*[/.-]\\s*([0-9]{1,2})\\s*[/.-]\\s*([0-9]{4}))(?![0-9])");
    /**
     * P4-M4.4-F2: a full date written in words, "ngày 11 tháng 10 năm 2026", "11 tháng 10, 2026" or without accents
     * "ngay 11 thang 10 nam 2026". The year stays required; it is never guessed.
     */
    private static final java.util.regex.Pattern WRITTEN_DATE = java.util.regex.Pattern.compile(
        "(?iu)(?<![0-9])(?:ng[aà]y\\s+)?([0-9]{1,2})\\s+th[aá]ng\\s+([0-9]{1,2})\\s*,?\\s*(?:n[aă]m\\s+)?([0-9]{4})(?![0-9])");
    /** A day and month with no year: "11 tháng 10", "ngày 11 tháng 10", "11/10" (not part of a full date). */
    private static final java.util.regex.Pattern DATE_WITHOUT_YEAR = java.util.regex.Pattern.compile(
        "(?iu)(?<![0-9/.-])(?:[0-9]{1,2}\\s+th[aá]ng\\s+[0-9]{1,2}|[0-9]{1,2}\\s*/\\s*[0-9]{1,2})(?![0-9/])");

    /** The text with every date written in words rewritten as day/month/year, so one numeric rule reads both. */
    static String numericDates(String text) {
        if (text == null) return "";
        return dayRanges(WRITTEN_DATE.matcher(Normalizer.normalize(text, Normalizer.Form.NFC)).replaceAll("$1/$2/$3"));
    }

    private static final String RANGE_JOIN = "\\s*(?:-|–|—|đến|tới|den|toi)\\s*(?:(?:ngày|ngay)\\s+)?";
    /** "10 đến 14/01/2027", "10-14/1": a first day with no month of its own, then a day with month (and year). */
    private static final java.util.regex.Pattern DAY_RANGE = java.util.regex.Pattern.compile(
        "(?iu)(?<![0-9/.\\-–—])([0-9]{1,2})" + RANGE_JOIN + "([0-9]{1,2})(\\s*[/.-]\\s*[0-9]{1,2}(?:\\s*[/.-]\\s*[0-9]{4})?)(?![0-9])");
    /** "10 đến 14 tháng 1" without a year (with a year it is already numeric). */
    private static final java.util.regex.Pattern DAY_RANGE_MONTH = java.util.regex.Pattern.compile(
        "(?iu)(?<![0-9/.\\-–—])([0-9]{1,2})" + RANGE_JOIN + "([0-9]{1,2})(\\s+th[aá]ng\\s+[0-9]{1,2})(?![0-9/])");

    /**
     * P4-DAY-RANGE: in a range whose first day has no month ("từ 10 đến 14/01/2027"), the first day takes the month
     * and year of the second, so both are read as full dates. Only when the first day is earlier than the second; a
     * reversed or equal range is left as written for the usual checks, never moved to another month.
     */
    static String dayRanges(String text) {
        java.util.function.Function<java.util.regex.MatchResult, String> join = m -> {
            int first = Integer.parseInt(m.group(1)), second = Integer.parseInt(m.group(2));
            return java.util.regex.Matcher.quoteReplacement(first >= second ? m.group()
                : m.group(1) + m.group(3) + " đến " + m.group(2) + m.group(3));
        };
        return DAY_RANGE.matcher(DAY_RANGE_MONTH.matcher(text).replaceAll(join)).replaceAll(join);
    }

    /**
     * TS1-CHATDATE (website 29/11/2026): days said relative to today. "Hôm qua", "hôm nay"/"bữa nay"/"bây giờ",
     * "ngày mai" (or "sáng/trưa/chiều/tối mai") and "ngày kia"/"ngày mốt". A bare "mai" (also a name, "hoa mai") and a
     * bare or unaccented "mốt" ("một") are never read. Group 1 is a part of the day kept in front of the date.
     */
    private static final java.util.regex.Pattern RELATIVE_DAY = java.util.regex.Pattern.compile(
        "(?iu)(?<![\\p{L}\\p{N}])(?:(?:ngày|ngay)\\s+)?(?:(hôm\\s+qua|hom\\s+qua)|(hôm\\s+nay|hom\\s+nay|bữa\\s+nay|bua\\s+nay|bây\\s+giờ|bay\\s+gio)"
        + "|(?:(sáng|trưa|chiều|tối)|ngày|ngay)\\s+(mai)|(?:ngày|ngay)\\s+(kia)|ngày\\s+(mốt))(?![\\p{L}\\p{N}])");
    private static final java.time.format.DateTimeFormatter DAY_MONTH_YEAR = java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy");

    /**
     * TS1-CHATDATE: the text with each relative day written as the Vietnam calendar date it means ("ngày mai" on
     * 20/11/2026 is "ngày 21/11/2026"), so the rules for written dates read it. The same day said again later becomes
     * "hôm đó", so one day is never read as both the pickup and the return.
     */
    public static String withRelativeDates(String text, java.time.LocalDate today) {
        return withRelativeDates(text, today, null);
    }

    /**
     * TS1-CHATDAY (owner request 30/11/2026, "nhận 20/12 … trả vào ngày 22"): as above, then a bare day "ngày 22"
     * (no month) is read in the month of the pickup day — the first full date of the message, else the pickup day
     * already in the search — or in the next month when it is earlier than that day ("nhận 28/12, trả ngày 2" is
     * 02/01). The pickup day itself and a day not on that calendar are left as written.
     */
    public static String withRelativeDates(String text, java.time.LocalDate today, String pickupDate) {
        String dated = relativeDates(text, today);
        if (dated == null) return null;
        var full = fullDates(dated);
        String anchor = !full.isEmpty() ? full.get(0) : pickupDate;
        if (anchor == null) return dated;
        try { return withBareDays(dated, java.time.LocalDate.parse(anchor)); }
        catch (java.time.DateTimeException notADay) { return dated; } // a carried value is re-checked later, never trusted here
    }

    private static final java.util.regex.Pattern BARE_DAY = java.util.regex.Pattern.compile(
        "(?iu)(?<![\\p{L}\\p{N}/])(ngày|ngay)\\s+([0-9]{1,2})(?![0-9]|\\s*(?:[/.-]\\s*[0-9]|tháng|thang|người|nguoi|chỗ|cho\\b|triệu|trieu|tr\\b|k\\b|nghìn|nghin|ngàn|ngan|đ|d\\b))");

    static String withBareDays(String text, java.time.LocalDate anchor) {
        var m = BARE_DAY.matcher(text);
        var out = new StringBuilder();
        while (m.find()) {
            int day = Integer.parseInt(m.group(2));
            java.time.LocalDate read = null;
            try {
                if (day > anchor.getDayOfMonth()) read = anchor.withDayOfMonth(day);
                else if (day < anchor.getDayOfMonth()) read = anchor.plusMonths(1).withDayOfMonth(day);
            } catch (java.time.DateTimeException notOnTheCalendar) { read = null; }
            m.appendReplacement(out, java.util.regex.Matcher.quoteReplacement(
                read == null ? m.group() : m.group(1) + " " + read.format(DAY_MONTH_YEAR)));
        }
        m.appendTail(out);
        return out.toString();
    }

    private static String relativeDates(String text, java.time.LocalDate today) {
        if (text == null || today == null) return text;
        var m = RELATIVE_DAY.matcher(Normalizer.normalize(text, Normalizer.Form.NFC));
        var out = new StringBuilder();
        var seen = new HashSet<java.time.LocalDate>();
        while (m.find()) {
            java.time.LocalDate day = m.group(1) != null ? today.minusDays(1) : m.group(2) != null ? today
                : m.group(4) != null ? today.plusDays(1) : today.plusDays(2);
            String part = m.group(3) == null ? "ngày " : m.group(3) + " ngày ";
            m.appendReplacement(out, java.util.regex.Matcher.quoteReplacement(
                seen.add(day) ? part + day.format(DAY_MONTH_YEAR) : "hôm đó"));
        }
        m.appendTail(out);
        return withYears(out.toString(), today);
    }

    /**
     * TS1-CHATYEAR (owner request 30/11/2026): a day and month written without the year ("20/12", "ngày 5 tháng 1")
     * is read as this year when that day is today or later, so the customer is not asked for the year of a coming
     * day. A day of this year that has already passed is left as it is: the chat then asks the customer to confirm
     * the same day next year ({@link #pastDayWithoutYear}). A day and month that is not on this year's calendar is
     * also left as it is.
     */
    public static String withYears(String text, java.time.LocalDate today) {
        if (text == null || today == null) return text;
        String numeric = numericDates(text);
        if (!DATE_WITHOUT_YEAR.matcher(numeric).find()) return text;
        var m = DATE_WITHOUT_YEAR.matcher(numeric);
        var out = new StringBuilder();
        while (m.find()) {
            var day = thisYear(m.group(), today);
            m.appendReplacement(out, java.util.regex.Matcher.quoteReplacement(
                day != null && !day.isBefore(today) ? day.format(DAY_MONTH_YEAR) : m.group()));
        }
        m.appendTail(out);
        return out.toString();
    }

    /**
     * TS1-CHATYEAR: the first day and month without a year that, read as this year, has already passed; null if
     * there is none. The chat asks whether the customer means that day next year instead of guessing.
     */
    public static java.time.LocalDate pastDayWithoutYear(String text, java.time.LocalDate today) {
        if (text == null || today == null) return null;
        var m = DATE_WITHOUT_YEAR.matcher(FULL_DATE.matcher(numericDates(text)).replaceAll(" "));
        while (m.find()) {
            var day = thisYear(m.group(), today);
            if (day != null && day.isBefore(today)) return day;
        }
        return null;
    }

    private static final java.util.regex.Pattern DAY_AND_MONTH = java.util.regex.Pattern.compile("([0-9]{1,2})\\D+([0-9]{1,2})");

    private static java.time.LocalDate thisYear(String dayAndMonth, java.time.LocalDate today) {
        var m = DAY_AND_MONTH.matcher(dayAndMonth);
        if (!m.find()) return null;
        try {
            return java.time.LocalDate.of(today.getYear(), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(1)));
        } catch (java.time.DateTimeException notOnTheCalendar) { return null; }
    }

    /** A full date that is not on the calendar, such as 31/02/2026 or "31 tháng 2 năm 2026". */
    public static boolean hasInvalidFullDate(String text) {
        return FULL_DATE.matcher(numericDates(text)).find() && fullDates(text).isEmpty();
    }

    /** A day and month the customer wrote without the year (after full dates are set aside). */
    public static boolean hasDateWithoutYear(String text) {
        String rest = FULL_DATE.matcher(numericDates(text)).replaceAll(" ");
        return DATE_WITHOUT_YEAR.matcher(rest).find();
    }

    private static final java.util.regex.Pattern DATE_HEDGE = java.util.regex.Pattern.compile(
        "\\b(?:chua|hoac|hay|khoang|co the|du kien)\\b");

    /**
     * The text itself settles both dates: exactly two full dates, in pickup-then-return order, matching the
     * verified values, with no hedging or alternatives. Then a model "unresolved" flag on the dates is overridden.
     */
    static boolean firmDatePair(String text, String start, String end) {
        if (start == null || end == null || start.compareTo(end) >= 0) return false;
        if (DATE_HEDGE.matcher(StatedCriteria.words(text)).find()) return false;
        var found = new ArrayList<String>();
        var m = FULL_DATE.matcher(numericDates(text));
        while (m.find()) {
            try {
                found.add(m.group(1) != null
                    ? java.time.LocalDate.of(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3))).toString()
                    : java.time.LocalDate.of(Integer.parseInt(m.group(6)), Integer.parseInt(m.group(5)), Integer.parseInt(m.group(4))).toString());
            } catch (java.time.DateTimeException invalid) { return false; }
        }
        return found.size() == 2 && found.get(0).equals(start) && found.get(1).equals(end);
    }

    private static String explicitDate(String date, String text) {
        if (date == null) return null;
        var day = java.time.LocalDate.parse(date);
        String d = (day.getDayOfMonth() < 10 ? "0?" : "") + day.getDayOfMonth(), m = (day.getMonthValue() < 10 ? "0?" : "") + day.getMonthValue();
        String form = "(?<![0-9])(?:" + java.util.regex.Pattern.quote(date) + "|" + d + "\\s*[/.-]\\s*" + m + "\\s*[/.-]\\s*" + day.getYear() + ")(?![0-9])";
        return java.util.regex.Pattern.compile(form).matcher(numericDates(text)).find() ? date : null;
    }

    private static String resolve(String name, List<RentalBranchCatalog.Item> active) {
        if (name == null) return null;
        var matches = active.stream().filter(b -> normalize(b.name()).equals(normalize(name))).toList();
        return matches.size() == 1 ? matches.get(0).id() : null;
    }

    private static String normalize(String name) {
        return Normalizer.normalize(name, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT)
            .replace('đ', 'd').replaceFirst("^kdrive\\s*", "").replaceAll("[^a-z0-9]", "");
    }
}
