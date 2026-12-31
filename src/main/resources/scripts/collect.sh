#!/bin/bash
# Local LLM Guard 远程节点采集脚本
# 通过 SSH 在算力盒子上执行，输出 key=value 分段文本，由网关解析。
# 只依赖 bash + coreutils + 可选 nvidia-smi，无需 python/jq。

echo "[host]"
echo "hostname=$(hostname 2>/dev/null)"
echo "kernel=$(uname -r 2>/dev/null)"

echo "[cpu]"
# 型号
if [ -r /proc/cpuinfo ]; then
  echo "model=$(grep -m1 'model name' /proc/cpuinfo | cut -d: -f2 | sed 's/^ *//')"
fi
echo "cores=$(nproc 2>/dev/null || echo 0)"
echo "load1=$(cut -d' ' -f1 /proc/loadavg 2>/dev/null)"

# CPU 使用率：/proc/stat 两次采样（间隔 200ms）
read_cpu() {
  awk '/^cpu / {print $2+$3+$4+$5+$6+$7+$8, $5+$6}' /proc/stat 2>/dev/null
}
S1=$(read_cpu); sleep 0.2; S2=$(read_cpu)
echo "stat1=$S1"
echo "stat2=$S2"

echo "[mem]"
if [ -r /proc/meminfo ]; then
  awk '/^MemTotal:/ {t=$2*1024} /^MemAvailable:/ {a=$2*1024} /^MemFree:/ {f=$2*1024} END {printf "total=%d\nfree=%d\navailable=%d\n", t, f, a}' /proc/meminfo
fi

echo "[disk]"
# df -B1: 文件系统 总 已用 可用 挂载点
df -B1 -x tmpfs -x devtmpfs -x overlay -x squashfs 2>/dev/null | awk 'NR>1 && $2>0 {printf "%s|%s|%s|%s|%s\n", $1, $6, $2, $3, $4}'

echo "[net]"
# /proc/net/dev: iface rx_bytes ... tx_bytes
awk 'NR>2 {gsub(":", "", $1); if ($1 != "lo") printf "%s|%s|%s\n", $1, $2, $10}' /proc/net/dev 2>/dev/null

echo "[gpu]"
if command -v nvidia-smi >/dev/null 2>&1; then
  nvidia-smi --query-gpu=name,temperature.gpu,utilization.gpu,memory.total,memory.used,memory.free,power.draw,power.limit,clocks.sm,clocks_event_reasons.sm \
    --format=csv,noheader,nounits 2>/dev/null | awk -F', *' '{printf "%s|%s|%s|%s|%s|%s|%s|%s|%s|%s\n", $1,$2,$3,$4,$5,$6,$7,$8,$9,$10}'
fi

echo "[gpuproc]"
if command -v nvidia-smi >/dev/null 2>&1; then
  nvidia-smi --query-compute-apps=pid,process_name,used_memory --format=csv,noheader,nounits 2>/dev/null \
    | awk -F', *' '{printf "%s|%s|%s\n", $1,$2,$3}'
fi

echo "[end]"
