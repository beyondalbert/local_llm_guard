package com.vllm.gateway.service;

import com.vllm.gateway.entity.SystemConfig;
import com.vllm.gateway.repository.SystemConfigMapper;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;

@Service
public class ConfigService {

    public static final String K_UPSTREAM_URL = "upstream.url";
    public static final String K_UPSTREAM_API_KEY = "upstream.api-key";
    public static final String K_DEFAULT_MODEL = "model.default";
    public static final String K_TEMPERATURE = "model.temperature";
    public static final String K_MAX_TOKENS = "model.max_tokens";
    public static final String K_TOP_P = "model.top_p";
    public static final String K_PRESENCE_PENALTY = "model.presence_penalty";
    public static final String K_FREQUENCY_PENALTY = "model.frequency_penalty";
    public static final String K_PRICE_INPUT = "price.input-per-m";
    public static final String K_PRICE_OUTPUT = "price.output-per-m";
    // 远程监控节点 SSH 统一凭据
    public static final String K_NODE_SSH_USER = "node.ssh-user";
    public static final String K_NODE_SSH_PASSWORD = "node.ssh-password";

    @Value("${vllm.upstream-url}")
    private String defaultUpstreamUrl;

    @Autowired
    private SystemConfigMapper systemConfigMapper;

    @PostConstruct
    public void ensureDefaults() {
        putIfAbsent(K_UPSTREAM_URL, defaultUpstreamUrl);
        putIfAbsent(K_UPSTREAM_API_KEY, "");
        putIfAbsent(K_DEFAULT_MODEL, "");
        putIfAbsent(K_TEMPERATURE, "0.7");
        putIfAbsent(K_MAX_TOKENS, "2048");
        putIfAbsent(K_TOP_P, "1.0");
        putIfAbsent(K_PRESENCE_PENALTY, "0.0");
        putIfAbsent(K_FREQUENCY_PENALTY, "0.0");
        putIfAbsent(K_PRICE_INPUT, "0.0");
        putIfAbsent(K_PRICE_OUTPUT, "0.0");
        putIfAbsent(K_NODE_SSH_USER, "");
        putIfAbsent(K_NODE_SSH_PASSWORD, "");
    }

    public String getUpstreamUrl() {
        return get(K_UPSTREAM_URL, defaultUpstreamUrl);
    }

    /**
     * 上游 vLLM 自己的 API Key（可空）。
     * 留空时网关会把客户端传来的 Key 透传给上游。
     */
    public String getUpstreamApiKey() {
        return get(K_UPSTREAM_API_KEY, "");
    }

    /** 远程监控节点统一 SSH 用户名。 */
    public String getNodeSshUser() {
        return get(K_NODE_SSH_USER, "");
    }

    /** 远程监控节点统一 SSH 密码。 */
    public String getNodeSshPassword() {
        return get(K_NODE_SSH_PASSWORD, "");
    }

    public String getDefaultModel() {
        return get(K_DEFAULT_MODEL, "");
    }

    public double getTemperature() {
        return parseDouble(get(K_TEMPERATURE, "0.7"), 0.7);
    }

    public int getMaxTokens() {
        return parseInt(get(K_MAX_TOKENS, "2048"), 2048);
    }

    public double getTopP() {
        return parseDouble(get(K_TOP_P, "1.0"), 1.0);
    }

    public double getPresencePenalty() {
        return parseDouble(get(K_PRESENCE_PENALTY, "0.0"), 0.0);
    }

    public double getFrequencyPenalty() {
        return parseDouble(get(K_FREQUENCY_PENALTY, "0.0"), 0.0);
    }

    /**
     * 输入每百万 Token 的价格（元）。
     */
    public double getInputPricePerM() {
        return parseDouble(get(K_PRICE_INPUT, "0.0"), 0.0);
    }

    /**
     * 输出每百万 Token 的价格（元）。
     */
    public double getOutputPricePerM() {
        return parseDouble(get(K_PRICE_OUTPUT, "0.0"), 0.0);
    }

    /**
     * 由 token 数量计算费用（元）。
     */
    public double calcCost(long promptTokens, long completionTokens) {
        return promptTokens / 1_000_000.0 * getInputPricePerM()
                + completionTokens / 1_000_000.0 * getOutputPricePerM();
    }

    /** 指定上游的价格计算，无则回退全局。 */
    public double calcCost(long promptTokens, long completionTokens,
                           Double inputPricePerM, Double outputPricePerM) {
        double in = inputPricePerM == null ? getInputPricePerM() : inputPricePerM;
        double out = outputPricePerM == null ? getOutputPricePerM() : outputPricePerM;
        return promptTokens / 1_000_000.0 * in + completionTokens / 1_000_000.0 * out;
    }

    public Map<String, Object> getAll() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("upstreamUrl", getUpstreamUrl());
        map.put("upstreamApiKey", getUpstreamApiKey());
        map.put("defaultModel", getDefaultModel());
        map.put("temperature", getTemperature());
        map.put("maxTokens", getMaxTokens());
        map.put("topP", getTopP());
        map.put("presencePenalty", getPresencePenalty());
        map.put("frequencyPenalty", getFrequencyPenalty());
        map.put("inputPricePerM", getInputPricePerM());
        map.put("outputPricePerM", getOutputPricePerM());
        map.put("currency", "CNY");
        map.put("nodeSshUser", getNodeSshUser());
        // 密码不回传明文，仅告知是否已设置
        map.put("nodeSshPasswordSet", !getNodeSshPassword().isEmpty());
        return map;
    }

    public void save(Map<String, Object> values) {
        if (values == null) {
            return;
        }
        saveValue(values, "upstreamUrl", K_UPSTREAM_URL);
        saveValue(values, "upstreamApiKey", K_UPSTREAM_API_KEY);
        saveValue(values, "defaultModel", K_DEFAULT_MODEL);
        saveValue(values, "temperature", K_TEMPERATURE);
        saveValue(values, "maxTokens", K_MAX_TOKENS);
        saveValue(values, "topP", K_TOP_P);
        saveValue(values, "presencePenalty", K_PRESENCE_PENALTY);
        saveValue(values, "frequencyPenalty", K_FREQUENCY_PENALTY);
        saveValue(values, "inputPricePerM", K_PRICE_INPUT);
        saveValue(values, "outputPricePerM", K_PRICE_OUTPUT);
        saveValue(values, "nodeSshUser", K_NODE_SSH_USER);
        // 密码：未传或为空则保留原值（前端不回显明文）
        if (values.containsKey("nodeSshPassword")) {
            Object pwd = values.get("nodeSshPassword");
            if (pwd != null && !String.valueOf(pwd).isEmpty()) {
                set(K_NODE_SSH_PASSWORD, String.valueOf(pwd));
            }
        }
    }

    private void saveValue(Map<String, Object> values, String key, String dbKey) {
        if (values.containsKey(key)) {
            Object value = values.get(key);
            set(dbKey, value == null ? "" : String.valueOf(value));
        }
    }

    private void putIfAbsent(String key, String value) {
        if (systemConfigMapper.selectById(key) == null) {
            SystemConfig config = new SystemConfig();
            config.setConfigKey(key);
            config.setConfigValue(value);
            systemConfigMapper.insert(config);
        }
    }

    private void set(String key, String value) {
        SystemConfig config = systemConfigMapper.selectById(key);
        if (config == null) {
            config = new SystemConfig();
            config.setConfigKey(key);
            config.setConfigValue(value);
            systemConfigMapper.insert(config);
        } else {
            config.setConfigValue(value);
            systemConfigMapper.updateById(config);
        }
    }

    private String get(String key, String defaultValue) {
        SystemConfig config = systemConfigMapper.selectById(key);
        if (config == null || config.getConfigValue() == null || config.getConfigValue().isBlank()) {
            return defaultValue;
        }
        return config.getConfigValue();
    }

    private int parseInt(String value, int defaultValue) {
        try {
            return Integer.parseInt(value.trim());
        } catch (Exception e) {
            return defaultValue;
        }
    }

    private double parseDouble(String value, double defaultValue) {
        try {
            return Double.parseDouble(value.trim());
        } catch (Exception e) {
            return defaultValue;
        }
    }
}
