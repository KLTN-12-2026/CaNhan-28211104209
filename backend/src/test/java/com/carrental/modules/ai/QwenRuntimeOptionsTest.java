package com.carrental.modules.ai;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class QwenRuntimeOptionsTest {

    @Test
    void defaultsKeepTheModelLoadedAndLeaveGpuLayersToOllama() {
        var d = QwenRuntimeOptions.DEFAULT;
        assertEquals("30m", d.keepAlive());
        assertNull(d.numGpu());
        assertEquals(Map.of("num_ctx", 4096, "num_predict", 512, "temperature", 0.1), d.modelOptions());
        // The Spring constructor: an empty or blank setting means "Ollama decides".
        assertNull(new QwenRuntimeOptions("30m", "").numGpu());
        assertNull(new QwenRuntimeOptions("30m", "  ").numGpu());
    }

    @Test
    void configuredValuesAreSentAsGiven() {
        var o = new QwenRuntimeOptions(" 2h ", " 22 ");
        assertEquals("2h", o.keepAlive());
        assertEquals(22, o.numGpu());
        assertEquals(22, o.modelOptions().get("num_gpu"));
        assertEquals(4096, o.modelOptions().get("num_ctx"));
        for (String k : List.of("0", "-1", "90s", "30m", "2h", "9999m")) assertEquals(k, new QwenRuntimeOptions(k, (Integer) null).keepAlive());
        assertEquals(0, new QwenRuntimeOptions("30m", 0).modelOptions().get("num_gpu"), "0 = CPU only is allowed");
    }

    @Test
    void invalidSettingsStopStartupWithAClearMessage() {
        for (String k : List.of("", "30", "30 m", "1d", "abc", "-5m", "10000m", "05m"))
            assertThrows(IllegalArgumentException.class, () -> new QwenRuntimeOptions(k, (Integer) null), k);
        assertThrows(IllegalArgumentException.class, () -> new QwenRuntimeOptions(null, (Integer) null));
        for (String g : List.of("-1", "abc", "1.5", "1000"))
            assertThrows(IllegalArgumentException.class, () -> new QwenRuntimeOptions("30m", g), g);
        var e = assertThrows(IllegalArgumentException.class, () -> new QwenRuntimeOptions("30m", "x"));
        assertTrue(e.getMessage().contains("app.qwen-num-gpu"));
    }

    @Test
    void theDefaultModelIsQwen3With4BParametersEverywhereItIsDeclared() throws Exception {
        // 25/11/2026: the project owner chose answer speed; QWEN_MODEL can still select qwen3:8b. One model for all callers.
        var yml = java.nio.file.Files.readString(java.nio.file.Path.of("src/main/resources/application.yml"));
        assertTrue(yml.contains("qwen-model: ${QWEN_MODEL:qwen3:4b}"));
        int declared = 0;
        try (var files = java.nio.file.Files.walk(java.nio.file.Path.of("src/main/java"))) {
            for (var f : files.filter(x -> x.toString().endsWith(".java")).toList()) {
                var m = java.util.regex.Pattern.compile("app[.]qwen-model:([^}]+)}").matcher(java.nio.file.Files.readString(f));
                while (m.find()) {
                    declared++;
                    assertEquals("qwen3:4b", m.group(1), f.toString());
                }
            }
        }
        // G3 (03/12/2026): the itinerary planner was removed, leaving health, chat, criteria service and criteria parser.
        assertEquals(4, declared);
    }
}
