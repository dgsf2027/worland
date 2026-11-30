<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  fetchCashflow, fetchCoverageGap,
  runDistribution, reverseDistribution, fetchDistributions, fetchDistributionDetail, exportCashflow,
  type Cashflow, type CoverageGapReport,
  type DistributionItem, type DistributionDetail,
} from '@/api/distribution'
import { saveCashBalance } from '@/api/workbench'
import { sessionRole } from '@/utils/session'

const canManage = computed(() => ['老板', '财务'].includes(sessionRole.value || ''))

function money(v?: number | null) {
  if (v === null || v === undefined) return '—'
  const a = Math.abs(v)
  return a >= 10000 ? (v / 10000).toFixed(2) + '万' : '¥' + Number(v).toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
}
function pct(v?: number | null) {
  if (v === null || v === undefined) return '—'
  return (v * 100).toFixed(2) + '%'
}
const roleTag: Record<string, string> = { GP: 'warning', LP: '' }

// ============ 资金调度与水位预测 ============
const cf = ref<Cashflow | null>(null)
const cfMonths = ref(12)
async function loadCashflow() { cf.value = await fetchCashflow(cfMonths.value) }
const maxFlow = computed(() => {
  if (!cf.value) return 1
  let m = 1
  for (const f of cf.value.forecast) m = Math.max(m, Math.abs(f.inflow), Math.abs(f.outflow))
  return m
})

// 校准银行可用余额
const balDlg = ref(false)
const balSaving = ref(false)
const balForm = reactive({ balance: 0, remark: '' })
function openBalanceDlg() {
  balForm.balance = cf.value?.openingCashBalance || 0
  balForm.remark = ''
  balDlg.value = true
}
async function submitBalance() {
  balSaving.value = true
  try {
    await saveCashBalance(balForm.balance, balForm.remark)
    balDlg.value = false
    ElMessage.success('银行可用余额已校准，水位线与兑付预警同步刷新')
    await Promise.all([loadCashflow(), loadGap()])
  } finally {
    balSaving.value = false
  }
}

const exporting = ref(false)
async function onExport() {
  exporting.value = true
  try {
    await exportCashflow({ months: cfMonths.value, tMinusDays: tMinus.value })
    ElMessage.success('已导出资金调度与分红 Excel 报表')
  } finally {
    exporting.value = false
  }
}

// ============ 采购月结账期兑付缺口预警 ============
const gap = ref<CoverageGapReport | null>(null)
const tMinus = ref(7)
async function loadGap() { gap.value = await fetchCoverageGap(tMinus.value) }

// ============ 结账分红测算 ============
const dists = ref<DistributionItem[]>([])
async function loadDists() { dists.value = await fetchDistributions({}) }
const runForm = reactive<{ period: string; profitBefore?: number; returnRate?: number; force: boolean }>({
  period: new Date().toISOString().slice(0, 7),
  profitBefore: undefined,
  returnRate: undefined,
  force: false,
})
async function doRun() {
  if (!/^\d{4}-\d{2}$/.test(runForm.period)) { ElMessage.warning('请填分配期 YYYY-MM'); return }
  const body: Record<string, any> = { period: runForm.period, force: runForm.force }
  if (runForm.profitBefore != null) body.profitBefore = runForm.profitBefore
  if (runForm.returnRate != null) body.returnRate = runForm.returnRate
  const d = await runDistribution(body)
  ElMessage.success(`分配 ${d.distribution.distributionNo} · 可分配 ${money(d.distribution.distributable)} · 现金 ${money(d.distribution.cash50)}`)
  detail.value = d; detailVisible.value = true
  loadDists(); loadCashflow(); loadGap()
}
async function doReverse(row: DistributionItem) {
  const { value } = await ElMessageBox.prompt(
    `冲销分配单 ${row.distributionNo}（原单置已冲销并释放账期可重算），请输入原因：`,
    '冲销分配单', { inputType: 'textarea', inputValue: '结账口径修正' })
  const impact = await reverseDistribution(row.id, { reason: value })
  await ElMessageBox.alert(impact.items.map((i) => '· ' + i).join('<br/>'),
    `冲销完成（${impact.reversalNo} · ${impact.period}）`, { dangerouslyUseHTMLString: true })
  loadDists(); loadCashflow(); loadGap()
}
const detailVisible = ref(false)
const detail = ref<DistributionDetail | null>(null)
async function openDetail(id: number) { detail.value = await fetchDistributionDetail(id); detailVisible.value = true }

onMounted(() => { loadCashflow(); loadGap(); loadDists() })
</script>

<template>
  <div class="cf-page">
    <div class="page-bar">
      <span class="sub-hint">统一真相源：真实银行余额 + 应收未收租金（扣部分已收） − 采购合同 40/30/30 月结应付 − 勾选的运营费</span>
      <div class="bar-actions">
        <el-button v-if="canManage" size="small" type="primary" plain @click="openBalanceDlg">🏦 校准银行余额</el-button>
        <el-button size="small" :loading="exporting" @click="onExport">⬇ 导出 Excel</el-button>
      </div>
    </div>

    <!-- ============ 顶部 4 张实战资金核心卡片 ============ -->
    <el-row :gutter="12" v-if="cf" style="margin-bottom: 12px">
      <el-col :span="6">
        <el-card shadow="never" class="kpi">
          <div class="kpi-t">当前银行可用余额</div>
          <div class="kpi-v">{{ money(cf.openingCashBalance) }}</div>
          <div class="kpi-sub">应收总额 {{ money(cf.receivable.total) }} · 应付总额 {{ money(cf.payable.total) }}</div>
        </el-card>
      </el-col>
      <el-col :span="6">
        <el-card shadow="never" class="kpi">
          <div class="kpi-t">未来 30 天（含逾期）收 / 付</div>
          <div class="kpi-v">
            <span class="pos">+{{ money(cf.upcoming30dInflow) }}</span> /
            <span class="neg">-{{ money(cf.upcoming30dOutflow) }}</span>
          </div>
          <div class="kpi-sub">共 {{ cf.upcomingItems?.length || 0 }} 笔到期收付待处理</div>
        </el-card>
      </el-col>
      <el-col :span="6">
        <el-card shadow="never" class="kpi" :class="{ 'kpi-danger': (cf.minForecastBalance || 0) < 0 }">
          <div class="kpi-t">未来 {{ cfMonths }} 月最低预计余额</div>
          <div class="kpi-v" :class="{ neg: (cf.minForecastBalance || 0) < 0 }">
            {{ money(cf.minForecastBalance) }}
          </div>
          <div class="kpi-sub">
            {{ cf.minForecastMonth ? `最低点出现在 ${cf.minForecastMonth}` : '暂无波动' }}
            {{ (cf.minForecastBalance || 0) < 0 ? ' · ⚠️ 存在资金缺口' : ' · ✅ 水位安全' }}
          </div>
        </el-card>
      </el-col>
      <el-col :span="6">
        <el-card shadow="never" class="kpi">
          <div class="kpi-t">采购本金回本进度</div>
          <div class="kpi-v">{{ (cf.principalRecoveryPct || 0).toFixed(1) }}%</div>
          <div class="kpi-sub">已回租金 {{ money(cf.totalRentCollected) }} / 采购本金 {{ money(cf.totalPurchasePrincipal) }}</div>
        </el-card>
      </el-col>
    </el-row>

    <!-- ============ 未来 30 天（含逾期）出纳逐笔排款表 ============ -->
    <el-card shadow="never" class="sec-card" v-if="cf">
      <div class="sec-head">
        <b>📅 未来 30 天（含已逾期）逐笔收付排款表</b>
        <span class="muted">按到期日排序，清晰列出每一笔应收客户租金与应付供应商月结货款</span>
      </div>
      <el-table :data="cf.upcomingItems || []" size="small" border stripe max-height="260" v-if="cf.upcomingItems?.length">
        <el-table-column label="方向" width="85" align="center">
          <template #default="{ row }">
            <el-tag size="small" :type="row.direction === 'IN' ? 'success' : 'danger'" effect="plain">
              {{ row.direction === 'IN' ? '收租 IN' : '付款 OUT' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="dueDate" label="到期日" width="110" />
        <el-table-column label="倒计时" width="95">
          <template #default="{ row }">
            <el-tag v-if="row.overdue" size="small" type="danger">逾期 {{ -row.daysToDue }} 天</el-tag>
            <span v-else class="muted">剩 {{ row.daysToDue }} 天</span>
          </template>
        </el-table-column>
        <el-table-column prop="counterparty" label="客户 / 供应商" min-width="180" show-overflow-tooltip />
        <el-table-column prop="docNo" label="合同号" width="175" show-overflow-tooltip />
        <el-table-column prop="stage" label="期次 / 月结节点" width="130" />
        <el-table-column label="金额" width="125" align="right">
          <template #default="{ row }">
            <b :class="row.direction === 'IN' ? 'pos' : 'neg'">
              {{ row.direction === 'IN' ? '+' : '-' }}{{ money(row.amount) }}
            </b>
          </template>
        </el-table-column>
      </el-table>
      <el-empty v-else description="未来 30 天内暂无待收付项" :image-size="44" />
    </el-card>

    <!-- ============ 未来 N 月真实银行余额水位预测曲线 ============ -->
    <el-card shadow="never" class="forecast" v-if="cf">
      <div class="sec-head">
        <b>📈 未来 {{ cfMonths }} 个月银行余额水位预测（流入绿 / 流出橙 / 底部为月末预计银行余额）</b>
        <div class="bar-actions">
          <el-input-number v-model="cfMonths" :min="6" :max="24" size="small" style="width: 100px" @change="loadCashflow" />
          <span class="muted">个月</span>
        </div>
      </div>
      <div class="bars">
        <div v-for="f in cf.forecast" :key="f.period" class="bar-col">
          <div class="bar-wrap">
            <div class="bar in" :style="{ height: (f.inflow / maxFlow * 64) + 'px' }" :title="'预计流入 ' + money(f.inflow)"></div>
            <div class="bar out" :style="{ height: (f.outflow / maxFlow * 64) + 'px' }" :title="'预计流出 ' + money(f.outflow)"></div>
          </div>
          <div class="bar-cum" :class="{ neg: (f.endingBalance ?? f.cumulative) < 0 }">
            {{ money(f.endingBalance ?? f.cumulative) }}
          </div>
          <div class="bar-x">{{ f.period.slice(2) }}</div>
        </div>
      </div>
    </el-card>

    <!-- ============ 采购月结账期兑付缺口预警 ============ -->
    <el-card shadow="never" class="gap-bar" v-if="gap" :class="{ red: gap.hasRedAlert }">
      <div class="gap-head">
        <span class="gap-title">{{ gap.hasRedAlert ? '🔴' : '🟢' }} 供应商账期兑付缺口预警（含 40/30/30 月结节点）</span>
        <el-tag :type="gap.hasRedAlert ? 'danger' : 'success'" size="small" effect="dark">
          {{ gap.hasRedAlert ? `${gap.redCount} 笔存在缺口` : '兑付安全' }}
        </el-tag>
        <span class="gap-note">可用缓冲资金（银行余额+可动留存）<b>{{ money(gap.usableReserve) }}</b></span>
        <el-input-number v-model="tMinus" :min="1" :max="90" size="small" style="width:105px" @change="loadGap" />
        <span class="gap-note">T-N 天</span>
      </div>
      <el-table :data="gap.items" size="small" border v-if="gap.items.length">
        <el-table-column label="预警" width="55" align="center"><template #default="{ row }">
          <span v-if="row.red">🔴</span><span v-else class="muted">🟢</span>
        </template></el-table-column>
        <el-table-column prop="counterparty" label="供应商" min-width="150" show-overflow-tooltip />
        <el-table-column prop="contractNo" label="采购合同号" width="160" show-overflow-tooltip />
        <el-table-column prop="stage" label="付款节点" width="110" />
        <el-table-column prop="dueDate" label="到期日" width="105" />
        <el-table-column label="本笔应付" width="105" align="right"><template #default="{ row }">{{ money(row.payableAmount) }}</template></el-table-column>
        <el-table-column label="届时预计余额" width="115" align="right"><template #default="{ row }">
          <b :class="{ neg: row.projectedCash < 0 }">{{ money(row.projectedCash) }}</b>
        </template></el-table-column>
        <el-table-column label="缺口与应对建议" min-width="220"><template #default="{ row }">
          <div v-if="row.red" class="gap-red">
            <div>缺口 <b class="neg">{{ money(row.gap) }}</b></div>
            <div class="fs">建议：{{ (row.fundingSources || []).join(' / ') }}</div>
          </div>
          <span v-else class="muted">资金充足</span>
        </template></el-table-column>
      </el-table>
      <el-empty v-else description="当前暂无未付采购应付节点" :image-size="44" />
    </el-card>

    <!-- ============ 结账分红测算 ============ -->
    <el-card shadow="never" class="sec-card">
      <div class="sec-head">
        <b>💰 月度结账分红测算（已扣经营账运营费与关联分摊 · 留存安全垫校验）</b>
        <el-tag v-if="cf && (cf.relatedPartyPayable || 0) > 0" type="warning" size="small" effect="plain">
          当前关联公司分摊挂账余额（2241）：{{ money(cf.relatedPartyPayable) }}（分红时可优先抵扣）
        </el-tag>
      </div>
      <div class="run-bar" v-if="canManage">
        <el-input v-model="runForm.period" placeholder="分配期 YYYY-MM" size="small" style="width:130px" />
        <el-input-number v-model="runForm.profitBefore" :controls="false" placeholder="提取前净利(留空自动取经营账)" size="small" style="width:215px" />
        <el-input-number v-model="runForm.returnRate" :controls="false" :precision="4" :step="0.01" placeholder="回报率(留空自动算)" size="small" style="width:165px" />
        <el-checkbox v-model="runForm.force" size="small">覆盖重算（冲销同期旧单）</el-checkbox>
        <el-button type="primary" size="small" @click="doRun">运行结账分红测算</el-button>
      </div>
      <el-table :data="dists" size="small" border>
        <el-table-column prop="distributionNo" label="分配单号" width="150" />
        <el-table-column prop="period" label="账期" width="80" />
        <el-table-column label="提取前净利" width="110" align="right"><template #default="{ row }">{{ money(row.profitBefore) }}</template></el-table-column>
        <el-table-column label="回报率" width="80" align="right"><template #default="{ row }">{{ pct(row.returnRate) }}</template></el-table-column>
        <el-table-column label="GP管理费" width="130" align="right"><template #default="{ row }">{{ money(row.mgmtFee) }}<span class="muted">({{ pct(row.mgmtFeeRate) }})</span></template></el-table-column>
        <el-table-column label="可分配" width="100" align="right"><template #default="{ row }">{{ money(row.distributable) }}</template></el-table-column>
        <el-table-column label="现金 / 滚存" width="155" align="right"><template #default="{ row }">{{ money(row.cash50) }} / {{ money(row.roll50) }}</template></el-table-column>
        <el-table-column label="分配后留存" width="135" align="right"><template #default="{ row }">
          {{ money(row.reserveAfter) }}
          <el-tag :type="row.reserveSufficient ? 'success' : 'danger'" size="small" effect="plain">{{ row.reserveSufficient ? '达标' : '不足' }}</el-tag>
        </template></el-table-column>
        <el-table-column label="状态" width="80"><template #default="{ row }">
          <el-tag :type="row.status === 'active' ? 'success' : 'info'" size="small">{{ row.status === 'active' ? '生效' : '已冲销' }}</el-tag>
        </template></el-table-column>
        <el-table-column label="操作" width="120" fixed="right"><template #default="{ row }">
          <el-button link type="primary" size="small" @click="openDetail(row.id)">详情</el-button>
          <el-button v-if="canManage && row.status === 'active' && !row.isReversal" link type="warning" size="small" @click="doReverse(row)">冲销</el-button>
        </template></el-table-column>
      </el-table>
    </el-card>

    <!-- 校准银行余额弹窗 -->
    <el-dialog v-model="balDlg" title="校准当前对公银行可用余额" width="440px">
      <el-form label-width="110px" size="small">
        <el-form-item label="银行可用余额" required>
          <el-input-number v-model="balForm.balance" :min="0" :precision="2" :controls="false" style="width: 100%" />
        </el-form-item>
        <el-form-item label="说明">
          <el-input v-model="balForm.remark" placeholder="如：截至今日对公网银余额核对" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="balDlg = false">取消</el-button>
        <el-button type="primary" :loading="balSaving" @click="submitBalance">保存校准</el-button>
      </template>
    </el-dialog>

    <!-- 分配详情弹窗 -->
    <el-dialog v-model="detailVisible" title="结账分红测算详情" width="760px">
      <template v-if="detail">
        <el-descriptions :column="3" border size="small">
          <el-descriptions-item label="分配单号">{{ detail.distribution.distributionNo }}</el-descriptions-item>
          <el-descriptions-item label="账期">{{ detail.distribution.period }}</el-descriptions-item>
          <el-descriptions-item label="分配日">{{ detail.distribution.bizDate }}</el-descriptions-item>
          <el-descriptions-item label="提取前净利">{{ money(detail.distribution.profitBefore) }}</el-descriptions-item>
          <el-descriptions-item label="回报率">{{ pct(detail.distribution.returnRate) }}</el-descriptions-item>
          <el-descriptions-item label="GP管理费">{{ money(detail.distribution.mgmtFee) }}({{ pct(detail.distribution.mgmtFeeRate) }})</el-descriptions-item>
          <el-descriptions-item label="可分配利润">{{ money(detail.distribution.distributable) }}</el-descriptions-item>
          <el-descriptions-item label="50%现金 / 50%滚存">{{ money(detail.distribution.cash50) }} / {{ money(detail.distribution.roll50) }}</el-descriptions-item>
          <el-descriptions-item label="分配后留存">{{ money(detail.distribution.reserveAfter) }}</el-descriptions-item>
        </el-descriptions>
        <div class="sub-title" style="margin-top: 12px">出资方分配明细</div>
        <el-table :data="detail.shares" size="small" border>
          <el-table-column prop="name" label="出资方" />
          <el-table-column label="角色" width="70"><template #default="{ row }">
            <el-tag :type="roleTag[row.role]" size="small">{{ row.role }}</el-tag>
          </template></el-table-column>
          <el-table-column label="占比" width="80" align="right"><template #default="{ row }">{{ pct(row.ratio) }}</template></el-table-column>
          <el-table-column label="现金份额" align="right"><template #default="{ row }">{{ money(row.cashShare) }}</template></el-table-column>
          <el-table-column label="滚存份额" align="right"><template #default="{ row }">{{ money(row.rollShare) }}</template></el-table-column>
          <el-table-column label="管理费" align="right"><template #default="{ row }">{{ money(row.mgmtFee) }}</template></el-table-column>
          <el-table-column label="本期收益" align="right"><template #default="{ row }"><b>{{ money(row.totalGain) }}</b></template></el-table-column>
        </el-table>
        <div class="sub-title" style="margin-top: 12px">计算步骤</div>
        <ul class="steps">
          <li v-for="(s, idx) in detail.steps" :key="idx">{{ s }}</li>
        </ul>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.cf-page { padding: 4px; }
.page-bar { display: flex; justify-content: space-between; align-items: center; gap: 10px; margin-bottom: 10px; flex-wrap: wrap; }
.sub-hint { font-size: 12px; color: #6b7280; }
.bar-actions { display: flex; align-items: center; gap: 8px; }
.sec-card { margin-bottom: 12px; }
.sec-head { display: flex; justify-content: space-between; align-items: center; flex-wrap: wrap; gap: 8px; margin-bottom: 10px; }
.kpi :deep(.el-card__body) { padding: 12px 14px; }
.kpi-danger { border-color: #f87171; background: #fef2f2; }
.kpi-t { font-size: 12px; color: #6b7280; }
.kpi-v { font-size: 20px; font-weight: 700; margin: 4px 0; color: #111827; }
.kpi-sub { font-size: 11.5px; color: #6b7280; }
.pos { color: #16a34a; }
.neg { color: #dc2626; }
.muted { color: #9ca3af; font-size: 12px; }
.forecast { margin-bottom: 12px; }
.bars { display: flex; align-items: flex-end; gap: 6px; overflow-x: auto; padding-top: 8px; }
.bar-col { flex: 1; min-width: 58px; text-align: center; }
.bar-wrap { display: flex; justify-content: center; align-items: flex-end; gap: 3px; height: 70px; }
.bar { width: 12px; border-radius: 3px 3px 0 0; min-height: 2px; }
.bar.in { background: #22c55e; }
.bar.out { background: #f59e0b; }
.bar-cum { font-size: 11px; margin-top: 4px; font-weight: 600; color: #374151; }
.bar-x { font-size: 11px; color: #9ca3af; }
.gap-bar { margin-bottom: 12px; }
.gap-bar.red { border-color: #f87171; background: #fffbfb; }
.gap-head { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; margin-bottom: 10px; }
.gap-title { font-weight: 700; font-size: 14px; }
.gap-note { font-size: 12px; color: #6b7280; }
.gap-red { font-size: 12px; }
.fs { color: #6b7280; margin-top: 2px; }
.run-bar { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; margin-bottom: 10px; }
.sub-title { font-weight: 600; font-size: 13px; margin-bottom: 6px; }
.steps { margin: 4px 0 0; padding-left: 18px; font-size: 12px; color: #4b5563; line-height: 1.7; }
</style>
