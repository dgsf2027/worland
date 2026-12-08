<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import BrandLockup from '@/components/BrandLockup.vue'
import OperationsDashboard from '@/components/OperationsDashboard.vue'
import ProjectPanoramaDrawer from '@/components/ProjectPanoramaDrawer.vue'
import { useDashboardData } from '@/api/dashboard'
import {
  cleanStaleTasks, executeDemoCleanup, fetchActionCards, fetchCashWaterline, fetchDataHealth,
  fetchDemoCleanupPreview, fetchWorkbench, saveCashBalance,
  type ActionCards, type CashWaterline, type DataHealth, type DemoCleanupPreview, type Workbench,
} from '@/api/workbench'
import { fetchWorkbenchProjectPanoramas, type ProjectPanoramaOverview } from '@/api/contract'
import { sessionRole } from '@/utils/session'

const router = useRouter()
const SLOGAN = '淬炼于火 · 锋利如曜'

const wb = ref<Workbench | null>(null)
const panoramas = ref<ProjectPanoramaOverview | null>(null)
const waterline = ref<CashWaterline | null>(null)
const actionCards = ref<ActionCards | null>(null)
const isLp = computed(() => (sessionRole.value || localStorage.getItem('rent_user_role') || '').toUpperCase() === 'LP')
function fmtWan(v?: number | null) {
  const n = Number(v || 0)
  return n >= 10000 ? '¥' + (n / 10000).toFixed(2) + '万' : '¥' + n.toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
}
const panoramaDrawer = ref(false)
const panoramaContractId = ref<number | null>(null)
const loading = ref(false)
const chartsLoading = ref(false)
const waterlineLoading = ref(false)
const failed = ref(false)
const updatedAt = ref('')
const months = ref(6)
const dashboard = useDashboardData()
const charts = dashboard.charts

const canManageFinance = computed(() => ['老板', '财务'].includes(sessionRole.value || localStorage.getItem('rent_user_role') || ''))

const now = () => new Date().toLocaleString('zh-CN', { timeZone: 'Asia/Shanghai', hour12: false, month: 'numeric', day: 'numeric', hour: '2-digit', minute: '2-digit' })

function openPanorama(contractId: number) {
  panoramaContractId.value = contractId
  panoramaDrawer.value = true
}

/** 并行加载工作台、图表、项目全景与资金水位线，任一源失败互不拖垮。 */
async function load() {
  if (loading.value) return
  loading.value = true
  chartsLoading.value = true
  waterlineLoading.value = true
  failed.value = false
  const [result, , panoRes, wlRes, acRes] = await Promise.allSettled([
    fetchWorkbench(),
    dashboard.load(months.value),
    fetchWorkbenchProjectPanoramas(),
    fetchCashWaterline(months.value),
    isLp.value ? Promise.resolve(null) : fetchActionCards(),
  ])
  if (result.status === 'fulfilled') {
    wb.value = result.value
    updatedAt.value = now()
  } else {
    wb.value = null
    failed.value = true
  }
  if (panoRes.status === 'fulfilled') panoramas.value = panoRes.value
  if (wlRes.status === 'fulfilled') waterline.value = wlRes.value
  if (acRes.status === 'fulfilled') actionCards.value = acRes.value
  loading.value = false
  chartsLoading.value = false
  waterlineLoading.value = false
}

async function changeMonths(value: number) {
  if (chartsLoading.value) return
  months.value = value
  chartsLoading.value = true
  waterlineLoading.value = true
  const [, wlRes] = await Promise.allSettled([
    dashboard.load(value),
    fetchCashWaterline(value),
  ])
  if (wlRes.status === 'fulfilled') waterline.value = wlRes.value
  chartsLoading.value = false
  waterlineLoading.value = false
}

async function onSimulateBalance(balance: number | null) {
  waterlineLoading.value = true
  try {
    waterline.value = await fetchCashWaterline(months.value, balance)
    ElMessage.success('已按试算余额重算资金水位线')
  } finally {
    waterlineLoading.value = false
  }
}

async function onSaveBalance(balance: number) {
  waterlineLoading.value = true
  try {
    await saveCashBalance(balance, '驾驶舱更新银行可用余额')
    waterline.value = await fetchCashWaterline(months.value)
    ElMessage.success('银行可用余额已保存，水位线已更新')
  } finally {
    waterlineLoading.value = false
  }
}

// ---- 数据体检 & 孤儿系统任务一键清理 ----
const healthDlg = ref(false)
const healthLoading = ref(false)
const healthCleaning = ref(false)
const healthData = ref<DataHealth | null>(null)

async function openHealth() {
  healthDlg.value = true
  healthLoading.value = true
  try {
    healthData.value = await fetchDataHealth()
  } finally {
    healthLoading.value = false
  }
}

async function doCleanStaleTasks() {
  if (!healthData.value?.staleTaskCount) return
  try {
    await ElMessageBox.confirm(
      `将把 ${healthData.value.staleTaskCount} 条来源单据已关闭/结清/删除的历史系统任务置为「已作废」，彻底消除假待办与假红灯。确认清理？`,
      '一键清理孤儿系统任务',
      { type: 'warning', confirmButtonText: '确认清理' },
    )
  } catch {
    return
  }
  healthCleaning.value = true
  try {
    const res = await cleanStaleTasks()
    ElMessage.success(`已清理 ${res.cleanedCount} 条历史无效系统任务`)
    healthData.value = await fetchDataHealth()
    load()
  } finally {
    healthCleaning.value = false
  }
}

function goHealthLink(link: string) {
  healthDlg.value = false
  if (link) router.push(link)
}

// ---- 自测演练数据安全预览与二次确认清场工具 (P3，绝不自动执行) ----
const demoDlg = ref(false)
const demoLoading = ref(false)
const demoExecuting = ref(false)
const demoPreview = ref<DemoCleanupPreview | null>(null)
const demoConfirmText = ref('')

async function openDemoCleanup() {
  demoConfirmText.value = ''
  demoDlg.value = true
  demoLoading.value = true
  try {
    demoPreview.value = await fetchDemoCleanupPreview()
  } finally {
    demoLoading.value = false
  }
}

async function doExecuteDemoCleanup() {
  if (demoConfirmText.value.trim() !== '确认清理自测数据') {
    ElMessage.warning('请准确输入：确认清理自测数据')
    return
  }
  demoExecuting.value = true
  try {
    const res = await executeDemoCleanup(demoConfirmText.value.trim())
    ElMessage.success(`清场完成：已安全清理 ${res.totalCleaned} 条自测演练记录，真实业务档案 0 影响`)
    demoDlg.value = false
    healthDlg.value = false
    load()
  } finally {
    demoExecuting.value = false
  }
}

onMounted(load)
defineExpose({ load })
</script>

<template>
  <div class="wb">
    <!-- 紧凑品牌条（不占用过多首屏高度） -->
    <div class="brand-strip">
      <BrandLockup variant="inline" :size="15" :en="false" />
      <span class="bs-slogan">{{ SLOGAN }}</span>
      <span class="bs-mission">愿景：科技赋能云仓 · 使命：为云仓提效降本</span>
    </div>

    <!-- 今日一站式行动卡（财务与经营每日 5 张高频直达卡 · P1） -->
    <div v-if="!isLp && actionCards" class="action-cards">
      <div class="ac-item" :class="{ warn: actionCards.pendingBankTotal > 0 }" @click="router.push('/automation?tab=bank')">
        <div class="ac-top"><span>🏦 银行流水双向待核销</span><span class="ac-go">对账 →</span></div>
        <div class="ac-val">{{ actionCards.pendingBankTotal }} 笔</div>
        <div class="ac-sub">收款 {{ actionCards.pendingBankIn }} 笔 · 付款 {{ actionCards.pendingBankOut }} 笔</div>
      </div>

      <div class="ac-item" :class="{ danger: actionCards.overdueInvoiceCount > 0, warn: actionCards.pendingInvoiceCount > 0 && !actionCards.overdueInvoiceCount }" @click="router.push('/rent?invoiceStatus=待开票')">
        <div class="ac-top"><span>🧾 待开 3% 销项发票</span><span class="ac-go">开票 →</span></div>
        <div class="ac-val">{{ actionCards.pendingInvoiceCount }} 笔</div>
        <div class="ac-sub">
          <span v-if="actionCards.overdueInvoiceCount > 0" class="ac-bad">已超期 {{ actionCards.overdueInvoiceCount }} 笔 · </span>
          金额 {{ fmtWan(actionCards.pendingInvoiceAmount) }}
        </div>
      </div>

      <div class="ac-item" :class="{ warn: actionCards.upcomingPayableCount > 0 || actionCards.paidNotInvoicedAmount > 0 }" @click="router.push('/purchase-contract')">
        <div class="ac-top"><span>📑 近7天应付 / 13%票缺口</span><span class="ac-go">付款 →</span></div>
        <div class="ac-val">{{ actionCards.upcomingPayableCount }} 笔 · {{ fmtWan(actionCards.upcomingPayableAmount) }}</div>
        <div class="ac-sub">已付未收 13% 进项票：{{ fmtWan(actionCards.paidNotInvoicedAmount) }}</div>
      </div>

      <div class="ac-item" :class="{ warn: actionCards.expenseDraftCount > 0 }" @click="router.push('/expense')">
        <div class="ac-top"><span>📋 本月运营费与关联分摊</span><span class="ac-go">入账 →</span></div>
        <div class="ac-val">{{ actionCards.expenseDraftCount > 0 ? `${actionCards.expenseDraftCount} 笔待核对` : '已入账 ✅' }}</div>
        <div class="ac-sub">本月 {{ fmtWan(actionCards.expensePeriodTotal) }} · 关联挂账 {{ fmtWan(actionCards.relatedPartyBalance) }}</div>
      </div>

      <div class="ac-item" :class="{ warn: actionCards.projectsNeedingPc > 0 || actionCards.assetAlertCount > 0 }" @click="router.push(actionCards.projectsNeedingPc > 0 ? '/project' : '/inventory?tab=overview')">
        <div class="ac-top"><span>🎯 联单待办 / 资产预警</span><span class="ac-go">处理 →</span></div>
        <div class="ac-val">{{ actionCards.projectsNeedingPc + actionCards.assetAlertCount }} 项</div>
        <div class="ac-sub">待配采购合同 {{ actionCards.projectsNeedingPc }} 项 · 资产提醒 {{ actionCards.assetAlertCount }} 项</div>
      </div>
    </div>

    <OperationsDashboard
      :workbench="wb"
      :panoramas="panoramas"
      :waterline="waterline"
      :charts="charts"
      :loading="loading"
      :charts-loading="chartsLoading"
      :waterline-loading="waterlineLoading"
      :failed="failed"
      :updated-at="updatedAt"
      :months="months"
      :can-manage-finance="canManageFinance"
      @change-months="changeMonths"
      @refresh="load"
      @open-panorama="openPanorama"
      @simulate-balance="onSimulateBalance"
      @save-balance="onSaveBalance"
      @open-health="openHealth"
    />

    <ProjectPanoramaDrawer v-model="panoramaDrawer" :contract-id="panoramaContractId" />

    <!-- 数据体检弹窗 -->
    <el-dialog v-model="healthDlg" title="🩺 经营数据体检与清理" width="660px">
      <div v-loading="healthLoading">
        <template v-if="healthData">
          <el-alert
            :type="healthData.healthy ? 'success' : 'warning'"
            :closable="false"
            show-icon
            style="margin-bottom: 12px"
            :title="healthData.healthy ? '体检通过：未发现残留孤儿任务、真实逾期或未绑定主合同的采购单据。' : '发现以下待核查/可清理项，请按建议处理：'"
          />
          <el-table :data="healthData.items" size="small" border>
            <el-table-column prop="label" label="检查项" min-width="170" />
            <el-table-column label="数量" width="80" align="center">
              <template #default="{ row }">
                <el-tag
                  size="small"
                  :type="row.level === 'critical' ? 'danger' : (row.level === 'warn' ? 'warning' : 'success')"
                >
                  {{ row.count }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="suggestion" label="说明与建议" min-width="240" />
            <el-table-column label="前往" width="75" align="center">
              <template #default="{ row }">
                <el-button link type="primary" size="small" @click="goHealthLink(row.link)">查看</el-button>
              </template>
            </el-table-column>
          </el-table>
        </template>
      </div>
      <template #footer>
        <el-button v-if="canManageFinance" type="danger" plain @click="openDemoCleanup">🧹 自测演练数据清场工具</el-button>
        <el-button @click="healthDlg = false">关闭</el-button>
        <el-button
          v-if="healthData && healthData.staleTaskCount > 0"
          type="warning"
          :loading="healthCleaning"
          @click="doCleanStaleTasks"
        >
          一键清理 {{ healthData.staleTaskCount }} 条孤儿系统任务
        </el-button>
      </template>
    </el-dialog>

    <!-- 自测演练数据安全清场弹窗（仅手动触发 + 二次口令确认） -->
    <el-dialog v-model="demoDlg" title="🧹 自测演练数据一键清场（只读预览 · 二次确认）" width="580px">
      <div v-loading="demoLoading">
        <template v-if="demoPreview">
          <el-alert type="success" :closable="false" show-icon :title="demoPreview.safetyNote" style="margin-bottom: 12px" />
          <el-descriptions :column="3" border size="small">
            <el-descriptions-item label="演练客户">{{ demoPreview.customerCount }} 家</el-descriptions-item>
            <el-descriptions-item label="演练供应商">{{ demoPreview.supplierCount }} 家</el-descriptions-item>
            <el-descriptions-item label="演练租赁合同">{{ demoPreview.contractCount }} 份</el-descriptions-item>
            <el-descriptions-item label="演练采购合同">{{ demoPreview.purchaseContractCount }} 份</el-descriptions-item>
            <el-descriptions-item label="演练项目">{{ demoPreview.projectCount }} 个</el-descriptions-item>
            <el-descriptions-item label="演练设备资产">{{ demoPreview.assetCount }} 台/套</el-descriptions-item>
            <el-descriptions-item label="演练收租单">{{ demoPreview.rentBillCount }} 笔</el-descriptions-item>
            <el-descriptions-item label="演练银行流水">{{ demoPreview.bankStatementCount }} 条</el-descriptions-item>
            <el-descriptions-item label="演练凭证">{{ demoPreview.voucherCount }} 张</el-descriptions-item>
          </el-descriptions>
          <div v-if="demoPreview.sampleItems.length" class="demo-list">
            <div class="demo-list-title">本次将清理的隔离演练明细（共 {{ demoPreview.totalCount }} 条）：</div>
            <div v-for="(item, idx) in demoPreview.sampleItems" :key="idx" class="demo-list-row">· {{ item }}</div>
          </div>
          <el-empty v-else description="当前系统中已无【自测演练】隔离测试数据" :image-size="56" />
          <div v-if="demoPreview.totalCount > 0" style="margin-top: 12px">
            <div style="font-size: 12px; color: #dc2626; margin-bottom: 6px">
              若你已确认整套系统验收完毕，请在下方输入 <b>确认清理自测数据</b> 后执行：
            </div>
            <el-input v-model="demoConfirmText" placeholder="请输入：确认清理自测数据" />
          </div>
        </template>
      </div>
      <template #footer>
        <el-button @click="demoDlg = false">暂不清理（继续保留）</el-button>
        <el-button
          v-if="demoPreview && demoPreview.totalCount > 0"
          type="danger"
          :disabled="demoConfirmText.trim() !== '确认清理自测数据'"
          :loading="demoExecuting"
          @click="doExecuteDemoCleanup"
        >
          确认清场 ({{ demoPreview.totalCount }} 条)
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.wb { max-width: 1480px; margin: 0 auto; padding: 0 4px 20px; }
.brand-strip {
  display: flex;
  align-items: center;
  gap: 14px;
  flex-wrap: wrap;
  padding: 7px 16px;
  margin-bottom: 12px;
  border-radius: 10px;
  background: var(--brand-dark-gradient);
  border: 1px solid var(--brand-gold-line);
}
.bs-slogan {
  color: var(--brand-gold-dim);
  font-size: 11.5px;
  letter-spacing: 0.18em;
  padding-left: 14px;
  border-left: 1px solid var(--brand-gold-line);
}
.bs-mission {
  margin-left: auto;
  color: var(--brand-gold-bright);
  font-size: 12px;
  letter-spacing: 0.08em;
}
@media (max-width: 760px) {
  .bs-slogan, .bs-mission { display: none; }
}
.action-cards {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(220px, 1fr));
  gap: 10px;
  margin-bottom: 12px;
}
.ac-item {
  background: #ffffff;
  border: 1px solid #e5e7eb;
  border-left: 3px solid #22c55e;
  border-radius: 8px;
  padding: 10px 12px;
  cursor: pointer;
  transition: transform 0.12s ease, box-shadow 0.12s ease;
}
.ac-item:hover {
  transform: translateY(-1px);
  box-shadow: 0 4px 12px rgba(15, 23, 42, 0.08);
}
.ac-item.warn { border-left-color: #f59e0b; background: #fffdf7; }
.ac-item.danger { border-left-color: #ef4444; background: #fff8f8; }
.ac-top { display: flex; justify-content: space-between; align-items: center; font-size: 12px; color: #475569; font-weight: 600; }
.ac-go { color: #2563eb; font-weight: 500; }
.ac-val { font-size: 18px; font-weight: 700; color: #0f172a; margin: 4px 0 2px; }
.ac-sub { font-size: 11.5px; color: #64748b; }
.ac-bad { color: #dc2626; font-weight: 600; }
.demo-list { margin-top: 10px; max-height: 160px; overflow-y: auto; background: #f8fafc; border: 1px solid #e2e8f0; border-radius: 6px; padding: 8px 10px; font-size: 12px; }
.demo-list-title { font-weight: 600; color: #334155; margin-bottom: 4px; }
.demo-list-row { color: #475569; line-height: 1.65; }
</style>
