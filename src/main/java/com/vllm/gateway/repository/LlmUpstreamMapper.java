package com.vllm.gateway.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.vllm.gateway.entity.LlmUpstream;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

@Mapper
public interface LlmUpstreamMapper extends BaseMapper<LlmUpstream> {

    @Select("SELECT COUNT(*) FROM llm_upstream")
    Long countAll();
}
