package com.vllm.gateway.controller;

import com.vllm.gateway.entity.MonitorNode;
import com.vllm.gateway.service.NodeMonitorService;
import com.vllm.gateway.util.R;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 远程监控节点：CRUD + 手工刷新 + 连接测试。
 */
@RestController
@RequestMapping("/api/admin/nodes")
public class NodeController {

    @Autowired
    private NodeMonitorService nodeMonitorService;

    /** 节点列表 + 缓存快照（不触发 SSH）。 */
    @GetMapping
    public R<List<Map<String, Object>>> list() {
        return R.ok(nodeMonitorService.snapshotList());
    }

    /** 节点配置列表（管理用，不含快照）。 */
    @GetMapping("/config")
    public R<List<MonitorNode>> config() {
        return R.ok(nodeMonitorService.listNodes());
    }

    /** 手工刷新：不传 id 刷全部启用节点，传 id 只刷该节点。 */
    @PostMapping("/refresh")
    public R<List<Map<String, Object>>> refresh(@RequestParam(required = false) Long id) {
        if (id != null) {
            nodeMonitorService.refreshOne(id);
            return R.ok(nodeMonitorService.snapshotList());
        }
        return R.ok(nodeMonitorService.refreshAll());
    }

    @PostMapping
    public R<MonitorNode> create(@RequestBody MonitorNode body) {
        if (invalid(body)) {
            return R.error(400, "名称与主机地址不能为空");
        }
        return R.ok(nodeMonitorService.createNode(body));
    }

    @PutMapping("/{id}")
    public R<MonitorNode> update(@PathVariable Long id, @RequestBody MonitorNode body) {
        MonitorNode existing = nodeMonitorService.getNode(id);
        if (existing == null) {
            return R.error(404, "节点不存在");
        }
        body.setId(id);
        if (invalid(body)) {
            return R.error(400, "名称与主机地址不能为空");
        }
        return R.ok(nodeMonitorService.updateNode(body));
    }

    @DeleteMapping("/{id}")
    public R<Void> delete(@PathVariable Long id) {
        nodeMonitorService.deleteNode(id);
        return R.ok();
    }

    /** 测试 SSH 连通性（用全局统一用户名/密码）。 */
    @PostMapping("/test")
    public R<Map<String, Object>> test(@RequestBody TestBody body) {
        if (body == null || body.host == null || body.host.isBlank()) {
            return R.error(400, "请填写主机地址");
        }
        return R.ok(nodeMonitorService.testConnection(body.host.trim(), body.sshPort));
    }

    public static class TestBody {
        public String host;
        public Integer sshPort;
    }

    private boolean invalid(MonitorNode n) {
        return n == null || n.getName() == null || n.getName().isBlank()
                || n.getHost() == null || n.getHost().isBlank();
    }
}
