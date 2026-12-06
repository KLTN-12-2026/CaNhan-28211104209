package com.carrental.modules.ai.chat;

import com.carrental.modules.ai.recommendation.RecommendationService;
import java.util.*;
import java.util.regex.Pattern;

/**
 * RT-CHAT-MODEL-SEATS (04/12/2026, owner): the vehicle model a chat message asks for. A model of the active catalog is
 * matched by its full name or its model word ("Xpander"); a model the catalog does not have is recognised only by a
 * known brand followed by a word ("Kia Morning") or a well-known model word ("Innova"), so the reply can say KDrive does
 * not have it. Nothing is said about a car outside the catalog beyond its name.
 */
final class ChatVehicleModels {
    /** The model asked for: its display name, and the catalog name when KDrive has it (null otherwise). */
    record Asked(String display, String catalogName, int at) {
        boolean inCatalog() { return catalogName != null; }
    }

    private static final String BRANDS = "toyota|honda|hyundai|kia|mazda|mitsubishi|ford|vinfast|suzuki|nissan|chevrolet"
        + "|mercedes|mercedes-benz|bmw|audi|lexus|peugeot|isuzu|subaru|volkswagen|mg|porsche|volvo|skoda|chery|haval|wuling";
    /**
     * A brand and the word after it. "Kia" is also Vietnamese ("ngày kia", "bên kia") and the word after a brand is often
     * not a model ("Toyota giá rẻ", "Toyota 7 chỗ"), so that word counts only when it is a known model, a model kept for
     * that brand, or carries a digit that is not a seat, party, day or price count.
     */
    private static final Pattern BRAND_MODEL = Pattern.compile(
        "\\b(" + BRANDS + ")\\s+(vf\\s?[0-9]{1,2}|[a-z][a-z0-9-]{0,14}|[0-9][a-z0-9-]{0,14}\\b"
        + "(?!\\s*(?:cho|nguoi|khach|ngay|dem|trieu|nghin|k|dong|chiec|xe)\\b))\\b");
    /** Model words that are safe only after their brand ("Honda City", "Kia Rio"). */
    private static final Set<String> WITH_BRAND = Set.of("city", "accord", "jazz", "brv", "br-v", "wr-v", "k3", "k5",
        "cerato", "rio", "sportage", "optima", "focus", "fiesta", "transit", "explorer", "ecosport", "rush", "hilux",
        "alphard", "kona", "venue", "palisade", "mirage", "triton", "celerio", "jimny", "ciaz", "lux", "navara", "terra",
        "sunny", "spark", "cruze", "colorado", "trailblazer", "glc", "gle", "gla", "gls", "zs", "hs");
    /** Well-known model words sold in Vietnam, recognised without a brand. */
    private static final Pattern KNOWN_MODEL = Pattern.compile("\\b(vios|innova|fortuner|corolla|camry|yaris|veloz|avanza"
        + "|raize|wigo|civic|cr-v|crv|hr-v|hrv|brio|accent|elantra|tucson|santa ?fe|santafe|creta|stargazer|custin|i10"
        + "|morning|soluto|seltos|sonet|carnival|carens|sorento|cx-5|cx5|cx-8|cx8|xpander|attrage|xforce|outlander|pajero"
        + "|ranger|everest|territory|ertiga|xl7|swift|almera|kicks|fadil|vf ?[3-9])\\b");
    private static final Pattern NEAR_ASK = Pattern.compile(
        "(?:\\b(?:co|con|thue|tim|can|muon|lay|dat|chon|goi y)\\b(?:\\s+(?:xe|o to|oto|mau|chiec|loai|con|mot|1|cai|dong))*\\s*)$");
    private static final Pattern ANY_MODEL = Pattern.compile("\\b(?:mau|xe|hang|hieu|dong xe)\\s+(?:nao|gi)\\s+cung\\s+(?:duoc|dc)\\b");

    private ChatVehicleModels() {}

    /** The one model the text asks for, or null (none, or several different ones: not guessed). */
    static Asked asked(String text, List<RecommendationService.CatalogModel> catalog) {
        if (text == null || text.isBlank()) return null;
        String t = " " + ChatService.fold(text).replaceAll("[,;:()\"]", " ").replaceAll("\\s+", " ") + " ";
        var found = new LinkedHashMap<String, Asked>();
        for (var m : catalog) {
            for (String key : keys(m.name())) {
                var hit = Pattern.compile("(?<![\\p{L}\\p{N}])" + Pattern.quote(key) + "(?![\\p{L}\\p{N}])").matcher(t);
                if (hit.find()) { found.putIfAbsent(m.name(), new Asked(m.name(), m.name(), hit.start())); break; }
            }
        }
        if (found.size() > 1) return null;
        // A model outside the catalog named beside one inside it ("Vios hoặc Kia Morning") is not narrowed to either.
        var inside = new HashSet<String>();
        for (var m : catalog) for (String key : keys(m.name())) inside.add(squash(key));
        var outside = new LinkedHashMap<String, Asked>();
        var brand = BRAND_MODEL.matcher(t);
        while (brand.find()) {
            String model = brand.group(2).replace(" ", "");
            if (!DIGIT_MODEL.matcher(model).matches() && !WITH_BRAND.contains(model)
                && !KNOWN_MODEL.matcher(" " + model + " ").find() || inside.contains(squash(model))
                || inside.contains(squash(brand.group(1) + model))) continue;
            outside.putIfAbsent(brand.group(1) + " " + model, new Asked(brand(brand.group(1)) + " " + cap(model), null, brand.start()));
        }
        if (outside.isEmpty()) {
            var known = KNOWN_MODEL.matcher(t);
            while (known.find()) {
                String model = known.group(1).replace(" ", "");
                if (!inside.contains(squash(model))) outside.putIfAbsent(model, new Asked(cap(model), null, known.start()));
            }
        }
        if (found.size() == 1) return outside.isEmpty() ? found.values().iterator().next() : null;
        return outside.size() == 1 ? outside.values().iterator().next() : null;
    }

    /**
     * The ways a catalog name is written: full or without the brand, with or without spaces and hyphens ("VinFast VF 5"
     * as "VF5", "Mazda CX-5" as "CX5", "Mazda2" as "Mazda 2"), and the first model word of a longer one ("Corolla" for
     * "Toyota Corolla Cross").
     */
    static List<String> keys(String name) {
        String full = ChatService.fold(name);
        String[] parts = full.split(" ", 2);
        var bases = new ArrayList<String>(List.of(full));
        if (parts.length == 2) {
            bases.add(parts[1]);
            String first = parts[1].split(" ")[0];
            if (parts[1].contains(" ") && first.length() >= 4) bases.add(first);
        }
        bases.add(full.replaceAll("(?<=[a-z])(?=[0-9])", " "));
        var keys = new LinkedHashSet<String>();
        for (String b : bases)
            for (String v : List.of(b, b.replace('-', ' '), b.replace(" ", ""), b.replace("-", ""), b.replace(' ', '-')))
                if (v.length() >= 2) keys.add(v.strip());
        return List.copyOf(keys);
    }

    static String squash(String word) { return word.replace(" ", "").replace("-", ""); }

    /** The text asks for that model: "có Xpander …", "thuê xe Vios …", or a vehicle request naming it. */
    static boolean requested(String text, Asked asked) {
        if (asked == null) return false;
        String t = " " + ChatService.fold(text).replaceAll("[,;:()\"]", " ").replaceAll("\\s+", " ") + " ";
        int at = Math.min(asked.at(), t.length());
        return NEAR_ASK.matcher(t.substring(0, at).stripTrailing()).find() && !ABOUT_THE_CAR.matcher(t.substring(at)).find();
    }

    /** After the model, a question about renting or about the car itself ("Thuê Xpander cần giấy tờ gì?"). */
    private static final Pattern ABOUT_THE_CAR = Pattern.compile("\\b(?:can gi|giay to|thu tuc|the nao|lam sao|quy dinh"
        + "|dieu kien|ghe|tieu hao|xang|an toan|bao hiem|coc|huy|tra muon)\\b");
    /** A model word with a digit ("c200", "x5", "320i", "3"), not a free-form token. */
    private static final Pattern DIGIT_MODEL = Pattern.compile("[a-z]{0,3}-?[0-9]{1,3}[a-z]{0,2}");

    /** "mẫu nào cũng được": the customer drops the model asked for earlier. */
    static boolean anyModel(String text) { return ANY_MODEL.matcher(ChatService.fold(text)).find(); }

    private static String brand(String word) {
        if (Set.of("bmw", "mg").contains(word)) return word.toUpperCase(Locale.ROOT);
        return word.equals("mercedes-benz") ? "Mercedes-Benz" : Character.toUpperCase(word.charAt(0)) + word.substring(1);
    }

    private static String cap(String word) {
        if (word.matches(".*[0-9].*") || word.length() <= 3) return word.toUpperCase(Locale.ROOT);
        return Character.toUpperCase(word.charAt(0)) + word.substring(1);
    }
}
