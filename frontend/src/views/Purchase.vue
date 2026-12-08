<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  fetchPurchases, fetchPurchaseDetail, createPurchaseOrder, receivePurchase, returnPurchase,
  editPurchaseHeader, replacePurchaseItems, editPayable, payPayable, unpayPayable,
  bindPurchaseContract, recordPurchaseAcceptance,
  type PurchaseListItem, type PurchaseDetail, type PayableLine,
} from '@/api/purchase'
import { fetchAssets, type AssetListItem } from '@/api/asset'
import { fetchCustomerPool, type CustomerPoolItem } from '@/api/customer'
import { fetchSupplierPool } from '@/api/supplier'
import { fetchContracts, fetchContractPaymentTerms, type ContractListItem,
  type ContractPaymentTermView } from '@/api/contract'
import ProofUploader from '@/components/payproof/ProofUploader.vue'
import ProofViewer from '@/components/payproof/ProofViewer.vue'
import ModuleTabBar from '@/components/ModuleTabBar.vue'
import { PURCHASE_MODULE_TABS } from '@/utils/moduleTabs'

const route = useRoute()
const router = useRouter()

const activeTab = ref('list')
const list = ref<PurchaseListItem[]>([])
const filters = reactive<{ status: string; keyword: string }>({ status: '', keyword: '' })
const statusTag: Record<string, string> = { 已入库: 'success', 已下单: 'warning', 已红冲: 'danger' }
const payTag: Record<string, string> = { 已付: 'success', 待付: 'warning', 红冲: 'danger' }

async function loadList() {
  const params: Record<string, any> = { page: 1, size: 100 }
  if (filters.status) params.status = filters.status
  if (filters.keyword) params.keyword = filters.keyword
  const res = await fetchPurchases(params)
  list.value = res.records
}

// ---- 详情 ----
const detail = ref<PurchaseDetail | null>(null)
async function openDetail(id: number) {
  detail.value = await fetchPurchaseDetail(id)
  activeTab.value = 'detail'
}

// ---- 下单:支持先签后采(选合同)与先采后签(不选合同,填意向客户/选未签约设备) ----
const orderDlg = ref(false)
const oForm = reactive<Record<string, any>>({
  no: '', contractId: undefined, intendedCustomerId: undefined,
  remark: '', expectReceiveDate: '',
  warrantyYears: 5, deliveryAddress: '', deliveryContact: '', weighTons: undefined,
})
const contracts = ref<ContractListItem[]>([])
const contractsLoading = ref(false)
const customers = ref<CustomerPoolItem[]>([])
const candidateAssets = ref<AssetListItem[]>([])
const assetsLoading = ref(false)
const pickedAssets = ref<AssetListItem[]>([])

async function loadCustomers() {
  customers.value = (await fetchCustomerPool({ page: 1, size: 500 })).records
}
async function loadContracts() {
  contractsLoading.value = true
  try {
    contracts.value = (await fetchContracts({ page: 1, size: 200 })).records.filter((c) => c.status !== '已作废')
  } finally {
    contractsLoading.value = false
  }
}
async function loadCandidateAssets(contractId?: number) {
  candidateAssets.value = []
  pickedAssets.value = []
  loadOrderPayTerms(contractId)
  assetsLoading.value = true
  try {
    if (contractId) {
      candidateAssets.value = (await fetchAssets({ contractId, page: 1, size: 500 })).records
    } else {
      // 先采后签：加载状态为采购/投放且尚未签约的设备
      const all = (await fetchAssets({ page: 1, size: 500 })).records
      candidateAssets.value = all.filter((a) => !a.contractId && (a.status === '采购' || a.status === '投放'))
    }
  } finally {
    assetsLoading.value = false
  }
}
/** 继承的合同付款方式(只读:付款方式以合同为唯一真相源,V118) */
const orderPayView = ref<ContractPaymentTermView | null>(null)
async function loadOrderPayTerms(contractId?: number) {
  orderPayView.value = null
  if (!contractId) return
  orderPayView.value = await fetchContractPaymentTerms(contractId)
}
/** 预计付款金额合计 = 勾选设备的合同价合计 */
const orderTotal = computed(() => pickedAssets.value.reduce((s, a) => s + Number(a.purchasePrice || 0), 0))
const unavailableTip = (row: AssetListItem) => (row.purchasePrice == null ? '该设备没有合同价，请先在设备台账或合同清单里填价格' : '')
async function openOrder() {
  Object.assign(oForm, {
    no: '', contractId: undefined, intendedCustomerId: undefined,
    remark: '', expectReceiveDate: '',
    warrantyYears: 5, deliveryAddress: '', deliveryContact: '', weighTons: undefined,
  })
  candidateAssets.value = []
  pickedAssets.value = []
  orderPayView.value = null
  orderDlg.value = true
  await Promise.all([
    contracts.value.length ? null : loadContracts(),
    customers.value.length ? null : loadCustomers(),
  ])
  await loadCandidateAssets(undefined)
}
async function submitOrder() {
  if (!oForm.no) { ElMessage.warning('采购单号必填'); return }
  if (!pickedAssets.value.length) { ElMessage.warning('请在下方勾选要采购的设备'); return }
  const noPrice = pickedAssets.value.filter((a) => a.purchasePrice == null)
  if (noPrice.length) { ElMessage.warning(`有 ${noPrice.length} 台设备没有合同价，请先填价格`); return }
  await createPurchaseOrder({
    no: oForm.no,
    contractId: oForm.contractId || undefined,
    intendedCustomerId: oForm.intendedCustomerId || undefined,
    remark: oForm.remark,
    expectReceiveDate: oForm.expectReceiveDate || undefined,
    warrantyYears: oForm.warrantyYears ?? undefined,
    deliveryAddress: oForm.deliveryAddress || undefined,
    deliveryContact: oForm.deliveryContact || undefined,
    weighTons: oForm.weighTons ?? undefined,
    items: pickedAssets.value.map((a) => ({ assetId: a.id })),
  })
  ElMessage.success(oForm.contractId
    ? '采购下单成功（已按合同付款方式一次生成全部阶段的应付）'
    : '先采后签采购单已创建（可待租赁合同签约后再补绑合同）')
  orderDlg.value = false
  loadList()
}

// ---- 补绑租赁合同（先采后签） ----
const bindDlg = ref(false)
const bindSaving = ref(false)
const bindContractId = ref<number | undefined>(undefined)
async function openBindContract() {
  bindContractId.value = undefined
  if (!contracts.value.length) await loadContracts()
  bindDlg.value = true
}
async function submitBindContract() {
  if (!detail.value || !bindContractId.value) { ElMessage.warning('请选择租赁合同'); return }
  bindSaving.value = true
  try {
    detail.value = await bindPurchaseContract(detail.value.id, bindContractId.value)
    bindDlg.value = false
    ElMessage.success('已补绑租赁合同，相关设备已自动关联')
    loadList()
  } finally {
    bindSaving.value = false
  }
}

// ---- 登记验收 / 资料审核 / 质保 ----
const accDlg = ref(false)
const accSaving = ref(false)
const accForm = reactive<Record<string, any>>({
  acceptanceDate: '', auditPassDate: '', warrantyYears: 5, weighTons: undefined,
  deliveryAddress: '', deliveryContact: '',
})
function openAcceptance() {
  const d = detail.value
  if (!d) return
  Object.assign(accForm, {
    acceptanceDate: d.acceptanceDate || new Date().toISOString().slice(0, 10),
    auditPassDate: d.auditPassDate || '',
    warrantyYears: d.warrantyYears ?? 5,
    weighTons: d.weighTons ?? undefined,
    deliveryAddress: d.deliveryAddress || '',
    deliveryContact: d.deliveryContact || '',
  })
  accDlg.value = true
}
async function submitAcceptance() {
  if (!detail.value) return
  accSaving.value = true
  try {
    detail.value = await recordPurchaseAcceptance(detail.value.id, {
      acceptanceDate: accForm.acceptanceDate || undefined,
      auditPassDate: accForm.auditPassDate || undefined,
      warrantyYears: accForm.warrantyYears ?? undefined,
      weighTons: accForm.weighTons ?? undefined,
      deliveryAddress: accForm.deliveryAddress || undefined,
      deliveryContact: accForm.deliveryContact || undefined,
    })
    accDlg.value = false
    ElMessage.success('验收/审核及质保已登记，对应月结/验收应付到期日已兑现')
    loadList()
  } finally {
    accSaving.value = false
  }
}
async function doReceive(row: PurchaseListItem) {
  await ElMessageBox.confirm(`入库将给单上的设备登记入库，并按付款条件逐台生成「入库」阶段应付，确认？`, '采购入库', { type: 'warning' })
  await receivePurchase(row.id)
  ElMessage.success('已入库（设备回写入库留痕 + 应付凭证）')
  loadList()
}
async function doReturn(row: PurchaseListItem) {
  try {
    const r = await ElMessageBox.prompt('退货红冲原因（敏感·供应链/老板）', '退货红冲', { inputPlaceholder: '如到货不符' })
    await returnPurchase(row.id, { reason: r.value })
    ElMessage.success('已退货红冲')
    loadList()
  } catch { /* cancelled or 403 */ }
}
function money(v?: number) { return v == null ? '🔒' : '¥' + v.toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 }) }

function goAsset(id?: number) {
  if (id) router.push({ path: '/asset', query: { id: String(id) } })
}
/** 跳合同 · 租金计划 */
function goContract(contractId?: number) {
  if (contractId) router.push({ path: '/contract', query: { id: String(contractId) } })
}
/** 跳收租 · 收租单，按合同过滤 */
function goRent(contractId?: number, contractNo?: string) {
  if (!contractId) return
  router.push({ path: '/rent', query: { contractId: String(contractId), contractNo: contractNo || '' } })
}

// ==================== 整单编辑（V120） ====================
const canEdit = computed(() => !!detail.value && detail.value.status !== '已红冲')

// ---- 单头 ----
const hdrDlg = ref(false)
const hdrSaving = ref(false)
const hdrForm = reactive<Record<string, any>>({
  no: '', supplierId: undefined, orderDate: '', expectReceiveDate: '', receiveDate: '', remark: '',
})
function openHdrEdit() {
  const d = detail.value
  if (!d) return
  Object.assign(hdrForm, {
    no: d.no, supplierId: d.supplierId, orderDate: d.orderDate || '',
    expectReceiveDate: d.expectReceiveDate || '', receiveDate: d.receiveDate || '', remark: d.remark || '',
  })
  hdrDlg.value = true
  if (!suppliers.value.length) loadSuppliers()
}
async function submitHdr() {
  if (!detail.value) return
  hdrSaving.value = true
  try {
    detail.value = await editPurchaseHeader(detail.value.id, {
      no: hdrForm.no,
      supplierId: hdrForm.supplierId,
      orderDate: hdrForm.orderDate || undefined,
      expectReceiveDate: hdrForm.expectReceiveDate || undefined,
      receiveDate: hdrForm.receiveDate || undefined,
      remark: hdrForm.remark,
    })
    hdrDlg.value = false
    ElMessage.success('单头已保存（预估到期日已按新的预计入库日重算）')
    loadList()
  } finally {
    hdrSaving.value = false
  }
}

// ---- 供应商下拉 ----
const suppliers = ref<{ id: number; name: string }[]>([])
async function loadSuppliers() {
  suppliers.value = (await fetchSupplierPool({ page: 1, size: 500 })).records.map((x) => ({ id: x.id, name: x.name }))
}

// ---- 明细（增减设备） ----
const itemDlg = ref(false)
const itemSaving = ref(false)
const itemCandidates = ref<AssetListItem[]>([])
const itemPicked = ref<number[]>([])
async function openItemEdit() {
  const d = detail.value
  if (!d || !d.contractId) { ElMessage.warning('本单没有合同，不能改明细'); return }
  itemCandidates.value = (await fetchAssets({ contractId: d.contractId, page: 1, size: 500 })).records
  itemPicked.value = d.items.filter((i) => i.assetId).map((i) => i.assetId as number)
  itemDlg.value = true
}
async function submitItems() {
  if (!detail.value) return
  if (!itemPicked.value.length) { ElMessage.warning('至少保留 1 台设备'); return }
  itemSaving.value = true
  try {
    detail.value = await replacePurchaseItems(detail.value.id, itemPicked.value)
    itemDlg.value = false
    ElMessage.success('明细已保存（应付与总额已重算）')
    loadList()
  } finally {
    itemSaving.value = false
  }
}
/** 该设备是否已付过款（已付的不允许从单上移除） */
const paidAssetIds = computed(() => new Set(
  (detail.value?.payables || []).filter((p) => p.status === '已付' && p.assetId).map((p) => p.assetId as number)))

// ---- 应付行编辑 ----
const payDlg = ref(false)
const paySaving = ref(false)
const payForm = reactive<Record<string, any>>({ id: 0, stage: '', amount: undefined, dueDate: '', remark: '' })
function openPayEdit(row: PayableLine) {
  Object.assign(payForm, {
    id: row.id, stage: row.stage, amount: row.amount, dueDate: row.dueDate || '', remark: row.remark || '',
  })
  payDlg.value = true
}
async function submitPayEdit() {
  paySaving.value = true
  try {
    await editPayable(payForm.id, {
      stage: payForm.stage,
      amount: payForm.amount,
      dueDate: payForm.dueDate || undefined,
      remark: payForm.remark,
    })
    payDlg.value = false
    ElMessage.success('应付已保存')
    if (detail.value) detail.value = await fetchPurchaseDetail(detail.value.id)
    loadList()
  } finally {
    paySaving.value = false
  }
}

// ---- 登记 / 撤销付款 ----
const payinDlg = ref(false)
const payinSaving = ref(false)
const payinForm = reactive<Record<string, any>>({ id: 0, stage: '', due: 0, paidAmount: 0, paidDate: '', remark: '', proofFileIds: [] as number[] })
const payinRest = computed(() => Math.max(0, Number(payinForm.due || 0) - Number(payinForm.paidAmount || 0)))
function openPayin(row: PayableLine) {
  Object.assign(payinForm, {
    id: row.id, stage: row.stage, due: row.amount || 0, paidAmount: row.amount || 0,
    paidDate: new Date().toISOString().slice(0, 10), remark: '', proofFileIds: [],
  })
  payinDlg.value = true
}
async function submitPayin() {
  if (!payinForm.paidAmount || Number(payinForm.paidAmount) <= 0) { ElMessage.warning('实付金额须大于 0'); return }
  if (!payinForm.proofFileIds.length) { ElMessage.warning('请先上传付款回单'); return }
  payinSaving.value = true
  try {
    await payPayable(payinForm.id, {
      paidAmount: payinForm.paidAmount, paidDate: payinForm.paidDate || undefined, remark: payinForm.remark,
      proofFileIds: payinForm.proofFileIds,
    })
    payinDlg.value = false
    ElMessage.success(payinRest.value > 0
      ? `已登记付款；差额 ${money(payinRest.value)} 已拆一行继续待付`
      : '已登记付款')
    if (detail.value) detail.value = await fetchPurchaseDetail(detail.value.id)
    loadList()
  } finally {
    payinSaving.value = false
  }
}
async function doUnpay(row: PayableLine) {
  try {
    await ElMessageBox.confirm(`撤销「${row.stage} ${money(row.amount)}」的付款登记？该笔会退回「待付」。`,
      '撤销付款', { type: 'warning' })
  } catch { return }
  await unpayPayable(row.id)
  ElMessage.success('已撤销付款，退回待付')
  if (detail.value) detail.value = await fetchPurchaseDetail(detail.value.id)
  loadList()
}

// ---- 付款回单(10-07 纪要:付款必须留回单) ----
const proofView = reactive<{ show: boolean; id: number; title: string }>({ show: false, id: 0, title: '' })
function openProofs(row: PayableLine) {
  Object.assign(proofView, { show: true, id: row.id, title: `付款回单 · ${row.stage}` })
}
const canSupplementPay = ['财务', '老板'].includes(localStorage.getItem('rent_user_role') || '')
async function onProofChanged() {
  if (detail.value) detail.value = await fetchPurchaseDetail(detail.value.id)
}

// ---- 收租对照：本单货款 vs 这份合同收回来的租金 ----
const cov = computed(() => detail.value?.rentCoverage || null)
/** 覆盖率百分比（后端只给经营角色，GP/LP 为空） */
const coveragePct = computed(() => {
  const r = cov.value?.coverageRatio
  return r == null ? null : Math.round(r * 1000) / 10
})
/** 进度条颜色：有逾期红、已覆盖绿、其余灰蓝 */
const coverageColor = computed(() => {
  if (cov.value?.overdueCount) return '#f56c6c'
  return (coveragePct.value ?? 0) >= 100 ? '#67c23a' : '#409eff'
})
const coverageNote = computed(() => {
  const c = cov.value
  if (!c) return ''
  if (detail.value?.status === '已红冲') return '本单已退货红冲，货款已整单冲销，覆盖率不适用'
  if (c.overdueCount) return `该合同有 ${c.overdueCount} 张收租单逾期，共 ${money(c.overdueAmount)}，先催收再排付款`
  if (coveragePct.value == null) return '租金覆盖率对当前角色不可见（含成本口径）'
  if (coveragePct.value >= 100) return '已收租金已覆盖本单货款'
  return `已收租金覆盖本单货款的 ${coveragePct.value}%，剩余靠后续租期回收`
})

onMounted(() => {
  loadList()
  // 从设备详情「采购单」跳转过来(?id=):直接打开采购详情
  const id = Number(route.query.id)
  if (id) openDetail(id)
})
</script>

<template>
  <div>
    <ModuleTabBar :items="PURCHASE_MODULE_TABS" hint="日常采购付款与 13% 进项票以采购合同为主线，按单入库仅用于逐件采购入库明细" />
    <el-alert type="info" :closable="false" show-icon style="margin-bottom:12px"
      title="支持「先签约后采购」与「先采购后补绑租赁合同」两种场景；按付款方式生成全部阶段应付，验收/审核通过后自动兑现月结账期并起算质保期。成本对 GP/LP 打码 🔒。" />
    <el-tabs v-model="activeTab">
      <el-tab-pane label="采购单列表" name="list">
        <div class="bar">
          <el-select v-model="filters.status" placeholder="状态" clearable style="width:120px" @change="loadList">
            <el-option label="已下单" value="已下单" /><el-option label="已入库" value="已入库" /><el-option label="已红冲" value="已红冲" />
          </el-select>
          <el-input v-model="filters.keyword" placeholder="采购单号" style="width:160px" @keyup.enter="loadList" clearable />
          <el-button @click="loadList">查询</el-button>
          <el-button type="primary" @click="openOrder">＋ 采购下单</el-button>
        </div>
        <el-table :data="list" size="small" border>
          <el-table-column prop="no" label="采购单号" width="150" />
          <el-table-column label="状态" width="90">
            <template #default="{ row }"><el-tag size="small" :type="statusTag[row.status] || 'info'">{{ row.status }}</el-tag></template>
          </el-table-column>
          <el-table-column prop="contractNo" label="合同" width="130" />
          <el-table-column prop="customerName" label="客户" width="120" />
          <el-table-column prop="supplierName" label="供应商" width="120" />
          <el-table-column label="采购总额" width="120"><template #default="{ row }">{{ money(row.totalAmount) }}</template></el-table-column>
          <el-table-column prop="itemCount" label="件数" width="70" />
          <el-table-column label="待付应付" width="120"><template #default="{ row }">{{ money(row.payableOutstanding) }}</template></el-table-column>
          <el-table-column label="租金回款（本合同）" width="170">
            <template #default="{ row }">
              <span v-if="row.rentCollected != null">已收 {{ money(row.rentCollected) }}</span>
              <span v-else class="muted">—</span>
              <div v-if="row.rentOverdueCount" class="over">逾期 {{ money(row.rentOverdueAmount) }}（{{ row.rentOverdueCount }} 张）</div>
            </template>
          </el-table-column>
          <el-table-column prop="orderDate" label="下单日" width="110" />
          <el-table-column label="操作" width="250" fixed="right">
            <template #default="{ row }">
              <el-button link size="small" @click="openDetail(row.id)">详情</el-button>
              <el-button v-if="row.status !== '已红冲'" link size="small" type="warning"
                @click="openDetail(row.id).then(openHdrEdit)">编辑</el-button>
              <el-button v-if="row.status === '已下单'" link size="small" type="primary" @click="doReceive(row)">入库</el-button>
              <el-button v-if="row.status !== '已红冲'" link size="small" type="danger" @click="doReturn(row)">退货红冲</el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>

      <el-tab-pane label="采购详情" name="detail" :disabled="!detail">
        <template v-if="detail">
          <div class="dt-bar">
            <span class="muted">试跑阶段数据可改：单头 / 明细 / 应付均可编辑；支持补绑租赁合同及登记验收/质保。已红冲的单只读。</span>
            <div style="display:flex;gap:8px">
              <el-button v-if="canEdit && !detail.contractId" type="primary" size="small" @click="openBindContract">补绑租赁合同</el-button>
              <el-button v-if="canEdit" type="success" size="small" @click="openAcceptance">登记验收 / 质保</el-button>
              <el-button v-if="canEdit" type="warning" size="small" @click="openHdrEdit">编辑单头</el-button>
            </div>
          </div>
          <el-descriptions :column="3" border>
            <el-descriptions-item label="采购单号">{{ detail.no }}</el-descriptions-item>
            <el-descriptions-item label="状态"><el-tag size="small" :type="statusTag[detail.status] || 'info'">{{ detail.status }}</el-tag></el-descriptions-item>
            <el-descriptions-item label="采购总额">{{ money(detail.totalAmount) }}</el-descriptions-item>
            <el-descriptions-item label="租赁合同">
              <a v-if="detail.contractId" class="lnk" @click="goContract(detail.contractId)">{{ detail.contractNo }}</a>
              <el-tag v-else size="small" type="warning" effect="plain">先采后签·待补绑</el-tag>
            </el-descriptions-item>
            <el-descriptions-item label="客户 / 意向客户">{{ detail.customerName || detail.intendedCustomerName || '—' }}</el-descriptions-item>
            <el-descriptions-item label="供应商">{{ detail.supplierName }}</el-descriptions-item>
            <el-descriptions-item label="待付应付">{{ money(detail.payableOutstanding) }}</el-descriptions-item>
            <el-descriptions-item label="下单日">{{ detail.orderDate }}</el-descriptions-item>
            <el-descriptions-item label="入库日">{{ detail.receiveDate || '—' }}</el-descriptions-item>
            <el-descriptions-item label="预计入库日">{{ detail.expectReceiveDate || '—' }}</el-descriptions-item>
            <el-descriptions-item label="验收合格 / 审核日">
              {{ detail.acceptanceDate || '—' }} / {{ detail.auditPassDate || '—' }}
            </el-descriptions-item>
            <el-descriptions-item label="质保 / 过磅">
              {{ detail.warrantyYears ? `${detail.warrantyYears}年` : '—' }}
              <span v-if="detail.warrantyEndDate">（至 {{ detail.warrantyEndDate }}）</span>
              <span v-if="detail.weighTons"> · {{ detail.weighTons }}吨</span>
            </el-descriptions-item>
            <el-descriptions-item v-if="detail.deliveryAddress || detail.deliveryContact" label="交付地 / 联系人" :span="3">
              {{ detail.deliveryAddress || '—' }} <span v-if="detail.deliveryContact">（{{ detail.deliveryContact }}）</span>
            </el-descriptions-item>
            <el-descriptions-item label="付款方式（继承自合同）" :span="3">
              {{ detail.contractPaymentTerms || '—' }}
            </el-descriptions-item>
          </el-descriptions>

          <template v-if="cov">
            <h4>收租对照（本单货款 ←→ 这份合同收回来的租金）</h4>
            <el-card shadow="never" class="cov">
              <div class="cov-head">
                <span>合同 <b>{{ cov.contractNo || '—' }}</b> · {{ cov.customerName || '—' }} · 在册收租单 {{ cov.billCount ?? 0 }} 张</span>
                <el-button link type="primary" @click="goRent(cov.contractId, cov.contractNo)">查看收租单 →</el-button>
              </div>
              <el-row :gutter="12" class="cov-row">
                <el-col :span="8">
                  <div class="cov-box">
                    <div class="cov-t">本单货款</div>
                    <div class="cov-v">{{ money(cov.purchaseTotal) }}</div>
                    <div class="muted">已付 {{ money(cov.paidAmount) }} · 待付 {{ money(cov.unpaidAmount) }}</div>
                  </div>
                </el-col>
                <el-col :span="8">
                  <div class="cov-box">
                    <div class="cov-t">该合同租金</div>
                    <div class="cov-v ok">已收 {{ money(cov.collectedAmount) }}</div>
                    <div class="muted">
                      待收 {{ money(cov.pendingAmount) }}
                      <span v-if="cov.overdueCount" class="over">· 逾期 {{ money(cov.overdueAmount) }}（{{ cov.overdueCount }} 张）</span>
                    </div>
                  </div>
                </el-col>
                <el-col :span="8">
                  <div class="cov-box">
                    <div class="cov-t">下一期到期</div>
                    <div class="cov-v">{{ cov.nextDueDate || '—' }}</div>
                    <div class="muted">
                      <span v-if="cov.nextDueAmount != null">应收 {{ money(cov.nextDueAmount) }}</span>
                      <span v-else>该合同已无未收租金</span>
                    </div>
                  </div>
                </el-col>
              </el-row>
              <div v-if="coveragePct != null" class="cov-bar">
                <span class="cov-t">租金覆盖率</span>
                <el-progress :percentage="Math.min(coveragePct, 100)" :color="coverageColor" :stroke-width="14"
                  :format="() => coveragePct + '%'" style="flex:1" />
              </div>
              <el-alert v-if="cov.openCaseCount" type="error" :closable="false" show-icon style="margin-top:8px"
                :title="`该合同有 ${cov.openCaseCount} 个逾期案开启中，当前处置步骤：${cov.openCaseStep}`" />
              <div class="muted" style="margin-top:6px">{{ coverageNote }}</div>
            </el-card>
          </template>

          <h4 class="h4-row">
            <span>明细（逐件·入库生成设备）</span>
            <el-button v-if="canEdit" type="warning" link size="small" @click="openItemEdit">编辑明细（增减设备）</el-button>
          </h4>
          <el-table :data="detail.items" size="small" border>
            <el-table-column label="设备（租赁台账）" min-width="180">
              <template #default="{ row }">
                <a v-if="row.assetId" class="lnk" @click="goAsset(row.assetId)">{{ row.assetLabel || ('#' + row.assetId) }}</a>
                <span v-else>{{ row.assetLabel || '—' }}</span>
              </template>
            </el-table-column>
            <el-table-column prop="supplierName" label="供应商" min-width="130"><template #default="{ row }">{{ row.supplierName || '—' }}</template></el-table-column>
            <el-table-column label="付款条件" min-width="240"><template #default="{ row }">{{ row.paymentTerms || '—' }}</template></el-table-column>
            <el-table-column label="预计付款金额" width="130"><template #default="{ row }">{{ money(row.expectedAmount) }}</template></el-table-column>
            <el-table-column label="已生成应付" width="130"><template #default="{ row }">{{ money(row.payableAmount) }}<div v-if="row.payableOutstanding" class="muted">待付 {{ money(row.payableOutstanding) }}</div></template></el-table-column>
            <el-table-column label="台账状态" width="110">
              <template #default="{ row }"><span v-if="row.assetId">#{{ row.assetId }} · {{ row.assetStatus }}</span><span v-else>未入库</span></template>
            </el-table-column>
          </el-table>

          <h4 class="h4-row">
            <span>应付计划（按合同付款方式逐台生成 = 负债）</span>
            <span class="muted">金额改过会标「手工」，之后改合同付款方式不会冲掉它</span>
          </h4>
          <el-table :data="detail.payables" size="small" border>
            <el-table-column label="设备（租赁台账）" min-width="170">
              <template #default="{ row }">
                <a v-if="row.assetId" class="lnk" @click="goAsset(row.assetId)">{{ row.assetLabel || row.serialNo || ('#' + row.assetId) }}</a>
                <span v-else class="muted">整单</span>
              </template>
            </el-table-column>
            <el-table-column prop="supplierName" label="供应商" min-width="120"><template #default="{ row }">{{ row.supplierName || '—' }}</template></el-table-column>
            <el-table-column prop="stage" label="付款阶段" width="100" />
            <el-table-column label="到期日" width="150">
              <template #default="{ row }">
                {{ row.dueDate || '—' }}
                <el-tag v-if="row.dueProvisional" size="small" type="info" effect="plain">预计</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="金额" width="150">
              <template #default="{ row }">
                {{ money(row.amount) }}
                <el-tag v-if="row.amountManual" size="small" type="warning" effect="plain">手工</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="状态" width="130">
              <template #default="{ row }">
                <el-tag size="small" :type="payTag[row.status] || 'info'">{{ row.status }}</el-tag>
                <div v-if="row.paidDate" class="muted">实付 {{ row.paidDate }}</div>
              </template>
            </el-table-column>
            <el-table-column prop="remark" label="备注" min-width="140" />
            <el-table-column label="回单" width="100">
              <template #default="{ row }">
                <el-link v-if="row.proofCount" type="primary" @click="openProofs(row)">📎 {{ row.proofCount }} 张</el-link>
                <el-tag v-else-if="row.status === '已付'" type="warning" size="small" effect="plain" style="cursor:pointer" @click="openProofs(row)">历史无回单</el-tag>
                <span v-else class="muted">—</span>
              </template>
            </el-table-column>
            <el-table-column v-if="canEdit" label="操作" width="180" fixed="right">
              <template #default="{ row }">
                <template v-if="row.status !== '红冲'">
                  <el-button link size="small" type="warning" @click="openPayEdit(row)">编辑</el-button>
                  <template v-if="detail?.pcId">
                    <el-tooltip content="本单已关联采购合同，付款/撤销请到「采购合同」页操作" placement="top">
                      <el-tag size="small" type="info" effect="plain">经采购合同付款</el-tag>
                    </el-tooltip>
                  </template>
                  <template v-else>
                    <el-button v-if="row.status === '待付'" link size="small" type="success" @click="openPayin(row)">登记付款</el-button>
                    <el-button v-if="row.status === '已付'" link size="small" type="danger" @click="doUnpay(row)">撤销付款</el-button>
                  </template>
                </template>
                <span v-else class="muted">—</span>
              </template>
            </el-table-column>
          </el-table>
        </template>
      </el-tab-pane>
    </el-tabs>

    <!-- 编辑单头 -->
    <el-dialog v-model="hdrDlg" title="编辑采购单头" width="560px">
      <el-form label-width="110px">
        <el-form-item label="采购单号"><el-input v-model="hdrForm.no" /></el-form-item>
        <el-form-item label="供应商">
          <el-select v-model="hdrForm.supplierId" filterable clearable style="width:100%">
            <el-option v-for="s in suppliers" :key="s.id" :label="s.name" :value="s.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="下单日">
          <el-date-picker v-model="hdrForm.orderDate" type="date" value-format="YYYY-MM-DD" style="width:180px" />
        </el-form-item>
        <el-form-item label="预计入库日">
          <el-date-picker v-model="hdrForm.expectReceiveDate" type="date" value-format="YYYY-MM-DD" style="width:180px" />
          <span class="muted" style="margin-left:8px">改了会重算本单标「预计」的到期日</span>
        </el-form-item>
        <el-form-item v-if="detail?.status === '已入库'" label="入库日">
          <el-date-picker v-model="hdrForm.receiveDate" type="date" value-format="YYYY-MM-DD" style="width:180px" />
        </el-form-item>
        <el-form-item label="备注"><el-input v-model="hdrForm.remark" type="textarea" :rows="2" /></el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="hdrDlg = false">取消</el-button>
        <el-button type="primary" :loading="hdrSaving" @click="submitHdr">保存</el-button>
      </template>
    </el-dialog>

    <!-- 编辑明细 -->
    <el-dialog v-model="itemDlg" title="编辑明细（勾选本单采购的设备）" width="760px">
      <el-alert type="info" :closable="false" show-icon style="margin-bottom:10px"
        title="取消勾选＝从本单移除（会解除采购关系并删掉它的待付应付）；已付过款的设备不允许移除。保存后总额与应付自动重算。" />
      <el-table :data="itemCandidates" size="small" border max-height="360">
        <el-table-column width="50">
          <template #default="{ row }">
            <el-checkbox
              :model-value="itemPicked.includes(row.id)"
              :disabled="row.purchasePrice == null || (paidAssetIds.has(row.id) && itemPicked.includes(row.id))"
              @change="(v: any) => v ? itemPicked.push(row.id) : itemPicked.splice(itemPicked.indexOf(row.id), 1)" />
          </template>
        </el-table-column>
        <el-table-column label="设备" min-width="180">
          <template #default="{ row }">
            {{ row.category }}{{ row.model ? ' · ' + row.model : '' }}
            <div class="muted">{{ row.serialNo }}</div>
          </template>
        </el-table-column>
        <el-table-column label="合同价" width="130"><template #default="{ row }">{{ money(row.purchasePrice) }}</template></el-table-column>
        <el-table-column prop="status" label="台账状态" width="100" />
        <el-table-column label="说明" min-width="160">
          <template #default="{ row }">
            <span v-if="row.purchasePrice == null" class="over">没有合同价，先去合同清单填单价</span>
            <span v-else-if="paidAssetIds.has(row.id)" class="muted">已付过款，不能移除</span>
            <span v-else class="muted">—</span>
          </template>
        </el-table-column>
      </el-table>
      <div class="muted">已勾 {{ itemPicked.length }} 台</div>
      <template #footer>
        <el-button @click="itemDlg = false">取消</el-button>
        <el-button type="primary" :loading="itemSaving" @click="submitItems">保存</el-button>
      </template>
    </el-dialog>

    <!-- 编辑应付行 -->
    <el-dialog v-model="payDlg" title="编辑应付" width="480px">
      <el-form label-width="100px">
        <el-form-item label="付款阶段"><el-input v-model="payForm.stage" maxlength="16" /></el-form-item>
        <el-form-item label="应付金额">
          <el-input-number v-model="payForm.amount" :min="0" :precision="2" controls-position="right" style="width:180px" />
          <div class="muted">改了会标「手工」，之后改合同付款方式不会冲掉它</div>
        </el-form-item>
        <el-form-item label="到期日">
          <el-date-picker v-model="payForm.dueDate" type="date" value-format="YYYY-MM-DD" style="width:180px" />
          <span class="muted" style="margin-left:8px">手工指定后不再算「预计」</span>
        </el-form-item>
        <el-form-item label="备注"><el-input v-model="payForm.remark" type="textarea" :rows="2" /></el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="payDlg = false">取消</el-button>
        <el-button type="primary" :loading="paySaving" @click="submitPayEdit">保存</el-button>
      </template>
    </el-dialog>

    <!-- 登记付款 -->
    <el-dialog v-model="payinDlg" :title="'登记付款 · ' + payinForm.stage" width="460px">
      <el-form label-width="100px">
        <el-form-item label="本笔应付">{{ money(payinForm.due) }}</el-form-item>
        <el-form-item label="实付金额">
          <el-input-number v-model="payinForm.paidAmount" :min="0" :max="payinForm.due" :precision="2"
            controls-position="right" style="width:180px" />
        </el-form-item>
        <el-form-item label="实付日期">
          <el-date-picker v-model="payinForm.paidDate" type="date" value-format="YYYY-MM-DD" style="width:180px" />
        </el-form-item>
        <el-form-item label="备注"><el-input v-model="payinForm.remark" /></el-form-item>
        <el-form-item label="付款回单" required><ProofUploader v-model="payinForm.proofFileIds" /></el-form-item>
      </el-form>
      <el-alert v-if="payinRest > 0" type="warning" :closable="false" show-icon
        :title="`少付 ${money(payinRest)}：保存后差额会拆成一行继续「待付」，仍算负债`" />
      <template #footer>
        <el-button @click="payinDlg = false">取消</el-button>
        <el-button type="primary" :loading="payinSaving" :disabled="!payinForm.proofFileIds.length" @click="submitPayin">确认登记</el-button>
      </template>
    </el-dialog>

    <!-- 付款回单 -->
    <ProofViewer v-model="proofView.show" biz-type="payable" :biz-id="proofView.id" :title="proofView.title"
      :can-supplement="canSupplementPay" @changed="onProofChanged" />

    <!-- 补绑租赁合同 -->
    <el-dialog v-model="bindDlg" title="补绑租赁合同（先采后签）" width="480px">
      <el-form label-width="100px">
        <el-form-item label="租赁合同" required>
          <el-select v-model="bindContractId" filterable style="width:100%" placeholder="选择待绑定的租赁合同">
            <el-option v-for="c in contracts" :key="c.id" :label="`${c.no} · ${c.customerName || ''} · ${c.status}`" :value="c.id" />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="bindDlg = false">取消</el-button>
        <el-button type="primary" :loading="bindSaving" @click="submitBindContract">确认补绑</el-button>
      </template>
    </el-dialog>

    <!-- 登记验收 / 资料审核 / 质保 -->
    <el-dialog v-model="accDlg" title="登记验收合格 / 资料审核 / 质保" width="520px">
      <el-form label-width="110px">
        <el-form-item label="验收合格日">
          <el-date-picker v-model="accForm.acceptanceDate" type="date" value-format="YYYY-MM-DD" style="width:200px" />
          <span class="muted" style="margin-left:8px">自动起算质保到期日</span>
        </el-form-item>
        <el-form-item label="审核通过日">
          <el-date-picker v-model="accForm.auditPassDate" type="date" value-format="YYYY-MM-DD" style="width:200px" />
          <span class="muted" style="margin-left:8px">兑现「审核通过」月结应付</span>
        </el-form-item>
        <el-form-item label="质保年限(年)">
          <el-input-number v-model="accForm.warrantyYears" :min="0" :max="20" :precision="0" style="width:140px" />
        </el-form-item>
        <el-form-item label="过磅重量(吨)">
          <el-input-number v-model="accForm.weighTons" :min="0" :precision="2" :controls="false" style="width:140px" placeholder="如 45" />
        </el-form-item>
        <el-form-item label="交付/安装地址"><el-input v-model="accForm.deliveryAddress" /></el-form-item>
        <el-form-item label="交付联系人"><el-input v-model="accForm.deliveryContact" placeholder="姓名 + 电话" /></el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="accDlg = false">取消</el-button>
        <el-button type="primary" :loading="accSaving" @click="submitAcceptance">保存</el-button>
      </template>
    </el-dialog>

    <!-- 下单弹窗 -->
    <el-dialog v-model="orderDlg" title="采购下单（支持先签约后采购 / 先采后签）" width="840px">
      <el-form :inline="true" size="small">
        <el-form-item label="采购单号" required><el-input v-model="oForm.no" placeholder="CG-2026-xxx" /></el-form-item>
        <el-form-item label="租赁合同">
          <el-select v-model="oForm.contractId" filterable clearable style="width:260px" :loading="contractsLoading"
            placeholder="可选（留空=先采后签）" @change="loadCandidateAssets">
            <el-option v-for="c in contracts" :key="c.id" :label="`${c.no} · ${c.customerName || ''} · ${c.status}`" :value="c.id" />
          </el-select>
        </el-form-item>
        <el-form-item v-if="!oForm.contractId" label="意向客户">
          <el-select v-model="oForm.intendedCustomerId" filterable clearable style="width:200px" placeholder="先采后签时记录">
            <el-option v-for="cu in customers" :key="cu.id" :label="cu.name" :value="cu.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="质保(年)"><el-input-number v-model="oForm.warrantyYears" :min="0" :max="20" :precision="0" :controls="false" style="width:70px" /></el-form-item>
        <el-form-item label="过磅(吨)"><el-input-number v-model="oForm.weighTons" :min="0" :precision="2" :controls="false" style="width:80px" /></el-form-item>
        <el-form-item label="交付地址"><el-input v-model="oForm.deliveryAddress" style="width:220px" placeholder="如 花都区茶塘园区B区1楼" /></el-form-item>
        <el-form-item label="交付联系人"><el-input v-model="oForm.deliveryContact" style="width:160px" placeholder="姓名+电话" /></el-form-item>
        <el-form-item label="备注"><el-input v-model="oForm.remark" style="width:180px" /></el-form-item>
      </el-form>
      <h4>勾选设备（该合同下的设备租赁台账；供应商、付款条件、预计付款金额自动带出）</h4>
      <el-table :data="candidateAssets" v-loading="assetsLoading" size="small" border max-height="300"
        @selection-change="(v: AssetListItem[]) => (pickedAssets = v)">
        <el-table-column type="selection" width="40" :selectable="(row: AssetListItem) => row.purchasePrice != null" />
        <el-table-column label="设备" min-width="170">
          <template #default="{ row }">
            {{ row.category }}{{ row.model ? ' · ' + row.model : '' }}
            <div class="muted">{{ row.serialNo }}</div>
          </template>
        </el-table-column>
        <el-table-column prop="supplierName" label="供应商" min-width="120"><template #default="{ row }">{{ row.supplierName || '—' }}</template></el-table-column>
        <el-table-column label="预计付款金额" width="130">
          <template #default="{ row }">
            {{ money(row.purchasePrice) }}
            <div v-if="unavailableTip(row)" class="muted">{{ unavailableTip(row) }}</div>
          </template>
        </el-table-column>
        <el-table-column prop="status" label="台账状态" width="100" />
      </el-table>
      <div v-if="oForm.contractId && !candidateAssets.length && !assetsLoading" class="muted">
        该合同下还没有设备：请先在「合同 · 签约与租金计划」的合同清单里按数量一键生成设备。
      </div>
      <h4>付款方式（继承自合同，不在这里改）</h4>
      <div v-if="orderPayView" class="inherit-box">
        <div><b>{{ orderPayView.describe || '该合同还没设付款方式' }}</b></div>
        <div class="muted">
          付款方式以合同为准。
          <a class="lnk" @click="goContract(oForm.contractId)">到合同里修改 →</a>
          <span v-if="!orderPayView.terms.length">（不设的话，下单时会按规则自动写入默认三段：首付30%下单 / 验收60%入库 / 尾款10%入库+90天）</span>
        </div>
      </div>
      <div v-else class="muted">先选合同，这里会显示继承的付款方式。</div>
      <el-form :inline="true" style="margin-top:8px">
        <el-form-item label="预计入库日">
          <el-date-picker v-model="oForm.expectReceiveDate" type="date" value-format="YYYY-MM-DD"
            placeholder="默认下单日 + 30 天" style="width:180px" />
        </el-form-item>
      </el-form>
      <div class="muted">
        已勾 {{ pickedAssets.length }} 台，预计付款合计 {{ money(orderTotal) }}。
        下单会按合同付款方式<b>一次生成全部阶段</b>的应付：「入库」阶段在实际入库前按预计入库日推算到期，标注「预计」，入库时自动改成真实日期。
      </div>
      <template #footer><el-button @click="orderDlg = false">取消</el-button><el-button type="primary" @click="submitOrder">下单</el-button></template>
    </el-dialog>
  </div>
</template>

<style scoped>
.bar { margin-bottom: 12px; display: flex; gap: 8px; align-items: center; }
h4 { margin: 16px 0 8px; }
.lnk { color: #2e6da4; cursor: pointer; font-weight: 600; }
.lnk:hover { text-decoration: underline; }
.muted { color: #909399; font-size: 12px; }
.over { color: #f56c6c; font-size: 12px; }
.cov { background: #fafcff; }
.cov-head { display: flex; justify-content: space-between; align-items: center; margin-bottom: 10px; font-size: 13px; }
.cov-row { margin-bottom: 4px; }
.cov-box { padding: 8px 10px; background: #fff; border: 1px solid #ebeef5; border-radius: 4px; }
.cov-t { color: #909399; font-size: 12px; }
.cov-v { font-size: 18px; font-weight: 600; margin: 2px 0; }
.cov-v.ok { color: #67c23a; }
.cov-bar { display: flex; align-items: center; gap: 10px; margin-top: 10px; }
.dt-bar { display: flex; align-items: center; justify-content: space-between; gap: 10px; margin-bottom: 10px; }
.h4-row { display: flex; align-items: center; justify-content: space-between; gap: 10px; }
.inherit-box { background: #f6f9ff; border: 1px solid #e3ecff; border-radius: 6px; padding: 8px 10px; font-size: 13px; }
</style>
