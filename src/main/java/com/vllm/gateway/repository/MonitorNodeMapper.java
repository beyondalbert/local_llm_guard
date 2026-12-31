package com.vllm.gateway.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.vllm.gateway.entity.MonitorNode;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface MonitorNodeMapper extends BaseMapper<MonitorNode> {
}
