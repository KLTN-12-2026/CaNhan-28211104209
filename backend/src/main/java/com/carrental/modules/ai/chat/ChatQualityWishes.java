package com.carrental.modules.ai.chat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * P8 (owner, 12/12/2026): quality wishes in the customer's words, read by rules (no model). Three wishes map to the
 * amenity tags Admin attaches to cars; other quality wishes are recognised only to say the chat cannot sort by them yet.
 *
 * <p>P8-RULES (13/12/2026): the message is read part by part (split at punctuation and at "nhưng", "chỉ cần", "vẫn
 * cần", "mà cần"), so "không cần", "khỏi", "bỏ" decline only the wishes said in their own part. A bad quality said
 * with a negation ("đừng chọn cốp bé", "không ngốn xăng") is the wish itself; "không phải không cần" is a wish; a part
 * asking what a word means or where to tap on screen is not a wish.
 */
final class ChatQualityWishes {
    static final String FUEL = "Tiết kiệm nhiên liệu", SEATS = "Ghế êm, rộng", TRUNK = "Cốp rộng";
    /** The approved tags, in the order they are shown. */
    static final List<String> TAGS = List.of(FUEL, SEATS, TRUNK);

    /** {@code declined}: approved tags the customer said they do not need ("không cần cốp rộng nữa"); dropped from the search. */
    record Read(List<String> tags, List<String> unsupported, List<String> declined) {
        Read(List<String> tags, List<String> unsupported) { this(tags, unsupported, List.of()); }
        boolean any() { return !tags.isEmpty() || !unsupported.isEmpty(); }
    }

    private static final String FUEL_WORD = "(?:xang|xag|xan|dau|nhien lieu)";
    private static final String NEG = "(?:khong|ko|k|dung|do|it|chang|hong|tranh)";
    private static final String STUFF = "(?:hanh ly|do dac|do|vali|va li|tui do|tui|qua)";
    private static final String MANY = "(?:nhieu|ca dong|mot dong|het|[3-9]|\\d\\d)";

    private static final Map<String, Pattern> TAGGED = new LinkedHashMap<>();
    private static final Map<String, Pattern> UNSUPPORTED = new LinkedHashMap<>();
    static {
        TAGGED.put(FUEL, Pattern.compile(String.join("|",
            "\\btiet ?kiem+ (?:tien )?(?:xang|xag|nhien lieu|dau|nang luong)\\b",
            "\\b(?:it|do|bot|giam|khong|ko|k|chang|hong)(?: muon)? (?:hao|ton|an|uong|ngon|ngot) (?:tien )?" + FUEL_WORD + "\\b",
            "\\b(?:hao|ton|an|uong) " + FUEL_WORD + " it\\b",
            "\\b(?:muc )?(?:hao|tieu hao)(?: xang| nhien lieu| dau)? (?:thap|it)\\b",
            "\\b(?:nhien lieu|xang|dau) (?:thi )?(?:tieu hao|hao|ton) (?:cang |rat )?it\\b",
            "\\b(?:nhe|do|bot|giam|tiet kiem) tien (?:do |doi )?" + FUEL_WORD + "\\b",
            "\\btien (?:xang|dau|nhien lieu) nhe\\b",
            "\\bton it (?:lit )?(?:xang|dau)\\b",
            "\\b(?:dung|khong|ko)(?: (?!can\\b|yeu\\b|uu\\b|loc\\b|muon\\b)\\S+){0,6}? (?:hao|ton|ngon|an|uong) " + FUEL_WORD + "\\b")));
        TAGGED.put(SEATS, Pattern.compile(String.join("|",
            "\\bghe(?: ngoi| sau| truoc)?(?: (?:phai|that|hoi|can|duoc|thi|that su))? (?:em|rong|thoai mai|de chiu|mem)\\b",
            "\\bngoi(?: \\S+)? (?:em lung|em|thoai mai|rong|de chiu|suong|duoi chan)\\b",
            "\\b(?:em|suong) lung\\b",
            "\\b(?:cho ngoi|khoa?n?g (?:ngoi|hanh khach)|khong gian(?: ngoi)?|hang ghe(?: sau)?)(?: \\S+)?? (?:rong|thoai mai|thoang|rong rai)\\b",
            "\\brong (?:cho ngoi|khoang ngoi|chan|cho de chan)\\b",
            "\\b(?:thoang|rong) cho de chan\\b",
            "\\b(?:khong|ko|do|it|chang|dung)(?: bi)? (?:moi|met|e|dau|nhuc) (?:lung|nguoi|chan)\\b",
            "\\b(?:di xa|ngoi lau|ngoi \\d+ tieng)(?: \\S+){0,2}? (?:khong|ko|it|do) (?:moi|met)\\b",
            "\\b(?:ghe|cho ngoi|hang ghe|khoang ngoi)(?: \\S+){0,2}? (?:dung|do|khong|ko|it|chang) (?:qua )?(?:chat|cung|bo goi|bo chan|ep)\\b",
            "\\b(?:dung|do|khong|ko|it)(?: bi)? (?:bo goi|bo chan|chat chan)\\b",
            "\\bxe rong rai\\b")));
        TAGGED.put(TRUNK, Pattern.compile(String.join("|",
            "\\bcop+(?: xe)?(?: (?:phai|du|that|hoi|thi|can|cung))? (?:rong rai|rong|to|lon|bu)\\b",
            "\\bcop+(?: \\S+){0,2}? (?:chua|de|bo|dung|cho)(?: duoc| dc| vua| het)? " + MANY + "\\b",
            "\\b(?:khoang|cho|ngan)(?: de| chua| dung)? (?:hanh ly|do dac|do)(?: \\S+){0,2}? (?:rong rai|rong|lon|to|thoang|bu)\\b",
            "\\bnhieu cho (?:de |chua )?(?:hanh ly|do)\\b",
            "\\b(?:de|chua|bo|cho|mang|dem|chat|dung)(?: duoc| dc| vua| het| theo)? " + MANY + "(?: \\S+)?? " + STUFF + "\\b",
            "\\b(?:cho|mang|dem) (?:do|hanh ly|do dac) nhieu\\b",
            "\\bnhieu (?:hanh ly|do dac|vali|va li)\\b",
            "\\bcho chua het\\b",
            "\\b(?:bo|de|cho) vua(?: \\S+){0,6}? (?:trong )?cop\\b",
            "\\b(?:dung|khong|ko)(?: \\S+){0,3}? (?:cop|cho hanh ly|khoang hanh ly|khoang de do)(?: \\S+)?? (?:be|chat|nho)\\b",
            "\\b(?:cop|cho hanh ly|khoang hanh ly|khoang de do)(?: \\S+)?? (?:dung|khong|ko) (?:qua )?(?:be|chat|nho)\\b")));
        UNSUPPORTED.put("chạy êm, ít xóc", Pattern.compile("\\b(?:chay em|xe di em|em (?:ai )?qua duong|giam xoc (?:tot|em)"
            + "|(?:it|khong|ko|do|giam|bot|chang)(?: bi| qua)? (?:soc|xoc|rung lac|rung|dan xoc|giat))\\b"));
        UNSUPPORTED.put("động cơ mạnh", Pattern.compile("\\b(?:(?:may|dong co)(?: \\S+){0,2}? (?:manh|khoe|boc)|(?:ga|chay) boc)\\b"));
        UNSUPPORTED.put("xe đời mới", Pattern.compile("\\b(?:doi moi|doi xe moi|xe moi tinh|doi 20\\d\\d|(?:muon|can|uu tien|lay|chon) xe moi)\\b"));
        UNSUPPORTED.put("cách âm, yên tĩnh", Pattern.compile("\\b(?:cach am|yen tinh|on ao|it (?:nghe )?tieng (?:on|lop|dong))\\b"));
        UNSUPPORTED.put("điều hòa mát", Pattern.compile("\\b(?:dieu hoa|may lanh)(?: \\S+)?? mat\\b"));
        // C-CHAT-COLOUR (lecturer question 15/12/2026): "xe 4 chỗ màu đỏ" — a colour right after the size, gearbox or body
        // of the car wanted; "ghế xe hôm qua màu đen" (a remark, not a wish) stays out.
        UNSUPPORTED.put("màu xe", Pattern.compile("\\b(?:xe mau \\S+|(?:[0-9]+ cho|so san|so tu dong|tu dong|sedan|suv|hatchback|mpv|ban tai)"
            + " mau (?:xanh|do|trang|den|bac|xam|ghi|vang|nau|cam|tim|hong)"
            + "|mau (?:xanh|do|trang|den|bac|xam|vang|nau|cam|tim|hong)(?: \\S+)? (?:nha|nhe|nhen|di|giup|cho|nghe))\\b"));
        UNSUPPORTED.put("cửa sổ trời", Pattern.compile("\\bcua so troi\\b"));
        UNSUPPORTED.put("camera 360", Pattern.compile("\\bcamera\\b"));
        UNSUPPORTED.put("gầm cao", Pattern.compile("\\bgam cao\\b"));
        UNSUPPORTED.put("nội thất sạch", Pattern.compile("\\b(?:noi that sach|(?:khong|ko) (?:am |bi )?mui)\\b"));
        UNSUPPORTED.put("sưởi ghế", Pattern.compile("\\b(?:suoi ghe|ghe (?:co )?suoi)\\b"));
        UNSUPPORTED.put("ghế chỉnh điện", Pattern.compile("\\bghe chinh dien\\b"));
        UNSUPPORTED.put("cốp điện", Pattern.compile("\\b(?:cop dien|(?:mo )?cop (?:mo )?tu dong)\\b"));
    }

    /** "không cần", "khỏi", "bỏ yêu cầu": the wishes of the same part are declined. */
    private static final Pattern DECLINED = Pattern.compile("\\b(?:(?:khong|ko|k|hong|hok|chang|dau co)(?: \\S+)?? "
        + "(?:can|yeu cau|bat buoc|quan trong|uu tien|muon|loc)|khoi|bo (?:yeu cau|tieu chi|loc|muc|di|qua)"
        + "|dung (?:chon|loc|tim|uu tien) theo)\\b");
    /** "hai cái đó / đều không cần": every wish of the sentence is declined. */
    private static final Pattern DECLINED_ALL = Pattern.compile("\\b(?:deu|ca hai|ca ba|hai cai do|ba cai do)(?: \\S+){0,3}? "
        + "(?:khong|ko|k|chang|hong) (?:can|yeu cau|uu tien)\\b");
    /** "không phải (em) không cần": a wish. */
    private static final Pattern DOUBLE_NEGATION = Pattern.compile("\\b(?:khong|ko) phai(?: la)?(?: \\S+)?? (?:khong|ko|k) (?:can|muon)\\b");
    /** Asking what a word means or where it is on screen is not a wish. */
    private static final Pattern META = Pattern.compile("\\b(?:nghia la gi|la gi|giai thich|bam vao|nhan vao|man hinh)\\b");
    private static final Pattern SENTENCES = Pattern.compile("[.;!?\\n]+");
    /** C-CHAT-COLOUR: a part about a past trip ("hôm qua tôi thuê xe 4 chỗ màu đỏ") names no outside wish. */
    private static final Pattern PAST = Pattern.compile("\\b(?:hom qua|hom truoc|lan truoc|thang truoc|tuan truoc|nam ngoai|nam truoc|truoc day|da tung|tung thue|da thue)\\b");
    /**
     * C-CHAT-COLOUR: "mẫu" (model) and "màu" (colour) fold to the same word; "mẫu đó" is never a colour. Only a "mẫu"
     * right after "xe" ("xe mẫu này") or followed by a word a colour pattern reads is marked, so other text (a branch named "Đà Nẵng · mẫu") is unchanged.
     */
    private static final Pattern MODEL_WORD = Pattern.compile("(?iu)(?<=(?<![\\p{L}\\p{N}])xe\\s)m\u1eabu|m\u1eabu(?=\\s+(?:\\S+\\s+)?(?:\u0111\u00f3|\u0111\u1ecf|xanh|"
        + "tr\u1eafng|\u0111en|b\u1ea1c|x\u00e1m|ghi|v\u00e0ng|n\u00e2u|cam|t\u00edm|h\u1ed3ng)(?![\\p{L}\\p{N}]))");
    /** The word a part was split at; it goes with the wish when the wish is blanked. */
    private static final Pattern CONNECTOR = Pattern.compile("^ *(?:nhung|chi can|van can|ma can)\\b");
    private static final Pattern PARTS = Pattern.compile("[,:()\\[\\]]+| (?=(?:nhung|chi can|van can|ma can)\\b)");

    private ChatQualityWishes() {}

    /** A part of the message, folded to bare words, with each wish found in it. */
    private record Part(String text, Map<String, List<int[]>> tagged, Map<String, List<int[]>> unsupported) {
        boolean any() { return !tagged.isEmpty() || !unsupported.isEmpty(); }
        StringBuilder withoutMatches() {
            var b = new StringBuilder(text);
            for (var spans : List.of(tagged.values(), unsupported.values()).stream().flatMap(java.util.Collection::stream).toList())
                for (var s : spans) for (int i = s[0]; i < s[1]; i++) b.setCharAt(i, ' ');
            return b;
        }
        boolean declined() { return DECLINED.matcher(withoutMatches()).find(); }
    }

    private static List<List<Part>> sentences(String message) {
        var out = new ArrayList<List<Part>>();
        for (var sentence : SENTENCES.split(message)) {
            var parts = new ArrayList<Part>();
            String marked = MODEL_WORD.matcher(java.text.Normalizer.normalize(sentence, java.text.Normalizer.Form.NFC)).replaceAll("kiểu");
            for (var raw : PARTS.split(ChatService.fold(marked))) {
                var text = " " + raw.replaceAll("[^a-z0-9]+", " ").strip() + " ";
                text = DOUBLE_NEGATION.matcher(text).replaceAll("can");
                if (text.isBlank()) continue;
                parts.add(new Part(text, spans(TAGGED, text), spans(UNSUPPORTED, text)));
            }
            if (!parts.isEmpty()) out.add(parts);
        }
        return out;
    }

    private static Map<String, List<int[]>> spans(Map<String, Pattern> patterns, String text) {
        var out = new LinkedHashMap<String, List<int[]>>();
        for (var e : patterns.entrySet()) {
            Matcher m = e.getValue().matcher(text);
            while (m.find()) out.computeIfAbsent(e.getKey(), k -> new ArrayList<>()).add(new int[] {m.start(), m.end()});
        }
        return out;
    }

    static Read read(String message) {
        if (message == null) return new Read(List.of(), List.of());
        var wanted = new java.util.LinkedHashSet<String>();
        var declined = new java.util.LinkedHashSet<String>();
        var unsupported = new java.util.LinkedHashSet<String>();
        for (var sentence : sentences(message)) {
            if (sentence.stream().anyMatch(p -> META.matcher(p.text()).find())) continue;
            // "cả hai đều không cần" declines the parts around it, but a part after it opened with "nhưng / vẫn cần / mà
            // cần / chỉ cần" (re-review 13/12) decides for itself: "..., cả hai đều không cần, nhưng vẫn cần cốp rộng".
            boolean allDeclined = false, turned = false;
            boolean anyAll = sentence.stream().anyMatch(p -> DECLINED_ALL.matcher(p.text()).find());
            for (var part : sentence) {
                if (DECLINED_ALL.matcher(part.text()).find()) allDeclined = true;
                else if (allDeclined && CONNECTOR.matcher(part.text()).find()) turned = true;
                if (!part.any()) continue;
                boolean no = (anyAll && !turned) || part.declined();
                // The customer's last word on a tag stands: "cần cốp rộng. thôi không cần cốp rộng nữa" declines it.
                for (var tag : part.tagged().keySet()) {
                    (no ? declined : wanted).add(tag);
                    (no ? wanted : declined).remove(tag);
                }
                // The last word stands for an outside wish too ("cần xe màu đỏ. thôi không cần xe màu đỏ nữa").
                if (no) unsupported.removeAll(part.unsupported().keySet());
                else if (!PAST.matcher(part.text()).find()) unsupported.addAll(part.unsupported().keySet());
            }
        }
        return new Read(TAGS.stream().filter(wanted::contains).toList(), List.copyOf(unsupported),
            TAGS.stream().filter(declined::contains).toList());
    }

    /**
     * The message folded, with every wish phrase blanked, and in a part that holds a wish also its "không cần", so
     * "chạy êm không xóc" or "không cần cốp rộng" is not read as a negation of the branch named in the same message.
     * Null stays null.
     */
    static String withoutWishes(String message) {
        if (message == null) return null;
        var out = new StringBuilder();
        for (var sentence : sentences(message))
            for (var part : sentence) {
                var text = part.any() ? part.withoutMatches() : new StringBuilder(part.text());
                if (part.any()) {
                    Matcher m = DECLINED.matcher(text);
                    while (m.find()) for (int i = m.start(); i < m.end(); i++) text.setCharAt(i, ' ');
                    text = new StringBuilder(CONNECTOR.matcher(text).replaceFirst(" "));
                }
                out.append(text).append(' ');
            }
        return out.toString().replaceAll(" +", " ").strip();
    }

    /** P8-MODEL: the name shown when only the model noticed a wish outside the tags; its own words are not shown. */
    static final String OTHER_WISHES = "các mong muốn khác của bạn";

    /**
     * P8-MODEL (Claude + Codex, 13/12/2026; changed after the review the same day): when the model gave a reading it
     * decides every tag, "no wish" included (a story about an earlier rental), except a tag it both wanted and declined;
     * the rules decide that tag, and every tag when the model gave no reading (8-key criteria, scripted model). An outside wish is shown with the rules' approved name when they found
     * one, otherwise a general name; never the model's words.
     */
    static Read combine(Read rules, ChatContract.Quality model) {
        if (model == null) return rules;
        // A tag the model both wanted and declined (marked unsure by ChatContract) is left to the rules.
        var unsure = new java.util.HashSet<String>(model.unsure());
        model.wanted().stream().filter(model.declined()::contains).forEach(unsure::add);
        var wanted = TAGS.stream().filter(t -> unsure.contains(t) ? rules.tags().contains(t) : model.wanted().contains(t)).toList();
        var declined = TAGS.stream().filter(t -> unsure.contains(t) ? rules.declined().contains(t) : model.declined().contains(t)).toList();
        var unsupported = !model.other() ? List.<String>of() : rules.unsupported().isEmpty() ? List.of(OTHER_WISHES) : rules.unsupported();
        return new Read(wanted, unsupported, declined);
    }

    /** Tags kept from the search so far plus those read now, approved names only, in the approved order. */
    static List<String> merged(List<String> kept, List<String> now) {
        return merged(kept, now, List.of());
    }

    /** As above, without the tags the customer now declines. */
    static List<String> merged(List<String> kept, List<String> now, List<String> declined) {
        return TAGS.stream().filter(t -> (kept != null && kept.contains(t) || now.contains(t)) && !declined.contains(t)).toList();
    }
}
