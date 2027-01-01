package com.vllm.gateway.service;

import com.jcraft.jsch.ChannelExec;
import com.jcraft.jsch.JSch;
import com.jcraft.jsch.Session;
import com.vllm.gateway.entity.MonitorNode;
import com.vllm.gateway.repository.MonitorNodeMapper;
import com.vllm.gateway.util.TimeUtil;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 远程节点监控：通过 SSH 在算力盒子上执行采集脚本，解析为与
 * {@link MonitorService#snapshot()} 同构的结构，并缓存最近一次结果。
 *
 * 不做定时采集 —— 仅在管理后台手工触发 refresh 时采集。
 */
@Service
public class NodeMonitorService {

    private static final Logger log = LoggerFactory.getLogger(NodeMonitorService.class);

    @Autowired
    private MonitorNodeMapper nodeMapper;

    @Autowired
    private ConfigService configService;

    private final ExecutorService executor = Executors.newFixedThreadPool(8, r -> {
        Thread t = new Thread(r, "node-monitor");
        t.setDaemon(true);
        return t;
    });

    /** nodeId -> 最近一次采集结果（含 online / error / timestamp / metrics） */
    private final Map<Long, Map<String, Object>> cache = new ConcurrentHashMap<>();

    /** nodeId -> 上一次网络计数（用于算速率） */
    private final Map<Long, long[]> prevNet = new ConcurrentHashMap<>();

    private volatile String collectScript;

    @PreDestroy
    public void shutdown() {
        executor.shutdownNow();
    }

    // ─────────────────────────── 节点 CRUD ───────────────────────────

    public List<MonitorNode> listNodes() {
        List<MonitorNode> all = nodeMapper.selectList(null);
        all.sort(Comparator.comparingInt((MonitorNode n) -> n.getSortOrder() == null ? 0 : n.getSortOrder())
                .thenComparing(n -> n.getId() == null ? 0L : n.getId()));
        return all;
    }

    public MonitorNode getNode(Long id) {
        return nodeMapper.selectById(id);
    }

    public MonitorNode createNode(MonitorNode n) {
        if (n.getSshPort() == null) n.setSshPort(22);
        if (n.getEnabled() == null) n.setEnabled(1);
        if (n.getSortOrder() == null) n.setSortOrder(0);
        n.setCreateTime(TimeUtil.now());
        n.setUpdateTime(TimeUtil.now());
        nodeMapper.insert(n);
        return n;
    }

    public MonitorNode updateNode(MonitorNode n) {
        n.setUpdateTime(TimeUtil.now());
        nodeMapper.updateById(n);
        return nodeMapper.selectById(n.getId());
    }

    public void deleteNode(Long id) {
        nodeMapper.deleteById(id);
        cache.remove(id);
        prevNet.remove(id);
    }

    // ─────────────────────────── 刷新 ───────────────────────────

    /** 刷新所有启用节点（并发）。返回每个节点的最新结果。 */
    public List<Map<String, Object>> refreshAll() {
        List<MonitorNode> nodes = listNodes();
        List<CompletableFuture<Void>> futures = new ArrayList<>();
        for (MonitorNode n : nodes) {
            if (n.getEnabled() != null && n.getEnabled() == 1) {
                futures.add(CompletableFuture.runAsync(() -> refreshOne(n), executor));
            }
        }
        CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();
        return snapshotList();
    }

    /** 刷新单个节点。 */
    public Map<String, Object> refreshOne(Long id) {
        MonitorNode n = nodeMapper.selectById(id);
        if (n == null) return null;
        refreshOne(n);
        return cache.get(id);
    }

    private void refreshOne(MonitorNode n) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", n.getId());
        result.put("name", n.getName());
        result.put("host", n.getHost());
        result.put("timestamp", System.currentTimeMillis());
        try {
            String output = runCollect(n);
            Map<String, Object> metrics = parse(output, n.getId());
            result.put("online", true);
            result.put("error", null);
            result.put("metrics", metrics);
        } catch (Exception e) {
            result.put("online", false);
            result.put("error", e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            result.put("metrics", null);
            log.warn("节点 {} ({}) 采集失败: {}", n.getName(), n.getHost(), e.getMessage());
        }
        cache.put(n.getId(), result);
    }

    /** 节点列表 + 缓存快照（不触发 SSH）。 */
    public List<Map<String, Object>> snapshotList() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (MonitorNode n : listNodes()) {
            Map<String, Object> cached = cache.get(n.getId());
            if (cached != null) {
                out.add(cached);
            } else {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", n.getId());
                item.put("name", n.getName());
                item.put("host", n.getHost());
                item.put("online", null);       // 尚未采集
                item.put("error", null);
                item.put("metrics", null);
                item.put("timestamp", null);
                out.add(item);
            }
        }
        return out;
    }

    // ─────────────────────────── SSH 采集 ───────────────────────────

    private String runCollect(MonitorNode n) throws Exception {
        String user = configService.getNodeSshUser();
        String password = configService.getNodeSshPassword();
        if (user == null || user.isBlank()) {
            throw new IllegalStateException("未配置全局 SSH 用户名（设备监控 → 节点设置）");
        }
        int port = n.getSshPort() == null ? 22 : n.getSshPort();

        Session session = null;
        ChannelExec channel = null;
        try {
            JSch jsch = new JSch();
            session = jsch.getSession(user, n.getHost(), port);
            if (password != null && !password.isEmpty()) {
                session.setPassword(password);
            }
            Properties cfg = new Properties();
            cfg.put("StrictHostKeyChecking", "no");
            cfg.put("PreferredAuthentications", "password,keyboard-interactive");
            session.setConfig(cfg);
            session.setTimeout(5000);
            session.connect(5000);

            channel = (ChannelExec) session.openChannel("exec");
            // 用 bash -s 从 stdin 读脚本，避免引号转义问题
            channel.setCommand("bash -s");
            channel.setInputStream(new java.io.ByteArrayInputStream(script().getBytes(StandardCharsets.UTF_8)));
            InputStream in = channel.getInputStream();
            channel.connect(5000);

            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            long deadline = System.currentTimeMillis() + 12000;
            while (true) {
                while (in.available() > 0) {
                    int r = in.read(buf);
                    if (r < 0) break;
                    bos.write(buf, 0, r);
                }
                if (channel.isClosed()) break;
                if (System.currentTimeMillis() > deadline) {
                    throw new IllegalStateException("采集超时");
                }
                Thread.sleep(50);
            }
            int exit = channel.getExitStatus();
            String out = bos.toString(StandardCharsets.UTF_8);
            if (exit != 0 && out.isBlank()) {
                throw new IllegalStateException("远端脚本退出码 " + exit);
            }
            return out;
        } finally {
            if (channel != null) channel.disconnect();
            if (session != null) session.disconnect();
        }
    }

    /** 测试 SSH 连通性。 */
    public Map<String, Object> testConnection(String host, Integer port) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", false);
        out.put("message", null);
        String user = configService.getNodeSshUser();
        String password = configService.getNodeSshPassword();
        if (user == null || user.isBlank()) {
            out.put("message", "未配置全局 SSH 用户名");
            return out;
        }
        Session session = null;
        try {
            JSch jsch = new JSch();
            session = jsch.getSession(user, host, port == null ? 22 : port);
            if (password != null && !password.isEmpty()) session.setPassword(password);
            Properties cfg = new Properties();
            cfg.put("StrictHostKeyChecking", "no");
            cfg.put("PreferredAuthentications", "password,keyboard-interactive");
            session.setConfig(cfg);
            session.setTimeout(6000);
            session.connect(6000);
            out.put("ok", true);
            out.put("message", "连接成功");
        } catch (Exception e) {
            out.put("message", e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        } finally {
            if (session != null) session.disconnect();
        }
        return out;
    }

    private String script() {
        if (collectScript == null) {
            try (InputStream is = getClass().getResourceAsStream("/scripts/collect.sh")) {
                collectScript = is == null ? "" : new String(is.readAllBytes(), StandardCharsets.UTF_8);
            } catch (Exception e) {
                collectScript = "";
            }
        }
        return collectScript;
    }

    // ─────────────────────────── 解析 ───────────────────────────

    /** 把采集脚本输出解析为与 MonitorService.snapshot() 同构的 Map。 */
    private Map<String, Object> parse(String output, Long nodeId) {
        Map<String, Object> metrics = new LinkedHashMap<>();
        Map<String, Object> cpu = new LinkedHashMap<>();
        Map<String, Object> mem = new LinkedHashMap<>();
        List<Map<String, Object>> disks = new ArrayList<>();
        List<Map<String, Object>> gpus = new ArrayList<>();
        List<Map<String, Object>> gpuProcs = new ArrayList<>();
        Map<String, long[]> netIfaces = new LinkedHashMap<>();

        String section = "";
        String cpuStat1 = null, cpuStat2 = null;
        String hostname = null;

        for (String raw : output.split("\n")) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("[") && line.endsWith("]")) {
                section = line.substring(1, line.length() - 1);
                continue;
            }
            switch (section) {
                case "host":
                    if (line.startsWith("hostname=")) hostname = val(line);
                    break;
                case "cpu":
                    if (line.startsWith("model=")) cpu.put("model", val(line));
                    else if (line.startsWith("cores=")) cpu.put("cores", parseLong(val(line)));
                    else if (line.startsWith("load1=")) cpu.put("load", parseDouble(val(line)));
                    else if (line.startsWith("stat1=")) cpuStat1 = val(line);
                    else if (line.startsWith("stat2=")) cpuStat2 = val(line);
                    break;
                case "mem":
                    if (line.startsWith("total=")) mem.put("total", parseLong(val(line)));
                    else if (line.startsWith("free=")) mem.put("free", parseLong(val(line)));
                    else if (line.startsWith("available=")) mem.put("available", parseLong(val(line)));
                    break;
                case "disk": {
                    String[] p = line.split("\\|");
                    if (p.length >= 5) {
                        Map<String, Object> d = new LinkedHashMap<>();
                        long total = parseLong(p[2]), used = parseLong(p[3]), free = parseLong(p[4]);
                        d.put("path", p[1]);
                        d.put("device", p[0]);
                        d.put("total", total);
                        d.put("used", used);
                        d.put("free", free);
                        d.put("usagePercent", total == 0 ? 0 : round(used / (double) total * 100));
                        disks.add(d);
                    }
                    break;
                }
                case "net": {
                    String[] p = line.split("\\|");
                    if (p.length >= 3) {
                        netIfaces.put(p[0], new long[] { parseLong(p[1]), parseLong(p[2]) });
                    }
                    break;
                }
                case "gpu": {
                    String[] p = line.split("\\|", -1);
                    if (p.length >= 6) {
                        Map<String, Object> g = new LinkedHashMap<>();
                        g.put("available", true);
                        g.put("name", p[0].trim());
                        g.put("temperature", parseLong(p[1]));
                        g.put("utilization", parseLong(p[2]));
                        long mt = parseLong(p[3]), mu = parseLong(p[4]), mf = parseLong(p[5]);
                        g.put("memTotal", mt * 1024L * 1024L);
                        g.put("memUsed", mu * 1024L * 1024L);
                        g.put("memFree", mf * 1024L * 1024L);
                        // 可选字段：GB10 等 SoC 可能不支持（空串或 [N/A]）
                        if (p.length > 6 && !isBlankOrNA(p[6])) g.put("powerDraw", parseDouble(p[6]));
                        if (p.length > 7 && !isBlankOrNA(p[7])) g.put("powerLimit", parseDouble(p[7]));
                        if (p.length > 8 && !isBlankOrNA(p[8])) g.put("clockSmMHz", parseLong(p[8]));
                        if (p.length > 9) {
                            // nvidia-smi 输出形如 "Not Active" / "Active" / "0x0000000000000004"
                            String th = p[9] == null ? "" : p[9].trim();
                            String lower = th.toLowerCase();
                            // 仅当明确为 Active（非 Not Active）时视为节流
                            boolean active = lower.equals("active") || lower.startsWith("active")
                                    || (lower.startsWith("0x") && !lower.equals("0x0000000000000000"));
                            g.put("throttled", active);
                        }
                        g.put("memUsagePercent", mt == 0 ? 0 : round(mu / (double) mt * 100));
                        gpus.add(g);
                    }
                    break;
                }
                case "gpuproc": {
                    String[] p = line.split("\\|");
                    if (p.length >= 3) {
                        Map<String, Object> pr = new LinkedHashMap<>();
                        pr.put("pid", parseLong(p[0]));
                        pr.put("name", p[1].trim());
                        pr.put("memBytes", parseLong(p[2]) * 1024L * 1024L);
                        gpuProcs.add(pr);
                    }
                    break;
                }
                default:
                    break;
            }
        }

        // CPU 使用率（两次 /proc/stat 差分）
        if (cpuStat1 != null && cpuStat2 != null) {
            String[] a = cpuStat1.split("\\s+");
            String[] b = cpuStat2.split("\\s+");
            if (a.length >= 2 && b.length >= 2) {
                long total1 = parseLong(a[0]), idle1 = parseLong(a[1]);
                long total2 = parseLong(b[0]), idle2 = parseLong(b[1]);
                long dt = total2 - total1, di = idle2 - idle1;
                double usage = dt > 0 ? (1.0 - di / (double) dt) * 100 : 0;
                cpu.put("usage", round(Math.max(0, Math.min(100, usage))));
            }
        }
        if (hostname != null) cpu.put("hostname", hostname);
        if (!cpu.containsKey("usage")) cpu.put("usage", 0);

        // 内存
        if (mem.containsKey("total")) {
            long total = (Long) mem.get("total");
            long avail = mem.containsKey("available") ? (Long) mem.get("available")
                    : (Long) mem.getOrDefault("free", 0L);
            long used = total - avail;
            mem.put("used", used);
            mem.put("free", avail);
            mem.put("usagePercent", total == 0 ? 0 : round(used / (double) total * 100));
        }

        // 网络速率（与上次差分）
        Map<String, Object> network = new LinkedHashMap<>();
        if (!netIfaces.isEmpty()) {
            long rxTotal = 0, txTotal = 0;
            List<Map<String, Object>> ifaces = new ArrayList<>();
            for (Map.Entry<String, long[]> e : netIfaces.entrySet()) {
                rxTotal += e.getValue()[0];
                txTotal += e.getValue()[1];
                Map<String, Object> it = new LinkedHashMap<>();
                it.put("name", e.getKey());
                it.put("rxBytes", e.getValue()[0]);
                it.put("txBytes", e.getValue()[1]);
                ifaces.add(it);
            }
            network.put("available", true);
            network.put("interfaces", ifaces);
            long[] prev = prevNet.get(nodeId);
            long now = System.currentTimeMillis();
            if (prev != null && prev[2] > 0) {
                double dt = (now - prev[2]) / 1000.0;
                if (dt > 0.3) {
                    network.put("rxRate", round(Math.max(0, (rxTotal - prev[0]) / dt)));
                    network.put("txRate", round(Math.max(0, (txTotal - prev[1]) / dt)));
                }
            }
            if (!network.containsKey("rxRate")) {
                network.put("rxRate", 0.0);
                network.put("txRate", 0.0);
            }
            prevNet.put(nodeId, new long[] { rxTotal, txTotal, now });
        } else {
            network.put("available", false);
        }

        // 磁盘汇总
        Map<String, Object> diskSummary = new LinkedHashMap<>();
        long dt = 0, du = 0;
        for (Map<String, Object> d : disks) {
            dt += ((Number) d.getOrDefault("total", 0L)).longValue();
            du += ((Number) d.getOrDefault("used", 0L)).longValue();
        }
        diskSummary.put("total", dt);
        diskSummary.put("used", du);
        diskSummary.put("free", dt - du);
        diskSummary.put("usagePercent", dt == 0 ? 0 : round(du / (double) dt * 100));
        diskSummary.put("count", disks.size());

        // JVM 段（远端无意义，留空占位以保持结构一致）
        Map<String, Object> jvm = new LinkedHashMap<>();

        metrics.put("cpu", cpu);
        metrics.put("memory", mem);
        metrics.put("disks", disks);
        metrics.put("disk", diskSummary);
        metrics.put("network", network);
        metrics.put("gpus", gpus.isEmpty() ? List.of(Map.of("available", false, "note", "未检测到 NVIDIA 显卡")) : gpus);
        metrics.put("gpuProcesses", gpuProcs);
        metrics.put("jvm", jvm);
        return metrics;
    }

    private String val(String line) {
        int i = line.indexOf('=');
        return i < 0 ? "" : line.substring(i + 1).trim();
    }

    private boolean isBlankOrNA(String s) {
        if (s == null) return true;
        String t = s.trim();
        return t.isEmpty() || t.equalsIgnoreCase("[N/A]") || t.equalsIgnoreCase("N/A")
                || t.equalsIgnoreCase("[Not Supported]");
    }

    private long parseLong(String s) {
        try {
            return (long) Double.parseDouble(s.trim());
        } catch (Exception e) {
            return 0;
        }
    }

    private double parseDouble(String s) {
        try {
            return Double.parseDouble(s.trim());
        } catch (Exception e) {
            return 0;
        }
    }

    private double round(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
