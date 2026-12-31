package com.vllm.gateway.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * 远程监控节点（局域网内的 GB10 算力盒子）。
 * SSH 用户名/密码为全局统一配置（system_config），节点只记录地址。
 */
@Data
@TableName("monitor_node")
public class MonitorNode {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String name;
    private String host;
    private Integer sshPort;
    private String sshUser;
    private Integer enabled;
    private Integer sortOrder;
    private String description;
    private String createTime;
    private String updateTime;
}
