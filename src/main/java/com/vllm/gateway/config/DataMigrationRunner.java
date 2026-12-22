package com.vllm.gateway.config;

import com.vllm.gateway.repository.ApiKeyMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

@Component
public class DataMigrationRunner implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(DataMigrationRunner.class);

    @Autowired
    private ApiKeyMapper apiKeyMapper;

    @Autowired
    private com.vllm.gateway.repository.ColumnMigrationMapper columnMigrationMapper;

    @Autowired(required = false)
    private com.vllm.gateway.service.ConfigService configService;

    @Autowired(required = false)
    private com.vllm.gateway.service.LlmUpstreamService upstreamService;

    @Value("${vllm.upstream-url:}")
    private String legacyUpstreamUrl;

    @Value("${spring.datasource.url}")
    private String datasourceUrl;

    @Override
    public void run(String... args) {
        try {
            Long keys = apiKeyMapper.selectCount(null);
            log.info("数据库: {} （API Key 数量: {}）", datasourceUrl, keys);
        } catch (Exception e) {
            log.warn("读取 API Key 数量失败: {}", e.getMessage());
        }
        try {
            List<Map<String, Object>> columns = apiKeyMapper.tableInfoApiKey();
            boolean hasPrefix = columns.stream()
                    .anyMatch(c -> "key_prefix".equalsIgnoreCase(String.valueOf(c.get("name"))));
            if (!hasPrefix) {
                apiKeyMapper.addKeyPrefixColumn();
                log.info("已为 api_key 表补充 key_prefix 列");
            }
        } catch (Exception e) {
            log.warn("api_key 表迁移检查失败（可忽略，若 key_prefix 列已存在）: {}", e.getMessage());
        }
        // 为已存在的表补齐新增列（多上游参数/价格 + 请求日志 upstream_id/cost）
        ensureColumns();
        // 首次启动：从旧版单上游配置种子一条上游（如果表为空）
        try {
            if (upstreamService != null) {
                String url = null;
                String apiKey = null;
                try {
                    if (configService != null) {
                        url = configService.getUpstreamUrl();
                        apiKey = configService.getUpstreamApiKey();
                    }
                } catch (Exception ignored) { }
                if ((url == null || url.isBlank()) && legacyUpstreamUrl != null && !legacyUpstreamUrl.isBlank()) {
                    url = legacyUpstreamUrl;
                }
                upstreamService.seedIfEmpty(url, apiKey, configService);
            }
        } catch (Exception e) {
            log.warn("上游种子失败（可忽略）: {}", e.getMessage());
        }
    }

    /** 逐列检查并补列，失败仅告警不影响启动。 */
    private void ensureColumns() {
        // llm_upstream：采样参数 + 独立价格
        ensureColumn("llm_upstream", "temperature", "REAL");
        ensureColumn("llm_upstream", "top_p", "REAL");
        ensureColumn("llm_upstream", "max_tokens", "INTEGER");
        ensureColumn("llm_upstream", "presence_penalty", "REAL");
        ensureColumn("llm_upstream", "frequency_penalty", "REAL");
        ensureColumn("llm_upstream", "input_price_per_m", "REAL");
        ensureColumn("llm_upstream", "output_price_per_m", "REAL");
        ensureColumn("llm_upstream", "currency", "TEXT");
        // request_log：上游归属 + 单次成本
        ensureColumn("request_log", "upstream_id", "INTEGER");
        ensureColumn("request_log", "cost", "REAL");
    }

    private void ensureColumn(String table, String column, String definition) {
        try {
            if (columnMigrationMapper.tableExists(table) == null
                    || columnMigrationMapper.tableExists(table) == 0) {
                return; // 表不存在（将由 schema.sql 创建）
            }
            List<Map<String, Object>> cols = columnMigrationMapper.tableInfo(table);
            boolean has = cols.stream()
                    .anyMatch(c -> column.equalsIgnoreCase(String.valueOf(c.get("name"))));
            if (!has) {
                columnMigrationMapper.addColumn(table, column, definition);
                log.info("已为 {} 表补充 {} 列", table, column);
            }
        } catch (Exception e) {
            log.warn("{} 表补列 {} 失败（可忽略，若列已存在）: {}", table, column, e.getMessage());
        }
    }
}
