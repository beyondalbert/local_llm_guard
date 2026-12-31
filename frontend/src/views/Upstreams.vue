<template>
  <div>
    <el-card>
      <div class="toolbar">
        <div class="title">上游服务</div>
        <div class="actions">
          <el-button @click="probeAll" :loading="probing">健康检查</el-button>
          <el-button type="primary" @click="openCreate">新增上游</el-button>
        </div>
      </div>
      <div class="tip">
        支持接入 <b>多个</b> 本地大模型服务（vLLM / Ollama / llama.cpp / LM Studio 等 OpenAI 兼容端点），可指向
        <b>本机</b> 或 <b>局域网中其他机器</b>（填写内网 IP / 主机名即可）。
        每个上游可配独立的默认参数与价格；终端通过统一接口调用时，网关按 <b>model 名称</b> 自动路由到对应上游，
        并从 <code>GET /v1/models</code> 聚合返回当前所有可用模型名。
      </div>

      <el-table :data="list" v-loading="loading" border stripe>
        <el-table-column prop="id" label="ID" width="70" />
        <el-table-column prop="sortOrder" label="排序" width="80" />
        <el-table-column prop="name" label="名称" min-width="120" />
        <el-table-column label="上游地址" min-width="220">
          <template #default="{ row }">
            <code class="mono">{{ row.baseUrl }}</code>
          </template>
        </el-table-column>
        <el-table-column label="API Key" width="140">
          <template #default="{ row }">
            <span v-if="row.hasApiKey" class="mono">{{ row.apiKeyMask || '****' }}</span>
            <span v-else class="muted">透传</span>
          </template>
        </el-table-column>
        <el-table-column label="模型规则" min-width="180">
          <template #default="{ row }">{{ row.modelPatterns || '全部（*）' }}</template>
        </el-table-column>
        <el-table-column label="价格" width="150">
          <template #default="{ row }">
            <span v-if="row.inputPricePerM != null || row.outputPricePerM != null" class="price-cell">
              入 {{ row.inputPricePerM ?? 0 }} · 出 {{ row.outputPricePerM ?? 0 }}
            </span>
            <span v-else class="muted">默认</span>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="110">
          <template #default="{ row }">
            <el-tag :type="row.enabled === 1 ? 'success' : 'info'">
              {{ row.enabled === 1 ? '启用' : '停用' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="健康" width="180">
          <template #default="{ row }">
            <span v-if="probeMap[row.id]">
              <el-tag v-if="probeMap[row.id].reachable" type="success" size="small">
                在线 · {{ (probeMap[row.id].models || []).length }} 模型
              </el-tag>
              <el-tooltip v-else :content="probeMap[row.id].error || '不可达'" placement="top">
                <el-tag type="danger" size="small">不可达</el-tag>
              </el-tooltip>
            </span>
            <el-popover
              v-if="probeMap[row.id] && probeMap[row.id].models && probeMap[row.id].models.length"
              trigger="hover"
              placement="top"
              :width="280"
            >
              <div class="model-pop">
                <div v-for="m in probeMap[row.id].models" :key="m">{{ m }}</div>
              </div>
              <template #reference>
                <span class="model-toggle">详情</span>
              </template>
            </el-popover>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="230" fixed="right">
          <template #default="{ row }">
            <el-button size="small" :loading="speedLoadingId === row.id" @click="speedTestRow(row)">测速</el-button>
            <el-button size="small" @click="openEdit(row)">编辑</el-button>
            <el-button size="small" type="danger" @click="remove(row)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>

      <!-- 测速结果 -->
      <div v-if="speedResult" class="speed-panel">
        <div class="speed-head">
          <span class="speed-title">测速结果 · {{ speedResult.name || speedResult.model }}</span>
          <el-link :underline="false" @click="speedResult = null">关闭</el-link>
        </div>
        <div v-if="speedResult.error" class="speed-err">
          <el-tag type="danger" size="small">不可用</el-tag>
          <span>{{ speedResult.error }}</span>
        </div>
        <div v-else class="speed-grid">
          <div class="speed-item">
            <span class="speed-label">状态</span>
            <el-tag type="success" size="small">联通</el-tag>
          </div>
          <div class="speed-item">
            <span class="speed-label">测试模型</span>
            <b>{{ speedResult.model }}</b>
          </div>
          <div class="speed-item">
            <span class="speed-label">首字延迟 TTFT</span>
            <b>{{ speedResult.ttftMs != null ? speedResult.ttftMs + ' ms' : '—' }}</b>
          </div>
          <div class="speed-item">
            <span class="speed-label">总耗时</span>
            <b>{{ speedResult.totalMs }} ms</b>
          </div>
          <div class="speed-item">
            <span class="speed-label">生成 tokens</span>
            <b>{{ speedResult.tokens }}</b>
          </div>
          <div class="speed-item">
            <span class="speed-label">生成速度</span>
            <b class="speed-tps">{{ speedResult.tokensPerSec }} tok/s</b>
          </div>
        </div>
        <div v-if="speedResult.sample" class="speed-sample">输出示例：{{ speedResult.sample }}</div>
      </div>
    </el-card>

    <el-dialog v-model="visible" :title="editingId ? '编辑上游' : '新增上游'" width="600px">
      <el-form :model="form" label-width="110px">
        <el-form-item label="名称" required>
          <el-input v-model="form.name" placeholder="例如：本机 vLLM / Ollama" />
        </el-form-item>
        <el-form-item label="上游地址" required>
          <el-input v-model="form.baseUrl" placeholder="http://192.168.1.23:8000/v1" />
          <div class="hint">支持局域网内任意主机：填内网 IP 或主机名（例如 <code>http://192.168.1.23:8000/v1</code> 或 <code>http://gpu-server:11434/v1</code>）。请填到 <b>/v1</b> 前缀，网关会自动拼 <code>/chat/completions</code> 与 <code>/models</code>。</div>
        </el-form-item>
        <el-form-item label="API Key">
          <el-input
            v-model="form.apiKey"
            :placeholder="editingId ? '不填表示保留原值；勾选右侧可清除' : '可选，无则透传客户端 Bearer'"
            type="password"
            show-password
          />
          <div class="hint">
            <el-checkbox v-if="editingId" v-model="form.clearApiKey">清除已保存的 API Key</el-checkbox>
          </div>
        </el-form-item>
        <el-form-item label="模型规则">
          <el-input v-model="form.modelPatterns" placeholder="逗号分隔，支持 * 通配。例如：qwen*,llama-3*">
            <template #append>
              <el-button :loading="detecting" @click="detectModels">检测可用模型</el-button>
            </template>
          </el-input>
          <div class="hint">
            请求的 model 命中规则即路由到此上游；<b>留空或写 * 表示接受全部</b>。多个上游重叠时按排序号，小的先命中。
          </div>
          <div class="detected" v-if="detectedModels.length">
            <div class="detected-head">
              <span class="detected-count">检测到 {{ detectedModels.length }} 个可用模型，点击加入规则</span>
              <span class="detected-actions">
                <el-link type="primary" :underline="false" @click="addAllModels">全选</el-link>
                <el-link :underline="false" @click="clearPatterns">清空</el-link>
              </span>
            </div>
            <div class="model-tags">
              <el-tag
                v-for="m in detectedModels"
                :key="m"
                size="small"
                class="model-tag"
                :class="{ 'is-added': patternList.includes(m) }"
                @click="toggleModel(m)"
              >{{ m }}</el-tag>
            </div>
          </div>
        </el-form-item>
        <el-form-item label="排序号">
          <el-input-number v-model="form.sortOrder" :min="0" :max="9999" />
        </el-form-item>
        <el-form-item label="启用">
          <el-switch v-model="form.enabled" :active-value="1" :inactive-value="0" />
        </el-form-item>
        <el-form-item label="描述">
          <el-input v-model="form.description" type="textarea" :rows="2" placeholder="例如：4090 单机 / 内网 8×A100" />
        </el-form-item>

        <el-form-item label="联通测速">
          <el-button :loading="testing" @click="speedTestForm">测试联通与速度</el-button>
          <span class="hint" style="margin-left:8px">用当前填写的地址/Key 发一个极小流式请求，测首字延迟与 tok/s</span>
          <div v-if="formSpeed" class="form-speed">
            <template v-if="formSpeed.error">
              <el-tag type="danger" size="small">不可用</el-tag>
              <span class="speed-err-text">{{ formSpeed.error }}</span>
            </template>
            <template v-else>
              <el-tag type="success" size="small">联通</el-tag>
              <span class="form-speed-text">
                模型 <b>{{ formSpeed.model }}</b> · TTFT <b>{{ formSpeed.ttftMs != null ? formSpeed.ttftMs + ' ms' : '—' }}</b>
                · 总耗时 <b>{{ formSpeed.totalMs }} ms</b> · <b class="speed-tps">{{ formSpeed.tokensPerSec }} tok/s</b>
                （{{ formSpeed.tokens }} tokens）
              </span>
            </template>
          </div>
        </el-form-item>

        <el-divider content-position="left">
          <span class="divider-label">默认参数（客户端未传时生效）</span>
        </el-divider>
        <el-row :gutter="12">
          <el-col :span="12">
            <el-form-item label="Temperature">
              <el-input-number v-model="form.temperature" :min="0" :max="2" :step="0.1" :precision="2" :controls="false" style="width:100%" placeholder="未设置"/>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="Top P">
              <el-input-number v-model="form.topP" :min="0" :max="1" :step="0.05" :precision="2" :controls="false" style="width:100%" placeholder="未设置"/>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="Max Tokens">
              <el-input-number v-model="form.maxTokens" :min="1" :max="32768" :step="256" :controls="false" style="width:100%" placeholder="未设置"/>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="Presence Penalty">
              <el-input-number v-model="form.presencePenalty" :min="-2" :max="2" :step="0.1" :precision="2" :controls="false" style="width:100%" placeholder="未设置"/>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="Frequency Penalty">
              <el-input-number v-model="form.frequencyPenalty" :min="-2" :max="2" :step="0.1" :precision="2" :controls="false" style="width:100%" placeholder="未设置"/>
            </el-form-item>
          </el-col>
        </el-row>
        <div class="hint" style="margin-bottom:8px">留空表示不注入，完全使用客户端传来的值。</div>

        <el-divider content-position="left">
          <span class="divider-label">价格（元 / 百万 Token，用于统计计费）</span>
        </el-divider>
        <el-row :gutter="12">
          <el-col :span="12">
            <el-form-item label="输入价格">
              <el-input v-model.number="form.inputPricePerM" placeholder="例如 2" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="输出价格">
              <el-input v-model.number="form.outputPricePerM" placeholder="例如 6" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="货币">
              <el-select v-model="form.currency" style="width:100%">
                <el-option label="CNY (¥)" value="CNY" />
                <el-option label="USD ($)" value="USD" />
              </el-select>
            </el-form-item>
          </el-col>
        </el-row>
        <div class="hint" style="margin-bottom:8px">留空则回退全局「模型配置」里的价格。</div>
      </el-form>
      <template #footer>
        <el-button @click="visible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="save">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import request from '../api'

const loading = ref(false)
const saving = ref(false)
const probing = ref(false)
const list = ref([])
const probeMap = reactive({})
const visible = ref(false)
const editingId = ref(null)
const detecting = ref(false)
const detectedModels = ref([])
const speedLoadingId = ref(null)
const speedResult = ref(null)
const testing = ref(false)
const formSpeed = ref(null)
const form = reactive(emptyForm())

// 对已保存上游测速
async function speedTestRow(row) {
  speedLoadingId.value = row.id
  try {
    const r = await request.post('/api/admin/upstreams/speedtest', { id: row.id })
    speedResult.value = { name: row.name, ...(r.data || {}) }
    if (r.data && r.data.error) {
      ElMessage.warning('测速失败：' + r.data.error)
    } else {
      ElMessage.success(`联通 · ${r.data.tokensPerSec} tok/s`)
    }
  } finally {
    speedLoadingId.value = null
  }
}

// 对表单里正在填写的上游（未保存）测速
async function speedTestForm() {
  if (!form.baseUrl) {
    ElMessage.warning('请先填写上游地址')
    return
  }
  testing.value = true
  formSpeed.value = null
  try {
    const r = await request.post('/api/admin/upstreams/speedtest', {
      id: editingId.value,
      baseUrl: form.baseUrl,
      apiKey: form.apiKey || ''
    })
    formSpeed.value = r.data || {}
    if (formSpeed.value.error) {
      ElMessage.warning('测速失败：' + formSpeed.value.error)
    } else {
      ElMessage.success(`联通 · ${formSpeed.value.tokensPerSec} tok/s`)
    }
  } finally {
    testing.value = false
  }
}

// 当前模型规则（拆成数组，用于高亮已加入的 tag）
const patternList = computed(() => (form.modelPatterns || '').split(',').map(s => s.trim()).filter(Boolean))

async function detectModels() {
  if (!form.baseUrl) {
    ElMessage.warning('请先填写上游地址')
    return
  }
  detecting.value = true
  try {
    const r = await request.post('/api/admin/upstreams/detect', {
      baseUrl: form.baseUrl,
      apiKey: form.apiKey || '',
      id: editingId.value
    })
    const data = r.data || {}
    detectedModels.value = data.models || []
    if (!data.reachable) {
      ElMessage.warning('无法连接上游，请检查地址与 Key')
      return
    }
    if (!detectedModels.value.length) {
      ElMessage.warning('上游可连但未返回模型列表')
      return
    }
    // 自动填入模型规则
    form.modelPatterns = detectedModels.value.join(',')
    ElMessage.success(`检测到 ${detectedModels.value.length} 个模型，已自动填入`)
  } finally {
    detecting.value = false
  }
}

function toggleModel(m) {
  const arr = patternList.value.slice()
  const i = arr.indexOf(m)
  if (i >= 0) arr.splice(i, 1)
  else arr.push(m)
  form.modelPatterns = arr.join(',')
}

function addAllModels() {
  const arr = patternList.value.slice()
  for (const m of detectedModels.value) {
    if (!arr.includes(m)) arr.push(m)
  }
  form.modelPatterns = arr.join(',')
}

function clearPatterns() {
  form.modelPatterns = ''
}

function emptyForm() {
  return {
    name: '', baseUrl: '', apiKey: '', modelPatterns: '*',
    enabled: 1, sortOrder: 0, description: '', clearApiKey: false,
    temperature: null, topP: null, maxTokens: null,
    presencePenalty: null, frequencyPenalty: null,
    inputPricePerM: null, outputPricePerM: null, currency: 'CNY'
  }
}

function extras() {
  return {
    temperature: form.temperature,
    topP: form.topP,
    maxTokens: form.maxTokens,
    presencePenalty: form.presencePenalty,
    frequencyPenalty: form.frequencyPenalty,
    inputPricePerM: form.inputPricePerM,
    outputPricePerM: form.outputPricePerM,
    currency: form.currency || 'CNY'
  }
}

async function loadList() {
  loading.value = true
  try {
    const r = await request.get('/api/admin/upstreams')
    list.value = r.data || []
  } finally {
    loading.value = false
  }
}

async function probeAll() {
  probing.value = true
  try {
    const r = await request.get('/api/admin/upstreams/probe')
    Object.keys(probeMap).forEach((k) => delete probeMap[k])
    ;(r.data || []).forEach((p) => { probeMap[p.id] = p })
    ElMessage.success('健康检查完成')
  } finally {
    probing.value = false
  }
}

function openCreate() {
  editingId.value = null
  detectedModels.value = []
  formSpeed.value = null
  Object.assign(form, emptyForm())
  visible.value = true
}

function openEdit(row) {
  editingId.value = row.id
  detectedModels.value = []
  formSpeed.value = null
  Object.assign(form, {
    name: row.name,
    baseUrl: row.baseUrl,
    apiKey: '',
    modelPatterns: row.modelPatterns || '',
    enabled: row.enabled ?? 1,
    sortOrder: row.sortOrder ?? 0,
    description: row.description || '',
    clearApiKey: false,
    temperature: row.temperature ?? null,
    topP: row.topP ?? null,
    maxTokens: row.maxTokens ?? null,
    presencePenalty: row.presencePenalty ?? null,
    frequencyPenalty: row.frequencyPenalty ?? null,
    inputPricePerM: row.inputPricePerM ?? null,
    outputPricePerM: row.outputPricePerM ?? null,
    currency: row.currency || 'CNY'
  })
  visible.value = true
}

async function save() {
  if (!form.name || !form.baseUrl) {
    ElMessage.warning('请填写名称与上游地址')
    return
  }
  saving.value = true
  try {
    if (editingId.value) {
      await request.put(`/api/admin/upstreams/${editingId.value}`, {
        name: form.name,
        baseUrl: form.baseUrl,
        apiKey: form.clearApiKey ? '' : form.apiKey,
        clearApiKey: form.clearApiKey,
        modelPatterns: form.modelPatterns,
        enabled: form.enabled,
        sortOrder: form.sortOrder,
        description: form.description,
        ...extras()
      })
    } else {
      await request.post('/api/admin/upstreams', {
        name: form.name,
        baseUrl: form.baseUrl,
        apiKey: form.apiKey,
        modelPatterns: form.modelPatterns,
        enabled: form.enabled,
        sortOrder: form.sortOrder,
        description: form.description,
        ...extras()
      })
    }
    ElMessage.success('已保存')
    visible.value = false
    await loadList()
  } finally {
    saving.value = false
  }
}

async function remove(row) {
  try {
    await ElMessageBox.confirm(`确认删除上游「${row.name}」？`, '提示', { type: 'warning' })
  } catch (e) {
    return
  }
  await request.delete(`/api/admin/upstreams/${row.id}`)
  ElMessage.success('已删除')
  await loadList()
}

onMounted(loadList)
</script>

<style scoped>
.toolbar { display: flex; justify-content: space-between; align-items: center; margin-bottom: 12px; }
.title { font-size: 16px; font-weight: 600; }
.actions { display: flex; gap: 8px; }
.tip { color: #64748b; font-size: 13px; margin-bottom: 12px; line-height: 1.6; }
.mono { font-family: Consolas, monospace; font-size: 12px; }
.muted { color: #94a3b8; font-size: 12px; }
.hint { color: #94a3b8; font-size: 12px; line-height: 1.4; margin-top: 4px; }
.model-pop { max-height: 200px; overflow: auto; font-size: 12px; line-height: 1.6; }
.model-toggle { margin-left: 6px; color: #3b82f6; font-size: 12px; cursor: pointer; }
.divider-label { color: #475569; font-size: 13px; font-weight: 600; }
.price-cell { font-size: 12px; color: #334155; white-space: nowrap; }
.detected { margin-top: 8px; padding: 8px 10px; background: #f8fafc; border-radius: 6px; }
.detected-head { display: flex; justify-content: space-between; align-items: center; margin-bottom: 6px; font-size: 12px; }
.detected-count { color: #10b981; font-weight: 500; }
.detected-actions { display: flex; gap: 10px; font-size: 12px; }
.model-tags { display: flex; flex-wrap: wrap; gap: 6px; max-height: 140px; overflow: auto; }
.model-tag { cursor: pointer; transition: transform .08s; }
.model-tag:hover { transform: translateY(-1px); }
.model-tag.is-added { background: #ecfdf5; border-color: #10b981; color: #065f46; }
.speed-panel { margin-top: 14px; padding: 12px 14px; background: #f8fafc; border: 1px solid #e2e8f0; border-radius: 8px; }
.speed-head { display: flex; justify-content: space-between; align-items: center; margin-bottom: 10px; }
.speed-title { font-size: 13px; font-weight: 600; color: #0f172a; }
.speed-err { display: flex; align-items: center; gap: 8px; font-size: 12px; color: #b91c1c; }
.speed-grid { display: grid; grid-template-columns: repeat(3, 1fr); gap: 10px 16px; }
.speed-item { display: flex; flex-direction: column; gap: 2px; }
.speed-label { font-size: 11px; color: #94a3b8; }
.speed-item b { font-size: 14px; color: #0f172a; }
.speed-tps { color: #059669 !important; }
.speed-sample { margin-top: 10px; font-size: 12px; color: #64748b; line-height: 1.5; }
.form-speed { margin-top: 8px; display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.form-speed-text { font-size: 12px; color: #475569; }
.speed-err-text { font-size: 12px; color: #b91c1c; }
@media (max-width: 700px) { .speed-grid { grid-template-columns: repeat(2, 1fr); } }
</style>
