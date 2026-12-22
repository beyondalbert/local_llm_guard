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
    private String createTime;
    private String updateTime;
}
