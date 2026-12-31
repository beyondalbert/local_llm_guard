package com.vllm.gateway.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.vllm.gateway.entity.LlmUpstream;
import com.vllm.gateway.repository.LlmUpstreamMapper;
import com.vllm.gateway.util.TimeUtil;
import com.vllm.gateway.util.TokenCountUtil;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 多上游本地大模型服务的路由与管理。
 * - 列表 CRUD
 * - 按请求 model 匹配上游（model_patterns，逗号分隔 glob；* 通配；空 = 全部）
 * - 聚合 /v1/models 与按上游查询模型列表
 */
@Service
public class LlmUpstreamService {

    @Autowired
    private LlmUpstreamMapper mapper;

    @Autowired
    private TokenCountUtil tokenCountUtil;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final HttpClient httpClient = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    private final ExecutorService executor = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "upstream-probe");
        t.setDaemon(true);
        return t;
    });

    @PreDestroy
    public void shutdown() {
        executor.shutdownNow();
    }

    // ─────────────────────────── 路由 ───────────────────────────

    /** 根据请求 model 选择上游（按 sortOrder → id 升序，首个模式匹配的启用项）。 */
    public LlmUpstream route(String model) {
        for (LlmUpstream u : listEnabled()) {
            if (matches(u, model)) return u;
        }
        return null;
    }

    /** 判断给定上游是否接受该 model。 */
    public boolean matches(LlmUpstream u, String model) {
        String patterns = u.getModelPatterns();
        if (patterns == null || patterns.isBlank()) return true; // 空 = 全部
        if (model == null) return false;
        String m = model.trim().toLowerCase(Locale.ROOT);
        for (String p : patterns.split(",")) {
            String pat = p.trim().toLowerCase(Locale.ROOT);
            if (pat.isEmpty()) continue;
            if (globMatch(pat, m)) return true;
        }
        return false;
    }

    /** 简单 glob：* 匹配任意串，? 匹配任意单字符，其余精确。 */
    private boolean globMatch(String pattern, String s) {
        int p = 0, sp = 0, star = -1, match = 0;
        while (sp < s.length()) {
            if (p < pattern.length() && (pattern.charAt(p) == '?')) {
                p++; sp++;
            } else if (p < pattern.length() && pattern.charAt(p) == '*') {
                star = p++; match = sp;
            } else if (p < pattern.length() && pattern.charAt(p) == s.charAt(sp)) {
                p++; sp++;
            } else if (star != -1) {
                p = star + 1; sp = ++match;
            } else {
                return false;
            }
        }
        while (p < pattern.length() && pattern.charAt(p) == '*') p++;
        return p == pattern.length();
    }

    /**
     * 将上游的默认采样参数合并进请求体：仅当客户端未提供对应字段时才填。
     * 客户端显式传值优先，保证 OpenAI 兼容语义不变。
     */
    public void applyParamDefaults(LlmUpstream u, com.fasterxml.jackson.databind.node.ObjectNode body) {
        if (u == null || body == null) return;
        putIfMissing(body, "temperature", u.getTemperature());
        putIfMissing(body, "top_p", u.getTopP());
        putIfMissing(body, "presence_penalty", u.getPresencePenalty());
        putIfMissing(body, "frequency_penalty", u.getFrequencyPenalty());
        if (u.getMaxTokens() != null && !body.has("max_tokens")) {
            body.put("max_tokens", u.getMaxTokens());
        }
    }

    private void putIfMissing(com.fasterxml.jackson.databind.node.ObjectNode body, String key, Double value) {
        if (value != null && !body.has(key)) body.put(key, value);
    }

    /** 计算一次请求成本（元）：优先上游价，未配置回退全局。 */
    public double costOf(LlmUpstream u, long prompt, long completion,
                         com.vllm.gateway.service.ConfigService config) {
        double in = (u != null && u.getInputPricePerM() != null) ? u.getInputPricePerM()
                : (config != null ? config.getInputPricePerM() : 0.0);
        double out = (u != null && u.getOutputPricePerM() != null) ? u.getOutputPricePerM()
                : (config != null ? config.getOutputPricePerM() : 0.0);
        return prompt / 1_000_000.0 * in + completion / 1_000_000.0 * out;
    }

    /** 上游的完整 base（去掉尾 /）。 */
    public String baseUrl(LlmUpstream u) {
        String b = u.getBaseUrl() == null ? "" : u.getBaseUrl().trim();
        while (b.endsWith("/")) b = b.substring(0, b.length() - 1);
        return b;
    }

    /** 上游鉴权头。有配置 api-key 时用之，否则回退客户端透传值。 */
    public String authHeader(LlmUpstream u, String clientAuth) {
        String configured = u.getApiKey();
        if (configured != null && !configured.isBlank()) {
            String a = configured.trim();
            return a.toLowerCase(Locale.ROOT).startsWith("bearer ") ? a : "Bearer " + a;
        }
        return clientAuth;
    }

    // ─────────────────────────── CRUD ───────────────────────────

    public List<LlmUpstream> listAll() {
        List<LlmUpstream> all = mapper.selectList(null);
        all.sort(Comparator.comparingInt((LlmUpstream u) -> u.getSortOrder() == null ? 0 : u.getSortOrder())
                .thenComparing(u -> u.getId() == null ? 0L : u.getId()));
        return all;
    }

    public List<LlmUpstream> listEnabled() {
        List<LlmUpstream> out = new ArrayList<>();
        for (LlmUpstream u : listAll()) {
            if (u.getEnabled() != null && u.getEnabled() == 1) out.add(u);
        }
        return out;
    }

    public LlmUpstream get(Long id) {
        return mapper.selectById(id);
    }

    public LlmUpstream create(LlmUpstream u) {
        normalize(u);
        if (u.getSortOrder() == null) u.setSortOrder(0);
        u.setCreateTime(TimeUtil.now());
        u.setUpdateTime(TimeUtil.now());
        mapper.insert(u);
        return u;
    }

    public LlmUpstream update(LlmUpstream u) {
        normalize(u);
        u.setUpdateTime(TimeUtil.now());
        mapper.updateById(u);
        return mapper.selectById(u.getId());
    }

    public void delete(Long id) {
        mapper.deleteById(id);
    }

    private void normalize(LlmUpstream u) {
        if (u.getEnabled() == null) u.setEnabled(1);
        if (u.getBaseUrl() != null) u.setBaseUrl(stripTrailingSlash(u.getBaseUrl().trim()));
        if (u.getModelPatterns() != null) u.setModelPatterns(u.getModelPatterns().trim());
    }

    /** 去掉 /v1 之后的尾斜杠，避免拼出 //models。 */
    private String stripTrailingSlash(String s) {
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s;
    }

    /** 种子：若表为空，从旧单上游配置创建一条。 */
    public void seedIfEmpty(String url, String apiKey) {
        seedIfEmpty(url, apiKey, null);
    }

    /** 种子（包含旧的 globalConfig）。 */
    public void seedIfEmpty(String url, String apiKey, com.vllm.gateway.service.ConfigService globalConfig) {
        try {
            if (mapper.selectCount(null) > 0) return;
            if (url == null || url.isBlank()) return;
            LlmUpstream u = new LlmUpstream();
            u.setName("默认");
            u.setBaseUrl(stripTrailingSlash(url.trim()));
            u.setApiKey(apiKey == null ? "" : apiKey);
            u.setModelPatterns("*");
            u.setEnabled(1);
            u.setSortOrder(0);
            u.setDescription("由旧版单上游配置自动迁移");
            // 将旧全局默认参数与价格拷贝过来（保持旧行为）
            if (globalConfig != null) {
                try {
                    u.setTemperature(globalConfig.getTemperature());
                    u.setTopP(globalConfig.getTopP());
                    u.setMaxTokens(globalConfig.getMaxTokens());
                    u.setPresencePenalty(globalConfig.getPresencePenalty());
                    u.setFrequencyPenalty(globalConfig.getFrequencyPenalty());
                    u.setInputPricePerM(globalConfig.getInputPricePerM());
                    u.setOutputPricePerM(globalConfig.getOutputPricePerM());
                    u.setCurrency("CNY");
                } catch (Exception ignored) { }
            }
            u.setCreateTime(TimeUtil.now());
            u.setUpdateTime(TimeUtil.now());
            mapper.insert(u);
        } catch (Exception ignored) { }
    }

    // ─────────────────────────── 上游能力查询 ───────────────────────────

    /** 单个上游的模型列表（调用其 /models）。失败返回 null。 */
    public JsonNode fetchModels(LlmUpstream u) {
        try {
            HttpRequest.Builder b = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl(u) + "/models"))
                    .timeout(Duration.ofSeconds(8))
                    .header("Accept", "application/json")
                    .GET();
            String auth = authHeader(u, null);
            if (auth != null && !auth.isBlank()) {
                b.header("Authorization", auth);
            }
            HttpResponse<String> resp = httpClient.send(b.build(), HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() == 200) {
                return objectMapper.readTree(resp.body());
            }
        } catch (Exception ignored) { }
        return null;
    }

    /**
     * 聚合所有启用上游的模型（供 /v1/models）。任一上游不可达不影响其它。
     * 返回 { object: "list", data: [ { id, object:"model", created, owned_by } ] }
     */
    public Map<String, Object> aggregateModels() {
        List<LlmUpstream> ups = listEnabled();
        List<CompletableFuture<Map<String, Object>>> futures = new ArrayList<>();
        for (LlmUpstream u : ups) {
            futures.add(CompletableFuture.supplyAsync(() -> probeEntry(u), executor));
        }
        List<Object> data = new ArrayList<>();
        List<Map<String, Object>> upstreams = new ArrayList<>();
        for (CompletableFuture<Map<String, Object>> f : futures) {
            Map<String, Object> entry = f.join();
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> objs = (List<Map<String, Object>>) entry.remove("modelObjects");
            if (objs != null) data.addAll(objs);
            upstreams.add(entry);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("object", "list");
        out.put("data", data);
        out.put("upstreams", upstreams);
        return out;
    }

    /** 拉取单上游模型：{ upstreamId, name, reachable, models:[id], modelObjects:[openai对象] }。 */
    private Map<String, Object> probeEntry(LlmUpstream u) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("upstreamId", u.getId());
        entry.put("name", u.getName());
        List<Object> ids = new ArrayList<>();
        List<Map<String, Object>> modelObjects = new ArrayList<>();
        JsonNode models = fetchModels(u);
        if (models != null && models.has("data")) {
            for (JsonNode n : models.get("data")) {
                String id = n.path("id").asText(null);
                if (id == null) continue;
                ids.add(id);
                Map<String, Object> obj = new LinkedHashMap<>();
                obj.put("id", id);
                obj.put("object", "model");
                obj.put("created", n.path("created").asLong(System.currentTimeMillis() / 1000));
                obj.put("owned_by", u.getName());
                obj.put("upstreamId", u.getId());
                obj.put("upstreamName", u.getName());
                modelObjects.add(obj);
            }
        }
        entry.put("reachable", models != null);
        entry.put("models", ids);
        entry.put("modelObjects", modelObjects);
        return entry;
    }

    // ─────────────────────────── 联通与速度测试 ───────────────────────────

    /**
     * 测试上游联通性与生成速度：发一个极小的流式 chat 请求，
     * 测首字延迟(TTFT)与生成速度(tok/s)。
     *
     * @param u      上游（已填好 baseUrl / apiKey）
     * @param model  要测的模型名；为空时自动取该上游第一个模型
     * @param prompt 测试提示词；为空用默认短句
     * @param maxTokens 最多生成 token 数（默认 64）
     */
    public Map<String, Object> speedTest(LlmUpstream u, String model, String prompt, Integer maxTokens) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("reachable", false);
        out.put("model", model);
        out.put("ttftMs", null);
        out.put("totalMs", null);
        out.put("tokens", 0);
        out.put("tokensPerSec", 0.0);
        out.put("error", null);

        // 未指定模型时自动探测
        if (model == null || model.isBlank()) {
            JsonNode models = fetchModels(u);
            if (models != null && models.has("data") && models.get("data").size() > 0) {
                model = models.get("data").get(0).path("id").asText(null);
            }
            if (model == null || model.isBlank()) {
                out.put("error", "无法确定测试模型（上游未返回模型列表）");
                return out;
            }
            out.put("model", model);
        }

        String text = (prompt == null || prompt.isBlank())
                ? "请用一句话介绍你自己。" : prompt;
        int maxTok = (maxTokens == null || maxTokens <= 0) ? 64 : maxTokens;

        try {
            ObjectNode body = objectMapper.createObjectNode();
            body.put("model", model);
            body.put("stream", true);
            body.put("max_tokens", maxTok);
            body.put("temperature", 0.0);
            var messages = body.putArray("messages");
            var msg = messages.addObject();
            msg.put("role", "user");
            msg.put("content", text);

            HttpRequest.Builder rb = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl(u) + "/chat/completions"))
                    .timeout(Duration.ofSeconds(120))
                    .header("Content-Type", "application/json")
                    .header("Accept", "text/event-stream")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8));
            String auth = authHeader(u, null);
            if (auth != null && !auth.isBlank()) rb.header("Authorization", auth);

            long t0 = System.currentTimeMillis();
            HttpResponse<InputStream> resp = httpClient.send(rb.build(), HttpResponse.BodyHandlers.ofInputStream());
            if (resp.statusCode() != 200) {
                String err = new String(resp.body().readAllBytes(), StandardCharsets.UTF_8);
                out.put("error", "HTTP " + resp.statusCode() + ": " + truncate(err, 200));
                return out;
            }

            long ttft = -1;
            long tFirst = -1;
            long tLast = t0;
            int tokens = 0;
            StringBuilder gen = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(resp.body(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.isEmpty() || !line.startsWith("data:")) continue;
                    String data = line.substring(5).trim();
                    if ("[DONE]".equals(data)) break;
                    try {
                        JsonNode chunk = objectMapper.readTree(data);
                        JsonNode choices = chunk.get("choices");
                        if (choices != null && choices.isArray() && !choices.isEmpty()) {
                            JsonNode delta = choices.get(0).get("delta");
                            if (delta != null) {
                                JsonNode content = delta.get("content");
                                if (content != null && content.isTextual() && !content.asText().isEmpty()) {
                                    String piece = content.asText();
                                    long now = System.currentTimeMillis();
                                    if (tFirst < 0) {
                                        tFirst = now;
                                        ttft = now - t0;
                                    }
                                    tLast = now;
                                    tokens += tokenCountUtil.count(piece);
                                    gen.append(piece);
                                }
                            }
                        }
                    } catch (Exception ignored) { }
                }
            }

            long totalMs = System.currentTimeMillis() - t0;
            out.put("reachable", true);
            out.put("ttftMs", ttft < 0 ? null : ttft);
            out.put("totalMs", totalMs);
            out.put("tokens", tokens);
            // 生成速度：从首字到最后一个 token 的速率（排除排队/预填充时间）
            double genSec = (tFirst > 0 && tLast > tFirst) ? (tLast - tFirst) / 1000.0 : 0.0;
            double tps = genSec > 0 ? tokens / genSec : (totalMs > 0 ? tokens / (totalMs / 1000.0) : 0.0);
            out.put("tokensPerSec", round2(tps));
            out.put("sample", truncate(gen.toString(), 120));
        } catch (Exception e) {
            out.put("error", e.getClass().getSimpleName() + ": " + e.getMessage());
        }
        return out;
    }

    private String truncate(String s, int max) {
        if (s == null) return null;
        return s.length() <= max ? s : s.substring(0, max) + "...";
    }

    private double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    // ─────────────────────────── 管理台用的健康检查 ───────────────────────────

    /** 单个上游是否可达。 */
    public Map<String, Object> probe(LlmUpstream u) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", u.getId());
        out.put("name", u.getName());
        JsonNode models = fetchModels(u);
        List<Object> ids = new ArrayList<>();
        if (models != null && models.has("data")) {
            for (JsonNode n : models.get("data")) {
                ids.add(n.path("id").asText(null));
            }
        }
        out.put("reachable", models != null);
        out.put("models", ids);
        return out;
    }
}
