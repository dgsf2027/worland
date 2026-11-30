<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  confirmExpense,
  createRelatedSettlement,
  deleteExpenseDraft,
  fetchExpenses,
  fetchExpenseSummary,
  fetchExpenseTemplates,
  fetchRelatedSettlements,
  generateMonthlyExpenseDrafts,
  saveExpense,
  saveExpenseTemplate,
  voidExpense,
  type ExpenseSummary,
  type ExpenseTemplate,
  type OperatingExpense,
  type RelatedSettlement,
} from '@/api/expense'
import { sessionRole } from '@/utils/session'

const canManage = computed(() => ['老板', '财务'].includes(sessionRole.value || ''))
const activeTab = ref('list')
const loading = ref(false)
const currentPeriod = ref(new Date().toISOString().slice(0, 7))
const filterCategory = ref('')
const filterBearMode = ref('')
const filterStatus = ref('')

const expenses = ref<OperatingExpense[]>([])
const summary = ref<ExpenseSummary | null>(null)
const settlements = ref<RelatedSettlement[]>([])
const templates = ref<ExpenseTemplate[]>([])

const CATEGORIES = ['财务代理记账费', 'IT技术咨询费', '律师费', '人员报销', '其他运营费']

function fmtMoney(v?: number | null) {
  if (v == null) return '¥0.00'
  return '¥' + Number(v).toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
}

function statusTag(s: string) {
  if (s === '已结清') return 'success'
  if (s === '已入账') return 'primary'
  if (s === '草稿') return 'warning'
  return 'info'
}

async function loadAll() {
  loading.value = true
  try {
    const [listRes, sumRes, stlRes, tplRes] = await Promise.all([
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
    expenses.value = listRes
    summary.value = sumRes
    settlements.value = stlRes
    templates.value = tplRes
  } finally {
    loading.value = false
  }
}

// ---- 新增/编辑费用单 ----
const expDlg = ref(false)
const expSaving = ref(false)
const expForm = reactive<Record<string, any>>({
  id: undefined,
  category: '财务代理记账费',
  bearMode: 'RELATED_ALLOC',
  sourceParty: '老板关联公司',
  bizDate: new Date().toISOString().slice(0, 10),
  amount: undefined,
  allocBasis: '',
  invoiceNo: '',
  remark: '',
  confirmNow: true,
})

function openCreateExpense() {
  Object.assign(expForm, {
    id: undefined,
    category: '财务代理记账费',
    bearMode: 'RELATED_ALLOC',
    sourceParty: '老板关联公司',
    bizDate: new Date().toISOString().slice(0, 10),
    amount: undefined,
    allocBasis: '',
    invoiceNo: '',
    remark: '',
    confirmNow: canManage.value,
  })
  expDlg.value = true
}

function openEditDraft(row: OperatingExpense) {
  Object.assign(expForm, {
    id: row.id,
    category: row.category,
    bearMode: row.bearMode,
    sourceParty: row.sourceParty,
    bizDate: row.bizDate,
    amount: row.amount,
    allocBasis: row.allocBasis || '',
    invoiceNo: row.invoiceNo || '',
    remark: row.remark || '',
    confirmNow: false,
  })
  expDlg.value = true
}

async function submitExpense() {
  if (!expForm.category) {
    ElMessage.warning('请选择费用分类')
    return
  }
  if (expForm.confirmNow && (!expForm.amount || expForm.amount <= 0)) {
    ElMessage.warning('立即入账时金额必须大于 0')
    return
  }
  expSaving.value = true
  try {
    await saveExpense({
      ...expForm,
      amount: expForm.amount ?? 0,
      hasInvoice: !!expForm.invoiceNo?.trim(),
    })
    expDlg.value = false
    ElMessage.success(expForm.confirmNow ? '已入账并自动生成凭证' : '草稿已保存')
    await loadAll()
  } finally {
    expSaving.value = false
  }
}

// ---- 草稿确认入账 ----
const confirmDlg = ref(false)
const confirmSaving = ref(false)
const confirmForm = reactive({
  id: 0,
  expenseNo: '',
  category: '',
  bearMode: 'RELATED_ALLOC',
  amount: 0,
  bizDate: '',
  allocBasis: '',
  remark: '',
})

function openConfirmDraft(row: OperatingExpense) {
  Object.assign(confirmForm, {
    id: row.id,
    expenseNo: row.expenseNo,
    category: row.category,
    bearMode: row.bearMode,
    amount: row.amount || 0,
    bizDate: row.bizDate,
    allocBasis: row.allocBasis || '',
    remark: row.remark || '',
  })
  confirmDlg.value = true
}

async function submitConfirmDraft() {
  if (!confirmForm.amount || confirmForm.amount <= 0) {
    ElMessage.warning('请填写大于 0 的实际分摊/费用金额')
    return
  }
  confirmSaving.value = true
  try {
    await confirmExpense(confirmForm.id, {
      amount: confirmForm.amount,
      bizDate: confirmForm.bizDate,
      allocBasis: confirmForm.allocBasis,
      remark: confirmForm.remark,
    })
    confirmDlg.value = false
    ElMessage.success('已确认入账（关联分摊仅入 ops 经营账，税务账已隔离）')
    await loadAll()
  } finally {
    confirmSaving.value = false
  }
}

async function handleVoid(row: OperatingExpense) {
  const { value } = await ElMessageBox.prompt(
    `确认作废「${row.expenseNo} · ${row.category} ${fmtMoney(row.amount)}」？已入账单据将自动生成红冲凭证并同步回退月报与关联往来余额。`,
    '作废红冲',
    { inputPlaceholder: '作废原因（如：金额录入有误）', confirmButtonText: '确认作废红冲' },
  )
  await voidExpense(row.id, value || '手工红冲作废')
  ElMessage.success('已作废并红冲凭证')
  await loadAll()
}

async function handleDelete(row: OperatingExpense) {
  await ElMessageBox.confirm(`确认删除「${row.expenseNo}」？`, '删除草稿', { type: 'warning' })
  await deleteExpenseDraft(row.id)
  ElMessage.success('已删除')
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

// ---- 关联公司往来清账 / 分红抵扣 ----
const settleDlg = ref(false)
const settleSaving = ref(false)
const settleForm = reactive({
  sourceParty: '老板关联公司',
  settleDate: new Date().toISOString().slice(0, 10),
  amount: undefined as number | undefined,
  settleMethod: '股东分红抵扣',
  remark: '',
})

function openSettle(party?: string, balance?: number) {
  Object.assign(settleForm, {
    sourceParty: party || '老板关联公司',
    settleDate: new Date().toISOString().slice(0, 10),
    amount: balance && balance > 0 ? balance : undefined,
    settleMethod: '股东分红抵扣',
    remark: '',
  })
  settleDlg.value = true
}

async function submitSettle() {
  if (!settleForm.amount || settleForm.amount <= 0) {
    ElMessage.warning('请输入大于 0 的清账/抵扣金额')
    return
  }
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

// ---- 月度分摊模板编辑 ----
const tplDlg = ref(false)
const tplSaving = ref(false)
const tplForm = reactive<Record<string, any>>({
  id: undefined,
  name: '',
  category: '财务代理记账费',
  bearMode: 'RELATED_ALLOC',
  sourceParty: '老板关联公司',
  defaultAmount: 0,
  allocBasis: '',
  dayOfMonth: 25,
  includeInWaterline: false,
  enabled: true,
})

function openEditTemplate(t?: ExpenseTemplate) {
  if (t) {
    Object.assign(tplForm, {
      id: t.id,
      name: t.name,
      category: t.category,
      bearMode: t.bearMode,
      sourceParty: t.sourceParty,
      defaultAmount: t.defaultAmount,
      allocBasis: t.allocBasis || '',
      dayOfMonth: t.dayOfMonth,
      includeInWaterline: t.includeInWaterline === 1,
      enabled: t.enabled === 1,
    })
  } else {
    Object.assign(tplForm, {
      id: undefined,
      name: '',
      category: '财务代理记账费',
      bearMode: 'RELATED_ALLOC',
      sourceParty: '老板关联公司',
      defaultAmount: 0,
      allocBasis: '',
      dayOfMonth: 25,
      includeInWaterline: false,
      enabled: true,
    })
  }
  tplDlg.value = true
}

async function submitTemplate() {
  if (!tplForm.name?.trim()) {
    ElMessage.warning('模板名称必填')
    return
  }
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
      title="双账严格隔离：老板关联公司分摊（财务代理记账 / IT技术咨询 / 律师费 / 人员报销）免票免合同、仅入经营账(ops)挂 2241 关联往来，绝不污染税务报税账(tax)，也不虚扣对公银行余额，自动联动月度利润表、GP/LP分红与企微晨报。"
    />

    <!-- KPI 总览条 -->
    <div class="kpi-grid" v-if="summary">
      <div class="kpi-card">
        <div class="kpi-label">{{ summary.period }} 经营账运营费用</div>
        <div class="kpi-val">{{ fmtMoney(summary.periodTotal) }}</div>
        <div class="kpi-sub">自动扣减月度经营利润与可分配净利</div>
      </div>
      <div class="kpi-card gold">
        <div class="kpi-label">其中：关联公司分摊（免票·仅ops）</div>
        <div class="kpi-val">{{ fmtMoney(summary.periodRelatedAlloc) }}</div>
        <div class="kpi-sub">本期税会差异（税务账隔离）：{{ fmtMoney(summary.periodBookTaxDiff) }}</div>
      </div>
      <div class="kpi-card">
        <div class="kpi-label">其中：本司对公实付（ops+tax）</div>
        <div class="kpi-val">{{ fmtMoney(summary.periodCompanyPaid) }}</div>
        <div class="kpi-sub">待核对草稿：{{ summary.draftCount }} 笔（{{ fmtMoney(summary.draftAmount) }}）</div>
      </div>
      <div class="kpi-card warn">
        <div class="kpi-label">累计关联分摊往来余额（2241）</div>
        <div class="kpi-val">{{ fmtMoney(summary.relatedPartyBalanceTotal) }}</div>
        <div class="kpi-sub">挂账不扣对公银行余额，支持后期清账/抵扣分红</div>
      </div>
    </div>

    <el-tabs v-model="activeTab" type="border-card">
      <!-- Tab 1: 费用与关联分摊台账 -->
      <el-tab-pane label="📋 费用与关联分摊台账" name="list">
        <div class="bar">
          <div class="bar-left">
            <el-date-picker
              v-model="currentPeriod"
              type="month"
              value-format="YYYY-MM"
              placeholder="全部账期"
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
            <el-button v-if="canManage" size="small" type="warning" plain :loading="generating" @click="handleGenerateDrafts">
              ⚡ 一键生成本月分摊草稿
            </el-button>
            <el-button size="small" type="primary" @click="openCreateExpense">+ 登记费用 / 关联分摊</el-button>
          </div>
        </div>

        <el-table :data="expenses" border stripe size="small">
          <el-table-column prop="expenseNo" label="费用单号" width="145" />
          <el-table-column prop="period" label="账期" width="85" />
          <el-table-column label="费用分类 / 科目" width="165">
            <template #default="{ row }">
              <div style="font-weight: 600">{{ row.category }}</div>
              <div class="sub">{{ row.accountCode }}</div>
            </template>
          </el-table-column>
          <el-table-column label="入账口径（双账隔离）" width="175">
            <template #default="{ row }">
              <el-tag size="small" :type="row.bearMode === 'RELATED_ALLOC' ? 'warning' : 'success'" effect="plain">
                {{ row.bearMode === 'RELATED_ALLOC' ? '关联分摊·仅ops免税账' : '本司对公实付·双账' }}
              </el-tag>
              <div class="sub">{{ row.sourceParty }}</div>
            </template>
          </el-table-column>
          <el-table-column label="金额 / 已清" width="135" align="right">
            <template #default="{ row }">
              <div style="font-weight: 600">{{ fmtMoney(row.amount) }}</div>
              <div class="sub" v-if="row.bearMode === 'RELATED_ALLOC' && row.status !== '草稿'">
                已清 {{ fmtMoney(row.settledAmount) }}
              </div>
            </template>
          </el-table-column>
          <el-table-column label="分摊依据 / 备注" min-width="210" show-overflow-tooltip>
            <template #default="{ row }">
              <div>{{ row.allocBasis || '—' }}</div>
              <div class="sub" v-if="row.remark">{{ row.remark }}</div>
            </template>
          </el-table-column>
          <el-table-column label="状态与凭证" width="140">
            <template #default="{ row }">
              <el-tag size="small" :type="statusTag(row.status)">{{ row.status }}</el-tag>
              <div class="sub" v-if="row.opsVoucherId">
                ops#{{ row.opsVoucherId }}{{ row.taxVoucherId ? ` / tax#${row.taxVoucherId}` : ' · 税账隔离' }}
              </div>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="175" fixed="right" v-if="canManage">
            <template #default="{ row }">
              <template v-if="row.status === '草稿'">
                <el-button link type="success" size="small" @click="openConfirmDraft(row)">确认入账</el-button>
                <el-button link type="primary" size="small" @click="openEditDraft(row)">编辑</el-button>
                <el-button link type="danger" size="small" @click="handleDelete(row)">删除</el-button>
              </template>
              <template v-else-if="row.status === '已入账' || row.status === '已结清'">
                <el-button link type="danger" size="small" @click="handleVoid(row)">作废红冲</el-button>
              </template>
              <template v-else-if="row.status === '已作废'">
                <el-button link type="info" size="small" @click="handleDelete(row)">删除</el-button>
              </template>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>

      <!-- Tab 2: 关联公司往来台账（2241） -->
      <el-tab-pane label="🤝 关联公司往来台账（2241）" name="related" v-if="canManage">
        <div class="bar">
          <b>应付关联公司分摊往来汇总（科目 2241 · 按 FIFO 自动冲减已挂账分摊单）</b>
          <el-button size="small" type="primary" @click="openSettle()">+ 登记清账 / 分红抵扣</el-button>
        </div>
        <el-table :data="summary?.relatedBalances || []" border size="small" style="margin-bottom: 18px">
          <el-table-column prop="sourceParty" label="关联公司名称" min-width="180" />
          <el-table-column label="累计分摊挂账" width="140" align="right">
            <template #default="{ row }">{{ fmtMoney(row.totalAllocated) }}</template>
          </el-table-column>
          <el-table-column label="累计已清账/抵扣" width="145" align="right">
            <template #default="{ row }">{{ fmtMoney(row.totalSettled) }}</template>
          </el-table-column>
          <el-table-column label="当前未结往来余额" width="155" align="right">
            <template #default="{ row }">
              <b :style="{ color: row.balance > 0 ? '#b45309' : '#16a34a' }">{{ fmtMoney(row.balance) }}</b>
            </template>
          </el-table-column>
          <el-table-column prop="openItemCount" label="待清分摊笔数" width="120" align="center" />
          <el-table-column label="操作" width="130">
            <template #default="{ row }">
              <el-button v-if="row.balance > 0" link type="primary" size="small" @click="openSettle(row.sourceParty, row.balance)">
                去清账 / 抵扣
              </el-button>
              <span v-else class="sub">已结清</span>
            </template>
          </el-table-column>
        </el-table>

        <div class="bar"><b>历史清账与分红抵扣明细</b></div>
        <el-table :data="settlements" border stripe size="small">
          <el-table-column prop="settlementNo" label="清账单号" width="150" />
          <el-table-column prop="sourceParty" label="关联公司" width="170" />
          <el-table-column prop="settleDate" label="清账日期" width="110" />
          <el-table-column label="金额" width="130" align="right">
            <template #default="{ row }"><b>{{ fmtMoney(row.amount) }}</b></template>
          </el-table-column>
          <el-table-column prop="settleMethod" label="清账方式" width="130" />
          <el-table-column label="经营账冲平凭证" width="125">
            <template #default="{ row }">{{ row.opsVoucherId ? `ops#${row.opsVoucherId}` : '—' }}</template>
          </el-table-column>
          <el-table-column prop="remark" label="备注" min-width="200" />
        </el-table>
      </el-tab-pane>

      <!-- Tab 3: 月度固定分摊模板 -->
      <el-tab-pane label="⚙️ 月度分摊模板（自动出草稿）" name="templates" v-if="canManage">
        <div class="bar">
          <b>每月 25 日自动生成以下启用模板草稿并推送企微核对（默认不扣未来银行现金水位，仅当勾选「计入水位」才参与现金预测）</b>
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
          <el-table-column label="月度参考金额" width="125" align="right">
            <template #default="{ row }">{{ fmtMoney(row.defaultAmount) }}</template>
          </el-table-column>
          <el-table-column label="计入资金水位" width="110" align="center">
            <template #default="{ row }">
              <el-tag size="small" :type="row.includeInWaterline === 1 ? 'danger' : 'info'" effect="plain">
                {{ row.includeInWaterline === 1 ? '计入流出' : '仅挂账不扣' }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="状态" width="80" align="center">
            <template #default="{ row }">
              <el-tag size="small" :type="row.enabled === 1 ? 'success' : 'info'">{{ row.enabled === 1 ? '启用' : '停用' }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="90">
            <template #default="{ row }">
              <el-button link type="primary" size="small" @click="openEditTemplate(row)">编辑</el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>
    </el-tabs>

    <!-- 新增/编辑费用单弹窗 -->
    <el-dialog v-model="expDlg" :title="expForm.id ? '编辑费用草稿' : '登记运营费用 / 关联公司分摊'" width="560px">
      <el-form :model="expForm" label-width="115px" size="small">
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
          <el-input v-model="expForm.sourceParty" placeholder="如：老板关联公司 / 某员工姓名" />
        </el-form-item>
        <el-form-item label="发生日期" required>
          <el-date-picker v-model="expForm.bizDate" type="date" value-format="YYYY-MM-DD" style="width: 100%" />
        </el-form-item>
        <el-form-item label="费用金额 (元)" required>
          <el-input-number v-model="expForm.amount" :min="0" :precision="2" :controls="false" style="width: 100%" placeholder="输入金额" />
        </el-form-item>
        <el-form-item label="分摊依据/事由">
          <el-input v-model="expForm.allocBasis" placeholder="免合同免发票；可简写分摊依据，如：11月集团财务/IT分摊" />
        </el-form-item>
        <el-form-item label="发票号 (选填)" v-if="expForm.bearMode === 'COMPANY_PAID'">
          <el-input v-model="expForm.invoiceNo" placeholder="有发票时选填" />
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="expForm.remark" />
        </el-form-item>
        <el-form-item label="立即入账" v-if="canManage && !expForm.id">
          <el-switch v-model="expForm.confirmNow" />
          <span class="sub" style="margin-left: 8px">
            {{ expForm.bearMode === 'RELATED_ALLOC' ? '仅过账经营账(ops)挂 2241 往来，不染税务账' : '同步过账 ops + tax 双账扣银行存款' }}
          </span>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="expDlg = false">取消</el-button>
        <el-button type="primary" :loading="expSaving" @click="submitExpense">
          {{ expForm.confirmNow && !expForm.id ? '保存并确认入账' : '保存草稿' }}
        </el-button>
      </template>
    </el-dialog>

    <!-- 草稿核对确认入账弹窗 -->
    <el-dialog v-model="confirmDlg" :title="`核对确认入账 · ${confirmForm.expenseNo}`" width="480px">
      <el-alert
        type="warning"
        :closable="false"
        style="margin-bottom: 12px"
        :title="confirmForm.bearMode === 'RELATED_ALLOC' ? '关联分摊模式：免票免合同，确认后仅生成经营账(ops)凭证（借管理费用/贷2241关联往来），绝不进入税务报税账。' : '本司实付模式：确认后生成 ops + tax 双账凭证并扣减银行存款。'"
      />
      <el-form label-width="100px" size="small">
        <el-form-item label="费用分类"><b>{{ confirmForm.category }}</b></el-form-item>
        <el-form-item label="实际金额" required>
          <el-input-number v-model="confirmForm.amount" :min="0.01" :precision="2" :controls="false" style="width: 100%" />
        </el-form-item>
        <el-form-item label="入账日期">
          <el-date-picker v-model="confirmForm.bizDate" type="date" value-format="YYYY-MM-DD" style="width: 100%" />
        </el-form-item>
        <el-form-item label="分摊依据">
          <el-input v-model="confirmForm.allocBasis" />
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="confirmForm.remark" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="confirmDlg = false">取消</el-button>
        <el-button type="success" :loading="confirmSaving" @click="submitConfirmDraft">确认入账并过账凭证</el-button>
      </template>
    </el-dialog>

    <!-- 关联公司往来清账弹窗 -->
    <el-dialog v-model="settleDlg" title="登记关联公司往来清账 / 分红抵扣（2241）" width="480px">
      <el-form :model="settleForm" label-width="105px" size="small">
        <el-form-item label="关联公司" required>
          <el-input v-model="settleForm.sourceParty" />
        </el-form-item>
        <el-form-item label="清账方式" required>
          <el-select v-model="settleForm.settleMethod" style="width: 100%">
            <el-option label="股东分红抵扣（不扣银行存款）" value="股东分红抵扣" />
            <el-option label="内部往来冲抵（不扣银行存款）" value="内部往来冲抵" />
            <el-option label="对公划转（扣经营账银行存款）" value="对公划转" />
          </el-select>
        </el-form-item>
        <el-form-item label="清账金额" required>
          <el-input-number v-model="settleForm.amount" :min="0.01" :precision="2" :controls="false" style="width: 100%" />
        </el-form-item>
        <el-form-item label="清账日期" required>
          <el-date-picker v-model="settleForm.settleDate" type="date" value-format="YYYY-MM-DD" style="width: 100%" />
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="settleForm.remark" placeholder="如：2026Q4 股东分红抵扣关联分摊费用" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="settleDlg = false">取消</el-button>
        <el-button type="primary" :loading="settleSaving" @click="submitSettle">确认清账</el-button>
      </template>
    </el-dialog>

    <!-- 编辑月度模板弹窗 -->
    <el-dialog v-model="tplDlg" :title="tplForm.id ? '编辑月度分摊模板' : '新增月度分摊模板'" width="500px">
      <el-form :model="tplForm" label-width="115px" size="small">
        <el-form-item label="模板名称" required>
          <el-input v-model="tplForm.name" />
        </el-form-item>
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
        <el-form-item label="来源关联公司">
          <el-input v-model="tplForm.sourceParty" />
        </el-form-item>
        <el-form-item label="月度参考金额">
          <el-input-number v-model="tplForm.defaultAmount" :min="0" :precision="2" :controls="false" style="width: 100%" />
        </el-form-item>
        <el-form-item label="计入资金水位">
          <el-switch v-model="tplForm.includeInWaterline" />
          <span class="sub" style="margin-left: 8px">关联挂账建议关闭；若每月需划出现金请开启</span>
        </el-form-item>
        <el-form-item label="启用状态">
          <el-switch v-model="tplForm.enabled" />
        </el-form-item>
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
</style>
