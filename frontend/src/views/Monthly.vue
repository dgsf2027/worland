<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  fetchMonthlyPackage, fetchMonthlyAnalysis, fetchMonthlyCalendar,
  generateMonthlyReport, fetchLlmCall, downloadMonthly,
  type MonthlyPackage, type AnalysisReport, type CalendarBoard, type LlmCallLog,
} from '@/api/monthly'
import { backfillDepreciation } from '@/api/voucher'

function money(v?: number | null) {
  if (v === null || v === undefined) return '—'
  const a = Math.abs(v)
  return a >= 10000
    ? (v / 10000).toFixed(2) + '万'
    : '¥' + Number(v).toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
}

const period = ref<string | undefined>(undefined)
const periods = ref<string[]>([])
const pkg = ref<MonthlyPackage | null>(null)
const report = ref<AnalysisReport | null>(null)
const calendar = ref<CalendarBoard | null>(null)
const activeTab = ref('profit')
const loading = ref(false)

const calStateType: Record<string, string> = { AUTO_DONE: 'success', PENDING_MANUAL: 'warning' }

async function loadAll() {
  loading.value = true
  try {
    pkg.value = await fetchMonthlyPackage(period.value)
    periods.value = pkg.value.periods
    period.value = pkg.value.period
    calendar.value = await fetchMonthlyCalendar(period.value)
    report.value = await fetchMonthlyAnalysis(period.value)
  } finally {
    loading.value = false
  }
}

async function onPeriodChange() { await loadAll() }
async function regenerate() {
  report.value = await fetchMonthlyAnalysis(period.value, true)
  ElMessage.success('已重新起草月度经营综述')
}
async function persist() {
  const r = await generateMonthlyReport(period.value)
  ElMessage.success('月度报表快照已落库 #' + r.id)
  calendar.value = await fetchMonthlyCalendar(period.value)
}

const canFinance = ['财务', '老板'].includes(localStorage.getItem('rent_user_role') || '')
const deprBackfilling = ref(false)
async function doBackfillDepr() {
  const target = period.value || undefined
  await ElMessageBox.confirm(
    `一键扫描并补提截至 ${target || '本月'} 的所有历史漏提资产折旧（仅记经营账 ops，已计提月份自动跳过）？`,
    '一键补提历史折旧',
    { type: 'warning', confirmButtonText: '确认补提' },
  )
  deprBackfilling.value = true
  try {
    const r = await backfillDepreciation(target)
    if (r.totalLinesGenerated === 0) {
      ElMessage.info(`截至 ${r.upToPeriod} 所有在役资产折旧均已计提完毕，无需补提`)
    } else {
      ElMessage.success(`已补提 ${r.totalLinesGenerated} 期折旧，合计 ${money(r.totalDepr)}（凭证 ${r.totalVouchersPosted} 张）`)
      await loadAll()
    }
  } finally {
    deprBackfilling.value = false
  }
}

const llmDialog = ref(false)
const llm = ref<LlmCallLog | null>(null)
async function openLlm() {
  if (!report.value?.llmCallId) return
  llm.value = await fetchLlmCall(report.value.llmCallId)
  llmDialog.value = true
}

onMounted(loadAll)
</script>

<template>
  <div v-loading="loading" class="monthly">
    <!-- 顶部账期与导出 -->
    <el-card shadow="never" class="bar">
      <div class="bar-inner">
        <div>
          <span class="lbl">账期</span>
          <el-select v-model="period" style="width: 140px" @change="onPeriodChange">
            <el-option v-for="p in periods" :key="p" :label="p" :value="p" />
          </el-select>
          <el-tag v-if="pkg?.locked" type="info" style="margin-left: 8px">经营账已锁账</el-tag>
        </div>
        <div class="actions">
          <el-button v-if="canFinance" size="small" type="warning" plain :loading="deprBackfilling" @click="doBackfillDepr">⚙️ 一键补提历史折旧</el-button>
          <el-button size="small" @click="persist">归档本月快照</el-button>
          <el-button size="small" type="success" @click="downloadMonthly(period, 'xlsx')">⬇ 导出月报 Excel</el-button>
          <el-button size="small" type="primary" @click="downloadMonthly(period, 'docx')">⬇ 导出经营分析 Word</el-button>
        </div>
      </div>
    </el-card>

    <!-- 三主表 + 三附表 -->
    <el-card shadow="never" class="sec">
      <template #header>
        <b>月度经营与财务报表（三主表：利润表 / 资金收支 / 家底表 · 三附表：客户应收账龄 / 供应商应付 / 分配表）</b>
      </template>
      <el-tabs v-model="activeTab">
        <!-- 主表 1：月度经营利润表（三层结构 + 项目月度贡献） -->
        <el-tab-pane label="① 月度经营利润表" name="profit">
          <el-alert
            v-if="pkg?.profit.bookTaxDiff && pkg.profit.bookTaxDiff > 0"
            type="warning"
            :closable="false"
            style="margin-bottom: 10px"
            :title="`本期税会差异：${money(pkg.profit.bookTaxDiff)}（老板关联公司无票分摊费用，已扣减经营净利润但与税务报税账 tax 严格隔离）`"
          />
          <el-table :data="pkg?.profit.rows || []" size="small" border>
            <el-table-column label="利润表项目" min-width="220">
              <template #default="{ row }">
                <b v-if="row.subtotal">{{ row.label }}</b><span v-else>{{ row.label }}</span>
              </template>
            </el-table-column>
            <el-table-column label="本期金额" width="160" align="right">
              <template #default="{ row }">
                <b v-if="row.subtotal" :class="{ neg: row.amount < 0, pos: row.amount > 0 }">{{ money(row.amount) }}</b>
                <span v-else :class="{ neg: row.amount < 0 }">{{ money(row.amount) }}</span>
              </template>
            </el-table-column>
            <el-table-column prop="note" label="口径说明" min-width="280" />
          </el-table>

          <div class="sub-sec" v-if="pkg?.profit.projectContributions?.length">
            <div class="sub-title">🎯 单项目月度盈利贡献拆解（{{ period }}）</div>
            <el-table :data="pkg.profit.projectContributions" size="small" border stripe>
              <el-table-column prop="projectNo" label="项目编号" width="185" />
              <el-table-column prop="projectName" label="项目名称" min-width="180" show-overflow-tooltip />
              <el-table-column prop="customerName" label="承租客户" min-width="170" show-overflow-tooltip />
              <el-table-column label="本期实收租金" width="125" align="right"><template #default="{ row }">{{ money(row.periodRent) }}</template></el-table-column>
              <el-table-column label="本期折旧" width="110" align="right"><template #default="{ row }">{{ money(row.periodDepr) }}</template></el-table-column>
              <el-table-column label="项目月毛利" width="120" align="right"><template #default="{ row }"><b>{{ money(row.grossProfit) }}</b></template></el-table-column>
              <el-table-column label="毛利率" width="90" align="right"><template #default="{ row }">{{ row.grossMarginPct }}%</template></el-table-column>
            </el-table>
          </div>
        </el-tab-pane>

        <!-- 主表 2：真实资金收支明细表 -->
        <el-tab-pane label="② 真实资金收支表" name="cashflow">
          <div class="kpis" v-if="pkg">
            <div class="kpi"><span>当前银行可用余额</span><b>{{ money(pkg.cashflow.currentBankBalance) }}</b></div>
            <div class="kpi"><span>本月资金流入 ({{ pkg.cashflow.inCount }}笔)</span><b class="pos">+{{ money(pkg.cashflow.inflow) }}</b></div>
            <div class="kpi"><span>本月资金流出 ({{ pkg.cashflow.outCount }}笔)</span><b class="neg">-{{ money(pkg.cashflow.outflow) }}</b></div>
            <div class="kpi"><span>本月净现金流</span><b :class="pkg.cashflow.net >= 0 ? 'pos' : 'neg'">{{ money(pkg.cashflow.net) }}</b></div>
          </div>
          <el-table :data="pkg?.cashflow.lines || []" size="small" border stripe v-if="pkg?.cashflow.lines?.length">
            <el-table-column prop="bizDate" label="日期" width="110" />
            <el-table-column label="方向" width="80" align="center">
              <template #default="{ row }">
                <el-tag size="small" :type="row.direction === 'IN' ? 'success' : 'danger'" effect="plain">
                  {{ row.direction === 'IN' ? '收入' : '支出' }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="voucherNo" label="凭证号" width="210" show-overflow-tooltip />
            <el-table-column prop="summary" label="摘要（含租金实收/货架采购付款/实付费用）" min-width="260" show-overflow-tooltip />
            <el-table-column label="金额" width="125" align="right">
              <template #default="{ row }">
                <b :class="row.direction === 'IN' ? 'pos' : 'neg'">{{ row.direction === 'IN' ? '+' : '-' }}{{ money(row.amount) }}</b>
              </template>
            </el-table-column>
          </el-table>
          <el-empty v-else description="本期暂无银行存款收支记录" :image-size="48" />
        </el-tab-pane>

        <!-- 主表 3：期末简易资产负债表（家底表） -->
        <el-tab-pane label="③ 期末家底表（资产负债）" name="balance">
          <el-row :gutter="14" v-if="pkg?.balanceSheet">
            <el-col :span="12">
              <el-card shadow="never" class="bs-card">
                <template #header><b>资产侧（公司家底）· 合计 {{ money(pkg.balanceSheet.totalAssets) }}</b></template>
                <div class="bs-row"><span>1. 当前银行可用存款</span><b>{{ money(pkg.balanceSheet.bankBalance) }}</b></div>
                <div class="bs-row"><span>2. 应收未收租金总额</span><b>{{ money(pkg.balanceSheet.receivableTotal) }}</b></div>
                <div class="bs-row"><span>3. 租赁设备账面净值（{{ pkg.asset.total }} 套/台，在租 {{ pkg.asset.rentedCount }}）</span><b>{{ money(pkg.balanceSheet.assetBookValue) }}</b></div>
                <div class="bs-row total"><span>资产总计</span><b>{{ money(pkg.balanceSheet.totalAssets) }}</b></div>
              </el-card>
            </el-col>
            <el-col :span="12">
              <el-card shadow="never" class="bs-card">
                <template #header><b>负债与权益侧 · 合计 {{ money(pkg.balanceSheet.totalLiabilitiesAndEquity) }}</b></template>
                <div class="bs-row"><span>1. 供应商货架应付（含 40/30/30 月结）</span><b class="neg">{{ money(pkg.balanceSheet.supplierPayableTotal) }}</b></div>
                <div class="bs-row"><span>2. 关联公司分摊往来挂账（2241）</span><b class="warn">{{ money(pkg.balanceSheet.relatedPartyPayable) }}</b></div>
                <div class="bs-row"><span>3. 股东实缴出资</span><b>{{ money(pkg.balanceSheet.paidInCapital) }}</b></div>
                <div class="bs-row"><span>4. 累计留存与未分配权益（含未来租金现值差）</span><b>{{ money(pkg.balanceSheet.retainedEquity) }}</b></div>
                <div class="bs-row total"><span>负债与所有者权益总计</span><b>{{ money(pkg.balanceSheet.totalLiabilitiesAndEquity) }}</b></div>
              </el-card>
            </el-col>
          </el-row>
        </el-tab-pane>

        <!-- 附表 1：客户应收与账龄台账 -->
        <el-tab-pane label="④ 客户应收与账龄" name="rentLedger">
          <div class="kpis" v-if="pkg">
            <div class="kpi"><span>本期应收</span><b>{{ money(pkg.rentLedger.totalReceivable) }}</b></div>
            <div class="kpi"><span>本期已收</span><b class="pos">{{ money(pkg.rentLedger.totalReceived) }}</b></div>
            <div class="kpi"><span>本期未收</span><b class="neg">{{ money(pkg.rentLedger.totalOutstanding) }}</b></div>
            <div class="kpi"><span>回款率</span><b>{{ pkg.rentLedger.collectionRate }}%</b></div>
            <div class="kpi"><span>正常未到期</span><b>{{ money(pkg.rentLedger.agingNormal) }}</b></div>
            <div class="kpi"><span>逾期 1-7天 / 8-15天 / 15天+</span><b class="neg">{{ money(pkg.rentLedger.aging1to7) }} / {{ money(pkg.rentLedger.aging8to15) }} / {{ money(pkg.rentLedger.agingOver15) }}</b></div>
          </div>
          <el-table :data="pkg?.rentLedger.rows || []" size="small" border stripe>
            <el-table-column prop="customerName" label="承租客户" min-width="180" show-overflow-tooltip />
            <el-table-column prop="contractNo" label="租赁合同号" width="185" show-overflow-tooltip />
            <el-table-column prop="billNo" label="收租单号" width="190" show-overflow-tooltip />
            <el-table-column prop="periodNo" label="期次" width="58" align="center" />
            <el-table-column prop="dueDate" label="到期日" width="105" />
            <el-table-column label="应收" width="105" align="right"><template #default="{ row }">{{ money(row.amount) }}</template></el-table-column>
            <el-table-column label="已收" width="105" align="right"><template #default="{ row }">{{ money(row.receivedAmount) }}</template></el-table-column>
            <el-table-column prop="status" label="状态" width="85" />
            <el-table-column label="账龄" width="90">
              <template #default="{ row }">
                <el-tag v-if="row.overdue" type="danger" size="small">逾 {{ row.overdueDays }} 天</el-tag>
                <span v-else class="muted">正常</span>
              </template>
            </el-table-column>
          </el-table>
        </el-tab-pane>

        <!-- 附表 2：供应商应付、缺票与关联往来 -->
        <el-tab-pane label="⑤ 供应商应付与关联往来" name="due">
          <div class="kpis" v-if="pkg">
            <div class="kpi"><span>客户应收未收总额</span><b>{{ money(pkg.dueSheet.receivableTotal) }}</b></div>
            <div class="kpi"><span>供应商货架应付总额</span><b class="neg">{{ money(pkg.dueSheet.payableTotal) }}</b></div>
            <div class="kpi"><span>已付未收 13% 进项票风险</span><b :class="(pkg.dueSheet.paidWithoutInvoiceTotal || 0) > 0 ? 'warn' : 'pos'">{{ money(pkg.dueSheet.paidWithoutInvoiceTotal) }}</b></div>
            <div class="kpi"><span>老板关联分摊挂账(2241)</span><b class="warn">{{ money(pkg.dueSheet.relatedPartyPayableTotal) }}</b></div>
          </div>
          <el-table :data="pkg?.dueSheet.payables || []" size="small" border stripe>
            <el-table-column prop="supplierName" label="上游供应商" min-width="175" show-overflow-tooltip />
            <el-table-column prop="contractNo" label="采购合同号" width="175" show-overflow-tooltip />
            <el-table-column prop="stage" label="月结付款节点" width="130" />
            <el-table-column prop="dueDate" label="到期日" width="110" />
            <el-table-column label="未付金额" width="125" align="right"><template #default="{ row }"><b>{{ money(row.amount) }}</b></template></el-table-column>
            <el-table-column label="状态" width="85">
              <template #default="{ row }">
                <el-tag v-if="row.overdue" type="danger" size="small">已逾期</el-tag>
                <el-tag v-else type="warning" size="small" effect="plain">待付</el-tag>
              </template>
            </el-table-column>
          </el-table>
        </el-tab-pane>

        <!-- 附表 3：GP/LP 分配表 -->
        <el-tab-pane label="⑥ GP/LP 分配表 🔒" name="distribution">
          <el-alert v-if="pkg && !pkg.distributionVisible" :title="pkg.distributionMaskNote" type="info" :closable="false" />
          <template v-else-if="pkg?.distribution?.present">
            <div class="kpis">
              <div class="kpi"><span>可分配</span><b>{{ money(pkg.distribution.distributable) }}</b></div>
              <div class="kpi"><span>GP管理费</span><b>{{ money(pkg.distribution.mgmtFee) }}</b></div>
              <div class="kpi"><span>现金 50%</span><b>{{ money(pkg.distribution.cash50) }}</b></div>
              <div class="kpi"><span>滚存 50%</span><b>{{ money(pkg.distribution.roll50) }}</b></div>
            </div>
            <el-tag size="small" style="margin-bottom: 8px">{{ pkg.distribution.scopeNote }}</el-tag>
            <el-table :data="pkg.distribution.shares" size="small" border>
              <el-table-column prop="name" label="出资人" />
              <el-table-column prop="role" label="角色" width="70" />
              <el-table-column label="现金份额" align="right"><template #default="{ row }">{{ money(row.cashShare) }}</template></el-table-column>
              <el-table-column label="滚存份额" align="right"><template #default="{ row }">{{ money(row.rollShare) }}</template></el-table-column>
              <el-table-column label="管理费" align="right"><template #default="{ row }">{{ money(row.mgmtFee) }}</template></el-table-column>
              <el-table-column label="本期收益" align="right"><template #default="{ row }"><b>{{ money(row.totalGain) }}</b></template></el-table-column>
            </el-table>
          </template>
          <el-empty v-else description="本期暂无生效分配单" />
        </el-tab-pane>
      </el-tabs>
    </el-card>

    <!-- 财务月度日历与经营分析报告折叠收纳，不挤占主表 -->
    <el-collapse>
      <el-collapse-item title="📅 财务月度工作日历与七节经营分析报告（点击展开）" name="extra">
        <div class="calendar" style="margin-bottom: 12px" v-if="calendar?.days?.length">
          <div v-for="d in calendar.days" :key="d.day" class="cal-day">
            <div class="cal-head">
              <span class="cal-num">{{ d.day }} 日</span>
              <el-tag size="small" :type="calStateType[d.state] || 'info'">
                {{ d.state === 'AUTO_DONE' ? '自动完成' : '待人工' }}
              </el-tag>
            </div>
            <div class="cal-fin">{{ d.financeAction }}</div>
            <div class="cal-auto">系统:{{ d.systemAuto }}</div>
            <div class="cal-note">{{ d.note }}</div>
          </div>
        </div>
        <div v-if="report">
          <div class="bar-inner" style="margin-bottom: 8px">
            <b>《月度经营分析报告》七节</b>
            <div class="actions">
              <el-button size="small" @click="regenerate">重新起草综述</el-button>
              <el-button v-if="report.llmCallId" size="small" link type="primary" @click="openLlm">查看 AI 溯源</el-button>
            </div>
          </div>
          <div v-for="s in report.sections" :key="s.key" class="ana-sec">
            <div class="ana-title">{{ s.title }}</div>
            <div class="ana-text">{{ s.narrative }}</div>
          </div>
        </div>
      </el-collapse-item>
    </el-collapse>

    <el-dialog v-model="llmDialog" title="AI 调用透明溯源" width="640px">
      <pre v-if="llm" class="pre">{{ JSON.stringify(llm, null, 2) }}</pre>
    </el-dialog>
  </div>
</template>

<style scoped>
.monthly { padding: 4px; }
.bar, .sec { margin-bottom: 12px; }
.bar-inner { display: flex; justify-content: space-between; align-items: center; flex-wrap: wrap; gap: 10px; }
.lbl { font-size: 13px; color: #666; margin-right: 8px; }
.actions { display: flex; gap: 8px; flex-wrap: wrap; }
.kpis { display: flex; flex-wrap: wrap; gap: 10px; margin-bottom: 12px; }
.kpi { flex: 1; min-width: 155px; background: #f9fafb; border: 1px solid #e5e7eb; border-radius: 6px; padding: 10px 12px; display: flex; flex-direction: column; gap: 4px; }
.kpi span { font-size: 12px; color: #6b7280; }
.kpi b { font-size: 16px; color: #111827; }
.sub-sec { margin-top: 16px; }
.sub-title { font-weight: 700; font-size: 13.5px; margin-bottom: 8px; }
.bs-card { height: 100%; }
.bs-row { display: flex; justify-content: space-between; padding: 8px 0; border-bottom: 1px dashed #e5e7eb; font-size: 13px; }
.bs-row.total { border-bottom: none; border-top: 2px solid #d1d5db; margin-top: 6px; padding-top: 10px; font-weight: 700; font-size: 14px; }
.pos { color: #16a34a; }
.warn { color: #d97706; }
.neg { color: #dc2626; }
.muted { color: #9ca3af; font-size: 12px; }
.calendar { display: grid; grid-template-columns: repeat(auto-fit, minmax(170px, 1fr)); gap: 10px; }
.cal-day { border: 1px solid #e5e7eb; border-radius: 6px; padding: 10px; font-size: 12px; }
.cal-head { display: flex; justify-content: space-between; margin-bottom: 6px; font-weight: 600; }
.cal-fin { font-weight: 600; margin-bottom: 3px; }
.cal-auto, .cal-note { color: #6b7280; font-size: 11.5px; }
.ana-sec { margin-bottom: 10px; padding: 8px 10px; background: #f9fafb; border-radius: 6px; }
.ana-title { font-weight: 600; font-size: 13px; margin-bottom: 4px; }
.ana-text { font-size: 12.5px; color: #374151; line-height: 1.65; white-space: pre-wrap; }
.pre { max-height: 420px; overflow: auto; font-size: 12px; background: #f8fafc; padding: 10px; }
</style>
