#!/bin/bash
# Local LLM Guard 远程节点采集脚本
# 通过 SSH 在算力盒子上执行，输出 key=value 分段文本，由网关解析。
# 只依赖 bash + coreutils + 可选 nvidia-smi，无需 python/jq。

echo "[host]"
echo "hostname=$(hostname 2>/dev/null)"
echo "kernel=$(uname -r 2>/dev/null)"

echo "[cpu]"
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
df -B1 -x tmpfs -x devtmpfs -x overlay -x squashfs 2>/dev/null | awk 'NR>1 && $2>0 {printf "%s|%s|%s|%s|%s\n", $1, $6, $2, $3, $4}'

echo "[net]"
awk 'NR>2 {gsub(":", "", $1); if ($1 != "lo") printf "%s|%s|%s\n", $1, $2, $10}' /proc/net/dev 2>/dev/null

# ---------- GPU ----------
# 定位 nvidia-smi：非交互 SSH 的 PATH 往往很精简，需要额外找常见路径
SMI="$(command -v nvidia-smi 2>/dev/null || true)"
if [ -z "$SMI" ]; then
  for c in /usr/bin/nvidia-smi /usr/local/bin/nvidia-smi /usr/local/nvidia/bin/nvidia-smi \
           /usr/lib/wsl/lib/nvidia-smi /opt/nvidia/bin/nvidia-smi; do
    if [ -x "$c" ]; then SMI="$c"; break; fi
  done
fi

echo "[gpu]"
if [ -n "$SMI" ]; then
  # 基础字段：几乎所有型号/驱动版本都支持
  BASE="$("$SMI" --query-gpu=name,temperature.gpu,utilization.gpu,memory.total,memory.used,memory.free \
          --format=csv,noheader,nounits 2>/dev/null || true)"
  # 可选字段：功耗 / SM 频率（GB10 等 SoC 可能不支持，失败则留空）
  EXTRA="$("$SMI" --query-gpu=power.draw,power.limit,clocks.sm \
           --format=csv,noheader,nounits 2>/dev/null || true)"
  # 节流状态：字段名随版本不同，逐个尝试
  THR="$("$SMI" --query-gpu=clocks_event_reasons.active --format=csv,noheader 2>/dev/null || true)"
  if [ -z "$THR" ]; then
    THR="$("$SMI" --query-gpu=clocks_throttle_reasons.active --format=csv,noheader 2>/dev/null || true)"
  fi

  i=0
  echo "$BASE" | while IFS= read -r line; do
    [ -z "$line" ] && continue
    i=$((i+1))
    b="$(echo "$line" | awk -F', *' '{printf "%s|%s|%s|%s|%s|%s", $1,$2,$3,$4,$5,$6}')"
    ex="$(echo "$EXTRA" | sed -n "${i}p" | awk -F', *' '{printf "%s|%s|%s", $1,$2,$3}')"
    th="$(echo "$THR" | sed -n "${i}p")"
    printf "%s|%s|%s\n" "$b" "$ex" "$th"
  done
fi

echo "[gpuproc]"
if [ -n "$SMI" ]; then
  "$SMI" --query-compute-apps=pid,process_name,used_memory --format=csv,noheader,nounits 2>/dev/null \
    | awk -F', *' '{printf "%s|%s|%s\n", $1,$2,$3}'
fi

echo "[end]"
