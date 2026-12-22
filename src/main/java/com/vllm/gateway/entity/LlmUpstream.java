package com.vllm.gateway.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

@Data
@TableName("llm_upstream")
public class LlmUpstream {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String name;
    private String baseUrl;
    private String apiKey;
    private String modelPatterns;
    private Integer enabled;
    private Integer sortOrder;
    private String description;

    // 与"模型配置"一致的默认采样参数（可选；未填则不覆盖客户端参数）
    private Double temperature;
    private Double topP;
    private Integer maxTokens;
    private Double presencePenalty;
    private Double frequencyPenalty;

    // 独立计价（元/百万 token）
    private Double inputPricePerM;
    private Double outputPricePerM;
    private String currency;

    private String createTime;
    private String updateTime;
}
