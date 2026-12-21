package com.carrental.modules.ai.chat;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * P8 held-out (13/12/2026): messages written independently of the rules are read by ChatQualityWishes and scored.
 * chat-p8 (v1) was scored once and then used to improve the rules (P8-RULES), so it is now a regression set;
 * chat-p8-v2 was written after that, without seeing the rules or v1, and is the held-out. The data's shape is
 * asserted; the scores are measured and written to target/p8-heldout/report-<set>.md, not used as a gate, so a
 * held-out miss never turns into a lowered label.
 */
class ChatQualityWishesHeldoutTest {
    static final List<String> HEADER = List.of("ma_ca", "nhom", "tin_nhan", "nhan", "tu_choi", "ngoai_nhan", "ghi_chu");
    static final Set<String> GROUPS = Set.of("mot_nhan", "nhieu_nhan", "tu_choi", "ngoai_nhan", "tron", "khong_mong_muon");

    record Case(String id, String group, String message, Set<String> tags, Set<String> declined, boolean outside) {}

    /** A data set: its folder, its case id pattern and the SHA-256 (LF) its labels were locked at before scoring. */
    record Set8(String dir, String idPattern, String sha256) {}
    static final Set8 V1 = new Set8("chat-p8", "P8H-\\d{3}", "c6f7f8ffabe47e3636a19433e721a7acbfdb0e29c42767c8d5674cb1c5c3b966");
    static final Set8 V2 = new Set8("chat-p8-v2", "P8V2-\\d{3}", "bb1af70291796ee3a2d8e3b666ca3cf499df9e08fdf54605378a7e009b20f0a1");
    /** v3 (13/12/2026): written after P8-RULES without the rules, v1 or v2, to measure the rules again. */
    static final Set8 V3 = new Set8("chat-p8-v3", "P8V3-\\d{3}", "bc03fd46328daef82ce5be892e3d969cb324cc41c31bc82d4b337386a66652e4");
    static final List<Set8> SETS = List.of(V1, V2, V3);

    static Path dataset(Set8 set) {
        for (var p : List.of(Path.of("../scripts/ai/evaluation/" + set.dir() + "/heldout-input.csv"),
                             Path.of("scripts/ai/evaluation/" + set.dir() + "/heldout-input.csv")))
            if (Files.exists(p)) return p;
        return fail(set.dir() + "/heldout-input.csv not found");
    }

    /** RFC 4180 rows: commas, double quotes around a cell, "" for a quote inside it. */
    static List<List<String>> csv(String text) {
        var rows = new ArrayList<List<String>>();
        var row = new ArrayList<String>();
        var cell = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quoted) {
                if (c == '"' && i + 1 < text.length() && text.charAt(i + 1) == '"') { cell.append('"'); i++; }
                else if (c == '"') quoted = false;
                else cell.append(c);
            } else if (c == '"') quoted = true;
            else if (c == ',') { row.add(cell.toString()); cell.setLength(0); }
            else if (c == '\n' || c == '\r') {
                if (c == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') i++;
                row.add(cell.toString()); cell.setLength(0);
                if (!(row.size() == 1 && row.get(0).isEmpty())) rows.add(row);
                row = new ArrayList<>();
            } else cell.append(c);
        }
        assertFalse(quoted, "unterminated quote");
        if (cell.length() > 0 || !row.isEmpty()) { row.add(cell.toString()); rows.add(row); }
        return rows;
    }

    static Set<String> labels(String cell, String id) {
        var out = new HashSet<String>();
        if (cell.isBlank()) return out;
        for (var s : cell.split("\\|")) {
            var t = s.strip();
            assertTrue(ChatQualityWishes.TAGS.contains(t), id + ": unknown tag '" + t + "'");
            assertTrue(out.add(t), id + ": tag repeated");
        }
        return out;
    }

    /**
     * Counts one case into {@code ok[variant] = (all three, wanted, declined, outside)}. Variant 0 is the rules; the others
     * (model, combined) score nothing when the model call failed, since the customer then gets an error.
     */
    static void tally(int[][] ok, Case c, List<ChatQualityWishes.Read> variants, boolean failed) {
        for (int v = 0; v < variants.size(); v++) {
            if (failed && v > 0) continue;
            var r = variants.get(v);
            boolean w = new java.util.HashSet<>(r.tags()).equals(c.tags()), d = new java.util.HashSet<>(r.declined()).equals(c.declined()),
                o = !r.unsupported().isEmpty() == c.outside();
            if (w) ok[v][1]++;
            if (d) ok[v][2]++;
            if (o) ok[v][3]++;
            if (w && d && o) ok[v][0]++;
        }
    }

    // Re-review 13/12: a failed model call scores nothing for the model or the combination, even on a no-wish case.
    @Test
    void aFailedModelCallScoresNothingButTheRules() {
        var none = new Case("X-1", "khong_mong_muon", "hỏi thủ tục", Set.of(), Set.of(), false);
        var empty = new ChatQualityWishes.Read(List.of(), List.of(), List.of());
        int[][] ok = new int[3][4];
        tally(ok, none, List.of(empty, empty, empty), true);
        assertArrayEquals(new int[] {1, 1, 1, 1}, ok[0]);
        assertArrayEquals(new int[] {0, 0, 0, 0}, ok[1]);
        assertArrayEquals(new int[] {0, 0, 0, 0}, ok[2]);
        tally(ok, none, List.of(empty, empty, empty), false);
        assertArrayEquals(new int[] {1, 1, 1, 1}, ok[2]);
        var wish = new Case("X-2", "mot_nhan", "cần cốp rộng", Set.of("Cốp rộng"), Set.of(), false);
        ok = new int[3][4];
        tally(ok, wish, List.of(empty, new ChatQualityWishes.Read(List.of("Cốp rộng"), List.of("màu xe"), List.of()), empty), false);
        assertArrayEquals(new int[] {0, 0, 1, 1}, ok[0]);
        assertArrayEquals(new int[] {0, 1, 1, 0}, ok[1], "an outside wish the case does not have is wrong");
    }

    // Re-review 13/12: a set whose text differs from its lock is refused on load.
    @Test
    void aSetThatDiffersFromItsLockIsRefusedOnLoad() {
        var forged = new Set8(V3.dir(), V3.idPattern(), "0".repeat(64));
        var e = assertThrows(org.opentest4j.AssertionFailedError.class, () -> cases(forged));
        assertTrue(e.getMessage().contains("differs from its locked labels"), e.getMessage());
    }

    /** SHA-256 of the text with LF line ends, as the sets were locked. */
    static String sha256(String text) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(text.replace("\r\n", "\n").getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    static List<Case> cases(Set8 set) throws IOException {
        var text = Files.readString(dataset(set), StandardCharsets.UTF_8);
        // Review 13/12: every reader of a set, the live measure included, refuses labels that differ from the lock.
        assertEquals(set.sha256(), sha256(text), set.dir() + " differs from its locked labels");
        assertFalse(text.startsWith("﻿"), "no BOM");
        var rows = csv(text);
        assertEquals(HEADER, rows.get(0), "header");
        var ids = new HashSet<String>();
        var out = new ArrayList<Case>();
        for (var r : rows.subList(1, rows.size())) {
            assertEquals(HEADER.size(), r.size(), "columns in " + r);
            String id = r.get(0);
            assertTrue(id.matches(set.idPattern()), "id " + id);
            assertTrue(ids.add(id), "duplicate " + id);
            assertTrue(GROUPS.contains(r.get(1)), id + ": group " + r.get(1));
            assertFalse(r.get(2).isBlank(), id + ": empty message");
            assertTrue(r.get(5).equals("0") || r.get(5).equals("1"), id + ": ngoai_nhan " + r.get(5));
            var tags = labels(r.get(3), id);
            var declined = labels(r.get(4), id);
            assertTrue(tags.stream().noneMatch(declined::contains), id + ": a tag both wanted and declined");
            out.add(new Case(id, r.get(1), r.get(2), tags, declined, r.get(5).equals("1")));
        }
        return out;
    }

    @Test
    void theSetsAreWellFormedAndCoverEveryGroupAndTag() throws IOException {
        for (var set : SETS) wellFormed(set);
    }

    @Test
    void theSetsShareNoMessage() throws IOException {
        var seen = new HashSet<String>();
        for (var set : SETS)
            for (var c : cases(set)) assertTrue(seen.add(ChatService.fold(c.message())), set.dir() + " repeats " + c.id());
    }

    static void wellFormed(Set8 set) throws IOException {
        var cases = cases(set);
        assertTrue(cases.size() >= 100, "at least 100 cases, got " + cases.size());
        for (var g : GROUPS) assertTrue(cases.stream().anyMatch(c -> c.group().equals(g)), "group " + g);
        for (var t : ChatQualityWishes.TAGS)
            assertTrue(cases.stream().filter(c -> c.tags().contains(t)).count() >= 20, "wanted " + t);
        assertTrue(cases.stream().filter(c -> !c.declined().isEmpty()).count() >= 10, "declined cases");
        assertTrue(cases.stream().filter(Case::outside).count() >= 20, "outside-tag cases");
        assertEquals(cases.size(), cases.stream().map(c -> c.message().strip()).distinct().count(), "messages repeat");
    }

    /** Measures the rules on the held-out; writes the report and the misses. Asserts the scoring ran on every case. */
    @Test
    void scoreTheRulesOnBothSets() throws IOException {
        for (var set : SETS) score(set);
    }

    static void score(Set8 set) throws IOException {
        var cases = cases(set);
        int tagsOk = 0, declinedOk = 0, outsideOk = 0, allOk = 0;
        Map<String, int[]> perTag = new LinkedHashMap<>(); // tp, fp, fn
        for (var t : ChatQualityWishes.TAGS) perTag.put(t, new int[3]);
        Map<String, int[]> perGroup = new LinkedHashMap<>(); // all-correct, total
        var misses = new StringBuilder();
        for (var c : cases) {
            var read = ChatQualityWishes.read(c.message());
            var tags = new HashSet<>(read.tags());
            var declined = new HashSet<>(read.declined());
            boolean outside = !read.unsupported().isEmpty();
            boolean t = tags.equals(c.tags()), d = declined.equals(c.declined()), o = outside == c.outside();
            for (var tag : ChatQualityWishes.TAGS) {
                var n = perTag.get(tag);
                if (tags.contains(tag) && c.tags().contains(tag)) n[0]++;
                else if (tags.contains(tag)) n[1]++;
                else if (c.tags().contains(tag)) n[2]++;
            }
            if (t) tagsOk++;
            if (d) declinedOk++;
            if (o) outsideOk++;
            var g = perGroup.computeIfAbsent(c.group(), k -> new int[2]);
            g[1]++;
            if (t && d && o) { allOk++; g[0]++; }
            else misses.append("| ").append(c.id()).append(" | ").append(c.group()).append(" | ")
                .append(c.message().replace("|", "/")).append(" | ").append(c.tags()).append(" / ").append(c.declined())
                .append(" / ").append(c.outside() ? 1 : 0).append(" | ").append(read.tags()).append(" / ")
                .append(read.declined()).append(" / ").append(outside ? 1 : 0).append(" |\n");
        }
        int n = cases.size();
        var report = new StringBuilder("# P8 " + set.dir() + ": ChatQualityWishes\n\n")
            .append("Cases: ").append(n).append("\n\n")
            .append("| Measure | Correct | Rate |\n|---|---|---|\n")
            .append(row("All three right", allOk, n)).append(row("Wanted tags (exact set)", tagsOk, n))
            .append(row("Declined tags (exact set)", declinedOk, n)).append(row("Outside-tag wish noticed", outsideOk, n))
            .append("\n| Tag | Precision | Recall | TP/FP/FN |\n|---|---|---|---|\n");
        perTag.forEach((tag, v) -> report.append("| ").append(tag).append(" | ").append(pct(v[0], v[0] + v[1]))
            .append(" | ").append(pct(v[0], v[0] + v[2])).append(" | ").append(Arrays.toString(v)).append(" |\n"));
        report.append("\n| Group | All right |\n|---|---|\n");
        perGroup.forEach((g, v) -> report.append(row(g, v[0], v[1])));
        report.append("\n## Misses (expected wanted / declined / outside | read)\n\n| Case | Group | Message | Expected | Read |\n|---|---|---|---|---|\n")
            .append(misses);
        var out = Path.of("target", "p8-heldout");
        Files.createDirectories(out);
        Files.writeString(out.resolve("report-" + set.dir() + ".md"), report, StandardCharsets.UTF_8);
        System.out.println("P8 " + set.dir() + ": all right " + allOk + "/" + n + ", tags " + tagsOk + "/" + n
            + ", declined " + declinedOk + "/" + n + ", outside " + outsideOk + "/" + n);
        assertEquals(n, perGroup.values().stream().mapToInt(v -> v[1]).sum(), "every case scored");
    }

    static String row(String name, int ok, int total) {
        return "| " + name + " | " + ok + "/" + total + " | " + pct(ok, total) + " |\n";
    }

    static String pct(int a, int b) {
        return b == 0 ? "-" : String.format(java.util.Locale.ROOT, "%.1f%%", 100.0 * a / b);
    }

    /** The labels were locked before each set's first score; a change shows here instead of passing silently. */
    @Test
    void theSetsAreLocked() throws Exception {
        for (var set : SETS) {
            assertEquals(set.sha256(), sha256(Files.readString(dataset(set), StandardCharsets.UTF_8)), set.dir());
        }
    }

    @Test
    void theCsvReaderHandlesQuotesCommasAndCrlf() {
        assertEquals(List.of(List.of("a", "b, c", "say \"hi\""), List.of("d", "", "e")),
            csv("a,\"b, c\",\"say \"\"hi\"\"\"\r\nd,,e\n"));
    }
}
