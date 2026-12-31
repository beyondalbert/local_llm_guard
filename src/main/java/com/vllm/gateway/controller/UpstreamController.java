package com.vllm.gateway.controller;

import com.vllm.gateway.entity.LlmUpstream;
import com.vllm.gateway.service.LlmUpstreamService;
import com.vllm.gateway.util.R;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 多上游本地大模型服务的增删改查与健康检查。
 */
@RestController
@RequestMapping("/api/admin/upstreams")
public class UpstreamController {

    @Autowired
    private LlmUpstreamService upstreamService;

    @GetMapping
    public R<List<Map<String, Object>>> list() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (LlmUpstream u : upstreamService.listAll()) {
            out.add(mask(u));
        }
        return R.ok(out);
    }

    /** 各上游健康检查 + 其模型列表。 */
    @GetMapping("/probe")
    public R<List<Map<String, Object>>> probe() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (LlmUpstream u : upstreamService.listAll()) {
            Map<String, Object> p = upstreamService.probe(u);
            p.put("enabled", u.getEnabled() != null && u.getEnabled() == 1);
            out.add(p);
        }
        return R.ok(out);
    }

    /** 聚合所有模型 + 归属上游（Chat 页选择器用）。 */
    @GetMapping("/models")
    public R<Map<String, Object>> models() {
        return R.ok(upstreamService.aggregateModels());
    }

    /**
     * 检测上游可用模型（不保存）。传入 baseUrl，可选 apiKey；
     * 若编辑场景下未传 apiKey 但传了 id，则复用已存上游的 key。
     */
    @PostMapping("/detect")
    public R<Map<String, Object>> detect(@RequestBody DetectBody body) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("reachable", false);
        out.put("models", new ArrayList<>());
        if (body == null || body.baseUrl == null || body.baseUrl.isBlank()) {
            return R.error(400, "请先填写上游地址");
        }
        LlmUpstream probeTarget = new LlmUpstream();
        probeTarget.setBaseUrl(body.baseUrl.trim());
        String key = body.apiKey;
        if ((key == null || key.isBlank()) && body.id != null && body.id > 0) {
            LlmUpstream stored = upstreamService.get(body.id);
            if (stored != null) key = stored.getApiKey();
        }
        probeTarget.setApiKey(key);
        com.fasterxml.jackson.databind.JsonNode data = upstreamService.fetchModels(probeTarget);
        List<String> modelIds = new ArrayList<>();
        if (data != null && data.has("data")) {
            for (com.fasterxml.jackson.databind.JsonNode n : data.get("data")) {
                String id = n.path("id").asText(null);
                if (id != null) modelIds.add(id);
            }
        }
        out.put("reachable", data != null);
        out.put("models", modelIds);
        return R.ok(out);
    }

    public static class DetectBody {
        public String baseUrl;
        public String apiKey;
        public Long id;
    }

    /**
     * 联通与速度测试。
     * - 已保存上游：传 id（可覆盖 model/prompt/maxTokens）
     * - 未保存（表单里刚填的）：传 baseUrl + 可选 apiKey
     */
    @PostMapping("/speedtest")
    public R<Map<String, Object>> speedTest(@RequestBody SpeedTestBody body) {
        if (body == null) {
            return R.error(400, "参数不能为空");
        }
        LlmUpstream target = null;
        if (body.id != null && body.id > 0) {
            target = upstreamService.get(body.id);
            if (target == null) {
                return R.error(404, "上游不存在");
            }
            // 允许用表单里改过的地址/Key 临时覆盖（未保存测试）
            if (body.baseUrl != null && !body.baseUrl.isBlank()) {
                target.setBaseUrl(body.baseUrl.trim());
            }
            if (body.apiKey != null && !body.apiKey.isBlank()) {
                target.setApiKey(body.apiKey);
            }
        } else {
            if (body.baseUrl == null || body.baseUrl.isBlank()) {
                return R.error(400, "请提供上游 id 或上游地址");
            }
            target = new LlmUpstream();
            target.setBaseUrl(body.baseUrl.trim());
            target.setApiKey(body.apiKey);
        }
        Map<String, Object> result = upstreamService.speedTest(target, body.model, body.prompt, body.maxTokens);
        return R.ok(result);
    }

    public static class SpeedTestBody {
        public Long id;
        public String baseUrl;
        public String apiKey;
        public String model;
        public String prompt;
        public Integer maxTokens;
    }

    @PostMapping
    public R<Map<String, Object>> create(@RequestBody LlmUpstream body) {
        if (invalid(body)) {
            return R.error(400, "名称与上游地址不能为空");
        }
        return R.ok(mask(upstreamService.create(body)));
    }

    @PutMapping("/{id}")
    public R<Map<String, Object>> update(@PathVariable Long id, @RequestBody UpdateBody body) {
        LlmUpstream existing = upstreamService.get(id);
        if (existing == null) {
            return R.error(404, "上游不存在");
        }
        LlmUpstream u = body.toEntity();
        u.setId(id);
        if (invalid(u)) {
            return R.error(400, "名称与上游地址不能为空");
        }
        // 前端不回传 api-key 明文（列表已脱敏）：未提供或为空则保留旧 key；显式 clear=true 时清除
        if (body.clearApiKey != null && body.clearApiKey) {
            u.setApiKey("");
        } else if (u.getApiKey() == null || u.getApiKey().isBlank()) {
            u.setApiKey(existing.getApiKey());
        }
        return R.ok(mask(upstreamService.update(u)));
    }

    @DeleteMapping("/{id}")
    public R<Void> delete(@PathVariable Long id) {
        upstreamService.delete(id);
        return R.ok();
    }

    /** 接受前端传入，额外带 clearApiKey 标记以便主动清空 api-key。 */
    public static class UpdateBody {
        public String name;
        public String baseUrl;
        public String apiKey;
        public String modelPatterns;
        public Integer enabled;
        public Integer sortOrder;
        public String description;
        public Double temperature;
        public Double topP;
        public Integer maxTokens;
        public Double presencePenalty;
        public Double frequencyPenalty;
        public Double inputPricePerM;
        public Double outputPricePerM;
        public String currency;
        public Boolean clearApiKey;

        public LlmUpstream toEntity() {
            LlmUpstream u = new LlmUpstream();
            u.setName(name);
            u.setBaseUrl(baseUrl);
            u.setApiKey(apiKey);
            u.setModelPatterns(modelPatterns);
            u.setEnabled(enabled);
            u.setSortOrder(sortOrder);
            u.setDescription(description);
            u.setTemperature(temperature);
            u.setTopP(topP);
            u.setMaxTokens(maxTokens);
            u.setPresencePenalty(presencePenalty);
            u.setFrequencyPenalty(frequencyPenalty);
            u.setInputPricePerM(inputPricePerM);
            u.setOutputPricePerM(outputPricePerM);
            u.setCurrency(currency);
            return u;
        }
    }

    private boolean invalid(LlmUpstream u) {
        return u == null || u.getName() == null || u.getName().isBlank()
                || u.getBaseUrl() == null || u.getBaseUrl().isBlank();
    }

    /** 返回给前端时隐藏 api-key 明文（仅保留末 4 位提示）。 */
    private Map<String, Object> mask(LlmUpstream u) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", u.getId());
        m.put("name", u.getName());
        m.put("baseUrl", u.getBaseUrl());
        m.put("modelPatterns", u.getModelPatterns());
        m.put("enabled", u.getEnabled());
        m.put("sortOrder", u.getSortOrder());
        m.put("description", u.getDescription());
        m.put("temperature", u.getTemperature());
        m.put("topP", u.getTopP());
        m.put("maxTokens", u.getMaxTokens());
        m.put("presencePenalty", u.getPresencePenalty());
        m.put("frequencyPenalty", u.getFrequencyPenalty());
        m.put("inputPricePerM", u.getInputPricePerM());
        m.put("outputPricePerM", u.getOutputPricePerM());
        m.put("currency", u.getCurrency());
        m.put("createTime", u.getCreateTime());
        m.put("updateTime", u.getUpdateTime());
        String key = u.getApiKey();
        boolean hasKey = key != null && !key.isBlank();
        m.put("hasApiKey", hasKey);
        m.put("apiKeyMask", hasKey ? "****" + key.substring(Math.max(0, key.length() - 4)) : "");
        return m;
    }
}
