<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  batchCreateMonthExpenses,
  batchDeleteExpenses,
  confirmExpense,
  createRelatedSettlement,
  dedupeExpenses,
  deleteExpenseDraft,
  fetchAnnualExpenseMatrix,
  fetchExpenses,
  fetchExpenseSummary,
  fetchExpenseTemplates,
  fetchRelatedSettlements,
  generateMonthlyExpenseDrafts,
  saveExpense,
  saveExpenseTemplate,
  spreadExpensesAcrossMonths,
  voidExpense,
  type AnnualMatrixResp,
  type ExpenseSummary,
  type ExpenseTemplate,
  type MonthCell,
  type OperatingExpense,
  type RelatedSettlement,
} from '@/api/expense'
import { sessionRole } from '@/utils/session'

const canManage = computed(() => ['老板', '财务'].includes(sessionRole.value || ''))
const activeTab = ref('matrix')
const loading = ref(false)
const nowYm = new Date().toISOString().slice(0, 7)
const selectedYear = ref(new Date().getFullYear())
const matrixBearMode = ref('')
const currentPeriod = ref(nowYm)
const filterCategory = ref('')
const filterBearMode = ref('')
const filterStatus = ref('')

const matrix = ref<AnnualMatrixResp | null>(null)
const expenses = ref<OperatingExpense[]>([])
const selectedExpenseIds = ref<number[]>([])
const summary = ref<ExpenseSummary | null>(null)
const settlements = ref<RelatedSettlement[]>([])
const templates = ref<ExpenseTemplate[]>([])

const CATEGORIES = ['财务代理记账费', 'IT技术咨询费', '律师费', '人员报销', '其他运营费']
const CORE_4 = ['财务代理记账费', 'IT技术咨询费', '律师费', '人员报销']
const MONTHS = [1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12]
const YEAR_OPTIONS = [new Date().getFullYear() - 1, new Date().getFullYear(), new Date().getFullYear() + 1]

const duplicateCellCount = computed(() => {
  if (!matrix.value) return 0
  let n = 0
  for (const r of matrix.value.rows) {
    for (const c of r.months) {
      if ((c.itemCount || 0) + (c.draftCount || 0) > 1) n++
    }
  }
  return n
})

function fmtMoney(v?: number | null) {
  if (v == null) return '¥0.00'
  return '¥' + Number(v).toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
}
function fmtShort(v?: number | null) {
  if (!v) return ''
  return Math.abs(v) >= 10000 ? (v / 10000).toFixed(2) + '万' : Number(v).toLocaleString('zh-CN', { maximumFractionDigits: 0 })
}
function statusTag(s: string) {
  if (s === '已结清') return 'success'
  if (s === '已入账') return 'primary'
  if (s === '草稿') return 'warning'
  return 'info'
}
function isPastOrCurrent(period: string) {
  return period <= nowYm
}

async function loadAll() {
  loading.value = true
  try {
    const [matRes, listRes, sumRes, stlRes, tplRes] = await Promise.all([
      fetchAnnualExpenseMatrix(selectedYear.value, matrixBearMode.value || undefined),
      fetchExpenses({
        period: currentPeriod.value || undefined,
        category: filterCategory.value || undefined,
        bearMode: filterBearMode.value || undefined,
        status: filterStatus.value || undefined,
      }),
      fetchExpenseSummary(currentPeriod.value || undefined),
      canManage.value ? fetchRelatedSettlements() : Promise.resolve([]),
      canManage.value ? fetchExpenseTemplates() : Promise.resolve([]),
    ])
    matrix.value = matRes
    expenses.value = listRes
    selectedExpenseIds.value = []
    summary.value = sumRes
    settlements.value = stlRes
    templates.value = tplRes
  } finally {
    loading.value = false
  }
}

// 点击矩阵格子：有数据跳分月明细（并可直接删除/编辑），空月直接打开统一录入弹窗
function onCellClick(cell: MonthCell, category?: string) {
  if (cell.postedAmount > 0 || cell.draftCount > 0) {
    currentPeriod.value = cell.period
    filterCategory.value = category || ''
    activeTab.value = 'list'
    loadAll()
  } else if (canManage.value) {
    openUnifiedEntry('single', cell.period, category)
  }
}

function handleSelectionChange(rows: OperatingExpense[]) {
  selectedExpenseIds.value = rows.map((r) => r.id)
}

// 一键去重清理（修复历史重复叠加的同月同分类记录）
const deduping = ref(false)
async function handleDedupe() {
  await ElMessageBox.confirm(
    `将扫描 ${selectedYear.value} 年所有「同月 + 同分类 + 同口径」出现重复叠加的记录，每个格子仅保留最新 1 笔，其余重复笔自动红冲凭证并删除。是否立即执行？`,
    '一键清理重复计算记录',
    { type: 'warning', confirmButtonText: '立即合并去重' },
  )
  deduping.value = true
  try {
    const res = await dedupeExpenses(selectedYear.value)
    if (res.removedCount === 0) {
      ElMessage.info(`${selectedYear.value} 年未发现重复记录`)
    } else {
      ElMessage.success(`去重完成：合并 ${res.groupsMerged} 组，清理重复 ${res.removedCount} 笔（回退重复额 ${fmtMoney(res.removedAmount)}）`)
    }
    await loadAll()
  } finally {
    deduping.value = false
  }
}

// 批量一键删除
const batchDeleting = ref(false)
async function handleBatchDelete() {
  if (!selectedExpenseIds.value.length) return
  await ElMessageBox.confirm(
    `确认删除已勾选的 ${selectedExpenseIds.value.length} 笔费用记录？已入账单据将自动红冲凭证并同步回退月报与 2241 关联往来余额。`,
    '批量删除确认',
    { type: 'warning', confirmButtonText: '确认删除' },
  )
  batchDeleting.value = true
  try {
    const n = await batchDeleteExpenses(selectedExpenseIds.value)
    ElMessage.success(`已删除 ${n} 笔记录并同步红冲凭证`)
    await loadAll()
  } finally {
    batchDeleting.value = false
  }
}

// 导出年度 1~12 月费用矩阵 CSV
function exportAnnualCsv() {
  if (!matrix.value) return
  const headers = ['费用分类', '会计科目', ...MONTHS.map((m) => `${matrix.value!.year}-${String(m).padStart(2, '0')}`), '全年合计', '其中关联分摊', '其中本司实付']
  const lines = [headers.join(',')]
  for (const r of matrix.value.rows) {
    lines.push([
      r.category,
      r.accountCode,
      ...r.months.map((c) => Number(c.postedAmount || 0).toFixed(2)),
      Number(r.yearTotal || 0).toFixed(2),
      Number(r.yearRelatedAlloc || 0).toFixed(2),
      Number(r.yearCompanyPaid || 0).toFixed(2),
    ].join(','))
  }
  lines.push([
    '月度合计',
    '',
    ...matrix.value.monthTotals.map((c) => Number(c.postedAmount || 0).toFixed(2)),
    Number(matrix.value.grandTotal || 0).toFixed(2),
    Number(matrix.value.grandRelatedAlloc || 0).toFixed(2),
    Number(matrix.value.grandCompanyPaid || 0).toFixed(2),
  ].join(','))
  const blob = new Blob(['\uFEFF' + lines.join('\n')], { type: 'text/csv;charset=utf-8;' })
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = `曜石运营与分摊费用-${matrix.value.year}年度按月汇总.csv`
  document.body.appendChild(a)
  a.click()
  a.remove()
  setTimeout(() => URL.revokeObjectURL(url), 10000)
}

// ---- ⚡ 统一「费用录入 / 按月分摊」弹窗（合并原两个按钮，默认开启自动覆盖防重） ----
const unifiedDlg = ref(false)
const unifiedSaving = ref(false)
const unifiedMode = ref<'single' | 'spread'>('single')
const unifiedForm = reactive({
  bearMode: 'RELATED_ALLOC',
  sourceParty: '老板关联公司',
  confirmNow: true,
  overwriteExisting: true,
  // 单月模式
  period: nowYm,
  items: CORE_4.map((c) => ({ category: c, amount: undefined as number | undefined, allocBasis: '' })),
  // 跨月均摊模式
  category: '律师费',
  startPeriod: `${new Date().getFullYear()}-01`,
  endPeriod: `${new Date().getFullYear()}-12`,
  totalAmount: undefined as number | undefined,
  allocBasis: '',
  remark: '',
})

const spreadPreview = computed(() => {
  if (!unifiedForm.startPeriod || !unifiedForm.endPeriod || !unifiedForm.totalAmount || unifiedForm.totalAmount <= 0) return ''
  const [sy, sm] = unifiedForm.startPeriod.split('-').map(Number)
  const [ey, em] = unifiedForm.endPeriod.split('-').map(Number)
  const months = (ey - sy) * 12 + (em - sm) + 1
  if (months <= 0 || months > 36) return '起止月份无效（最多 36 个月）'
  const per = (unifiedForm.totalAmount / months).toFixed(2)
  return `将自动拆分为 ${months} 个月（每月约 ¥${per}，尾差调平至 ${unifiedForm.endPeriod}）${unifiedForm.overwriteExisting ? '；同月同分类已有旧数将自动覆盖不重复计算' : ''}`
})

function openUnifiedEntry(mode: 'single' | 'spread' = 'single', period?: string, category?: string) {
  unifiedMode.value = mode
  const y = selectedYear.value
  unifiedForm.bearMode = 'RELATED_ALLOC'
  unifiedForm.sourceParty = '老板关联公司'
  unifiedForm.confirmNow = true
  unifiedForm.overwriteExisting = true
  unifiedForm.period = period || currentPeriod.value || nowYm
  unifiedForm.items = CORE_4.map((c) => ({ category: c, amount: undefined, allocBasis: '' }))
  unifiedForm.category = category || '律师费'
  unifiedForm.startPeriod = `${y}-01`
  unifiedForm.endPeriod = `${y}-12`
  unifiedForm.totalAmount = undefined
  unifiedForm.allocBasis = ''
  unifiedForm.remark = ''
  unifiedDlg.value = true
}

async function submitUnified() {
  unifiedSaving.value = true
  try {
    if (unifiedMode.value === 'single') {
      if (!unifiedForm.period) { ElMessage.warning('请选择归属月份'); return }
      const validItems = unifiedForm.items.filter((i) => i.amount && i.amount > 0)
      if (!validItems.length) { ElMessage.warning('请至少填写一项大于 0 的金额'); return }
      const res = await batchCreateMonthExpenses({
        period: unifiedForm.period,
        bearMode: unifiedForm.bearMode,
        sourceParty: unifiedForm.sourceParty,
        confirmNow: unifiedForm.confirmNow,
        overwriteExisting: unifiedForm.overwriteExisting,
        items: validItems,
      })
      unifiedDlg.value = false
      ElMessage.success(`${unifiedForm.period} 已录入 ${res.createdCount} 项（已防重覆盖），合计 ${fmtMoney(res.totalAmount)}`)
      currentPeriod.value = unifiedForm.period
      selectedYear.value = Number(unifiedForm.period.slice(0, 4))
    } else {
      if (!unifiedForm.startPeriod || !unifiedForm.endPeriod || !unifiedForm.totalAmount || unifiedForm.totalAmount <= 0) {
        ElMessage.warning('请完整填写起止月份与均摊总金额')
        return
      }
      const res = await spreadExpensesAcrossMonths({
        category: unifiedForm.category,
        bearMode: unifiedForm.bearMode,
        sourceParty: unifiedForm.sourceParty,
        startPeriod: unifiedForm.startPeriod,
        endPeriod: unifiedForm.endPeriod,
        totalAmount: unifiedForm.totalAmount,
        allocBasis: unifiedForm.allocBasis,
        remark: unifiedForm.remark,
        confirmNow: unifiedForm.confirmNow,
        overwriteExisting: unifiedForm.overwriteExisting,
      })
      unifiedDlg.value = false
      ElMessage.success(`跨月均摊完成：已拆分为 ${res.createdCount} 个月（已防重覆盖），总额 ${fmtMoney(res.totalAmount)}`)
      selectedYear.value = Number(unifiedForm.startPeriod.slice(0, 4))
    }
    await loadAll()
  } finally {
    unifiedSaving.value = false
  }
}

// ---- 单笔新增/编辑费用单 ----
const expDlg = ref(false)
const expSaving = ref(false)
const expForm = reactive<Record<string, any>>({
  id: undefined, period: nowYm, category: '财务代理记账费', bearMode: 'RELATED_ALLOC',
  sourceParty: '老板关联公司', amount: undefined, allocBasis: '', invoiceNo: '', remark: '',
  confirmNow: true, overwriteExisting: true,
})
function openCreateExpense() {
  const p = currentPeriod.value || nowYm
  Object.assign(expForm, {
    id: undefined, period: p, category: '财务代理记账费', bearMode: 'RELATED_ALLOC',
    sourceParty: '老板关联公司', amount: undefined, allocBasis: '', invoiceNo: '', remark: '',
    confirmNow: canManage.value, overwriteExisting: true,
  })
  expDlg.value = true
}
function openEditDraft(row: OperatingExpense) {
  Object.assign(expForm, {
    id: row.id, period: row.period, category: row.category, bearMode: row.bearMode,
    sourceParty: row.sourceParty, amount: row.amount, allocBasis: row.allocBasis || '',
    invoiceNo: row.invoiceNo || '', remark: row.remark || '', confirmNow: false, overwriteExisting: false,
  })
  expDlg.value = true
}
async function submitExpense() {
  if (!expForm.period || !expForm.category) { ElMessage.warning('归属月份与费用分类必填'); return }
  if (expForm.confirmNow && (!expForm.amount || expForm.amount <= 0)) { ElMessage.warning('立即入账时金额必须大于 0'); return }
  expSaving.value = true
  try {
    await saveExpense({ ...expForm, amount: expForm.amount ?? 0, hasInvoice: !!expForm.invoiceNo?.trim() })
    expDlg.value = false
    ElMessage.success(expForm.confirmNow ? `已入账至 ${expForm.period}` : '草稿已保存')
    currentPeriod.value = expForm.period
    selectedYear.value = Number(expForm.period.slice(0, 4))
    await loadAll()
  } finally {
    expSaving.value = false
  }
}

// ---- 草稿确认入账 ----
const confirmDlg = ref(false)
const confirmSaving = ref(false)
const confirmForm = reactive({ id: 0, expenseNo: '', period: nowYm, category: '', bearMode: 'RELATED_ALLOC', amount: 0, allocBasis: '', remark: '' })
function openConfirmDraft(row: OperatingExpense) {
  Object.assign(confirmForm, {
    id: row.id, expenseNo: row.expenseNo, period: row.period, category: row.category,
    bearMode: row.bearMode, amount: row.amount || 0, allocBasis: row.allocBasis || '', remark: row.remark || '',
  })
  confirmDlg.value = true
}
async function submitConfirmDraft() {
  if (!confirmForm.amount || confirmForm.amount <= 0) { ElMessage.warning('请填写大于 0 的实际金额'); return }
  confirmSaving.value = true
  try {
    await confirmExpense(confirmForm.id, {
      period: confirmForm.period, amount: confirmForm.amount, allocBasis: confirmForm.allocBasis, remark: confirmForm.remark,
    })
    confirmDlg.value = false
    ElMessage.success(`已确认入账至 ${confirmForm.period}`)
    await loadAll()
  } finally {
    confirmSaving.value = false
  }
}

async function handleVoid(row: OperatingExpense) {
  const { value } = await ElMessageBox.prompt(
    `确认作废「${row.expenseNo} · ${row.period} ${row.category} ${fmtMoney(row.amount)}」？`,
    '作废红冲',
    { inputPlaceholder: '作废原因', confirmButtonText: '确认作废' },
  )
  await voidExpense(row.id, value || '手工红冲作废')
  ElMessage.success('已作废并红冲凭证')
  await loadAll()
}

// 一键删除（草稿/已入账/已作废均支持，已入账自动红冲凭证）
async function handleDelete(row: OperatingExpense) {
  const posted = row.status === '已入账' || row.status === '已结清'
  await ElMessageBox.confirm(
    posted
      ? `确认删除已入账单据「${row.expenseNo} · ${row.period} ${row.category} ${fmtMoney(row.amount)}」？系统将自动红冲关联凭证并同步回退月报与 2241 关联往来余额。`
      : `确认删除「${row.expenseNo} · ${row.period} ${row.category}」？`,
    '删除费用单',
    { type: 'warning', confirmButtonText: '确认删除' },
  )
  await deleteExpenseDraft(row.id)
  ElMessage.success(posted ? '已删除并自动红冲凭证' : '已删除')
  await loadAll()
}

const generating = ref(false)
async function handleGenerateDrafts() {
  generating.value = true
  try {
    const res = await generateMonthlyExpenseDrafts(currentPeriod.value || undefined)
    ElMessage.success(`账期 ${res.period}：新生成 ${res.createdCount} 笔草稿（跳过已有 ${res.skippedCount} 笔）`)
    await loadAll()
  } finally {
    generating.value = false
  }
}

// ---- 关联公司往来清账 ----
const settleDlg = ref(false)
const settleSaving = ref(false)
const settleForm = reactive({ sourceParty: '老板关联公司', settleDate: new Date().toISOString().slice(0, 10), amount: undefined as number | undefined, settleMethod: '股东分红抵扣', remark: '' })
function openSettle(party?: string, balance?: number) {
  Object.assign(settleForm, {
    sourceParty: party || '老板关联公司', settleDate: new Date().toISOString().slice(0, 10),
    amount: balance && balance > 0 ? balance : undefined, settleMethod: '股东分红抵扣', remark: '',
  })
  settleDlg.value = true
}
async function submitSettle() {
  if (!settleForm.amount || settleForm.amount <= 0) { ElMessage.warning('请输入大于 0 的清账/抵扣金额'); return }
  settleSaving.value = true
  try {
    await createRelatedSettlement(settleForm)
    settleDlg.value = false
    ElMessage.success('清账已登记并自动生成经营账冲平凭证')
    await loadAll()
  } finally {
    settleSaving.value = false
  }
}

// ---- 月度模板编辑 ----
const tplDlg = ref(false)
const tplSaving = ref(false)
const tplForm = reactive<Record<string, any>>({
  id: undefined, name: '', category: '财务代理记账费', bearMode: 'RELATED_ALLOC',
  sourceParty: '老板关联公司', defaultAmount: 0, allocBasis: '', dayOfMonth: 25, includeInWaterline: false, enabled: true,
})
function openEditTemplate(t?: ExpenseTemplate) {
  Object.assign(tplForm, t ? {
    id: t.id, name: t.name, category: t.category, bearMode: t.bearMode,
    sourceParty: t.sourceParty, defaultAmount: t.defaultAmount, allocBasis: t.allocBasis || '',
    dayOfMonth: t.dayOfMonth, includeInWaterline: t.includeInWaterline === 1, enabled: t.enabled === 1,
  } : {
    id: undefined, name: '', category: '财务代理记账费', bearMode: 'RELATED_ALLOC',
    sourceParty: '老板关联公司', defaultAmount: 0, allocBasis: '', dayOfMonth: 25, includeInWaterline: false, enabled: true,
  })
  tplDlg.value = true
}
async function submitTemplate() {
  if (!tplForm.name?.trim()) { ElMessage.warning('模板名称必填'); return }
  tplSaving.value = true
  try {
    await saveExpenseTemplate(tplForm)
    tplDlg.value = false
    ElMessage.success('月度模板已保存')
    await loadAll()
  } finally {
    tplSaving.value = false
  }
}

onMounted(loadAll)
</script>

<template>
  <div class="exp-page" v-loading="loading">
    <el-alert
      type="info"
      :closable="false"
      style="margin-bottom: 12px"
      title="按归属月份严格分账 · 自动覆盖防重 · 双账隔离：无论按单月快录还是跨月均摊，同月同分类默认自动覆盖合并绝不重复计算；所有费用单均支持一键删除（已入账自动红冲凭证）。"
    />

    <!-- KPI 总览条 -->
    <div class="kpi-grid" v-if="matrix && summary">
      <div class="kpi-card">
        <div class="kpi-label">{{ matrix.year }} 全年累计运营与分摊费</div>
        <div class="kpi-val">{{ fmtMoney(matrix.grandTotal) }}</div>
        <div class="kpi-sub">关联分摊 {{ fmtMoney(matrix.grandRelatedAlloc) }} · 本司实付 {{ fmtMoney(matrix.grandCompanyPaid) }}</div>
      </div>
      <div class="kpi-card">
        <div class="kpi-label">{{ summary.period }} 当月已入账（ops）</div>
        <div class="kpi-val">{{ fmtMoney(summary.periodTotal) }}</div>
        <div class="kpi-sub">待核对草稿：{{ summary.draftCount }} 笔（{{ fmtMoney(summary.draftAmount) }}）</div>
      </div>
      <div class="kpi-card gold">
        <div class="kpi-label">{{ matrix.year }} 全年税会差异（仅ops免税账）</div>
        <div class="kpi-val">{{ fmtMoney(matrix.grandBookTaxDiff) }}</div>
        <div class="kpi-sub">经营账按月扣净利，税务报税账 0 污染</div>
      </div>
      <div class="kpi-card warn">
        <div class="kpi-label">累计关联分摊往来余额（2241）</div>
        <div class="kpi-val">{{ fmtMoney(summary.relatedPartyBalanceTotal) }}</div>
        <div class="kpi-sub">按月清晰挂账，支持后期分红抵扣或清账</div>
      </div>
    </div>

    <el-tabs v-model="activeTab" type="border-card">
      <!-- Tab 1: 📊 年度按月矩阵（1~12月） -->
      <el-tab-pane label="📊 年度按月矩阵（1~12月）" name="matrix">
        <div class="bar">
          <div class="bar-left">
            <el-select v-model="selectedYear" size="small" style="width: 105px" @change="loadAll">
              <el-option v-for="y in YEAR_OPTIONS" :key="y" :label="`${y} 年`" :value="y" />
            </el-select>
            <el-select v-model="matrixBearMode" clearable placeholder="全部口径" size="small" style="width: 155px" @change="loadAll">
              <el-option label="关联分摊(无票·仅ops)" value="RELATED_ALLOC" />
              <el-option label="本司对公实付(双账)" value="COMPANY_PAID" />
            </el-select>
            <span class="sub">点击任意月份格子可查看明细、删除或补录</span>
          </div>
          <div class="bar-right">
            <el-button
              v-if="canManage && duplicateCellCount > 0"
              size="small"
              type="danger"
              plain
              :loading="deduping"
              @click="handleDedupe"
            >
              🧹 清理重复项（发现 {{ duplicateCellCount }} 格重复）
            </el-button>
            <el-button v-if="canManage" size="small" type="primary" @click="openUnifiedEntry('single')">
              ⚡ 费用录入 / 按月分摊（防重合并）
            </el-button>
            <el-button size="small" @click="exportAnnualCsv">⬇ 导出年度按月 CSV</el-button>
          </div>
        </div>

        <el-table v-if="matrix" :data="matrix.rows" border size="small" class="matrix-tbl">
          <el-table-column prop="category" label="费用分类" width="135" fixed="left">
            <template #default="{ row }">
              <div style="font-weight: 600">{{ row.category }}</div>
              <div class="sub">{{ row.accountCode }}</div>
            </template>
          </el-table-column>
          <el-table-column v-for="(m, idx) in MONTHS" :key="m" :label="`${m}月`" min-width="84" align="right">
            <template #default="{ row }">
              <div class="cell-btn" @click="onCellClick(row.months[idx], row.category)">
                <template v-if="row.months[idx].postedAmount > 0">
                  <span class="cell-amt">{{ fmtShort(row.months[idx].postedAmount) }}</span>
                  <span v-if="row.months[idx].itemCount > 1" class="dup-badge" title="存在多笔叠加，点击可查看或点上方一键去重">
                    ×{{ row.months[idx].itemCount }}
                  </span>
                </template>
                <el-tag v-else-if="row.months[idx].draftCount > 0" size="small" type="warning" effect="plain">草稿</el-tag>
                <span v-else-if="isPastOrCurrent(row.months[idx].period)" class="cell-miss">未录</span>
                <span v-else class="cell-future">—</span>
              </div>
            </template>
          </el-table-column>
          <el-table-column label="全年合计" width="110" align="right" fixed="right">
            <template #default="{ row }"><b>{{ fmtMoney(row.yearTotal) }}</b></template>
          </el-table-column>
        </el-table>

        <!-- 月度合计汇总条 -->
        <div class="month-total-strip" v-if="matrix">
          <div class="mt-head">月度合计（点击月份可跳该月明细并管理/删除）：</div>
          <div class="mt-items">
            <button
              v-for="c in matrix.monthTotals"
              :key="c.period"
              type="button"
              class="mt-chip"
              :class="{ active: c.period === currentPeriod, has: c.postedAmount > 0 }"
              @click="onCellClick(c)"
            >
              <span>{{ c.month }}月</span>
              <b>{{ c.postedAmount > 0 ? fmtShort(c.postedAmount) : (c.draftCount > 0 ? '草稿' : '0') }}</b>
            </button>
          </div>
        </div>
      </el-tab-pane>

      <!-- Tab 2: 📋 分月明细台账（含单条删除 + 勾选批量删除） -->
      <el-tab-pane label="📋 分月明细台账" name="list">
        <div class="bar">
          <div class="bar-left">
            <el-date-picker
              v-model="currentPeriod"
              type="month"
              value-format="YYYY-MM"
              clearable
              placeholder="全部月份"
              size="small"
              style="width: 130px"
              @change="loadAll"
            />
            <el-select v-model="filterCategory" clearable placeholder="全部分类" size="small" style="width: 145px" @change="loadAll">
              <el-option v-for="c in CATEGORIES" :key="c" :label="c" :value="c" />
            </el-select>
            <el-select v-model="filterBearMode" clearable placeholder="全部口径" size="small" style="width: 155px" @change="loadAll">
              <el-option label="关联分摊(无票·仅ops)" value="RELATED_ALLOC" />
              <el-option label="本司对公实付(双账)" value="COMPANY_PAID" />
            </el-select>
            <el-select v-model="filterStatus" clearable placeholder="全部状态" size="small" style="width: 110px" @change="loadAll">
              <el-option label="草稿" value="草稿" />
              <el-option label="已入账" value="已入账" />
              <el-option label="已结清" value="已结清" />
              <el-option label="已作废" value="已作废" />
            </el-select>
          </div>
          <div class="bar-right">
            <el-button
              v-if="canManage && selectedExpenseIds.length > 0"
              size="small"
              type="danger"
              :loading="batchDeleting"
              @click="handleBatchDelete"
            >
              🗑️ 批量删除 ({{ selectedExpenseIds.length }})
            </el-button>
            <el-button v-if="canManage" size="small" type="primary" plain @click="openUnifiedEntry('single')">
              ⚡ 费用录入 / 按月分摊
            </el-button>
            <el-button v-if="canManage" size="small" type="warning" plain :loading="generating" @click="handleGenerateDrafts">
              按模板出草稿
            </el-button>
            <el-button size="small" type="primary" @click="openCreateExpense">+ 单笔登记</el-button>
          </div>
        </div>

        <el-table :data="expenses" border stripe size="small" @selection-change="handleSelectionChange">
          <el-table-column v-if="canManage" type="selection" width="42" />
          <el-table-column prop="period" label="归属月份" width="90" sortable />
          <el-table-column prop="expenseNo" label="费用单号" width="140" />
          <el-table-column label="费用分类 / 科目" width="150">
            <template #default="{ row }">
              <div style="font-weight: 600">{{ row.category }}</div>
              <div class="sub">{{ row.accountCode }}</div>
            </template>
          </el-table-column>
          <el-table-column label="入账口径（双账隔离）" width="165">
            <template #default="{ row }">
              <el-tag size="small" :type="row.bearMode === 'RELATED_ALLOC' ? 'warning' : 'success'" effect="plain">
                {{ row.bearMode === 'RELATED_ALLOC' ? '关联分摊·仅ops' : '本司对公实付' }}
              </el-tag>
              <div class="sub">{{ row.sourceParty }}</div>
            </template>
          </el-table-column>
          <el-table-column label="金额 / 已清" width="125" align="right">
            <template #default="{ row }">
              <div style="font-weight: 600">{{ fmtMoney(row.amount) }}</div>
              <div class="sub" v-if="row.bearMode === 'RELATED_ALLOC' && row.status !== '草稿'">
                已清 {{ fmtMoney(row.settledAmount) }}
              </div>
            </template>
          </el-table-column>
          <el-table-column label="分摊依据 / 备注" min-width="190" show-overflow-tooltip>
            <template #default="{ row }">
              <div>{{ row.allocBasis || '—' }}</div>
              <div class="sub" v-if="row.remark">{{ row.remark }}</div>
            </template>
          </el-table-column>
          <el-table-column label="状态与凭证" width="135">
            <template #default="{ row }">
              <el-tag size="small" :type="statusTag(row.status)">{{ row.status }}</el-tag>
              <div class="sub" v-if="row.opsVoucherId">
                ops#{{ row.opsVoucherId }}{{ row.taxVoucherId ? ` / tax#${row.taxVoucherId}` : ' · 税账隔离' }}
              </div>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="185" fixed="right" v-if="canManage">
            <template #default="{ row }">
              <template v-if="row.status === '草稿'">
                <el-button link type="success" size="small" @click="openConfirmDraft(row)">入账</el-button>
                <el-button link type="primary" size="small" @click="openEditDraft(row)">编辑</el-button>
                <el-button link type="danger" size="small" @click="handleDelete(row)">删除</el-button>
              </template>
              <template v-else-if="row.status === '已入账' || row.status === '已结清'">
                <el-button link type="warning" size="small" @click="handleVoid(row)">红冲</el-button>
                <el-button link type="danger" size="small" @click="handleDelete(row)">删除</el-button>
              </template>
              <template v-else>
                <el-button link type="danger" size="small" @click="handleDelete(row)">删除</el-button>
              </template>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>

      <!-- Tab 3: 🤝 关联公司往来台账（2241 · 含按月明细） -->
      <el-tab-pane label="🤝 关联公司往来台账（2241）" name="related" v-if="canManage">
        <div class="bar">
          <b>应付关联公司分摊往来汇总（科目 2241 · FIFO 自动冲减）</b>
          <el-button size="small" type="primary" @click="openSettle()">+ 登记清账 / 分红抵扣</el-button>
        </div>
        <el-table :data="summary?.relatedBalances || []" border size="small" style="margin-bottom: 16px">
          <el-table-column prop="sourceParty" label="关联公司名称" min-width="180" />
          <el-table-column label="累计分摊挂账" width="140" align="right"><template #default="{ row }">{{ fmtMoney(row.totalAllocated) }}</template></el-table-column>
          <el-table-column label="累计已清账/抵扣" width="145" align="right"><template #default="{ row }">{{ fmtMoney(row.totalSettled) }}</template></el-table-column>
          <el-table-column label="当前未结往来余额" width="155" align="right">
            <template #default="{ row }"><b :style="{ color: row.balance > 0 ? '#b45309' : '#16a34a' }">{{ fmtMoney(row.balance) }}</b></template>
          </el-table-column>
          <el-table-column prop="openItemCount" label="待清笔数" width="95" align="center" />
          <el-table-column label="操作" width="125">
            <template #default="{ row }">
              <el-button v-if="row.balance > 0" link type="primary" size="small" @click="openSettle(row.sourceParty, row.balance)">去清账 / 抵扣</el-button>
              <span v-else class="sub">已结清</span>
            </template>
          </el-table-column>
        </el-table>

        <div class="bar"><b>{{ selectedYear }} 年按月关联分摊挂账明细</b></div>
        <el-table :data="matrix?.relatedByMonth || []" border stripe size="small" style="margin-bottom: 16px">
          <el-table-column prop="period" label="归属月份" width="110" />
          <el-table-column prop="sourceParty" label="关联公司" min-width="170" />
          <el-table-column prop="count" label="笔数" width="75" align="center" />
          <el-table-column label="当月分摊额" width="135" align="right"><template #default="{ row }">{{ fmtMoney(row.allocated) }}</template></el-table-column>
          <el-table-column label="已清账/抵扣" width="135" align="right"><template #default="{ row }">{{ fmtMoney(row.settled) }}</template></el-table-column>
          <el-table-column label="该月未结余额" width="140" align="right">
            <template #default="{ row }"><b :style="{ color: row.balance > 0 ? '#b45309' : '#16a34a' }">{{ fmtMoney(row.balance) }}</b></template>
          </el-table-column>
        </el-table>

        <div class="bar"><b>历史清账与分红抵扣记录</b></div>
        <el-table :data="settlements" border stripe size="small">
          <el-table-column prop="settlementNo" label="清账单号" width="150" />
          <el-table-column prop="sourceParty" label="关联公司" width="160" />
          <el-table-column prop="settleDate" label="清账日期" width="110" />
          <el-table-column label="金额" width="130" align="right"><template #default="{ row }"><b>{{ fmtMoney(row.amount) }}</b></template></el-table-column>
          <el-table-column prop="settleMethod" label="清账方式" width="125" />
          <el-table-column label="经营账凭证" width="110"><template #default="{ row }">{{ row.opsVoucherId ? `ops#${row.opsVoucherId}` : '—' }}</template></el-table-column>
          <el-table-column prop="remark" label="备注" min-width="180" />
        </el-table>
      </el-tab-pane>

      <!-- Tab 4: ⚙️ 月度分摊模板 -->
      <el-tab-pane label="⚙️ 月度分摊模板" name="templates" v-if="canManage">
        <div class="bar">
          <b>每月 25 日自动按模板生成当月草稿并推企微核对（关联挂账默认不扣未来现金水位）</b>
          <el-button size="small" type="primary" @click="openEditTemplate()">+ 新增模板</el-button>
        </div>
        <el-table :data="templates" border stripe size="small">
          <el-table-column prop="name" label="模板名称" min-width="180" />
          <el-table-column prop="category" label="费用分类" width="135" />
          <el-table-column label="口径" width="145">
            <template #default="{ row }">
              <el-tag size="small" :type="row.bearMode === 'RELATED_ALLOC' ? 'warning' : 'success'" effect="plain">
                {{ row.bearMode === 'RELATED_ALLOC' ? '关联分摊(仅ops)' : '本司实付(双账)' }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="sourceParty" label="默认来源方" width="130" />
          <el-table-column label="月度参考金额" width="125" align="right"><template #default="{ row }">{{ fmtMoney(row.defaultAmount) }}</template></el-table-column>
          <el-table-column label="计入资金水位" width="110" align="center">
            <template #default="{ row }">
              <el-tag size="small" :type="row.includeInWaterline === 1 ? 'danger' : 'info'" effect="plain">
                {{ row.includeInWaterline === 1 ? '计入流出' : '仅挂账不扣' }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="状态" width="75" align="center">
            <template #default="{ row }"><el-tag size="small" :type="row.enabled === 1 ? 'success' : 'info'">{{ row.enabled === 1 ? '启用' : '停用' }}</el-tag></template>
          </el-table-column>
          <el-table-column label="操作" width="80">
            <template #default="{ row }"><el-button link type="primary" size="small" @click="openEditTemplate(row)">编辑</el-button></template>
          </el-table-column>
        </el-table>
      </el-tab-pane>
    </el-tabs>

    <!-- ⚡ 合并后的统一弹窗：费用录入 / 按月分摊（默认自动覆盖防重复计算） -->
    <el-dialog v-model="unifiedDlg" title="⚡ 费用录入 / 按月分摊（自动合并防重复计算）" width="680px">
      <div style="margin-bottom: 12px; display: flex; justify-content: space-between; align-items: center; flex-wrap: wrap; gap: 8px">
        <el-radio-group v-model="unifiedMode" size="small">
          <el-radio-button value="single">按单月四项快录</el-radio-button>
          <el-radio-button value="spread">按跨月自动均摊（季/年打包）</el-radio-button>
        </el-radio-group>
        <el-checkbox v-model="unifiedForm.overwriteExisting" size="small">
          同月同分类自动覆盖合并（防重复计算）
        </el-checkbox>
      </div>

      <el-form label-width="105px" size="small">
        <el-row :gutter="12">
          <el-col :span="12">
            <el-form-item label="入账口径">
              <el-radio-group v-model="unifiedForm.bearMode">
                <el-radio-button value="RELATED_ALLOC">关联分摊(仅ops)</el-radio-button>
                <el-radio-button value="COMPANY_PAID">本司实付(双账)</el-radio-button>
              </el-radio-group>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="来源关联公司">
              <el-input v-model="unifiedForm.sourceParty" />
            </el-form-item>
          </el-col>
        </el-row>

        <!-- 模式 1：单月四项快录 -->
        <template v-if="unifiedMode === 'single'">
          <el-form-item label="归属月份" required>
            <el-date-picker v-model="unifiedForm.period" type="month" value-format="YYYY-MM" style="width: 160px" />
            <el-switch v-model="unifiedForm.confirmNow" style="margin-left: 16px" />
            <span class="sub" style="margin-left: 6px">立即确认入账（未填金额的项自动跳过）</span>
          </el-form-item>
          <el-table :data="unifiedForm.items" border size="small">
            <el-table-column prop="category" label="费用分类" width="140" />
            <el-table-column label="本月分摊/发生金额 (元)" width="175">
              <template #default="{ row }">
                <el-input-number v-model="row.amount" :min="0" :precision="2" :controls="false" size="small" style="width: 100%" placeholder="0 或留空跳过" />
              </template>
            </el-table-column>
            <el-table-column label="分摊依据 / 备注 (选填)">
              <template #default="{ row }">
                <el-input v-model="row.allocBasis" size="small" placeholder="免票免合同，可简写说明" />
              </template>
            </el-table-column>
          </el-table>
        </template>

        <!-- 模式 2：跨月自动均摊 -->
        <template v-else>
          <el-form-item label="费用分类" required>
            <el-select v-model="unifiedForm.category" style="width: 100%">
              <el-option v-for="c in CATEGORIES" :key="c" :label="c" :value="c" />
            </el-select>
          </el-form-item>
          <el-form-item label="起止归属月份" required>
            <div style="display: flex; align-items: center; gap: 8px; width: 100%">
              <el-date-picker v-model="unifiedForm.startPeriod" type="month" value-format="YYYY-MM" placeholder="起始月" style="flex: 1" />
              <span>至</span>
              <el-date-picker v-model="unifiedForm.endPeriod" type="month" value-format="YYYY-MM" placeholder="结束月" style="flex: 1" />
            </div>
          </el-form-item>
          <el-form-item label="待均摊总额" required>
            <el-input-number v-model="unifiedForm.totalAmount" :min="0.01" :precision="2" :controls="false" style="width: 100%" placeholder="如全年律师费 24000" />
          </el-form-item>
          <el-alert v-if="spreadPreview" type="success" :closable="false" :title="spreadPreview" style="margin-bottom: 12px" />
          <el-form-item label="分摊依据">
            <el-input v-model="unifiedForm.allocBasis" placeholder="如：2026年度常年法律顾问费按月分摊" />
          </el-form-item>
          <el-form-item label="拆月后立即入账">
            <el-switch v-model="unifiedForm.confirmNow" />
            <span class="sub" style="margin-left: 8px">关闭则先存为各月草稿，开启则直接入各月经营账</span>
          </el-form-item>
        </template>
      </el-form>
      <template #footer>
        <el-button @click="unifiedDlg = false">取消</el-button>
        <el-button type="primary" :loading="unifiedSaving" @click="submitUnified">
          {{ unifiedMode === 'single' ? `保存到 ${unifiedForm.period}` : '确认按月拆分保存' }}
        </el-button>
      </template>
    </el-dialog>

    <!-- 单笔新增/编辑费用单弹窗 -->
    <el-dialog v-model="expDlg" :title="expForm.id ? '编辑费用草稿' : '单笔登记运营费用 / 关联分摊'" width="560px">
      <el-form :model="expForm" label-width="115px" size="small">
        <el-form-item label="归属月份" required>
          <el-date-picker v-model="expForm.period" type="month" value-format="YYYY-MM" style="width: 160px" />
          <span class="sub" style="margin-left: 8px">凭证与月报严格按此归属月份入账</span>
        </el-form-item>
        <el-form-item label="入账口径" required>
          <el-radio-group v-model="expForm.bearMode">
            <el-radio-button value="RELATED_ALLOC">关联公司分摊（无票免税账）</el-radio-button>
            <el-radio-button value="COMPANY_PAID">本司对公实付（双账）</el-radio-button>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="费用分类" required>
          <el-select v-model="expForm.category" style="width: 100%">
            <el-option v-for="c in CATEGORIES" :key="c" :label="c" :value="c" />
          </el-select>
        </el-form-item>
        <el-form-item :label="expForm.bearMode === 'RELATED_ALLOC' ? '分摊关联公司' : '收款方/报销人'">
          <el-input v-model="expForm.sourceParty" />
        </el-form-item>
        <el-form-item label="费用金额 (元)" required>
          <el-input-number v-model="expForm.amount" :min="0" :precision="2" :controls="false" style="width: 100%" />
        </el-form-item>
        <el-form-item label="分摊依据/事由"><el-input v-model="expForm.allocBasis" placeholder="免合同免发票；可简写分摊依据" /></el-form-item>
        <el-form-item label="发票号 (选填)" v-if="expForm.bearMode === 'COMPANY_PAID'"><el-input v-model="expForm.invoiceNo" /></el-form-item>
        <el-form-item label="备注"><el-input v-model="expForm.remark" /></el-form-item>
        <el-form-item label="防重复覆盖" v-if="!expForm.id">
          <el-switch v-model="expForm.overwriteExisting" />
          <span class="sub" style="margin-left: 8px">同月同分类已有旧数时自动覆盖合并（防重复计算）</span>
        </el-form-item>
        <el-form-item label="立即入账" v-if="canManage && !expForm.id">
          <el-switch v-model="expForm.confirmNow" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="expDlg = false">取消</el-button>
        <el-button type="primary" :loading="expSaving" @click="submitExpense">保存</el-button>
      </template>
    </el-dialog>

    <!-- 草稿核对确认入账弹窗 -->
    <el-dialog v-model="confirmDlg" :title="`核对确认入账 · ${confirmForm.expenseNo}`" width="480px">
      <el-form label-width="100px" size="small">
        <el-form-item label="费用分类"><b>{{ confirmForm.category }}</b></el-form-item>
        <el-form-item label="归属月份" required><el-date-picker v-model="confirmForm.period" type="month" value-format="YYYY-MM" style="width: 100%" /></el-form-item>
        <el-form-item label="实际金额" required><el-input-number v-model="confirmForm.amount" :min="0.01" :precision="2" :controls="false" style="width: 100%" /></el-form-item>
        <el-form-item label="分摊依据"><el-input v-model="confirmForm.allocBasis" /></el-form-item>
        <el-form-item label="备注"><el-input v-model="confirmForm.remark" /></el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="confirmDlg = false">取消</el-button>
        <el-button type="success" :loading="confirmSaving" @click="submitConfirmDraft">确认入账至 {{ confirmForm.period }}</el-button>
      </template>
    </el-dialog>

    <!-- 关联公司往来清账弹窗 -->
    <el-dialog v-model="settleDlg" title="登记关联公司往来清账 / 分红抵扣（2241）" width="480px">
      <el-form :model="settleForm" label-width="105px" size="small">
        <el-form-item label="关联公司" required><el-input v-model="settleForm.sourceParty" /></el-form-item>
        <el-form-item label="清账方式" required>
          <el-select v-model="settleForm.settleMethod" style="width: 100%">
            <el-option label="股东分红抵扣（不扣银行存款）" value="股东分红抵扣" />
            <el-option label="内部往来冲抵（不扣银行存款）" value="内部往来冲抵" />
            <el-option label="对公划转（扣经营账银行存款）" value="对公划转" />
          </el-select>
        </el-form-item>
        <el-form-item label="清账金额" required><el-input-number v-model="settleForm.amount" :min="0.01" :precision="2" :controls="false" style="width: 100%" /></el-form-item>
        <el-form-item label="清账日期" required><el-date-picker v-model="settleForm.settleDate" type="date" value-format="YYYY-MM-DD" style="width: 100%" /></el-form-item>
        <el-form-item label="备注"><el-input v-model="settleForm.remark" /></el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="settleDlg = false">取消</el-button>
        <el-button type="primary" :loading="settleSaving" @click="submitSettle">确认清账</el-button>
      </template>
    </el-dialog>

    <!-- 月度模板编辑弹窗 -->
    <el-dialog v-model="tplDlg" :title="tplForm.id ? '编辑月度分摊模板' : '新增月度分摊模板'" width="500px">
      <el-form :model="tplForm" label-width="115px" size="small">
        <el-form-item label="模板名称" required><el-input v-model="tplForm.name" /></el-form-item>
        <el-form-item label="费用分类" required>
          <el-select v-model="tplForm.category" style="width: 100%">
            <el-option v-for="c in CATEGORIES" :key="c" :label="c" :value="c" />
          </el-select>
        </el-form-item>
        <el-form-item label="入账口径">
          <el-radio-group v-model="tplForm.bearMode">
            <el-radio-button value="RELATED_ALLOC">关联分摊(仅ops)</el-radio-button>
            <el-radio-button value="COMPANY_PAID">本司实付(双账)</el-radio-button>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="来源关联公司"><el-input v-model="tplForm.sourceParty" /></el-form-item>
        <el-form-item label="月度参考金额"><el-input-number v-model="tplForm.defaultAmount" :min="0" :precision="2" :controls="false" style="width: 100%" /></el-form-item>
        <el-form-item label="计入资金水位">
          <el-switch v-model="tplForm.includeInWaterline" />
          <span class="sub" style="margin-left: 8px">关联挂账建议关闭；若每月划现请开启</span>
        </el-form-item>
        <el-form-item label="启用状态"><el-switch v-model="tplForm.enabled" /></el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="tplDlg = false">取消</el-button>
        <el-button type="primary" :loading="tplSaving" @click="submitTemplate">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.exp-page { padding: 4px 0; }
.kpi-grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(220px, 1fr)); gap: 12px; margin-bottom: 14px; }
.kpi-card { background: #fff; border: 1px solid #e5e7eb; border-radius: 8px; padding: 14px 16px; }
.kpi-card.gold { border-color: #f59e0b; background: #fffbeb; }
.kpi-card.warn { border-color: #fb923c; background: #fff7ed; }
.kpi-label { font-size: 12px; color: #6b7280; margin-bottom: 6px; }
.kpi-val { font-size: 22px; font-weight: 700; color: #111827; }
.kpi-sub { font-size: 11.5px; color: #6b7280; margin-top: 4px; }
.bar { display: flex; justify-content: space-between; align-items: center; flex-wrap: wrap; gap: 10px; margin-bottom: 12px; }
.bar-left, .bar-right { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; }
.sub { font-size: 12px; color: #6b7280; margin-top: 2px; }
.cell-btn { cursor: pointer; padding: 4px 2px; border-radius: 4px; display: inline-flex; align-items: center; gap: 3px; }
.cell-btn:hover { background: #eff6ff; }
.cell-amt { font-weight: 600; color: #111827; }
.dup-badge { font-size: 10px; background: #fee2e2; color: #dc2626; padding: 0 4px; border-radius: 8px; font-weight: 600; }
.cell-miss { font-size: 11px; color: #d1d5db; }
.cell-future { color: #e5e7eb; }
.month-total-strip { margin-top: 12px; padding: 10px 12px; background: #f8fafc; border: 1px solid #e5e7eb; border-radius: 6px; }
.mt-head { font-size: 12px; font-weight: 600; color: #4b5563; margin-bottom: 8px; }
.mt-items { display: grid; grid-template-columns: repeat(12, minmax(64px, 1fr)); gap: 6px; overflow-x: auto; }
.mt-chip { border: 1px solid #e5e7eb; background: #fff; border-radius: 6px; padding: 6px 4px; cursor: pointer; display: flex; flex-direction: column; align-items: center; font-size: 11.5px; color: #6b7280; }
.mt-chip.has { border-color: #93c5fd; color: #1d4ed8; }
.mt-chip.active { border-color: #2563eb; background: #eff6ff; }
.mt-chip b { font-size: 12px; margin-top: 2px; }
</style>
