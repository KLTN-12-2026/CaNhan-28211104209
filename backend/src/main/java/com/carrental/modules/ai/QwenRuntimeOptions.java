package com.carrental.modules.ai;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * P1-M1.3: the Ollama runtime settings every local Qwen call sends (chat, criteria parser, itinerary planner).
 * They are shared on purpose: Ollama reloads the model (about 11 s here) whenever a request asks for a different
 * {@code num_gpu} or context size, so the three callers must ask for the same ones.
 *
 * <ul>
 *   <li>{@code keep_alive} ({@code app.qwen-keep-alive}, default {@value #DEFAULT_KEEP_ALIVE}): how long the model
 *       stays loaded after the last call, so a question after a pause does not pay the load again.</li>
 *   <li>{@code num_gpu} ({@code app.qwen-num-gpu}, default empty): model layers placed on the GPU. Empty leaves the
 *       choice to Ollama. The best value depends on the machine's GPU memory, so it is configuration, not code.</li>
 * </ul>
 * Context size, output limit and temperature stay fixed.
 */
@Component
public final class QwenRuntimeOptions {
    public static final String DEFAULT_KEEP_ALIVE = "30m";
    public static final int NUM_CTX = 4096;
    public static final int NUM_PREDICT = 512;
    public static final double TEMPERATURE = 0.1;
    private static final Pattern KEEP_ALIVE = Pattern.compile("0|-1|[1-9][0-9]{0,3}[smh]");
    static final int MAX_NUM_GPU = 999;
    // Declared after the pattern and bound it uses: static fields initialise in source order.
    /** Used where no Spring context provides the configured instance (unit tests that build a caller directly). */
    public static final QwenRuntimeOptions DEFAULT = new QwenRuntimeOptions(DEFAULT_KEEP_ALIVE, (Integer) null);

    private final String keepAlive;
    private final Integer numGpu;

    @Autowired
    public QwenRuntimeOptions(@Value("${app.qwen-keep-alive:" + DEFAULT_KEEP_ALIVE + "}") String keepAlive,
                              @Value("${app.qwen-num-gpu:}") String numGpu) {
        this(keepAlive, parseNumGpu(numGpu));
    }

    public QwenRuntimeOptions(String keepAlive, Integer numGpu) {
        String k = keepAlive == null ? "" : keepAlive.strip();
        if (!KEEP_ALIVE.matcher(k).matches())
            throw new IllegalArgumentException("app.qwen-keep-alive phải có dạng như 30m, 2h, 90s, 0 hoặc -1.");
        if (numGpu != null && (numGpu < 0 || numGpu > MAX_NUM_GPU))
            throw new IllegalArgumentException("app.qwen-num-gpu phải là số nguyên từ 0 đến " + MAX_NUM_GPU + " hoặc để trống.");
        this.keepAlive = k;
        this.numGpu = numGpu;
    }

    private static Integer parseNumGpu(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return Integer.valueOf(value.strip());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("app.qwen-num-gpu phải là số nguyên từ 0 đến " + MAX_NUM_GPU + " hoặc để trống.");
        }
    }

    public String keepAlive() { return keepAlive; }

    /** {@code null} when Ollama chooses. */
    public Integer numGpu() { return numGpu; }

    /** The {@code options} object of an Ollama chat request. */
    public Map<String, Object> modelOptions() {
        var options = new LinkedHashMap<String, Object>();
        options.put("num_ctx", NUM_CTX);
        options.put("num_predict", NUM_PREDICT);
        options.put("temperature", TEMPERATURE);
        if (numGpu != null) options.put("num_gpu", numGpu);
        return Map.copyOf(options);
    }
}
