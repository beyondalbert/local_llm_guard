package com.vllm.gateway.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.vllm.gateway.entity.RequestLog;
import com.vllm.gateway.repository.ChatSessionMapper;
import com.vllm.gateway.repository.RequestLogMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class StatService {

    private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    @Autowired
    private RequestLogMapper requestLogMapper;

    @Autowired
    private ChatSessionMapper chatSessionMapper;

    @Autowired
    private ConfigService configService;

    public Map<String, Object> dashboard() {
        Map<String, Object> map = new HashMap<>();
        double inPerTok = perToken(configService.getInputPricePerM());
        double outPerTok = perToken(configService.getOutputPricePerM());
        long totalPrompt = nvl(requestLogMapper.sumPromptTokens());
        long totalCompletion = nvl(requestLogMapper.sumCompletionTokens());
        map.put("totalRequests", nvl(requestLogMapper.countAll()));
        map.put("totalPromptTokens", totalPrompt);
        map.put("totalCompletionTokens", totalCompletion);
        map.put("totalTokens", totalPrompt + totalCompletion);
        map.put("totalCost", nvlD(requestLogMapper.sumCost(inPerTok, outPerTok)));
        map.put("inputPricePerM", configService.getInputPricePerM());
        map.put("outputPricePerM", configService.getOutputPricePerM());
        map.put("currency", "CNY");
        map.put("totalSessions", nvl(chatSessionMapper.countAll()));

        String todayStart = LocalDate.now().atStartOfDay().format(TIME_FORMAT);
        String tomorrowStart = LocalDate.now().plusDays(1).atStartOfDay().format(TIME_FORMAT);
        map.put("todayRequests", nvl(requestLogMapper.countBetween(todayStart, tomorrowStart)));
        map.put("todayTokens", nvl(requestLogMapper.sumTokensBetween(todayStart, tomorrowStart)));
        map.put("todayCost", nvlD(requestLogMapper.sumCostBetween(todayStart, tomorrowStart, inPerTok, outPerTok)));

        String sevenDaysAgo = LocalDate.now().minusDays(6).atStartOfDay().format(TIME_FORMAT);
        List<Map<String, Object>> byDay = requestLogMapper.countByDay(sevenDaysAgo);
        Map<String, Long> dayCount = new LinkedHashMap<>();
        for (Map<String, Object> row : byDay) {
            Object day = row.get("day");
            Object cnt = row.get("cnt");
            if (day != null) {
                dayCount.put(String.valueOf(day), cnt == null ? 0L : ((Number) cnt).longValue());
            }
        }
        List<Map<String, Object>> trend = new ArrayList<>();
        for (int i = 6; i >= 0; i--) {
            String day = LocalDate.now().minusDays(i).format(DATE_FORMAT);
            Map<String, Object> point = new HashMap<>();
            point.put("date", day);
            point.put("count", dayCount.getOrDefault(day, 0L));
            trend.add(point);
        }
        map.put("requestTrend", trend);
        map.put("modelDistribution", requestLogMapper.countByModel());
        map.put("statusDistribution", requestLogMapper.countByStatus());
        map.put("keyUsage", requestLogMapper.usageByKey(inPerTok, outPerTok));
        map.put("upstreamUsage", requestLogMapper.usageByUpstream(inPerTok, outPerTok));
        return map;
    }

    /** 每百万价格 -> 每个 token 价格 */
    private double perToken(double perM) {
        return perM / 1_000_000.0;
    }

    private double nvlD(Double v) {
        return v == null ? 0.0 : v;
    }

    public List<Map<String, Object>> dailyStats(int days, List<Long> apiKeyIds) {
        if (days <= 0) {
            days = 7;
        }
        LocalDate startDate = LocalDate.now().minusDays(days - 1L);
        String start = startDate.atStartOfDay().format(TIME_FORMAT);
        List<Long> keys = (apiKeyIds == null || apiKeyIds.isEmpty()) ? null : apiKeyIds;
        List<Map<String, Object>> rows = requestLogMapper.dailyStats(start, keys,
                perToken(configService.getInputPricePerM()),
                perToken(configService.getOutputPricePerM()));

        Map<String, Map<String, Object>> byDay = new LinkedHashMap<>();
        for (Map<String, Object> row : rows) {
            Object day = row.get("day");
            if (day == null) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("date", String.valueOf(day));
            item.put("requests", toLong(row.get("requests")));
            item.put("promptTokens", toLong(row.get("promptTokens")));
            item.put("completionTokens", toLong(row.get("completionTokens")));
            item.put("totalTokens", toLong(row.get("totalTokens")));
            item.put("totalCost", toDouble(row.get("totalCost")));
            byDay.put(String.valueOf(day), item);
        }

        List<Map<String, Object>> result = new ArrayList<>();
        for (int i = days - 1; i >= 0; i--) {
            String day = LocalDate.now().minusDays(i).format(DATE_FORMAT);
            Map<String, Object> item = byDay.get(day);
            if (item == null) {
                item = new LinkedHashMap<>();
                item.put("date", day);
                item.put("requests", 0L);
                item.put("promptTokens", 0L);
                item.put("completionTokens", 0L);
                item.put("totalTokens", 0L);
                item.put("totalCost", 0.0);
            }
            result.add(item);
        }
        return result;
    }

    @Autowired(required = false)
    private com.vllm.gateway.repository.LlmUpstreamMapper llmUpstreamMapper;

    public Map<String, Object> detail(int page, int size, String model, Long apiKeyId,
                                      Integer status, String startTime, String endTime) {
        QueryWrapper<RequestLog> wrapper = buildWrapper(model, apiKeyId, status, startTime, endTime);
        wrapper.orderByDesc("request_time");
        Page<RequestLog> result = requestLogMapper.selectPage(new Page<>(page, size), wrapper);
        java.util.Map<Long, String> upstreamNames = loadUpstreamNames();
        List<Map<String, Object>> rows = new ArrayList<>();
        for (RequestLog r : result.getRecords()) {
            Map<String, Object> row = new HashMap<>();
            row.put("id", r.getId());
            row.put("apiKeyId", r.getApiKeyId());
            row.put("model", r.getModel());
            row.put("promptTokens", r.getPromptTokens());
            row.put("completionTokens", r.getCompletionTokens());
            row.put("requestIp", r.getRequestIp());
            row.put("costMs", r.getCostMs());
            row.put("status", r.getStatus());
            row.put("errorMsg", r.getErrorMsg());
            row.put("requestTime", r.getRequestTime());
            row.put("upstreamId", r.getUpstreamId());
            row.put("upstreamName", r.getUpstreamId() == null ? "未分配" : upstreamNames.getOrDefault(r.getUpstreamId(), "已删除上游"));
            row.put("cost", r.getCost());
            rows.add(row);
        }
        Map<String, Object> map = new HashMap<>();
        map.put("total", result.getTotal());
        map.put("records", rows);
        return map;
    }

    private java.util.Map<Long, String> loadUpstreamNames() {
        java.util.Map<Long, String> m = new java.util.HashMap<>();
        if (llmUpstreamMapper == null) return m;
        try {
            for (com.vllm.gateway.entity.LlmUpstream u : llmUpstreamMapper.selectList(null)) {
                m.put(u.getId(), u.getName());
            }
        } catch (Exception ignored) { }
        return m;
    }

    public byte[] exportCsv(String model, Long apiKeyId, Integer status,
                            String startTime, String endTime) {
        QueryWrapper<RequestLog> wrapper = buildWrapper(model, apiKeyId, status, startTime, endTime);
        wrapper.orderByDesc("request_time");
        List<RequestLog> logs = requestLogMapper.selectList(wrapper);

        StringBuilder sb = new StringBuilder();
        sb.append('\ufeff');
        java.util.Map<Long, String> upstreamNames = loadUpstreamNames();
        sb.append("ID,API Key ID,Model,上游,输入Tok,输出Tok,总Tok,请求 IP,耗时(ms),成本(元),状态,错误信息,请求时间\n");
        for (RequestLog log : logs) {
            long pt = log.getPromptTokens() == null ? 0 : log.getPromptTokens();
            long ct = log.getCompletionTokens() == null ? 0 : log.getCompletionTokens();
            String uname = log.getUpstreamId() == null ? "未分配" : upstreamNames.getOrDefault(log.getUpstreamId(), "已删除上游");
            String cost = log.getCost() == null ? "" : String.valueOf(log.getCost());
            sb.append(csv(log.getId())).append(',')
              .append(csv(log.getApiKeyId())).append(',')
              .append(csv(log.getModel())).append(',')
              .append(csv(uname)).append(',')
              .append(csv(pt)).append(',')
              .append(csv(ct)).append(',')
              .append(csv(pt + ct)).append(',')
              .append(csv(log.getRequestIp())).append(',')
              .append(csv(log.getCostMs())).append(',')
              .append(csv(cost)).append(',')
              .append(csv(log.getStatus())).append(',')
              .append(csv(log.getErrorMsg())).append(',')
              .append(csv(log.getRequestTime())).append('\n');
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    private QueryWrapper<RequestLog> buildWrapper(String model, Long apiKeyId, Integer status,
                                                  String startTime, String endTime) {
        QueryWrapper<RequestLog> wrapper = new QueryWrapper<>();
        if (model != null && !model.isBlank()) {
            wrapper.eq("model", model);
        }
        if (apiKeyId != null) {
            wrapper.eq("api_key_id", apiKeyId);
        }
        if (status != null) {
            wrapper.eq("status", status);
        }
        if (startTime != null && !startTime.isBlank()) {
            wrapper.ge("request_time", startTime);
        }
        if (endTime != null && !endTime.isBlank()) {
            wrapper.le("request_time", endTime);
        }
        return wrapper;
    }

    private double toDouble(Object value) {
        if (value == null) {
            return 0.0;
        }
        if (value instanceof Number) {
            return ((Number) value).doubleValue();
        }
        try {
            return Double.parseDouble(String.valueOf(value));
        } catch (Exception e) {
            return 0.0;
        }
    }

    private long nvl(Long value) {
        return value == null ? 0L : value;
    }

    private long toLong(Object value) {
        return value == null ? 0L : ((Number) value).longValue();
    }

    private String csv(Object value) {
        if (value == null) {
            return "";
        }
        String s = String.valueOf(value);
        if (s.contains(",") || s.contains("\"") || s.contains("\n") || s.contains("\r")) {
            return "\"" + s.replace("\"", "\"\"") + "\"";
        }
        return s;
    }
}
