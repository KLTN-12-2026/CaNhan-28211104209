package com.carrental.modules.ai.chat;

import com.carrental.modules.ai.parser.CriteriaResolver;
import com.carrental.modules.booking.service.RentalBranchCatalog;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * A2.2 (13/12/2026): questions about where KDrive has branches ("Sài Gòn có chi nhánh không", "có những chi nhánh nào",
 * "Hội An nhận xe được không") are answered by the backend from the ACTIVE branches, without the model and without the
 * daily allowance. The wording is the backend's; places are named from a fixed list, never echoed from the message.
 * A search ("tìm xe ở Đà Nẵng", dates, party size, budget, "có xe nào") is not a branch question, and "nhận ở Đà Nẵng
 * được không" for an ACTIVE branch stays a search. Having a branch does not mean a vehicle is free; the reply says so.
 */
final class ChatBranchQuestions {
    static final String ENTRY = "K-D01";
    static final String NEXT_STEP =
        "Có chi nhánh chưa chắc còn xe trống. Bạn cho mình chi nhánh nhận, ngày nhận và ngày trả để mình tìm xe nhé.";

    private ChatBranchQuestions() {}

    /** Places a customer may name, by the name the reply uses; each alias is written without accents. */
    private static final Map<String, List<String>> PLACES = new LinkedHashMap<>();
    static {
        place("TP. Hồ Chí Minh", "thanh pho ho chi minh", "tp ho chi minh", "ho chi minh", "tp hcm", "tphcm", "hcm", "sai gon", "sg");
        place("Hà Nội", "ha noi");
        place("Đà Nẵng", "da nang");
        place("Huế", "thua thien hue", "hue");
        place("Hội An", "hoi an");
        place("Quảng Nam", "quang nam");
        place("Quảng Ngãi", "quang ngai");
        place("Quảng Trị", "quang tri");
        place("Quảng Bình", "quang binh", "dong hoi");
        place("Quy Nhơn", "quy nhon", "binh dinh");
        place("Nha Trang", "nha trang", "khanh hoa");
        place("Đà Lạt", "da lat", "lam dong");
        place("Phan Thiết", "phan thiet", "mui ne", "binh thuan");
        place("Vũng Tàu", "vung tau");
        place("Phú Quốc", "phu quoc");
        place("Cần Thơ", "can tho");
        place("Hải Phòng", "hai phong");
        place("Hạ Long", "ha long", "quang ninh");
        place("Ninh Bình", "ninh binh");
        place("Sa Pa", "sa pa", "sapa", "lao cai");
        place("Hà Giang", "ha giang");
        place("Nghệ An", "nghe an");
        place("Thanh Hóa", "thanh hoa");
        place("Buôn Ma Thuột", "buon ma thuot", "dak lak");
        place("Gia Lai", "gia lai", "pleiku");
        place("Kon Tum", "kon tum");
        place("Đồng Nai", "dong nai", "bien hoa");
        place("Bình Dương", "binh duong");
        place("Phú Yên", "phu yen", "tuy hoa");
    }

    private static void place(String name, String... aliases) { PLACES.put(name, List.of(aliases)); }

    private static final String ASKS = "(?:khong|ko|k|hong|hok|chua|ha|vay|the|nhi|a)";
    /** Provinces, cities or areas asked about as one group: "tỉnh", "tỉnh thành", "thành phố", "khu vực", … */
    private static final String AREAS = "(?:nhung |cac |may )?(?:tinh(?: thanh)?|thanh pho|tp|noi|khu vuc|dia phuong|vung) nao";
    /**
     * "những/các/mấy chi nhánh", "chi nhánh nào / ở đâu", "danh sách chi nhánh"; CHAT-BRANCH-LIST (18/12/2026):
     * "có chi nhánh ở những tỉnh nào", "chi nhánh nằm ở các thành phố nào", "tỉnh nào có chi nhánh".
     */
    private static final Pattern LIST = Pattern.compile("\\b(?:nhung|cac|may|bao nhieu) chi nhanh\\b"
        + "|\\bchi nhanh (?:nao|o dau|tai dau|o nhung dau)\\b|\\bdanh sach (?:cac )?chi nhanh\\b"
        + "|\\bchi nhanh(?: (?:cua )?kdrive)?(?: (?:nam|dat|hoat dong))? (?:o|tai) " + AREAS + "\\b"
        + "|\\b" + AREAS + " co chi nhanh\\b"
        // Round 2 (18/12/2026): where KDrive itself is, without "chi nhánh": "KDrive có ở những tỉnh nào",
        // "KDrive hoạt động ở đâu", "những tỉnh có KDrive".
        + "|\\bkdrive(?: (?:co mat|hoat dong|co))? (?:o|tai) (?:dau|nhung dau|" + AREAS + ")\\b"
        + "|\\b(?:nhung |cac |may )?(?:tinh(?: thanh)?|thanh pho|tp|noi|khu vuc|dia phuong|vung)(?: nao)? (?:co mat|co) kdrive\\b");
    /** "X có chi nhánh không", "có chi nhánh ở X không". */
    private static final Pattern EXISTS = Pattern.compile("\\bco chi nhanh\\b");
    /** "nhận/lấy/thuê/trả xe ở X được không". */
    private static final Pattern PICKUP = Pattern.compile("\\b(?:nhan|lay|thue|tra)\\b");
    private static final Pattern POSSIBLE = Pattern.compile("\\b(?:duoc|dc)\\b");
    private static final Pattern QUESTION = Pattern.compile("\\b(?:khong|ko|k|hong|hok|chua)\\b|\\b" + ASKS + "$");
    /** Asking for vehicles makes it a search. */
    private static final Pattern FIND = Pattern.compile(
        "\\b(?:tim|co xe|xe nao|xe trong|con xe|book|dat xe|dat cho)\\b|\\b[0-9]+ ?(?:c|cho|nguoi)\\b");

    enum Kind { LIST, PLACE }

    /** {@code place} is the name the reply uses, null for a list question; {@code branch} the ACTIVE branch it names. */
    record Question(Kind kind, String place, RentalBranchCatalog.Item branch) {}

    /** A cheap look at the words alone: only then are the ACTIVE branches read. */
    static boolean cue(String message) {
        if (message == null) return false;
        String w = words(message);
        return LIST.matcher(w).find() || EXISTS.matcher(w).find() || PICKUP.matcher(w).find() && POSSIBLE.matcher(w).find();
    }

    /** The branch question the message asks, or null when it asks something else (a search, the route rule, …). */
    static Question read(String message, List<RentalBranchCatalog.Item> active) {
        if (!cue(message)) return null;
        String w = words(message);
        if (FIND.matcher(w).find() || !CriteriaResolver.fullDates(message).isEmpty() || CriteriaResolver.hasDateWithoutYear(message)
            || CriteriaResolver.statedPassengers(message, false) != null || CriteriaResolver.statedBudget(message, false) != null)
            return null;
        var named = named(w, active);
        var branches = new CriteriaResolver(null).mentioned(message, active).candidates();
        if (LIST.matcher(w).find()) return new Question(Kind.LIST, null, null);
        if (!QUESTION.matcher(w).find()) return null;
        if (EXISTS.matcher(w).find()) {
            if (named.size() == 1) {
                var place = named.get(0);
                return new Question(Kind.PLACE, place, branchFor(place, active, branches));
            }
            if (named.isEmpty() && branches.size() == 1)
                return new Question(Kind.PLACE, branches.get(0).name(), branches.get(0));
            return new Question(Kind.LIST, null, null);
        }
        // "nhận ở Đà Nẵng được không" names an ACTIVE branch: that is a search, as before.
        if (!branches.isEmpty() || named.size() != 1) return null;
        var place = named.get(0);
        if (branchFor(place, active, branches) != null) return null;
        return new Question(Kind.PLACE, place, null);
    }

    /** The reply: what the backend knows about the place and the ACTIVE branches, then the approved rule. */
    static String reply(Question q, List<RentalBranchCatalog.Item> active, String rule) {
        var names = active.stream().map(RentalBranchCatalog.Item::name).distinct().toList();
        String list = names.isEmpty() ? "Hiện hệ thống chưa có chi nhánh KDrive nào đang hoạt động."
            : "Các chi nhánh KDrive đang hoạt động: " + String.join(", ", names) + ".";
        var parts = new ArrayList<String>();
        if (q.kind() == Kind.LIST) parts.add(list);
        else if (q.branch() != null) {
            parts.add("Có, chi nhánh " + q.branch().name() + " đang hoạt động.");
            if (names.size() > 1) parts.add(list);
        } else {
            parts.add("Hiện KDrive chưa có chi nhánh ở " + q.place() + ".");
            parts.add(list);
        }
        String head = String.join(" ", parts);
        var out = new ArrayList<String>();
        out.add(head);
        if (rule != null && !rule.isBlank()) out.add(rule);
        if (!names.isEmpty()) out.add(NEXT_STEP);
        return String.join("\n\n", out);
    }

    /** The places from the fixed list that the words name (the longest alias wins inside a name, "da nang" not "nang"). */
    private static List<String> named(String w, List<RentalBranchCatalog.Item> active) {
        var found = new ArrayList<String>();
        for (var e : PLACES.entrySet())
            for (String alias : e.getValue())
                if (Pattern.compile("(?<![a-z0-9])" + Pattern.quote(alias) + "(?![a-z0-9])").matcher(w).find()) {
                    found.add(e.getKey());
                    break;
                }
        return found;
    }

    /** The ACTIVE branch at a place: one whose name carries an alias of the place. */
    private static RentalBranchCatalog.Item branchFor(String place, List<RentalBranchCatalog.Item> active,
                                                      List<RentalBranchCatalog.Item> mentioned) {
        var aliases = PLACES.get(place);
        var at = active.stream().filter(b -> {
            String bw = words(b.name());
            return aliases.stream().anyMatch(a -> Pattern.compile("(?<![a-z0-9])" + Pattern.quote(a) + "(?![a-z0-9])").matcher(bw).find());
        }).toList();
        if (!at.isEmpty()) return at.get(0);
        // A branch the message names by its initials ("ĐN") is the place only when its name carries the place.
        return mentioned.stream().filter(b -> b.name() != null && words(b.name()).contains(aliases.get(0))).findFirst().orElse(null);
    }

    static String words(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFD).replaceAll("\\p{M}", "")
            .toLowerCase(Locale.ROOT).replace('đ', 'd').replaceAll("[^a-z0-9]+", " ").strip();
    }
}
