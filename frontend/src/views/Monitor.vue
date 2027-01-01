<template>
  <div class="monitor-page">
    <div class="toolbar">
      <div class="title">设备监控</div>
      <div class="actions">
        <span class="updated">上次刷新：{{ lastUpdate || '—' }}</span>
        <el-button size="small" type="primary" @click="openAddNode">+ 添加设备</el-button>
        <el-button size="small" @click="refreshAll" :loading="refreshing">刷新全部</el-button>
        <el-button size="small" @click="loadLocal" :loading="loading">刷新本机</el-button>
        <el-button size="small" @click="openNodeManage">节点管理</el-button>
      </div>
    </div>

    <!-- ===== 节点卡片（本机 + 远程算力盒子） ===== -->
    <div class="node-grid">
      <div class="node-card" :class="{ active: selectedNode === 'local' }" @click="selectNode('local')">
        <div class="node-head">
          <span class="node-dot online"></span>
          <span class="node-name">本机（{{ localHostname }}）</span>
        </div>
        <div class="node-body">
          <div class="node-metric"><span>CPU</span><b>{{ percent(detail.cpu?.usage) }}%</b></div>
          <div class="node-metric"><span>内存</span><b>{{ percent(detail.memory?.usagePercent) }}%</b></div>
          <div class="node-metric"><span>GPU</span><b>{{ gpu.available ? (gpu.utilization + '%') : '—' }}</b></div>
        </div>
      </div>

      <div
        v-for="n in nodes"
        :key="n.id"
        class="node-card"
        :class="{ active: selectedNode === n.id, offline: n.online === false }"
        @click="selectNode(n.id)"
      >
        <div class="node-head">
          <span class="node-dot" :class="n.online === false ? 'off' : (n.online === null ? 'unknown' : 'online')"></span>
          <span class="node-name">{{ n.name }}</span>
          <span class="node-host">{{ n.host }}</span>
          <el-button
            class="node-refresh"
            size="small"
            text
            :loading="refreshingId === n.id"
            title="刷新此节点"
            @click.stop="refreshOne(n)"
          >↻</el-button>
        </div>
        <div v-if="n.online === false" class="node-err" :title="n.error">{{ n.error || '采集失败' }}</div>
        <div v-else-if="n.metrics" class="node-body">
          <div class="node-metric"><span>CPU</span><b>{{ percent(n.metrics.cpu?.usage) }}%</b></div>
          <div class="node-metric"><span>内存</span><b>{{ percent(n.metrics.memory?.usagePercent) }}%</b></div>
          <div class="node-metric"><span>GPU</span><b>{{ nodeGpu(n) }}</b></div>
        </div>
        <div v-else class="node-err muted">尚未采集，点「刷新」</div>
      </div>

      <!-- 添加入口卡片 -->
      <div class="node-card add-card" @click="openAddNode">
        <div class="add-inner">
          <span class="add-plus">+</span>
          <span class="add-text">添加设备</span>
        </div>
      </div>
    </div>

    <div v-loading="loading" class="monitor-body">
      <!-- ===== 概览卡片：CPU / 内存 / 磁盘 / 网络 ===== -->
      <div class="overview-grid">
        <div class="ov-card">
          <div class="ov-head">
            <span class="ov-title">CPU</span>
            <span class="ov-state" :class="cpuState">{{ cpuTempTxt }}</span>
          </div>
          <div class="ov-main">
            <span class="ov-big">{{ ovCpu }}<small>%</small></span>
            <span class="ov-model" :title="detail.cpu?.model">{{ detail.cpu?.model || 'CPU' }}</span>
          </div>
          <div class="ov-sub">{{ detail.cpu?.cores }} 核 · 负载 {{ fmtNum(detail.cpu?.load) }}</div>
          <div ref="cpuSparkEl" class="spark"></div>
        </div>

        <div class="ov-card">
          <div class="ov-head">
            <span class="ov-title">内存 RAM</span>
          </div>
          <div class="ov-main">
            <span class="ov-big">{{ percent(detail.memory?.usagePercent) }}<small>%</small></span>
            <span class="ov-model">{{ fmtSize(detail.memory?.used) }} / {{ fmtSize(detail.memory?.total) }}</span>
          </div>
          <div class="ov-sub">{{ fmtSize(detail.memory?.free) }} 可用</div>
          <div ref="memSparkEl" class="spark"></div>
        </div>

        <div class="ov-card">
          <div class="ov-head">
            <span class="ov-title">磁盘</span>
          </div>
          <div class="ov-main">
            <span class="ov-big">{{ percent(detail.disk?.usagePercent) }}<small>%</small></span>
            <span class="ov-model">{{ fmtSize(detail.disk?.used) }} / {{ fmtSize(detail.disk?.total) }}</span>
          </div>
          <div class="ov-sub">{{ fmtSize(detail.disk?.free) }} 可用</div>
          <div ref="diskSparkEl" class="spark"></div>
        </div>

        <div class="ov-card">
          <div class="ov-head">
            <span class="ov-title">网络</span>
            <span class="ov-state net-up" v-if="detail.network?.available">在线</span>
          </div>
          <div class="ov-main">
            <span class="ov-big small">{{ fmtRate(detail.network?.rxRate) }}</span>
          </div>
          <div class="ov-sub">↓ 下载 {{ fmtRate(detail.network?.rxRate) }} · ↑ 上传 {{ fmtRate(detail.network?.txRate) }}</div>
          <div ref="netSparkEl" class="spark"></div>
        </div>
      </div>

      <!-- ===== GPU ===== -->
      <div class="section-card" v-if="gpu.available">
        <div class="section-head">
          <span class="gpu-led"></span>
          <span class="section-title">{{ gpu.name }}</span>
          <span class="gpu-util">{{ gpu.utilization }}%</span>
        </div>
        <div class="gpu-grid">
          <div class="gpu-ring">
            <el-progress type="dashboard" :percentage="clamp(gpu.utilization)" :width="120" :stroke-width="9"
                         :color="utilColor">
              <template #default>
                <span class="ring-center">
                  <strong>{{ gpu.utilization }}%</strong>
                  <small>用量</small>
                </span>
              </template>
            </el-progress>
          </div>
          <div class="gpu-stats">
            <div class="bs-row" v-if="gpu.temperature != null"><span>温度</span><b :class="tempClass">{{ gpu.temperature }}°C</b></div>
            <div class="bs-row"><span>功耗</span><b>{{ fmtNum(gpu.powerDraw) }} / {{ fmtNum(gpu.powerLimit) }} W</b></div>
            <div class="bs-row"><span>SM 频率</span><b>{{ gpu.clockSmMHz || '—' }} MHz</b></div>
            <div class="bs-row"><span>状态</span><b>{{ gpu.throttled ? '受限 (throttled)' : '正常' }}</b></div>
          </div>
          <div class="gpu-vram">
            <div class="bs-row"><span>显存 VRAM</span><b>{{ percent(gpu.memUsagePercent) }}%</b></div>
            <el-progress :percentage="clamp(gpu.memUsagePercent)" :stroke-width="12" :color="vramColor" />
            <div class="vram-detail">
              <span>{{ fmtSize(gpu.memUsed) }} 已用</span>
              <span>{{ fmtSize(gpu.memFree) }} 可用</span>
            </div>
          </div>
        </div>

        <!-- GPU 进程 -->
        <div class="proc-block" v-if="gpuProcesses.length">
          <div class="proc-title">GPU 进程（按显存）</div>
          <table class="proc-table">
            <thead><tr><th>PID</th><th>进程</th><th class="r">显存</th></tr></thead>
            <tbody>
              <tr v-for="(p, i) in gpuProcesses.slice(0, 8)" :key="i">
                <td class="mono">{{ p.pid }}</td>
                <td class="proc-name" :title="p.name">{{ p.name }}</td>
                <td class="r mono">{{ fmtSize(p.memBytes) }}</td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>
      <div class="section-card" v-else>
        <div class="section-head">
          <span class="gpu-led off"></span>
          <span class="section-title">显卡（GPU）</span>
        </div>
        <div class="gpu-note">{{ gpu.note || '未检测到 GPU' }}</div>
      </div>

      <!-- ===== 明细：CPU / 内存 / 磁盘 / 网络 ===== -->
      <div class="detail-grid">
        <div class="section-card">
          <div class="section-title">CPU 详情</div>
          <div class="det-item"><span>型号</span><strong class="ellipsis">{{ detail.cpu?.model || '—' }}</strong></div>
          <div class="det-item"><span>核心数</span><strong>{{ detail.cpu?.cores }}</strong></div>
          <div class="det-item"><span>负载 (1min)</span><strong>{{ fmtNum(detail.cpu?.load) }}</strong></div>
          <div class="det-item"><span>进程 CPU</span><strong>{{ fmtNum(detail.cpu?.processCpu) }}%</strong></div>
          <div class="det-item"><span>温度</span><strong>{{ detail.cpu?.temperature != null ? detail.cpu.temperature + '°C' : '—' }}</strong></div>
        </div>

        <div class="section-card">
          <div class="section-title">内存 / JVM</div>
          <div class="det-item"><span>总内存</span><strong>{{ fmtSize(detail.memory?.total) }}</strong></div>
          <div class="det-item"><span>已用 / 可用</span><strong>{{ fmtSize(detail.memory?.used) }} / {{ fmtSize(detail.memory?.free) }}</strong></div>
          <el-divider />
          <div class="det-item"><span>JVM 堆</span><strong>{{ fmtSize(detail.jvm?.heapUsed) }} / {{ fmtSize(detail.jvm?.heapMax) }}</strong></div>
          <div class="det-item"><span>运行时长</span><strong>{{ fmtUptime(detail.jvm?.uptime) }}</strong></div>
        </div>

        <div class="section-card">
          <div class="section-title">磁盘</div>
          <div class="disk-row" v-for="(d, i) in detail.disks" :key="i">
            <div class="disk-head"><span class="mono">{{ d.path }}</span><span>{{ percent(d.usagePercent) }}%</span></div>
            <el-progress :percentage="clamp(d.usagePercent)" :stroke-width="10" />
            <div class="disk-sub">
              <span>{{ fmtSize(d.used) }} / {{ fmtSize(d.total) }}</span>
              <span>{{ fmtSize(d.free) }} 可用</span>
            </div>
          </div>
        </div>

        <div class="section-card">
          <div class="section-title">网络接口</div>
          <template v-if="detail.network?.interfaces && detail.network.interfaces.length">
            <div class="iface-row" v-for="(it, i) in detail.network.interfaces" :key="i">
              <div class="iface-head">
                <span class="mono">{{ it.name }}</span>
              </div>
              <div class="iface-io"><span class="down">↓ {{ fmtSize(it.rxBytes) }}</span><span class="up">↑ {{ fmtSize(it.txBytes) }}</span></div>
            </div>
          </template>
          <div class="iface-empty" v-else>暂无网络数据</div>
        </div>
      </div>
    </div>

    <!-- ===== 节点管理对话框 ===== -->
    <el-dialog v-model="nodeDialog" title="节点管理" width="760px">
      <div class="ssh-cred">
        <div class="ssh-title">全局 SSH 凭据（所有节点统一使用）</div>
        <div class="ssh-row">
          <el-input v-model="sshForm.nodeSshUser" placeholder="SSH 用户名，如 spark" style="width:200px" />
          <el-input
            v-model="sshForm.nodeSshPassword"
            type="password"
            show-password
            :placeholder="sshForm.nodeSshPasswordSet ? '已设置，留空则保留原密码' : 'SSH 密码'"
            style="width:240px"
          />
          <el-button type="primary" :loading="sshSaving" @click="saveSshCred">保存凭据</el-button>
        </div>
      </div>

      <el-divider />

      <div class="node-list-head">
        <span class="node-list-title">节点列表</span>
        <el-button size="small" type="primary" @click="resetNodeForm">新增节点</el-button>
      </div>

      <el-table :data="nodes" border stripe size="small" style="margin-bottom:14px">
        <el-table-column prop="id" label="ID" width="60" />
        <el-table-column prop="name" label="名称" min-width="110" />
        <el-table-column prop="host" label="主机" min-width="130" />
        <el-table-column prop="sshPort" label="端口" width="70" />
        <el-table-column label="状态" width="90">
          <template #default="{ row }">
            <el-tag v-if="row.online === true" type="success" size="small">在线</el-tag>
            <el-tag v-else-if="row.online === false" type="danger" size="small">离线</el-tag>
            <el-tag v-else type="info" size="small">未采集</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="210">
          <template #default="{ row }">
            <el-button size="small" :loading="refreshingId === row.id" @click="refreshOne(row)">刷新</el-button>
            <el-button size="small" @click="editNode(row)">编辑</el-button>
            <el-button size="small" type="danger" @click="removeNode(row)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>

      <div class="node-form">
        <div class="node-form-title">{{ nodeForm.id ? '编辑节点' : '新增节点' }}</div>
        <el-form :model="nodeForm" label-width="90px" size="small">
          <el-row :gutter="12">
            <el-col :span="12">
              <el-form-item label="名称" required>
                <el-input v-model="nodeForm.name" placeholder="如 GB10-01" />
              </el-form-item>
            </el-col>
            <el-col :span="12">
              <el-form-item label="主机地址" required>
                <el-input v-model="nodeForm.host" placeholder="192.168.1.23" />
              </el-form-item>
            </el-col>
            <el-col :span="8">
              <el-form-item label="SSH 端口">
                <el-input-number v-model="nodeForm.sshPort" :min="1" :max="65535" :controls="false" style="width:100%" />
              </el-form-item>
            </el-col>
            <el-col :span="8">
              <el-form-item label="排序">
                <el-input-number v-model="nodeForm.sortOrder" :min="0" :controls="false" style="width:100%" />
              </el-form-item>
            </el-col>
            <el-col :span="8">
              <el-form-item label="启用">
                <el-switch v-model="nodeForm.enabled" :active-value="1" :inactive-value="0" />
              </el-form-item>
            </el-col>
            <el-col :span="24">
              <el-form-item label="描述">
                <el-input v-model="nodeForm.description" placeholder="可选" />
              </el-form-item>
            </el-col>
          </el-row>
          <div class="node-form-actions">
            <el-button :loading="nodeTesting" @click="testNode">测试连接</el-button>
            <el-button type="primary" :loading="nodeSaving" @click="saveNode">保存节点</el-button>
            <span v-if="nodeTestResult" class="test-result" :class="nodeTestResult.ok ? 'ok' : 'fail'">
              {{ nodeTestResult.ok ? '✓ ' : '✗ ' }}{{ nodeTestResult.message }}
            </span>
          </div>
        </el-form>
      </div>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import request from '../api'
import * as echarts from 'echarts'

const loading = ref(false)
const refreshing = ref(false)
const refreshingId = ref(null)
const lastUpdate = ref('')
const detail = reactive({})

// 节点相关
const nodes = ref([])
const selectedNode = ref('local')
const localHostname = ref('本机')
const nodeDialog = ref(false)
const nodeForm = reactive({
  id: null, name: '', host: '', sshPort: 22, enabled: 1, sortOrder: 0, description: ''
})
const nodeSaving = ref(false)
const nodeTesting = ref(false)
const nodeTestResult = ref(null)
const sshForm = reactive({ nodeSshUser: '', nodeSshPassword: '', nodeSshPasswordSet: false })
const sshSaving = ref(false)

// sparkline DOM + 数据
const cpuSparkEl = ref(), memSparkEl = ref(), diskSparkEl = ref(), netSparkEl = ref()
const histCpu = ref([]), histMem = ref([]), histDisk = ref([]), histNet = ref([])
let charts = {}

const gpu = computed(() => (detail.gpus || []).find(g => g.available) || detail.gpus?.[0] || {})
const gpuProcesses = computed(() => detail.gpuProcesses || [])

const ovCpu = computed(() => percent(detail.cpu?.usage))
const cpuTempTxt = computed(() => detail.cpu?.temperature != null ? `${detail.cpu.temperature}°C` : '')
const cpuState = computed(() => {
  const t = detail.cpu?.temperature
  if (t == null) return ''
  if (t >= 80) return 'hot'
  if (t >= 65) return 'warm'
  return 'cool'
})
const tempClass = computed(() => {
  const t = gpu.value.temperature
  if (t == null) return ''
  if (t >= 80) return 'hot'
  if (t >= 65) return 'warm'
  return 'cool'
})
const utilColor = computed(() => {
  const u = gpu.value.utilization || 0
  if (u >= 80) return '#ef4444'
  if (u >= 50) return '#f59e0b'
  return '#10b981'
})
const vramColor = computed(() => {
  const u = gpu.value.memUsagePercent || 0
  if (u >= 85) return '#ef4444'
  if (u >= 60) return '#f59e0b'
  return '#3b82f6'
})

async function loadLocal() {
  loading.value = true
  try {
    const r = await request.get('/api/admin/monitor')
    Object.keys(detail).forEach(k => delete detail[k])
    Object.assign(detail, r.data || {})
    if (detail.cpu?.hostname) localHostname.value = detail.cpu.hostname
    updateSparklines()
    const t = detail.timestamp && new Date(detail.timestamp)
    lastUpdate.value = t ? t.toLocaleString() : '—'
    await nextTick()
    renderCharts()
  } finally {
    loading.value = false
  }
}

/** 加载节点列表（缓存快照，不触发 SSH）。 */
async function loadNodes() {
  const r = await request.get('/api/admin/nodes')
  nodes.value = r.data || []
}

/** 手工刷新：采集所有启用节点（SSH）。 */
async function refreshAll() {
  refreshing.value = true
  try {
    const r = await request.post('/api/admin/nodes/refresh')
    nodes.value = r.data || []
    const failed = nodes.value.filter(n => n.online === false)
    if (failed.length > 0) {
      const first = failed[0]
      ElMessage.warning(`刷新完成，${failed.length} 个节点采集失败：${first.name} - ${first.error || '未知错误'}`)
    } else if (nodes.value.length === 0) {
      ElMessage.info('尚未添加任何设备，请先点「+ 添加设备」')
    } else {
      ElMessage.success(`刷新完成，共 ${nodes.value.length} 个节点`)
    }
    await loadLocal()
    if (selectedNode.value !== 'local') applyNodeDetail(selectedNode.value)
  } finally {
    refreshing.value = false
  }
}

/** 刷新单个节点。 */
async function refreshOne(n) {
  refreshingId.value = n.id
  try {
    const r = await request.post(`/api/admin/nodes/refresh?id=${n.id}`)
    nodes.value = r.data || []
    const cur = nodes.value.find(x => x.id === n.id)
    if (cur && cur.online === false) {
      ElMessage.warning(`${cur.name} 采集失败：${cur.error || '未知错误'}`)
    } else if (cur) {
      ElMessage.success(`${cur.name} 刷新成功`)
    }
    if (selectedNode.value === n.id) applyNodeDetail(n.id)
  } finally {
    refreshingId.value = null
  }
}

/** 选中节点：本机或远程节点，切换下方详情数据源。 */
function selectNode(id) {
  selectedNode.value = id
  if (id === 'local') {
    loadLocal()
  } else {
    applyNodeDetail(id)
  }
}

function applyNodeDetail(id) {
  const n = nodes.value.find(x => x.id === id)
  Object.keys(detail).forEach(k => delete detail[k])
  if (n && n.metrics) {
    Object.assign(detail, n.metrics)
    detail.timestamp = n.timestamp
  }
  updateSparklines()
  nextTick().then(() => renderCharts())
}

function nodeGpu(n) {
  const g = (n.metrics?.gpus || []).find(x => x.available)
  return g ? (g.utilization + '%') : '—'
}

// ─────────── 节点管理 ───────────
/** 从工具栏/卡片直接打开“添加设备”。 */
async function openAddNode() {
  await openNodeManage()
  resetNodeForm()
}

async function openNodeManage() {
  nodeDialog.value = true
  await loadNodes()
  // 加载全局 SSH 凭据
  try {
    const r = await request.get('/api/admin/config')
    const c = r.data || {}
    sshForm.nodeSshUser = c.nodeSshUser || ''
    sshForm.nodeSshPassword = ''
    sshForm.nodeSshPasswordSet = !!c.nodeSshPasswordSet
  } catch (e) { /* ignore */ }
}

async function saveSshCred() {
  sshSaving.value = true
  try {
    await request.put('/api/admin/config', {
      nodeSshUser: sshForm.nodeSshUser,
      nodeSshPassword: sshForm.nodeSshPassword
    })
    ElMessage.success('SSH 凭据已保存')
    sshForm.nodeSshPassword = ''
    sshForm.nodeSshPasswordSet = true
  } finally {
    sshSaving.value = false
  }
}

function resetNodeForm() {
  Object.assign(nodeForm, { id: null, name: '', host: '', sshPort: 22, enabled: 1, sortOrder: 0, description: '' })
  nodeTestResult.value = null
}

function editNode(n) {
  Object.assign(nodeForm, {
    id: n.id, name: n.name, host: n.host, sshPort: n.sshPort || 22,
    enabled: n.enabled ?? 1, sortOrder: n.sortOrder ?? 0, description: n.description || ''
  })
  nodeTestResult.value = null
}

async function testNode() {
  if (!nodeForm.host) { ElMessage.warning('请填写主机地址'); return }
  nodeTesting.value = true
  nodeTestResult.value = null
  try {
    const r = await request.post('/api/admin/nodes/test', { host: nodeForm.host, sshPort: nodeForm.sshPort })
    nodeTestResult.value = r.data || {}
    if (r.data?.ok) ElMessage.success('连接成功')
    else ElMessage.warning('连接失败：' + (r.data?.message || ''))
  } finally {
    nodeTesting.value = false
  }
}

async function saveNode() {
  if (!nodeForm.name || !nodeForm.host) { ElMessage.warning('请填写名称与主机地址'); return }
  nodeSaving.value = true
  try {
    const payload = {
      name: nodeForm.name, host: nodeForm.host, sshPort: nodeForm.sshPort,
      enabled: nodeForm.enabled, sortOrder: nodeForm.sortOrder, description: nodeForm.description
    }
    if (nodeForm.id) await request.put(`/api/admin/nodes/${nodeForm.id}`, payload)
    else await request.post('/api/admin/nodes', payload)
    ElMessage.success('已保存')
    resetNodeForm()
    await loadNodes()
  } finally {
    nodeSaving.value = false
  }
}

async function removeNode(n) {
  try {
    await ElMessageBox.confirm(`确认删除节点「${n.name}」？`, '提示', { type: 'warning' })
  } catch (e) { return }
  await request.delete(`/api/admin/nodes/${n.id}`)
  ElMessage.success('已删除')
  if (selectedNode.value === n.id) selectedNode.value = 'local'
  await loadNodes()
}

function updateSparklines() {
  const push = (arr, v, maxLen) => { arr.push(v); if (arr.length > maxLen) arr.shift() }
  push(histCpu.value, clamp(detail.cpu?.usage), 40)
  push(histMem.value, clamp(detail.memory?.usagePercent), 40)
  push(histDisk.value, clamp(detail.disk?.usagePercent), 40)
  push(histNet.value, fmtRateNum(detail.network?.rxRate), 40)
}

function sparkOption(data, color) {
  return {
    grid: { left: 2, right: 2, top: 2, bottom: 2 },
    xAxis: { type: 'category', show: false },
    yAxis: { type: 'value', show: false, min: 0 },
    series: [{
      type: 'line', data, symbol: 'none', smooth: true, lineStyle: { width: 2, color },
      areaStyle: { color: hexA(color, 0.25) }
    }],
    tooltip: { show: false }
  }
}

function hexA(hex, a) {
  const r = parseInt(hex.slice(1, 3), 16), g = parseInt(hex.slice(3, 5), 16), b = parseInt(hex.slice(5, 7), 16)
  return `rgba(${r},${g},${b},${a})`
}

function renderCharts() {
  const specs = [
    [cpuSparkEl.value, histCpu.value, '#10b981'],
    [memSparkEl.value, histMem.value, '#3b82f6'],
    [diskSparkEl.value, histDisk.value, '#f59e0b'],
    [netSparkEl.value, histNet.value, '#8b5cf6']
  ]
  specs.forEach(([el, data, color]) => {
    if (!el) return
    if (!charts[color]) {
      charts[color] = echarts.init(el)
    }
    charts[color].setOption(sparkOption(data, color), true)
  })
}

function toggleAuto(v) {
  // 已移除自动刷新（不做定时采集）
}

function fmtRateNum(v) {
  const n = Number(v) || 0
  return n
}

function percent(v) {
  const n = Number(v)
  if (isNaN(n)) return 0
  return Math.round(n)
}

function clamp(v) {
  const n = Number(v) || 0
  return Math.min(100, Math.max(0, Math.round(n)))
}

function fmtNum(v) {
  const n = Number(v)
  if (isNaN(n)) return '0'
  return (Math.round(n * 100) / 100).toString()
}

function fmtRate(v) {
  const n = Number(v) || 0
  const units = ['B/s', 'KB/s', 'MB/s', 'GB/s']
  let i = 0
  let x = n
  while (x >= 1000 && i < units.length - 1) { x /= 1000; i++ }
  return x.toFixed(x >= 10 || i === 0 ? 0 : 1) + ' ' + units[i]
}

function fmtSize(bytes) {
  const n = Number(bytes) || 0
  if (n === 0) return '0 B'
  const units = ['B', 'KB', 'MB', 'GB', 'TB']
  let i = 0
  let v = n
  while (v >= 1024 && i < units.length - 1) { v /= 1024; i++ }
  return (v >= 10 || i === 0 ? v.toFixed(0) : v.toFixed(1)) + ' ' + units[i]
}

function fmtUptime(ms) {
  const s = Number(ms) || 0
  const days = Math.floor(s / 86400000)
  const hours = Math.floor((s % 86400000) / 3600000)
  const mins = Math.floor((s % 3600000) / 60000)
  if (days > 0) return `${days}天 ${hours}小时`
  if (hours > 0) return `${hours}小时 ${mins}分`
  return `${mins}分`
}

function onResize() {
  Object.values(charts).forEach(c => c && c.resize())
}

onMounted(() => {
  loadLocal()
  loadNodes()
  window.addEventListener('resize', onResize)
})
onBeforeUnmount(() => {
  window.removeEventListener('resize', onResize)
  Object.values(charts).forEach(c => c && c.dispose())
  charts = {}
})
</script>

<style scoped>
.monitor-page { padding: 16px; max-width: 1280px; margin: 0 auto; }
.toolbar { display: flex; justify-content: space-between; align-items: center; margin-bottom: 16px; flex-wrap: wrap; gap: 8px; }
.title { font-size: 16px; font-weight: 600; color: #0f172a; }
.actions { display: flex; align-items: center; gap: 14px; flex-wrap: wrap; }
.updated { font-size: 12px; color: #909399; }
.autorefresh { display: flex; align-items: center; gap: 6px; font-size: 12px; color: #64748b; }

.monitor-body { display: flex; flex-direction: column; gap: 16px; }

/* 节点卡片 */
.node-grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(240px, 1fr)); gap: 12px; margin-bottom: 16px; }
.node-card { background: #fff; border: 1px solid #eef2f7; border-radius: 10px; padding: 12px 14px; cursor: pointer; transition: all .15s; }
.node-card:hover { border-color: #cbd5e1; }
.node-card.active { border-color: #3b82f6; box-shadow: 0 0 0 2px rgba(59,130,246,.12); }
.node-card.offline { border-color: #fecaca; background: #fef2f2; }
.node-head { display: flex; align-items: center; gap: 6px; margin-bottom: 8px; }
.node-dot { width: 8px; height: 8px; border-radius: 50%; flex-shrink: 0; }
.node-dot.online { background: #10b981; }
.node-dot.off { background: #ef4444; }
.node-dot.unknown { background: #cbd5e1; }
.node-name { font-size: 13px; font-weight: 600; color: #0f172a; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.node-host { font-size: 11px; color: #94a3b8; margin-left: auto; }
.node-refresh { padding: 2px 4px !important; min-width: 22px; font-size: 13px; color: #64748b; margin-left: 4px; }
.node-refresh:hover { color: #3b82f6; }
.node-body { display: flex; gap: 14px; }
.node-metric { display: flex; flex-direction: column; }
.node-metric span { font-size: 11px; color: #94a3b8; }
.node-metric b { font-size: 14px; color: #0f172a; }
.node-err { font-size: 12px; color: #b91c1c; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.node-err.muted { color: #94a3b8; }
.node-card.add-card { display: flex; align-items: center; justify-content: center; border-style: dashed; border-color: #cbd5e1; background: #fafbfc; min-height: 78px; }
.node-card.add-card:hover { border-color: #3b82f6; background: #f0f7ff; }
.add-inner { display: flex; flex-direction: column; align-items: center; gap: 2px; color: #64748b; }
.add-plus { font-size: 20px; line-height: 1; color: #3b82f6; }
.add-text { font-size: 12px; }

/* 节点管理对话框 */
.ssh-cred { background: #f8fafc; border-radius: 8px; padding: 12px 14px; }
.ssh-title { font-size: 13px; font-weight: 600; color: #0f172a; margin-bottom: 8px; }
.ssh-row { display: flex; gap: 10px; align-items: center; flex-wrap: wrap; }
.node-list-head { display: flex; justify-content: space-between; align-items: center; margin-bottom: 8px; }
.node-list-title { font-size: 13px; font-weight: 600; color: #0f172a; }
.node-form { border-top: 1px solid #f1f5f9; padding-top: 12px; }
.node-form-title { font-size: 13px; font-weight: 600; color: #0f172a; margin-bottom: 10px; }
.node-form-actions { display: flex; align-items: center; gap: 10px; margin-left: 90px; }
.test-result { font-size: 12px; }
.test-result.ok { color: #059669; }
.test-result.fail { color: #b91c1c; }

/* 概览网格 */
.overview-grid { display: grid; grid-template-columns: repeat(4, 1fr); gap: 14px; }
.ov-card { background: #fff; border: 1px solid #eef2f7; border-radius: 12px; padding: 14px 16px; box-shadow: 0 1px 3px rgba(16,24,40,.04); }
.ov-head { display: flex; justify-content: space-between; align-items: center; margin-bottom: 8px; }
.ov-title { font-size: 13px; color: #64748b; font-weight: 600; }
.ov-state { font-size: 11px; padding: 2px 8px; border-radius: 999px; }
.ov-main { display: flex; align-items: baseline; gap: 8px; margin-bottom: 4px; }
.ov-big { font-size: 30px; font-weight: 700; color: #0f172a; line-height: 1; }
.ov-big small { font-size: 15px; font-weight: 600; color: #94a3b8; }
.ov-big.small { font-size: 22px; }
.ov-model { font-size: 12px; color: #94a3b8; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; flex: 1; }
.ov-sub { font-size: 12px; color: #94a3b8; margin-bottom: 8px; }
.spark { height: 34px; }
.cool { color: #10b981; }
.warm { color: #f59e0b; }
.hot { color: #ef4444; }
.net-up { color: #10b981; background: #ecfdf5; }

/* 区块卡片 */
.section-card { background: #fff; border: 1px solid #eef2f7; border-radius: 12px; padding: 16px; box-shadow: 0 1px 3px rgba(16,24,40,.04); }
.section-title { font-size: 14px; font-weight: 600; color: #0f172a; display: inline-block; }
.detail-grid { display: grid; grid-template-columns: repeat(4, 1fr); gap: 14px; }
.det-item { display: flex; justify-content: space-between; padding: 6px 0; font-size: 13px; }
.det-item span { color: #64748b; }
.det-item strong { color: #0f172a; }
.ellipsis { max-width: 62%; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }

/* GPU */
.gpu-led { width: 9px; height: 9px; border-radius: 50%; background: #10b981; display: inline-block; margin-right: 8px; }
.gpu-led.off { background: #cbd5e1; }
.section-head { display: flex; align-items: center; gap: 8px; margin-bottom: 16px; }
.section-head .section-title { flex: 1; }
.gpu-util { font-size: 18px; font-weight: 700; color: #0f172a; }
.gpu-grid { display: grid; grid-template-columns: auto 1fr 1.3fr; gap: 24px; align-items: center; }
.gpu-ring { display: flex; justify-content: center; }
.ring-center { display: flex; flex-direction: column; align-items: center; }
.ring-center strong { font-size: 24px; color: #0f172a; }
.ring-center small { font-size: 11px; color: #94a3b8; }
.bs-row { display: flex; justify-content: space-between; align-items: center; padding: 6px 0; font-size: 13px; }
.bs-row span { color: #64748b; }
.bs-row b { color: #0f172a; }
.vram-detail { display: flex; justify-content: space-between; font-size: 12px; color: #94a3b8; margin-top: 6px; }
.gpu-note { color: #f59e0b; font-size: 13px; padding: 8px 0; }

/* GPU 进程表 */
.proc-block { margin-top: 16px; border-top: 1px solid #f1f5f9; padding-top: 12px; }
.proc-title { font-size: 12px; color: #64748b; font-weight: 600; margin-bottom: 8px; }
.proc-table { width: 100%; border-collapse: collapse; font-size: 12px; }
.proc-table th { text-align: left; color: #94a3b8; font-weight: 500; padding: 4px 6px; border-bottom: 1px solid #f1f5f9; }
.proc-table td { padding: 4px 6px; border-bottom: 1px solid #f8fafc; color: #334155; }
.proc-name { max-width: 200px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.mono { font-family: 'SFMono-Regular', Consolas, monospace; }
.r { text-align: right; }

/* 磁盘 / 网络 */
.disk-row { padding: 8px 0; border-bottom: 1px solid #f8fafc; }
.disk-row:last-child { border-bottom: none; }
.disk-head { display: flex; justify-content: space-between; font-size: 12px; color: #334155; margin-bottom: 4px; }
.disk-sub { display: flex; justify-content: space-between; font-size: 11px; color: #94a3b8; margin-top: 4px; }
.iface-row { padding: 7px 0; border-bottom: 1px solid #f8fafc; }
.iface-head { font-size: 12px; color: #0f172a; }
.iface-io { display: flex; justify-content: space-between; font-size: 12px; margin-top: 2px; color: #64748b; }
.iface-io .down { color: #3b82f6; }
.iface-io .up { color: #8b5cf6; }
.iface-empty { color: #94a3b8; font-size: 13px; padding: 8px 0; }

@media (max-width: 1100px) {
  .overview-grid { grid-template-columns: repeat(2, 1fr); }
  .detail-grid { grid-template-columns: repeat(2, 1fr); }
  .gpu-grid { grid-template-columns: 1fr; gap: 16px; }
}
@media (max-width: 700px) {
  .monitor-page { padding: 12px; }
  .overview-grid, .detail-grid { grid-template-columns: 1fr; }
}
</style>
