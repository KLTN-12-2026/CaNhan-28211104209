package com.carrental.modules.ai.knowledge;

import java.text.Normalizer;
import java.util.*;
import org.springframework.stereotype.Component;

/**
 * Picks the approved passages relevant to a customer question, deterministically and without a model.
 * Vietnamese text is folded (no diacritics, đ→d, lower case) and split into syllables; features are content
 * syllables plus adjacent syllable pairs, weighted by IDF over the entries' sample questions. An entry scores
 * the share of the question's weight that its sample questions cover (its answer text counts at
 * {@value #ANSWER_WEIGHT}). Words the knowledge never uses still count in the total, so an unrelated question
 * cannot reach the threshold through one incidental word. Only ANSWER entries are retrievable; refusal
 * replies (group G) are fixed rules in the system prompt.
 *
 * <p>Parameters were tuned on a development set and then frozen before a held-out measurement (C2.2).
 */
@Component
public class KnowledgeRetriever {
    public static final int TOP_K = 4;
    static final double ANSWER_WEIGHT = 0.3;
    static final double THRESHOLD = 0.2;
    static final double RELATIVE = 0.5;
    private static final Set<String> STOP = Set.of((
        "toi ban minh co khong the nao la gi duoc thi sao cua va o khi nhu cho oi a nhe voi mot nhung cac de "
        + "vay ai chu roi nay do kia hay hoac neu ma lam can phai se da dang muon nhieu bao lau").split(" "));

    public record Match(KnowledgeBase.Entry entry, double score) {}

    private final List<KnowledgeBase.Entry> entries;
    private final Map<String, Set<String>> questionFeatures = new HashMap<>();
    private final Map<String, Set<String>> answerFeatures = new HashMap<>();
    private final Map<String, Integer> documentFrequency = new HashMap<>();

    public KnowledgeRetriever(KnowledgeBase knowledge) {
        entries = knowledge.entries().stream().filter(e -> e.kind() == KnowledgeBase.Kind.ANSWER).toList();
        for (var e : entries) {
            var q = new HashSet<String>();
            e.questions().forEach(text -> q.addAll(features(text)));
            questionFeatures.put(e.id(), q);
            answerFeatures.put(e.id(), features(e.answer()));
            q.forEach(f -> documentFrequency.merge(f, 1, Integer::sum));
        }
    }

    /** N2: what the model may choose from; weaker than {@link #retrieve}, so a weak choice has to be confirmed. */
    public static final int CANDIDATES = 6;
    static final double CANDIDATE_MIN = 0.14;

    /** N2: at most {@link #CANDIDATES} entries scoring at least {@value #CANDIDATE_MIN} and a fifth of the best. */
    public List<Match> candidates(String text) {
        var all = scored(text);
        if (all.isEmpty()) return List.of();
        double floor = Math.max(CANDIDATE_MIN, all.get(0).score() * 0.2);
        return all.stream().limit(CANDIDATES).filter(m -> m.score() >= floor).toList();
    }

    /** Every entry with its score for the text, best first; empty when the text has no feature. */
    private List<Match> scored(String text) {
        var query = features(text == null ? "" : text);
        double total = 0;
        for (String f : query) total += idf(f);
        if (total == 0) return List.of();
        var out = new ArrayList<Match>();
        for (var e : entries) {
            double s = 0;
            for (String f : query) {
                if (questionFeatures.get(e.id()).contains(f)) s += idf(f);
                else if (answerFeatures.get(e.id()).contains(f)) s += ANSWER_WEIGHT * idf(f);
            }
            out.add(new Match(e, s / total));
        }
        out.sort(Comparator.comparingDouble(Match::score).reversed().thenComparing(m -> m.entry().id()));
        return out;
    }

    /** At most {@link #TOP_K} passages, best first; empty when nothing in the knowledge is relevant. */
    public List<Match> retrieve(String text) {
        var query = features(text == null ? "" : text);
        double total = 0;
        for (String f : query) total += idf(f);
        if (total == 0) return List.of();
        var scored = new ArrayList<Match>();
        for (var e : entries) {
            var q = questionFeatures.get(e.id());
            var a = answerFeatures.get(e.id());
            double s = 0;
            for (String f : query) {
                if (q.contains(f)) s += idf(f);
                else if (a.contains(f)) s += ANSWER_WEIGHT * idf(f);
            }
            scored.add(new Match(e, s / total));
        }
        scored.sort(Comparator.comparingDouble(Match::score).reversed().thenComparing(m -> m.entry().id()));
        double best = scored.get(0).score();
        if (best < THRESHOLD) return List.of();
        double floor = Math.max(THRESHOLD, best * RELATIVE);
        return scored.stream().limit(TOP_K).filter(m -> m.score() >= floor).toList();
    }

    /**
     * L2: the closest ANSWER entries for suggestions, even below {@link #THRESHOLD}: at most {@code n}, best first,
     * each scoring at least {@code min} and at least {@link #RELATIVE} of the best. Never used to ground an answer.
     */
    public List<Match> nearest(String text, int n, double min) {
        var query = features(text == null ? "" : text);
        double total = 0;
        for (String f : query) total += idf(f);
        if (total == 0) return List.of();
        var scored = new ArrayList<Match>();
        for (var e : entries) {
            double s = 0;
            for (String f : query) {
                if (questionFeatures.get(e.id()).contains(f)) s += idf(f);
                else if (answerFeatures.get(e.id()).contains(f)) s += ANSWER_WEIGHT * idf(f);
            }
            scored.add(new Match(e, s / total));
        }
        scored.sort(Comparator.comparingDouble(Match::score).reversed().thenComparing(m -> m.entry().id()));
        double floor = Math.max(min, scored.get(0).score() * RELATIVE);
        return scored.stream().limit(n).filter(m -> m.score() > 0 && m.score() >= floor).toList();
    }

    /** Content syllables of the text (stop words and single letters left out): a measure of how much it says. */
    public static int contentSyllables(String text) {
        int n = 0;
        for (String w : syllables(text == null ? "" : text)) if (!STOP.contains(w) && w.length() > 1) n++;
        return n;
    }

    private double idf(String feature) {
        return Math.log((entries.size() + 1) / (documentFrequency.getOrDefault(feature, 0) + 0.5));
    }

    /** Folded syllables: "Đặt cọc?" → [dat, coc]. */
    static List<String> syllables(String text) {
        String folded = Normalizer.normalize(text.toLowerCase(Locale.ROOT), Normalizer.Form.NFD)
            .replace('đ', 'd').replaceAll("\\p{M}", "");
        var out = new ArrayList<String>();
        for (String w : folded.split("[^a-z0-9]+")) if (!w.isEmpty()) out.add(w);
        return out;
    }

    /**
     * L3: folded phrases that mean the same thing, rewritten to one form on both sides (sample questions and the
     * customer's question) before features are taken. Longest phrases first; whole syllables only. Chosen from the
     * v3 development set; ambiguous short forms ("bot", which is also "bớt") are deliberately left out.
     */
    static final List<String[]> SYNONYMS = List.of(
        new String[] {"giay phep lai xe", "bang gplx"},
        new String[] {"bang lai xe", "bang gplx"},
        new String[] {"bang lai", "bang gplx"},
        // P1-M1.2: "bằng hạng B" names a licence class, like the "GPLX hạng …" sample questions.
        new String[] {"bang hang", "gplx hang"},
        new String[] {"tro ly ao", "tro ly"},
        new String[] {"chatbot", "tro ly"},
        new String[] {"hinh anh", "anh"},
        // M6 (#2): "hinh" alone also starts "hinh thuc", "dia hinh", "hinh phat"; only photo contexts become "anh".
        new String[] {"hinh gplx", "anh gplx"},
        new String[] {"hinh bang", "anh bang"},
        new String[] {"chup hinh", "chup anh"},
        new String[] {"tro chuyen", "chat"},
        new String[] {"hoi thoai", "chat"},
        new String[] {"cay so", "km"},
        new String[] {"review", "danh gia"},
        new String[] {"nhan xet", "danh gia"},
        new String[] {"truc tuyen", "online"},
        new String[] {"qua mang", "online"},
        // N5: chosen on the CX4 development paraphrases; "trễ" only with "trả/giờ/hạn" ("trẻ em" folds the same).
        new String[] {"ki lo met", "km"},
        new String[] {"kilomet", "km"},
        new String[] {"kilometer", "km"},
        new String[] {"tra tre", "tra muon"},
        new String[] {"tre gio", "muon gio"},
        new String[] {"tre han", "muon han"},
        new String[] {"hoan tra xe", "tra xe"},
        new String[] {"hoan xe", "tra xe"},
        new String[] {"muon them", "thue them"},
        new String[] {"thue tiep", "thue them"},
        new String[] {"cam do", "the chap"},
        new String[] {"nguoi lai", "tai xe"},
        new String[] {"hu hai", "hong"},
        new String[] {"hu hong", "hong"},
        new String[] {"hong hoc", "hong"},
        new String[] {"va cham", "va quet"},
        new String[] {"nhien lieu", "xang"},
        new String[] {"binh xang", "xang"},
        new String[] {"phu thu", "phi"},
        new String[] {"hoan coc", "tra lai coc"},
        new String[] {"lay lai coc", "tra lai coc"},
        new String[] {"nhan lai coc", "tra lai coc"},
        // DEMO-H2 (06/12/2026): everyday wordings of the same acts; whole phrases only ("lấy" alone is not "nhận").
        new String[] {"lay xe", "nhan xe"},
        new String[] {"bot tien", "giam tien"},
        new String[] {"ve som", "tra som"},
        new String[] {"con han", "con hieu luc"},
        new String[] {"het han", "het hieu luc"},
        new String[] {"ban chinh", "ban goc"},
        new String[] {"tai len", "gui"});

    static List<String> canonical(List<String> syllables) {
        String s = " " + String.join(" ", syllables) + " ";
        for (String[] p : SYNONYMS) s = s.replace(" " + p[0] + " ", " " + p[1] + " ");
        var out = new ArrayList<String>();
        for (String w : s.trim().split(" ")) if (!w.isEmpty()) out.add(w);
        return out;
    }

    static Set<String> features(String text) {
        var t = canonical(syllables(text));
        var f = new LinkedHashSet<String>();
        for (String w : t) if (!STOP.contains(w) && w.length() > 1) f.add(w);
        for (int i = 0; i + 1 < t.size(); i++) {
            if (STOP.contains(t.get(i)) && STOP.contains(t.get(i + 1))) continue;
            f.add(t.get(i) + "_" + t.get(i + 1));
        }
        return f;
    }
}
