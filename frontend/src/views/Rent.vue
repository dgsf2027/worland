<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  fetchBills, matchBill, batchMatch, customerFifoMatch, reverseBill, refundBill, issueBillInvoice, runGen, fetchCashCheck,
  fetchOverdue, overdueExtend, overduePenalty, overdueLock, overdueRepossess, overdueRepay, runScan,
  type BillItem, type CashCheck, type OverdueItem, type CustomerFifoMatchResult,
} from '@/api/rent'
import { fetchCustomerPool, type CustomerPoolItem } from '@/api/customer'
import ProofUploader from '@/components/payproof/ProofUploader.vue'
import ProofViewer from '@/components/payproof/ProofViewer.vue'
import SnapRecognize from '@/components/payproof/SnapRecognize.vue'
import type { RecognizedInvoice, RecognizedReceipt } from '@/api/purchaseContract'

const tab = ref<'bills' | 'overdue'>('bills')

function money(v?: number | null) {
  if (v === null || v === undefined) return '—'
  return v >= 10000 || v <= -10000 ? (v / 10000).toFixed(2) + '万' : '¥' + v.toLocaleString()
}
const statusType: Record<string, string> = { 待收: 'info', 部分已收: 'warning', 已核销: 'success', 逾期: 'danger', 红冲: 'warning' }
const kindType: Record<string, string> = { 正常: '', 红冲: 'warning', 退款: 'info', 罚息: 'danger' }
const stepType: Record<string, string> = { 延期: 'info', 罚息: 'warning', 锁机: 'danger', 收回: 'danger', 关闭: 'success' }
const invoiceStatusType: Record<string, string> = { 未开票: 'info', 待开票: 'warning', 已开票: 'success', 免开: 'info' }
function isInvoiceOverdue(row: BillItem) {
  if (row.invoiceStatus !== '待开票' || !row.invoiceDueDate) return false
  return row.invoiceDueDate < new Date().toISOString().slice(0, 10)
}

// ---- 收租单列表 ----
const filters = reactive<{ status: string; billKind: string; invoiceStatus: string; contractId?: number; customerId?: number }>({
  status: '', billKind: '', invoiceStatus: '',
})
// 从客户详情「查看收租」跳转过来(?customerId=):只看该客户合同下的收租单
// 从采购应付「查看收租单」跳转过来(?contractId=):只看该合同的收租单
const route = useRoute()
const router = useRouter()
const customerName = ref('')
const contractNo = ref('')
function clearCustomer() {
  filters.customerId = undefined
  customerName.value = ''
  router.replace({ path: '/rent' })
  loadBills()
}
function clearContract() {
  filters.contractId = undefined
  contractNo.value = ''
  router.replace({ path: '/rent' })
  loadBills()
}
const statuses = ['待收', '部分已收', '已核销', '逾期', '红冲']
const kinds = ['正常', '红冲', '退款', '罚息']
const bills = ref<BillItem[]>([])
const total = ref(0)
const loading = ref(false)
const selected = ref<BillItem[]>([])
async function loadBills() {
  loading.value = true
  try {
    const params: Record<string, any> = { page: 1, size: 100 }
    if (filters.status) params.status = filters.status
    if (filters.billKind) params.billKind = filters.billKind
    if (filters.invoiceStatus) params.invoiceStatus = filters.invoiceStatus
    if (filters.contractId) params.contractId = filters.contractId
    if (filters.customerId) params.customerId = filters.customerId
    const res = await fetchBills(params)
    bills.value = res.records
    total.value = res.total
  } finally {
    loading.value = false
  }
}
function onSelect(rows: BillItem[]) { selected.value = rows }
const isMatchable = (b: BillItem) => b.status === '待收' || b.status === '部分已收' || b.status === '逾期'
const selectableCount = computed(() => selected.value.filter(isMatchable).length)
const selectedSum = computed(() =>
  selected.value.filter(isMatchable).reduce((s, b) => s + Math.max(0, (b.amount || 0) - (b.receivedAmount || 0)), 0))

// ---- 生成收租单 ----
async function doGen() {
  const r = await runGen()
  ElMessage.success(`生成 ${r.generated} 张(窗口<= ${r.horizon})· 跳过 ${r.skipped}`)
  loadBills(); loadCashCheck()
}

// ---- 收付款登记:核销/批量核销/退款/还款统一先传回单(10-07 纪要) ----
const canFinance = ['财务', '老板'].includes(localStorage.getItem('rent_user_role') || '')
type CashMode = 'match' | 'batch' | 'refund' | 'repay'
const cash = reactive<{
  show: boolean; mode: CashMode; title: string; summary: string; bill?: BillItem; ids: number[]
  caseId?: number; amount: number; bankSerial: string; invoiceNo: string; invoiceDate: string
  proofFileIds: number[]; saving: boolean
}>({ show: false, mode: 'match', title: '', summary: '', ids: [], amount: 0, bankSerial: '', invoiceNo: '', invoiceDate: '', proofFileIds: [], saving: false })
function openCash(mode: CashMode, opts: { bill?: BillItem; ids?: number[]; caseId?: number; title: string; summary: string; amount?: number }) {
  Object.assign(cash, {
    show: true, mode, bill: opts.bill, ids: opts.ids || [], caseId: opts.caseId, title: opts.title,
    summary: opts.summary, amount: opts.amount || 0, bankSerial: '', invoiceNo: '',
    invoiceDate: new Date().toISOString().slice(0, 10), proofFileIds: [], saving: false,
  })
}
const canSubmitCash = computed(() => {
  if (cash.mode === 'match' || cash.mode === 'batch') {
    return cash.proofFileIds.length > 0 || cash.bankSerial.trim().length > 0
  }
  return cash.proofFileIds.length > 0
})
async function submitCash() {
  if (!canSubmitCash.value) {
    ElMessage.warning(cash.mode === 'match' || cash.mode === 'batch' ? '请上传收款回单图片，或填写银行流水号（二选一）' : '请先上传回单')
    return
  }
  cash.saving = true
  try {
    if (cash.mode === 'match') {
      const payload: Record<string, any> = {
        receivedAmount: cash.amount,
        proofFileIds: cash.proofFileIds,
        bankSerial: cash.bankSerial.trim() || undefined,
      }
      if (cash.invoiceNo.trim()) {
        payload.invoiceNo = cash.invoiceNo.trim()
        payload.invoiceDate = cash.invoiceDate || undefined
      }
      const res = await matchBill(cash.bill!.id, payload)
      ElMessage.success(res.status === '部分已收'
        ? `已登记部分收款 ${money(cash.amount)}（累计已收 ${money(res.receivedAmount)}）`
        : (cash.invoiceNo.trim() ? '已全额核销、自动生成双账凭证并登记 3% 销项专票' : '已全额核销并自动生成双账凭证，销项发票已进入「待开票」队列'))
    } else if (cash.mode === 'batch') {
      await batchMatch(cash.ids, cash.proofFileIds, cash.bankSerial.trim() || undefined)
      ElMessage.success(`已批量核销 ${cash.ids.length} 张并自动生成双账凭证`)
    } else if (cash.mode === 'refund') {
      await refundBill(cash.bill!.id, { amount: cash.amount, reason: '退款', proofFileIds: cash.proofFileIds })
      ElMessage.success('已生成退款单')
    } else {
      const r = await overdueRepay(cash.caseId!, { proofFileIds: cash.proofFileIds })
      ElMessage.success(`已关案(${r.caseStatus})· 承租关系${r.assetsRestored ? '存续' : '已收回'}`)
      loadOverdue()
    }
    cash.show = false
    loadBills(); loadCashCheck()
  } finally {
    cash.saving = false
  }
}
const billProof = reactive<{ show: boolean; id: number; title: string }>({ show: false, id: 0, title: '' })
function openBillProof(row: BillItem) { Object.assign(billProof, { show: true, id: row.id, title: '回单 · ' + row.billNo }) }

// ---- 核销（支持分次部分收款） ----
function doMatch(row: BillItem) {
  const already = Number(row.receivedAmount || 0)
  const remaining = Math.max(0.01, Math.round((Number(row.amount || 0) - already) * 100) / 100)
  openCash('match', {
    bill: row,
    title: '到账核销（支持部分收款）',
    summary: `${row.billNo} · 应收 ${money(row.amount)} · 已收 ${money(already)} · 剩余 ${money(remaining)}`,
    amount: remaining,
  })
}
function doBatchMatch() {
  const targets = selected.value.filter(isMatchable)
  if (!targets.length) { ElMessage.warning('请勾选待收/部分已收/逾期收租单'); return }
  openCash('batch', { ids: targets.map((b) => b.id), title: '批量核销', summary: `${targets.length} 张 · 合计 ${money(selectedSum.value)}（按各单剩余应收全额）` })
}

// ---- V140: 同客户多合同合并打款 FIFO 自动拆单 + 预收多期一键核销 ----
const customers = ref<CustomerPoolItem[]>([])
const fifo = reactive<{
  show: boolean
  customerId?: number
  receivedAmount: number
  bankSerial: string
  proofFileIds: number[]
  includeUnbilledSchedules: boolean
  remark: string
  saving: boolean
  result: CustomerFifoMatchResult | null
}>({
  show: false,
  customerId: undefined,
  receivedAmount: 0,
  bankSerial: '',
  proofFileIds: [],
  includeUnbilledSchedules: true,
  remark: '',
  saving: false,
  result: null,
})
async function openFifoDialog() {
  fifo.result = null
  fifo.customerId = filters.customerId || undefined
  fifo.receivedAmount = selectedSum.value > 0 ? Math.round(selectedSum.value * 100) / 100 : 0
  fifo.bankSerial = ''
  fifo.proofFileIds = []
  fifo.includeUnbilledSchedules = true
  fifo.remark = ''
  fifo.show = true
  if (!customers.value.length) {
    const res = await fetchCustomerPool({ page: 1, size: 200 }).catch(() => ({ records: [] as CustomerPoolItem[] }))
    customers.value = res.records || []
  }
}
const canSubmitFifo = computed(() =>
  !!fifo.customerId && fifo.receivedAmount > 0 && (fifo.proofFileIds.length > 0 || fifo.bankSerial.trim().length > 0))
function onFifoReceiptRecognized(data: RecognizedReceipt) {
  if (data.amount && data.amount > 0) fifo.receivedAmount = Number(data.amount)
  if (data.bankSerial && !fifo.bankSerial) fifo.bankSerial = data.bankSerial
}
async function submitFifoMatch() {
  if (!canSubmitFifo.value || !fifo.customerId) {
    ElMessage.warning('请选择客户、填写实收金额，并提供回单图片或银行流水号（二选一）')
    return
  }
  fifo.saving = true
  try {
    const res = await customerFifoMatch({
      customerId: fifo.customerId,
      receivedAmount: fifo.receivedAmount,
      bankSerial: fifo.bankSerial.trim() || undefined,
      proofFileIds: fifo.proofFileIds.length ? fifo.proofFileIds : undefined,
      includeUnbilledSchedules: fifo.includeUnbilledSchedules,
      remark: fifo.remark.trim() || undefined,
    })
    fifo.result = res
    ElMessage.success(`FIFO 拆单核销完成：共核销 ${res.matchedBillCount} 笔（预收生单 ${res.autoGeneratedBillCount} 笔），已分配 ${money(res.totalAllocated)}`)
    loadBills(); loadCashCheck()
  } finally {
    fifo.saving = false
  }
}

// ---- 销项发票登记 ----
const invDlg = ref(false)
const invSaving = ref(false)
const invForm = reactive<{ bill?: BillItem; invoiceNo: string; invoiceDate: string; invoiceAmount: number; invoiceTaxPct: number }>({
  bill: undefined, invoiceNo: '', invoiceDate: '', invoiceAmount: 0, invoiceTaxPct: 3,
})
function openInvoiceDlg(row: BillItem) {
  Object.assign(invForm, {
    bill: row,
    invoiceNo: row.invoiceNo || '',
    invoiceDate: row.invoiceDate || new Date().toISOString().slice(0, 10),
    invoiceAmount: Number(row.invoiceAmount ?? row.receivedAmount ?? row.amount ?? 0),
    invoiceTaxPct: row.invoiceTaxRate != null ? Math.round(row.invoiceTaxRate * 10000) / 100 : 3,
  })
  invDlg.value = true
}
function onReceiptRecognized(data: RecognizedReceipt) {
  if (data.amount && data.amount > 0 && (cash.mode === 'match' || cash.mode === 'refund')) {
    cash.amount = Number(data.amount)
  }
}
function onInvoiceRecognized(data: RecognizedInvoice) {
  if (data.invoiceNo) invForm.invoiceNo = data.invoiceNo
  if (data.issueDate) invForm.invoiceDate = data.issueDate
  if (data.totalAmount && data.totalAmount > 0) invForm.invoiceAmount = Number(data.totalAmount)
  if (data.taxRate != null && data.taxRate >= 0) {
    invForm.invoiceTaxPct = data.taxRate <= 1 ? Math.round(data.taxRate * 10000) / 100 : Number(data.taxRate)
  }
}
async function submitBillInvoice() {
  if (!invForm.bill || !invForm.invoiceNo.trim()) { ElMessage.warning('发票号码必填'); return }
  invSaving.value = true
  try {
    await issueBillInvoice(invForm.bill.id, {
      invoiceNo: invForm.invoiceNo.trim(),
      invoiceDate: invForm.invoiceDate || undefined,
      invoiceAmount: invForm.invoiceAmount,
      invoiceTaxRate: Math.round(invForm.invoiceTaxPct * 10000) / 1000000,
    })
    invDlg.value = false
    ElMessage.success('销项发票已登记')
    loadBills(); loadCashCheck()
  } finally {
    invSaving.value = false
  }
}

// ---- 红冲 / 退款 ----
async function doReverse(row: BillItem) {
  const { value } = await ElMessageBox.prompt(`红冲 ${row.billNo}(P0-F:原子+幂等+锁账守卫)· 原因`, '红冲', { inputType: 'textarea' })
  const impact = await reverseBill(row.id, { reason: value })
  ElMessageBox.alert(impact.items.map((i) => '· ' + i).join('<br/>'), `红冲影响清单(记账期 ${impact.accountPeriod})`, { dangerouslyUseHTMLString: true })
  loadBills(); loadCashCheck()
}
function doRefund(row: BillItem) {
  openCash('refund', { bill: row, title: '退款', summary: `${row.billNo} · 已收 ${money(row.receivedAmount)}`, amount: Number(row.receivedAmount || row.amount) })
}

// ---- 钱该动没动稽核 ----
const cashCheck = ref<CashCheck | null>(null)
async function loadCashCheck() { cashCheck.value = await fetchCashCheck() }

// ---- 逾期案 ----
const overdue = ref<OverdueItem[]>([])
const overdueLoading = ref(false)
const overdueStatus = ref('')
async function loadOverdue() {
  overdueLoading.value = true
  try {
    const params: Record<string, any> = { page: 1, size: 100 }
    if (overdueStatus.value) params.status = overdueStatus.value
    const res = await fetchOverdue(params)
    overdue.value = res.records
  } finally {
    overdueLoading.value = false
  }
}
async function doScan() {
  const r = await runScan()
  ElMessage.success(`逾期检测:标逾期 ${r.marked} 单 · 开案 ${r.opened} 个`)
  loadOverdue(); loadBills(); loadCashCheck()
}
async function askOwnerDeadline(title: string): Promise<{ owner: string; deadline?: string }> {
  const { value } = await ElMessageBox.prompt(`${title} · 裁决人(必填)`, title, { inputValue: '财务' })
  return { owner: value }
}
async function stepExtend(c: OverdueItem) {
  const { owner } = await askOwnerDeadline('延期')
  const { value } = await ElMessageBox.prompt('展期天数', '延期', { inputValue: '10', inputPattern: /^\d+$/ })
  await overdueExtend(c.id, { owner, days: Number(value), reason: '协商展期' })
  ElMessage.success('已延期'); loadOverdue()
}
async function stepPenalty(c: OverdueItem) {
  const { owner } = await askOwnerDeadline('罚息')
  await overduePenalty(c.id, { owner })
  ElMessage.success('已计罚息单'); loadOverdue(); loadBills()
}
async function stepLock(c: OverdueItem) {
  const { owner } = await askOwnerDeadline('锁机')
  await overdueLock(c.id, { owner, reason: '物权主张' })
  ElMessage.success('已锁机(物权在我方)'); loadOverdue()
}
async function stepRepossess(c: OverdueItem) {
  await ElMessageBox.confirm('收回:生成收回单 + 设备转「收回待处置」+ 结案?', '收回', { type: 'warning' })
  const { owner } = await askOwnerDeadline('收回')
  await overdueRepossess(c.id, { owner, reason: '长期逾期收回' })
  ElMessage.success('已收回 · 设备转收回待处置'); loadOverdue(); loadBills()
}
function stepRepay(c: OverdueItem) {
  openCash('repay', { caseId: c.id, title: '还款恢复', summary: `核销逾期单 ${c.billNo} 并关闭本案` })
}

onMounted(() => {
  if (typeof route.query.status === 'string' && route.query.status) {
    filters.status = route.query.status
  }
  if (typeof route.query.invoiceStatus === 'string' && route.query.invoiceStatus) {
    filters.invoiceStatus = route.query.invoiceStatus
  }
  const cid = Number(route.query.customerId)
  if (cid) {
    filters.customerId = cid
    customerName.value = String(route.query.customerName || `客户#${cid}`)
  }
  const ctId = Number(route.query.contractId)
  if (ctId) {
    filters.contractId = ctId
    contractNo.value = String(route.query.contractNo || `合同#${ctId}`)
  }
  loadBills(); loadCashCheck(); loadOverdue()
})
</script>

<template>
  <div class="rent-page">
    <!-- 钱该动没动稽核带 -->
    <el-card shadow="never" class="audit-bar" v-if="cashCheck">
      <span class="audit-title">💰 钱该动没动稽核</span>
      <el-tag :type="cashCheck.billNotGenerated ? 'danger' : 'success'" size="small">到期未生成单 {{ cashCheck.billNotGenerated }}</el-tag>
      <el-tag :type="cashCheck.receivedNotMatched ? 'danger' : 'success'" size="small">已到账未核销 {{ cashCheck.receivedNotMatched }}</el-tag>
      <el-tag :type="cashCheck.matchedNoVoucher ? 'warning' : 'success'" size="small">已核销缺凭证 {{ cashCheck.matchedNoVoucher }}</el-tag>
      <el-tag :type="cashCheck.matchedNoProof ? 'warning' : 'success'" size="small">已核销无回单 {{ cashCheck.matchedNoProof }}</el-tag>
      <el-tag :type="cashCheck.pendingInvoice ? 'warning' : 'success'" size="small">待开销项票 {{ cashCheck.pendingInvoice ?? 0 }}</el-tag>
      <el-tag v-if="cashCheck.overdueInvoice" type="danger" size="small">超期未开票 {{ cashCheck.overdueInvoice }}</el-tag>
      <el-tag :type="cashCheck.allClear ? 'success' : 'info'" size="small">{{ cashCheck.allClear ? '✓ 全清' : '有待办' }}</el-tag>
      <el-popover v-if="!cashCheck.allClear" trigger="hover" width="440" placement="bottom">
        <template #reference><el-button link type="primary" size="small">明细</el-button></template>
        <div class="audit-detail">
          <div v-if="cashCheck.billNotGeneratedDetail.length"><b>到期未生成单</b><div v-for="(d,i) in cashCheck.billNotGeneratedDetail" :key="'a'+i">· {{ d }}</div></div>
          <div v-if="cashCheck.receivedNotMatchedDetail.length"><b>已到账未核销</b><div v-for="(d,i) in cashCheck.receivedNotMatchedDetail" :key="'b'+i">· {{ d }}</div></div>
          <div v-if="cashCheck.matchedNoVoucherDetail.length"><b>已核销缺凭证(待 M3)</b><div v-for="(d,i) in cashCheck.matchedNoVoucherDetail.slice(0,8)" :key="'c'+i">· {{ d }}</div></div>
          <div v-if="cashCheck.matchedNoProofDetail?.length"><b>已核销无回单(可补传)</b><div v-for="(d,i) in cashCheck.matchedNoProofDetail.slice(0,8)" :key="'d'+i">· {{ d }}</div></div>
          <div v-if="cashCheck.overdueInvoiceDetail?.length"><b style="color:#f56c6c">超期未开销项票</b><div v-for="(d,i) in cashCheck.overdueInvoiceDetail.slice(0,8)" :key="'e'+i">· {{ d }}</div></div>
          <div v-if="cashCheck.pendingInvoiceDetail?.length"><b>待开销项票</b><div v-for="(d,i) in cashCheck.pendingInvoiceDetail.slice(0,8)" :key="'f'+i">· {{ d }}</div></div>
        </div>
      </el-popover>
    </el-card>

    <el-tabs v-model="tab">
      <!-- ============ 收租单 · 批量核销 ============ -->
      <el-tab-pane label="收租单 · 批量核销" name="bills">
        <div class="toolbar">
          <el-select v-model="filters.status" placeholder="状态" clearable size="small" style="width:110px" @change="loadBills">
            <el-option v-for="s in statuses" :key="s" :label="s" :value="s" />
          </el-select>
          <el-select v-model="filters.billKind" placeholder="性质" clearable size="small" style="width:105px" @change="loadBills">
            <el-option v-for="k in kinds" :key="k" :label="k" :value="k" />
          </el-select>
          <el-select v-model="filters.invoiceStatus" placeholder="销项票态" clearable size="small" style="width:110px" @change="loadBills">
            <el-option label="待开票" value="待开票" />
            <el-option label="已开票" value="已开票" />
            <el-option label="未开票" value="未开票" />
          </el-select>
          <el-button size="small" @click="loadBills">查询</el-button>
          <el-tag v-if="filters.customerId" size="small" closable @close="clearCustomer">只看客户：{{ customerName }}</el-tag>
          <el-tag v-if="filters.contractId" size="small" type="warning" closable @close="clearContract">只看合同：{{ contractNo }}</el-tag>
          <el-button size="small" type="primary" @click="doGen">⏱ 生成到期收租单(T-3)</el-button>
          <el-button v-if="canFinance" size="small" type="success" :disabled="!selectableCount" @click="doBatchMatch">
            ✓ 批量核销{{ selectableCount ? `(${selectableCount}张 · ${money(selectedSum)})` : '' }}
          </el-button>
          <el-button v-if="canFinance" size="small" type="warning" @click="openFifoDialog">
            ⚡ 合并打款 / 预收多期 (FIFO)
          </el-button>
          <span class="total">共 {{ total }} 张</span>
        </div>

        <el-table :data="bills" v-loading="loading" size="small" border @selection-change="onSelect">
          <el-table-column type="selection" width="42" :selectable="isMatchable" />
          <el-table-column prop="billNo" label="收租单号" min-width="175" show-overflow-tooltip />
          <el-table-column prop="contractNo" label="合同" width="140" show-overflow-tooltip />
          <el-table-column prop="customerName" label="客户" width="110" show-overflow-tooltip />
          <el-table-column prop="periodNo" label="期" width="52" />
          <el-table-column prop="dueDate" label="到期日" width="105" />
          <el-table-column label="应收" width="95"><template #default="{ row }"><span :class="{ neg: row.amount < 0 }">{{ money(row.amount) }}</span></template></el-table-column>
          <el-table-column label="已收" width="90"><template #default="{ row }">{{ money(row.receivedAmount) }}</template></el-table-column>
          <el-table-column label="状态" width="95"><template #default="{ row }">
            <el-tag :type="statusType[row.status] || 'info'" size="small">{{ row.status }}</el-tag>
            <el-tag v-if="row.overdue" type="danger" size="small" effect="plain" style="margin-left:2px">逾{{ row.overdueDays }}d</el-tag>
          </template></el-table-column>
          <el-table-column label="销项发票" width="135"><template #default="{ row }">
            <template v-if="row.billKind === '正常' && row.status !== '红冲'">
              <el-tag :type="isInvoiceOverdue(row) ? 'danger' : (invoiceStatusType[row.invoiceStatus || '未开票'] || 'info')" size="small" effect="plain">
                {{ isInvoiceOverdue(row) ? '超期未开票' : (row.invoiceStatus || '未开票') }}
              </el-tag>
              <div v-if="row.invoiceNo" class="muted">{{ row.invoiceNo }}</div>
              <div v-else-if="row.invoiceStatus === '待开票' && row.invoiceDueDate" class="muted">限 {{ row.invoiceDueDate }}</div>
            </template>
            <span v-else class="muted">—</span>
          </template></el-table-column>
          <el-table-column label="性质" width="65"><template #default="{ row }"><el-tag :type="kindType[row.billKind]" size="small" effect="plain">{{ row.billKind }}</el-tag></template></el-table-column>
          <el-table-column label="回单" width="75"><template #default="{ row }">
            <el-link v-if="row.proofCount" type="primary" @click="openBillProof(row)">📎 {{ row.proofCount }}</el-link>
            <el-tag v-else-if="row.status === '已核销' && (row.billKind === '正常' || row.billKind === '罚息')" type="warning" size="small" effect="plain" style="cursor:pointer" @click="openBillProof(row)">无回单</el-tag>
            <span v-else>—</span>
          </template></el-table-column>
          <el-table-column label="操作" width="210" fixed="right"><template #default="{ row }">
            <el-button v-if="canFinance && isMatchable(row)" link type="success" size="small" @click="doMatch(row)">{{ row.status === '部分已收' ? '续核销' : '核销' }}</el-button>
            <el-button v-if="canFinance && row.billKind === '正常' && (row.status === '已核销' || row.status === '部分已收') && row.invoiceStatus !== '已开票'" link type="primary" size="small" @click="openInvoiceDlg(row)">登记开票</el-button>
            <el-button v-if="row.status !== '红冲' && row.billKind !== '红冲' && row.billKind !== '退款'" link type="warning" size="small" @click="doReverse(row)">红冲</el-button>
            <el-button v-if="canFinance && row.status === '已核销' && row.billKind === '正常'" link type="info" size="small" @click="doRefund(row)">退款</el-button>
          </template></el-table-column>
        </el-table>
        <p class="tip">勾选待收/逾期单 → 批量核销;红冲走 P0-F(原子事务 + reverses_id 唯一幂等键 + 锁账守卫),返回影响清单。收入为简化流水,凭证待 M3。</p>
      </el-tab-pane>

      <!-- ============ 逾期 · 三步走 ============ -->
      <el-tab-pane label="逾期案 · 三步走" name="overdue">
        <div class="toolbar">
          <el-select v-model="overdueStatus" placeholder="案态" clearable size="small" style="width:110px" @change="loadOverdue">
            <el-option label="开启" value="开启" /><el-option label="关闭" value="关闭" />
          </el-select>
          <el-button size="small" @click="loadOverdue">查询</el-button>
          <el-button size="small" type="danger" @click="doScan">🔍 逾期检测(扫过期未付·自动开案)</el-button>
        </div>
        <el-table :data="overdue" v-loading="overdueLoading" size="small" border>
          <el-table-column prop="billNo" label="逾期收租单" min-width="170" show-overflow-tooltip />
          <el-table-column prop="contractNo" label="合同" width="140" show-overflow-tooltip />
          <el-table-column prop="customerName" label="客户" width="100" show-overflow-tooltip />
          <el-table-column label="当前步" width="80"><template #default="{ row }"><el-tag :type="stepType[row.step]" size="small">{{ row.step }}</el-tag></template></el-table-column>
          <el-table-column label="案态" width="70"><template #default="{ row }"><el-tag :type="row.status === '开启' ? 'danger' : 'success'" size="small">{{ row.status }}</el-tag></template></el-table-column>
          <el-table-column label="累计罚息" width="90"><template #default="{ row }">{{ money(row.penaltyAmount) }}</template></el-table-column>
          <el-table-column prop="owner" label="裁决人" width="80" />
          <el-table-column prop="deadline" label="期限" width="110" />
          <el-table-column prop="nextAction" label="下一步" min-width="150" show-overflow-tooltip />
          <el-table-column label="三步走处置" width="270" fixed="right"><template #default="{ row }">
            <template v-if="row.status === '开启'">
              <el-button link type="info" size="small" @click="stepExtend(row)">延期</el-button>
              <el-button link type="warning" size="small" @click="stepPenalty(row)">罚息</el-button>
              <el-button link type="danger" size="small" @click="stepLock(row)">锁机</el-button>
              <el-button link type="danger" size="small" @click="stepRepossess(row)">收回</el-button>
              <el-button v-if="canFinance" link type="success" size="small" @click="stepRepay(row)">还款恢复</el-button>
            </template>
            <span v-else class="muted">已结案</span>
          </template></el-table-column>
        </el-table>
        <p class="tip">内外一视同仁,物权在我方。延期→罚息(按 rule 罚息率计罚息单)→锁机(物权主张)→收回(生成收回单+设备转收回待处置)。还款到账即关案恢复;每案必裁决人 + 期限。</p>
      </el-tab-pane>
    </el-tabs>

    <!-- 收付款登记:回单图片或银行流水号二选一，支持同窗同步登记 3% 销项专票 -->
    <el-dialog v-model="cash.show" :title="cash.title" width="540px" destroy-on-close>
      <el-form label-width="115px" size="small">
        <el-form-item label="单据">{{ cash.summary }}</el-form-item>
        <el-form-item v-if="cash.mode === 'match'" label="本次实收(元)">
          <el-input-number v-model="cash.amount" :min="0.01" :precision="2" controls-position="right" style="width:200px" />
          <span class="muted" style="margin-left:8px">少于剩余应收将记「部分已收」</span>
        </el-form-item>
        <el-form-item v-if="cash.mode === 'refund'" label="退款金额">
          <el-input-number v-model="cash.amount" :min="0.01" :precision="2" controls-position="right" style="width:180px" />
        </el-form-item>
        <el-form-item v-if="cash.mode === 'match' || cash.mode === 'batch'" label="银行流水号">
          <el-input v-model="cash.bankSerial" placeholder="填网银流水号可免传回单图（与下方回单二选一）" />
        </el-form-item>
        <el-form-item :label="cash.mode === 'refund' ? '退款回单' : '收款回单'" :required="cash.mode === 'refund' || cash.mode === 'repay'">
          <ProofUploader v-model="cash.proofFileIds" recognize-kind="receipt" @recognized="onReceiptRecognized" />
          <div class="muted" style="margin-top:4px">上传银行回单图片/PDF 时自动 OCR 识别并回填实收金额（核销时与上方银行流水号二选一）</div>
        </el-form-item>
        <template v-if="cash.mode === 'match'">
          <el-divider content-position="left" style="margin:12px 0">同窗顺手登记 3% 销项专票（可选 · 留空则进入待开票队列）</el-divider>
          <el-form-item label="3% 销项发票号">
            <el-input v-model="cash.invoiceNo" placeholder="已开票可直接填写票号，一窗办结收款+凭证+开票" />
          </el-form-item>
          <el-form-item v-if="cash.invoiceNo.trim()" label="开票日期">
            <el-date-picker v-model="cash.invoiceDate" type="date" value-format="YYYY-MM-DD" style="width:180px" />
          </el-form-item>
        </template>
      </el-form>
      <template #footer>
        <el-button @click="cash.show = false">取消</el-button>
        <el-button type="primary" :disabled="!canSubmitCash" :loading="cash.saving" @click="submitCash">确认</el-button>
      </template>
    </el-dialog>

    <!-- 销项发票登记 -->
    <el-dialog v-model="invDlg" title="登记销项发票（开给客户的租金专票）" width="520px">
      <el-form label-width="100px">
        <el-form-item label="拍照/PDF识别">
          <SnapRecognize kind="invoice" label="拍照识别发票" @recognized="onInvoiceRecognized" />
        </el-form-item>
        <el-form-item label="收租单">{{ invForm.bill?.billNo }}</el-form-item>
        <el-form-item label="发票号码" required><el-input v-model="invForm.invoiceNo" placeholder="20位电子专票号码" /></el-form-item>
        <el-form-item label="开票日期"><el-date-picker v-model="invForm.invoiceDate" type="date" value-format="YYYY-MM-DD" style="width:180px" /></el-form-item>
        <el-form-item label="开票金额(元)"><el-input-number v-model="invForm.invoiceAmount" :min="0.01" :precision="2" controls-position="right" style="width:180px" /></el-form-item>
        <el-form-item label="税率(%)"><el-input-number v-model="invForm.invoiceTaxPct" :min="0" :max="100" :precision="2" controls-position="right" style="width:140px" /></el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="invDlg = false">取消</el-button>
        <el-button type="primary" :loading="invSaving" @click="submitBillInvoice">确认登记</el-button>
      </template>
    </el-dialog>
    <ProofViewer v-model="billProof.show" biz-type="rent_bill" :biz-id="billProof.id" :title="billProof.title"
      :can-supplement="canFinance" @changed="loadBills(); loadCashCheck()" />

    <!-- V140: 同客户多合同合并打款 FIFO 自动拆单 + 预收多期一键核销 -->
    <el-dialog v-model="fifo.show" title="⚡ 同客户多合同合并打款 FIFO 自动拆单 / 预收多期" width="660px" destroy-on-close>
      <el-alert
        type="info"
        :closable="false"
        style="margin-bottom: 12px"
        title="适用于同一客户将多份合同租金合并一笔打款，或提前连缴多期：按到期日先后自动跨合同 FIFO 拆单核销；若金额大于已出账单，自动穿透生成后续期次收租单并过账双账凭证。"
      />
      <el-form label-width="125px" size="small">
        <el-form-item label="承租客户" required>
          <el-select v-model="fifo.customerId" filterable placeholder="选择承租客户" style="width: 100%">
            <el-option v-for="c in customers" :key="c.id" :label="c.name" :value="c.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="合并实收总额(元)" required>
          <el-input-number v-model="fifo.receivedAmount" :min="0.01" :precision="2" controls-position="right" style="width: 220px" />
          <span class="muted" style="margin-left: 8px">如货架+播种墙合打 ¥16,436.18</span>
        </el-form-item>
        <el-form-item label="银行流水号">
          <el-input v-model="fifo.bankSerial" placeholder="填网银流水号可免传回单图（与下方回单二选一）" />
        </el-form-item>
        <el-form-item label="收款回单图片">
          <ProofUploader v-model="fifo.proofFileIds" recognize-kind="receipt" @recognized="onFifoReceiptRecognized" />
        </el-form-item>
        <el-form-item label="预收穿透未生单">
          <el-switch v-model="fifo.includeUnbilledSchedules" active-text="开启：余款自动生成后续期次收租单并核销" inactive-text="仅冲抵已生成收租单" />
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="fifo.remark" placeholder="如：客户12月合并支付货架+播种墙两期租金" />
        </el-form-item>
      </el-form>

      <div v-if="fifo.result" style="margin-top: 12px">
        <el-divider content-position="left">拆单核销结果明细（共 {{ fifo.result.matchedBillCount }} 笔 · 实分 {{ money(fifo.result.totalAllocated) }} · 余款 {{ money(fifo.result.remainingUnallocated) }}）</el-divider>
        <el-table :data="fifo.result.allocations" size="small" border>
          <el-table-column prop="contractNo" label="租赁合同" min-width="150" show-overflow-tooltip />
          <el-table-column prop="periodNo" label="期" width="48" align="center" />
          <el-table-column prop="dueDate" label="到期日" width="100" />
          <el-table-column label="本次拆单额" width="105" align="right">
            <template #default="{ row }">{{ money(row.allocatedAmount) }}</template>
          </el-table-column>
          <el-table-column label="状态" width="90" align="center">
            <template #default="{ row }">
              <el-tag :type="statusType[row.statusAfter] || 'info'" size="small">{{ row.statusAfter }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="来源" width="85" align="center">
            <template #default="{ row }">
              <el-tag v-if="row.autoGeneratedBill" type="warning" size="small" effect="plain">预收生单</el-tag>
              <span v-else class="muted">已有账单</span>
            </template>
          </el-table-column>
        </el-table>
      </div>

      <template #footer>
        <el-button @click="fifo.show = false">关闭</el-button>
        <el-button type="primary" :disabled="!canSubmitFifo" :loading="fifo.saving" @click="submitFifoMatch">确认执行 FIFO 拆单核销</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.rent-page { padding: 4px; }
.audit-bar { margin-bottom: 10px; }
.audit-bar :deep(.el-card__body) { padding: 8px 12px; display: flex; align-items: center; gap: 10px; }
.audit-title { font-weight: 600; }
.audit-detail { font-size: 12px; line-height: 1.7; }
.audit-detail b { color: #e6a23c; }
.toolbar { display: flex; align-items: center; gap: 8px; margin-bottom: 10px; flex-wrap: wrap; }
.toolbar .total { margin-left: auto; font-size: 12px; color: #666; }
.tip { font-size: 12px; color: #999; margin-top: 8px; }
.neg { color: #e6a23c; }
.muted { color: #bbb; font-size: 12px; }
</style>
