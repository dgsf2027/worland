<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  createProject,
  createProjectKitAsset,
  deleteBizFile,
  deleteProject,
  downloadBizFile,
  fetchBizFiles,
  fetchProjectDetail,
  fetchProjects,
  syncProjectsFromContracts,
  updateProject,
  updateProjectDelivery,
  updateProjectPropertyRights,
  uploadBizFile,
  type ProjectDetail,
  type ProjectFileItem,
  type ProjectListItem,
} from '@/api/project'
import { fetchCustomerPool, type CustomerPoolItem } from '@/api/customer'
import { fetchSupplierPool, type SupplierPoolItem } from '@/api/supplier'
import { fetchContracts, type ContractListItem } from '@/api/contract'
import {
  addPcInvoice,
  fetchPurchaseContract,
  fetchPurchaseContracts,
  payPurchaseContract,
  type PcContract,
  type PcDetail,
} from '@/api/purchaseContract'
import {
  customerFifoMatch,
  fetchBills,
  issueBillInvoice,
  matchBill,
  type BillItem,
} from '@/api/rent'
import { fetchAssets, type AssetListItem } from '@/api/asset'
import { sessionRole } from '@/utils/session'
import QuickPurchaseContractDialog, { type QuickPcSeed } from '@/components/QuickPurchaseContractDialog.vue'
import ProofUploader from '@/components/payproof/ProofUploader.vue'

const router = useRouter()
const isLp = computed(() => (sessionRole.value || '').toUpperCase() === 'LP')
const canWrite = computed(() => ['老板', '财务', '供应链', '销售'].includes(sessionRole.value || ''))
const canFinance = computed(() => ['老板', '财务'].includes(sessionRole.value || ''))

const STAGES = ['全部', '报价测算', '合同落定', '排产发货', '安装验收', '收租履约', '质保维保', '留购结项']
const stageFilter = ref('全部')
const keyword = ref('')
const loading = ref(false)
const list = ref<ProjectListItem[]>([])

const customers = ref<CustomerPoolItem[]>([])
const suppliers = ref<SupplierPoolItem[]>([])
const contracts = ref<ContractListItem[]>([])
const purchaseContracts = ref<PcContract[]>([])
const assets = ref<AssetListItem[]>([])

async function loadOptions() {
  const [cRes, sRes, ctRes, pcRes, aRes] = await Promise.allSettled([
    fetchCustomerPool({ page: 1, size: 200 }),
    fetchSupplierPool({ page: 1, size: 200 }),
    fetchContracts({ page: 1, size: 200 }),
    fetchPurchaseContracts(),
    fetchAssets({ page: 1, size: 200 }),
  ])
  if (cRes.status === 'fulfilled') customers.value = cRes.value.records || []
  if (sRes.status === 'fulfilled') suppliers.value = sRes.value.records || []
  if (ctRes.status === 'fulfilled') contracts.value = ctRes.value.records || []
  if (pcRes.status === 'fulfilled') purchaseContracts.value = pcRes.value || []
  if (aRes.status === 'fulfilled') assets.value = aRes.value.records || []
}

async function loadList() {
  loading.value = true
  try {
    list.value = await fetchProjects({
      stage: stageFilter.value === '全部' ? undefined : stageFilter.value,
      keyword: keyword.value.trim() || undefined,
    })
  } finally {
    loading.value = false
  }
}

const syncing = ref(false)
const quickPcVisible = ref(false)
const quickPcSeed = ref<QuickPcSeed | null>(null)

function openQuickPcForProject(row: ProjectListItem | ProjectDetail) {
  if (!row.rentContractId) {
    ElMessage.warning('请先为该项目绑定租赁合同，再一键生成配套采购合同')
    return
  }
  quickPcSeed.value = {
    rentContractId: row.rentContractId,
    rentContractNo: row.rentContractNo || `CT#${row.rentContractId}`,
    customerName: row.customerName,
    defaultAmount: (row as any).quotePrincipal || undefined,
    defaultSupplierId: row.supplierId || undefined,
    defaultWarrantyYears: (row as any).warrantyYears ?? 5,
    defaultAddress: (row as any).deliveryAddress || undefined,
    defaultContact: (row as any).deliveryContact || undefined,
  }
  quickPcVisible.value = true
}

async function onQuickPcCreated() {
  await Promise.all([loadList(), loadOptions()])
  if (drawerVisible.value && detail.value) {
    await openDetail(detail.value.id)
  }
}
async function handleSyncFromContracts() {
  syncing.value = true
  try {
    const res = await syncProjectsFromContracts()
    if (res.createdCount > 0) {
      ElMessage.success(`已从现有租赁合同同步生成 ${res.createdCount} 个项目`)
      await loadList()
    } else {
      ElMessage.info('所有生效租赁合同均已纳入项目中心')
    }
  } finally {
    syncing.value = false
  }
}

// ---- 新建 / 编辑项目 ----
const formVisible = ref(false)
const formMode = ref<'create' | 'edit'>('create')
const editingId = ref<number | null>(null)
const formSaving = ref(false)
const form = reactive<Record<string, any>>({
  projectNo: '',
  name: '',
  assetMode: '工程套装',
  customerId: undefined,
  supplierId: undefined,
  rentContractId: undefined,
  purchaseContractId: undefined,
  primaryAssetId: undefined,
  palletSlots: undefined,
  plannedTons: undefined,
  warehouseZone: '',
  deliveryAddress: '',
  deliveryContact: '',
  warrantyYears: 5,
  quotePrincipal: undefined,
  quoteAnnualRate: 0.20,
  quoteTermMonths: 60,
  quoteMonthRent: undefined,
  quoteBuyoutPrice: undefined,
  remark: '',
})

function resetForm() {
  Object.assign(form, {
    projectNo: '',
    name: '',
    assetMode: '工程套装',
    customerId: undefined,
    supplierId: undefined,
    rentContractId: undefined,
    purchaseContractId: undefined,
    primaryAssetId: undefined,
    palletSlots: undefined,
    plannedTons: undefined,
    warehouseZone: '',
    deliveryAddress: '',
    deliveryContact: '',
    warrantyYears: 5,
    quotePrincipal: undefined,
    quoteAnnualRate: 0.20,
    quoteTermMonths: 60,
    quoteMonthRent: undefined,
    quoteBuyoutPrice: undefined,
    remark: '',
  })
}

async function openCreate() {
  formMode.value = 'create'
  editingId.value = null
  resetForm()
  formVisible.value = true
  if (!customers.value.length) await loadOptions()
}

async function openEdit(d: ProjectDetail) {
  formMode.value = 'edit'
  editingId.value = d.id
  Object.assign(form, {
    projectNo: d.projectNo,
    name: d.name,
    assetMode: d.assetMode || '工程套装',
    customerId: d.customerId,
    supplierId: d.supplierId,
    rentContractId: d.rentContractId,
    purchaseContractId: d.purchaseContractId,
    primaryAssetId: d.primaryAssetId,
    palletSlots: d.palletSlots,
    plannedTons: d.plannedTons,
    warehouseZone: d.warehouseZone || '',
    deliveryAddress: d.deliveryAddress || '',
    deliveryContact: d.deliveryContact || '',
    warrantyYears: d.warrantyYears ?? 5,
    quotePrincipal: d.quotePrincipal,
    quoteAnnualRate: d.quoteAnnualRate,
    quoteTermMonths: d.quoteTermMonths,
    quoteMonthRent: d.quoteMonthRent,
    quoteBuyoutPrice: d.quoteBuyoutPrice,
    remark: d.remark || '',
  })
  formVisible.value = true
  if (!customers.value.length) await loadOptions()
}

async function submitForm() {
  if (!form.name?.trim()) {
    ElMessage.warning('项目名称必填')
    return
  }
  formSaving.value = true
  try {
    const payload = { ...form }
    if (formMode.value === 'create') {
      const id = await createProject(payload)
      ElMessage.success('租赁项目已创建')
      formVisible.value = false
      await loadList()
      await openDetail(id)
    } else if (editingId.value) {
      detail.value = await updateProject(editingId.value, payload)
      ElMessage.success('项目信息与双合同绑定已保存')
      formVisible.value = false
      await loadList()
    }
  } finally {
    formSaving.value = false
  }
}

// ---- 项目详情抽屉（7步主线 + 交付验收工作台 + 真实利润全景） ----
const drawerVisible = ref(false)
const detailLoading = ref(false)
const detail = ref<ProjectDetail | null>(null)
const deliveryFiles = ref<ProjectFileItem[]>([])
const fileUploading = ref(false)

// ---- V140: 抽屉内「一页办结」关联单据（收租单 + 采购合同节点） ----
const projectBills = ref<BillItem[]>([])
const projectPcDetail = ref<PcDetail | null>(null)
const unpaidProjectBills = computed(() =>
  projectBills.value.filter((b) => b.billKind === '正常' && ['待收', '部分已收', '逾期'].includes(b.status)),
)
const pendingInvoiceBills = computed(() =>
  projectBills.value.filter(
    (b) => b.billKind === '正常' && ['已核销', '部分已收'].includes(b.status) && b.invoiceStatus !== '已开票',
  ),
)
const unpaidPcTerms = computed(() => (projectPcDetail.value?.terms || []).filter((t) => (t.unpaid ?? 0) > 0))

// ---- V140: 物权风控四件套弹窗 ----
const rightsDlg = ref(false)
const rightsSaving = ref(false)
const rightsForm = reactive<Record<string, any>>({
  signedContractVerified: false,
  signedContractDate: '',
  deliveryNameplateVerified: false,
  zhongdengRegNo: '',
  zhongdengRegDate: '',
  zhongdengExpireDate: '',
  insurancePolicyNo: '',
  insuranceAmount: undefined as number | undefined,
  insuranceBeneficiary: '广州市曜石智能科技有限公司',
  insuranceExpireDate: '',
  clearPendingSign: false,
})
function openRightsDlg(d: ProjectDetail) {
  Object.assign(rightsForm, {
    signedContractVerified: !!d.signedContractVerified,
    signedContractDate: d.signedContractDate || '',
    deliveryNameplateVerified: !!d.deliveryNameplateVerified,
    zhongdengRegNo: d.zhongdengRegNo || '',
    zhongdengRegDate: d.zhongdengRegDate || '',
    zhongdengExpireDate: d.zhongdengExpireDate || '',
    insurancePolicyNo: d.insurancePolicyNo || '',
    insuranceAmount: d.insuranceAmount ?? d.quotePrincipal ?? undefined,
    insuranceBeneficiary: d.insuranceBeneficiary || '广州市曜石智能科技有限公司',
    insuranceExpireDate: d.insuranceExpireDate || '',
    clearPendingSign: false,
  })
  rightsDlg.value = true
}
async function submitPropertyRights() {
  if (!detail.value) return
  rightsSaving.value = true
  try {
    const payload = {
      signedContractVerified: !!rightsForm.signedContractVerified,
      signedContractDate: rightsForm.signedContractDate || null,
      deliveryNameplateVerified: !!rightsForm.deliveryNameplateVerified,
      zhongdengRegNo: rightsForm.zhongdengRegNo?.trim() || null,
      zhongdengRegDate: rightsForm.zhongdengRegDate || null,
      zhongdengExpireDate: rightsForm.zhongdengExpireDate || null,
      insurancePolicyNo: rightsForm.insurancePolicyNo?.trim() || null,
      insuranceAmount: rightsForm.insuranceAmount ?? null,
      insuranceBeneficiary: rightsForm.insuranceBeneficiary?.trim() || null,
      insuranceExpireDate: rightsForm.insuranceExpireDate || null,
      clearPendingSign: !!rightsForm.clearPendingSign,
    }
    detail.value = await updateProjectPropertyRights(detail.value.id, payload)
    ElMessage.success(`物权风控四件套已保存（当前完备度 ${detail.value.rightsScore ?? 0}/4）`)
    rightsDlg.value = false
    await loadList()
  } finally {
    rightsSaving.value = false
  }
}

// ---- V140: 抽屉内一页办结 5 项快捷操作 ----
const quickRentDlg = ref(false)
const quickRentSaving = ref(false)
const quickRentForm = reactive({
  billId: undefined as number | undefined,
  receivedAmount: 0,
  bankSerial: '',
  proofFileIds: [] as number[],
  invoiceNo: '',
  invoiceDate: new Date().toISOString().slice(0, 10),
})
function openQuickRentMatch(bill?: BillItem) {
  const target = bill || unpaidProjectBills.value[0]
  if (!target) {
    ElMessage.info('当前项目暂无待收/未核销收租单，可使用「合并/预收多期 FIFO」预收后续期次')
    return
  }
  const rem = Math.max(0.01, Math.round((Number(target.amount || 0) - Number(target.receivedAmount || 0)) * 100) / 100)
  Object.assign(quickRentForm, {
    billId: target.id,
    receivedAmount: rem,
    bankSerial: '',
    proofFileIds: [],
    invoiceNo: '',
    invoiceDate: new Date().toISOString().slice(0, 10),
  })
  quickRentDlg.value = true
}
function onQuickRentBillChange(id: number) {
  const b = unpaidProjectBills.value.find((x) => x.id === id)
  if (b) {
    quickRentForm.receivedAmount = Math.max(0.01, Math.round((Number(b.amount || 0) - Number(b.receivedAmount || 0)) * 100) / 100)
  }
}
async function submitQuickRentMatch() {
  if (!quickRentForm.billId) return
  if (!quickRentForm.bankSerial.trim() && !quickRentForm.proofFileIds.length) {
    ElMessage.warning('请填写银行流水号或上传收款回单图片（二选一）')
    return
  }
  quickRentSaving.value = true
  try {
    const payload: Record<string, any> = {
      receivedAmount: quickRentForm.receivedAmount,
      bankSerial: quickRentForm.bankSerial.trim() || undefined,
      proofFileIds: quickRentForm.proofFileIds.length ? quickRentForm.proofFileIds : undefined,
    }
    if (quickRentForm.invoiceNo.trim()) {
      payload.invoiceNo = quickRentForm.invoiceNo.trim()
      payload.invoiceDate = quickRentForm.invoiceDate || undefined
    }
    await matchBill(quickRentForm.billId, payload)
    ElMessage.success(quickRentForm.invoiceNo.trim() ? '已核销收租、过账凭证并登记 3% 销项专票' : '已核销收租并自动生成双账凭证')
    quickRentDlg.value = false
    if (detail.value) await Promise.all([openDetail(detail.value.id), loadList()])
  } finally {
    quickRentSaving.value = false
  }
}

const quickFifoDlg = ref(false)
const quickFifoSaving = ref(false)
const quickFifoForm = reactive({
  receivedAmount: 0,
  bankSerial: '',
  proofFileIds: [] as number[],
  includeUnbilledSchedules: true,
  remark: '',
})
function openQuickFifo() {
  if (!detail.value?.customerId) {
    ElMessage.warning('该项目尚未绑定承租客户')
    return
  }
  const sum = unpaidProjectBills.value.reduce((s, b) => s + Math.max(0, Number(b.amount || 0) - Number(b.receivedAmount || 0)), 0)
  Object.assign(quickFifoForm, {
    receivedAmount: sum > 0 ? Math.round(sum * 100) / 100 : Number(detail.value.quoteMonthRent || 0),
    bankSerial: '',
    proofFileIds: [],
    includeUnbilledSchedules: true,
    remark: '',
  })
  quickFifoDlg.value = true
}
async function submitQuickFifo() {
  if (!detail.value?.customerId || quickFifoForm.receivedAmount <= 0) return
  if (!quickFifoForm.bankSerial.trim() && !quickFifoForm.proofFileIds.length) {
    ElMessage.warning('请填写银行流水号或上传收款回单图片（二选一）')
    return
  }
  quickFifoSaving.value = true
  try {
    const res = await customerFifoMatch({
      customerId: detail.value.customerId,
      receivedAmount: quickFifoForm.receivedAmount,
      bankSerial: quickFifoForm.bankSerial.trim() || undefined,
      proofFileIds: quickFifoForm.proofFileIds.length ? quickFifoForm.proofFileIds : undefined,
      includeUnbilledSchedules: quickFifoForm.includeUnbilledSchedules,
      remark: quickFifoForm.remark.trim() || undefined,
    })
    ElMessage.success(`FIFO 合并/预收核销完成：拆单 ${res.matchedBillCount} 笔（预收生单 ${res.autoGeneratedBillCount} 笔）`)
    quickFifoDlg.value = false
    await Promise.all([openDetail(detail.value.id), loadList()])
  } finally {
    quickFifoSaving.value = false
  }
}

const quickSalesInvDlg = ref(false)
const quickSalesInvSaving = ref(false)
const quickSalesInvForm = reactive({
  billId: undefined as number | undefined,
  invoiceNo: '',
  invoiceDate: new Date().toISOString().slice(0, 10),
  invoiceAmount: 0,
  invoiceTaxPct: 3,
})
function openQuickSalesInvoice(bill?: BillItem) {
  const target = bill || pendingInvoiceBills.value[0]
  if (!target) {
    ElMessage.info('当前项目暂无待开 3% 销项票的已收账单')
    return
  }
  Object.assign(quickSalesInvForm, {
    billId: target.id,
    invoiceNo: target.invoiceNo || '',
    invoiceDate: new Date().toISOString().slice(0, 10),
    invoiceAmount: Number(target.receivedAmount ?? target.amount ?? 0),
    invoiceTaxPct: target.invoiceTaxRate != null ? Math.round(target.invoiceTaxRate * 10000) / 100 : 3,
  })
  quickSalesInvDlg.value = true
}
function onQuickSalesInvBillChange(id: number) {
  const b = pendingInvoiceBills.value.find((x) => x.id === id)
  if (b) quickSalesInvForm.invoiceAmount = Number(b.receivedAmount ?? b.amount ?? 0)
}
async function submitQuickSalesInvoice() {
  if (!quickSalesInvForm.billId || !quickSalesInvForm.invoiceNo.trim()) {
    ElMessage.warning('请选择收租单并填写销项发票号码')
    return
  }
  quickSalesInvSaving.value = true
  try {
    await issueBillInvoice(quickSalesInvForm.billId, {
      invoiceNo: quickSalesInvForm.invoiceNo.trim(),
      invoiceDate: quickSalesInvForm.invoiceDate || undefined,
      invoiceAmount: quickSalesInvForm.invoiceAmount,
      invoiceTaxRate: Math.round(quickSalesInvForm.invoiceTaxPct * 10000) / 1000000,
    })
    ElMessage.success('3% 销项发票已登记')
    quickSalesInvDlg.value = false
    if (detail.value) await Promise.all([openDetail(detail.value.id), loadList()])
  } finally {
    quickSalesInvSaving.value = false
  }
}

const quickPcPayDlg = ref(false)
const quickPcPaySaving = ref(false)
const quickPcPayForm = reactive({
  termId: undefined as number | undefined,
  amount: 0,
  paidDate: new Date().toISOString().slice(0, 10),
  bankSerial: '',
  proofFileIds: [] as number[],
  remark: '',
})
function openQuickPcPay() {
  if (!detail.value?.purchaseContractId || !projectPcDetail.value) {
    ElMessage.warning('该项目尚未绑定采购合同')
    return
  }
  const t = unpaidPcTerms.value[0]
  Object.assign(quickPcPayForm, {
    termId: t?.id,
    amount: t ? Number(t.unpaid) : Number(projectPcDetail.value.contract.summary.unpaid || 0),
    paidDate: new Date().toISOString().slice(0, 10),
    bankSerial: '',
    proofFileIds: [],
    remark: '',
  })
  quickPcPayDlg.value = true
}
function onQuickPcTermChange(id?: number) {
  const t = unpaidPcTerms.value.find((x) => x.id === id)
  if (t) quickPcPayForm.amount = Number(t.unpaid)
}
async function submitQuickPcPay() {
  if (!detail.value?.purchaseContractId || quickPcPayForm.amount <= 0) return
  if (!quickPcPayForm.bankSerial.trim() && !quickPcPayForm.proofFileIds.length) {
    ElMessage.warning('请填写银行流水号或上传付款回单图片（二选一）')
    return
  }
  quickPcPaySaving.value = true
  try {
    const body: Record<string, any> = {
      amount: quickPcPayForm.amount,
      paidDate: quickPcPayForm.paidDate,
      bankSerial: quickPcPayForm.bankSerial.trim() || undefined,
      proofFileIds: quickPcPayForm.proofFileIds.length ? quickPcPayForm.proofFileIds : undefined,
      remark: quickPcPayForm.remark.trim() || undefined,
    }
    if (quickPcPayForm.termId) {
      body.allocs = [{ termId: quickPcPayForm.termId, amount: quickPcPayForm.amount }]
    }
    await payPurchaseContract(detail.value.purchaseContractId, body)
    ElMessage.success('采购付款已登记并自动过账双账凭证')
    quickPcPayDlg.value = false
    await Promise.all([openDetail(detail.value.id), loadList()])
  } finally {
    quickPcPaySaving.value = false
  }
}

const quickPcInvDlg = ref(false)
const quickPcInvSaving = ref(false)
const quickPcInvForm = reactive({
  invoiceNo: '',
  invoiceType: '专票',
  issueDate: new Date().toISOString().slice(0, 10),
  totalAmount: 0,
  taxRatePct: 13,
  remark: '',
})
function openQuickPcInvoice() {
  if (!detail.value?.purchaseContractId || !projectPcDetail.value) {
    ElMessage.warning('该项目尚未绑定采购合同')
    return
  }
  Object.assign(quickPcInvForm, {
    invoiceNo: '',
    invoiceType: '专票',
    issueDate: new Date().toISOString().slice(0, 10),
    totalAmount: Number(projectPcDetail.value.contract.summary.uninvoiced || projectPcDetail.value.contract.totalAmount || 0),
    taxRatePct: Math.round((projectPcDetail.value.contract.taxRate ?? 0.13) * 10000) / 100,
    remark: '',
  })
  quickPcInvDlg.value = true
}
async function submitQuickPcInvoice() {
  if (!detail.value?.purchaseContractId || !quickPcInvForm.invoiceNo.trim() || quickPcInvForm.totalAmount <= 0) {
    ElMessage.warning('请填写进项发票号和含税总额')
    return
  }
  quickPcInvSaving.value = true
  try {
    const rate = Math.round(quickPcInvForm.taxRatePct * 10000) / 1000000
    const amountExTax = Math.round((quickPcInvForm.totalAmount / (1 + rate)) * 100) / 100
    const taxAmount = Math.round((quickPcInvForm.totalAmount - amountExTax) * 100) / 100
    await addPcInvoice(detail.value.purchaseContractId, {
      invoiceNo: quickPcInvForm.invoiceNo.trim(),
      invoiceType: quickPcInvForm.invoiceType,
      issueDate: quickPcInvForm.issueDate,
      sellerName: projectPcDetail.value?.contract.supplierName,
      amountExTax,
      taxAmount,
      totalAmount: quickPcInvForm.totalAmount,
      taxRate: rate,
      remark: quickPcInvForm.remark.trim() || undefined,
    })
    ElMessage.success('13% 采购进项发票已登记')
    quickPcInvDlg.value = false
    await Promise.all([openDetail(detail.value.id), loadList()])
  } finally {
    quickPcInvSaving.value = false
  }
}

const deliveryForm = reactive<Record<string, any>>({
  productionStartDate: '',
  shippedDate: '',
  installDoneDate: '',
  loadTestDate: '',
  actualWeighTons: undefined,
  acceptanceDate: '',
  auditPassDate: '',
  warrantyYears: 5,
  palletSlots: undefined,
  warehouseZone: '',
  deliveryAddress: '',
  deliveryContact: '',
})
const deliverySaving = ref(false)

function fillDeliveryForm(d: ProjectDetail) {
  Object.assign(deliveryForm, {
    productionStartDate: d.productionStartDate || '',
    shippedDate: d.shippedDate || '',
    installDoneDate: d.installDoneDate || '',
    loadTestDate: d.loadTestDate || '',
    actualWeighTons: d.actualWeighTons,
    acceptanceDate: d.acceptanceDate || '',
    auditPassDate: d.auditPassDate || '',
    warrantyYears: d.warrantyYears ?? 5,
    palletSlots: d.palletSlots,
    warehouseZone: d.warehouseZone || '',
    deliveryAddress: d.deliveryAddress || '',
    deliveryContact: d.deliveryContact || '',
  })
}

async function openDetail(id: number) {
  drawerVisible.value = true
  detailLoading.value = true
  projectBills.value = []
  projectPcDetail.value = null
  try {
    const d = await fetchProjectDetail(id)
    detail.value = d
    fillDeliveryForm(d)
    const [filesRes, billsRes, pcRes] = await Promise.allSettled([
      fetchBizFiles('project_delivery', id),
      d.rentContractId ? fetchBills({ contractId: d.rentContractId, page: 1, size: 100 }) : Promise.resolve({ records: [] as BillItem[] }),
      d.purchaseContractId && !isLp.value ? fetchPurchaseContract(d.purchaseContractId) : Promise.resolve(null),
    ])
    deliveryFiles.value = filesRes.status === 'fulfilled' ? filesRes.value : []
    projectBills.value = billsRes.status === 'fulfilled' ? (billsRes.value.records || []) : []
    projectPcDetail.value = pcRes.status === 'fulfilled' ? pcRes.value : null
  } finally {
    detailLoading.value = false
  }
}

async function submitDelivery() {
  if (!detail.value) return
  deliverySaving.value = true
  try {
    const body: Record<string, any> = {}
    for (const k of Object.keys(deliveryForm)) {
      if (deliveryForm[k] !== '' && deliveryForm[k] !== undefined) body[k] = deliveryForm[k]
    }
    detail.value = await updateProjectDelivery(detail.value.id, body)
    fillDeliveryForm(detail.value)
    ElMessage.success('现场交付与验收已保存，已自动联动采购月结账期、5年质保与资产台账')
    await loadList()
  } finally {
    deliverySaving.value = false
  }
}

const kitCreating = ref(false)
async function handleCreateKitAsset() {
  if (!detail.value) return
  try {
    await ElMessageBox.confirm(
      `将为项目「${detail.value.name}」按【工程套装】建 1 套资产台账（货位数：${detail.value.palletSlots ?? '未填'}，吨数：${detail.value.actualWeighTons ?? detail.value.plannedTons ?? '未填'}t），不再逐件拆单台。确认？`,
      '一键建工程套装资产',
      { type: 'info', confirmButtonText: '确认建档' },
    )
  } catch {
    return
  }
  kitCreating.value = true
  try {
    await createProjectKitAsset(detail.value.id)
    ElMessage.success('已生成「工程套装」资产台账并回填本项目')
    await openDetail(detail.value.id)
    await loadList()
  } finally {
    kitCreating.value = false
  }
}

async function handleDeliveryUpload(ev: Event) {
  const input = ev.target as HTMLInputElement
  const file = input.files?.[0]
  if (!file || !detail.value) return
  fileUploading.value = true
  try {
    await uploadBizFile('project_delivery', detail.value.id, file)
    ElMessage.success(`已上传「${file.name}」`)
    deliveryFiles.value = await fetchBizFiles('project_delivery', detail.value.id)
  } finally {
    fileUploading.value = false
    input.value = ''
  }
}

async function handleDeleteFile(f: ProjectFileItem) {
  if (!detail.value) return
  await ElMessageBox.confirm(`确认删除附件「${f.fileName}」？`, '删除附件', { type: 'warning' })
  await deleteBizFile(f.id)
  deliveryFiles.value = await fetchBizFiles('project_delivery', detail.value.id)
  ElMessage.success('已删除')
}

async function handleDeleteProject(row?: { id: number; projectNo: string; name: string }) {
  const target = row || detail.value
  if (!target) return
  try {
    await ElMessageBox.confirm(`确认安全删除项目「${target.projectNo} · ${target.name}」？（不影响已生效财务单据，可随时重新同步）`, '删除项目', {
      type: 'warning',
      confirmButtonText: '确认删除',
    })
  } catch { return }
  await deleteProject(target.id)
  ElMessage.success('项目已删除')
  if (detail.value?.id === target.id) {
    drawerVisible.value = false
    detail.value = null
  }
  await loadList()
}

function fmtMoney(v?: number | null) {
  if (v == null) return '—'
  return '¥' + Number(v).toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
}
function fmtPct(v?: number | null) {
  if (v == null) return '—'
  return (Number(v) * 100).toFixed(1) + '%'
}
function stageTagType(stage: string) {
  if (stage === '留购结项') return 'success'
  if (stage === '收租履约' || stage === '质保维保') return 'primary'
  if (stage === '安装验收' || stage === '排产发货') return 'warning'
  return 'info'
}

onMounted(async () => {
  await Promise.all([loadList(), loadOptions()])
})
</script>

<template>
  <div class="project-page">
    <div class="toolbar">
      <div class="toolbar-left">
        <el-radio-group v-model="stageFilter" size="small" @change="loadList">
          <el-radio-button v-for="s in STAGES" :key="s" :value="s">{{ s }}</el-radio-button>
        </el-radio-group>
        <el-input
          v-model="keyword"
          placeholder="搜索项目编号/名称/库区"
          clearable
          size="small"
          style="width: 220px"
          @keyup.enter="loadList"
          @clear="loadList"
        />
        <el-button size="small" @click="loadList">查询</el-button>
      </div>
      <div class="toolbar-right" v-if="canWrite">
        <el-button size="small" :loading="syncing" @click="handleSyncFromContracts">🔄 从现有合同同步</el-button>
        <el-button type="primary" size="small" @click="openCreate">+ 新建租赁项目</el-button>
      </div>
    </div>

    <el-alert
      type="info"
      :closable="false"
      style="margin-bottom: 12px"
      title="一单到底主线：每个货架采购+出租项目串联 ①报价测算 → ②双合同落定 → ③排产发货 → ④过磅安装验收 → ⑤收租开票 → ⑥5年质保 → ⑦留购结项，现场验收后自动推算采购月结账期与真实毛利。"
    />

    <el-table :data="list" v-loading="loading" border stripe @row-click="(r: ProjectListItem) => openDetail(r.id)" style="cursor: pointer">
      <el-table-column prop="projectNo" label="项目编号" width="145" />
      <el-table-column label="项目名称与形态" min-width="210">
        <template #default="{ row }">
          <div style="font-weight: 600">{{ row.name }}</div>
          <div class="sub-line">
            <el-tag size="small" :type="row.assetMode === '工程套装' ? 'warning' : 'info'" effect="plain">
              {{ row.assetMode || '工程套装' }}
            </el-tag>
            <span v-if="row.palletSlots"> {{ row.palletSlots }} 货位</span>
            <span v-if="row.actualWeighTons || row.plannedTons"> · {{ row.actualWeighTons ?? row.plannedTons }} 吨</span>
            <span v-if="row.warehouseZone"> · {{ row.warehouseZone }}</span>
          </div>
        </template>
      </el-table-column>
      <el-table-column label="当前阶段（7步主线）" width="160">
        <template #default="{ row }">
          <el-tag :type="stageTagType(row.stage)" size="small">{{ row.stage }}</el-tag>
          <div class="sub-line">第 {{ row.currentStepNo }} / 7 步</div>
        </template>
      </el-table-column>
      <el-table-column label="物权四件套" width="120" align="center">
        <template #default="{ row }">
          <el-tooltip
            :content="row.rightsComplete ? '物权四件套全部齐备 ✓' : `待补：${(row.missingRights || []).join('、') || '签章/铭牌/中登/保险'}`"
            placement="top"
          >
            <el-tag
              :type="(row.rightsScore ?? 0) >= 4 ? 'success' : (row.rightsScore ?? 0) >= 2 ? 'warning' : 'danger'"
              size="small"
              effect="plain"
            >
              🛡️ {{ row.rightsScore ?? 0 }} / 4
            </el-tag>
          </el-tooltip>
          <div v-if="row.insuranceExpireDate" class="sub-line">险至 {{ row.insuranceExpireDate }}</div>
        </template>
      </el-table-column>
      <el-table-column label="承租客户 / 供应商" min-width="180">
        <template #default="{ row }">
          <div>客：{{ row.customerName || '待定' }}</div>
          <div class="sub-line">供：{{ row.supplierName || '待定' }}</div>
        </template>
      </el-table-column>
      <el-table-column label="双合同与套装" min-width="165">
        <template #default="{ row }">
          <div>租：{{ row.rentContractNo || '未签' }}</div>
          <div class="sub-line">采：{{ row.purchaseContractNo || '未签' }}</div>
        </template>
      </el-table-column>
      <el-table-column v-if="!isLp" label="采购投入" width="125" align="right">
        <template #default="{ row }">{{ fmtMoney(row.purchaseTotal) }}</template>
      </el-table-column>
      <el-table-column label="实收租金" width="125" align="right">
        <template #default="{ row }">{{ fmtMoney(row.receivedRent) }}</template>
      </el-table-column>
      <el-table-column v-if="!isLp" label="净现金流 / 预计毛利" width="165" align="right">
        <template #default="{ row }">
          <div :style="{ color: (row.actualNetCashflow ?? 0) >= 0 ? '#16a34a' : '#d97706', fontWeight: 600 }">
            {{ fmtMoney(row.actualNetCashflow) }}
          </div>
          <div class="sub-line">毛利 {{ fmtMoney(row.expectedGrossProfit) }}</div>
        </template>
      </el-table-column>
      <el-table-column label="回本进度" width="110" align="center">
        <template #default="{ row }">
          <span v-if="row.paybackProgress != null">{{ fmtPct(row.paybackProgress) }}</span>
          <span v-else>—</span>
          <div v-if="row.paybackPeriodNo" class="sub-line">第{{ row.paybackPeriodNo }}期回本</div>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="190" fixed="right">
        <template #default="{ row }">
          <el-button link type="primary" size="small" @click.stop="openDetail(row.id)">详情</el-button>
          <el-button
            v-if="canWrite && row.rentContractId && !row.purchaseContractId"
            link
            type="success"
            size="small"
            @click.stop="openQuickPcForProject(row)"
          >
            配采购合同
          </el-button>
          <el-button v-if="canWrite" link type="danger" size="small" @click.stop="handleDeleteProject(row)">删除</el-button>
        </template>
      </el-table-column>
    </el-table>

    <!-- 新建/编辑项目弹窗 -->
    <el-dialog v-model="formVisible" :title="formMode === 'create' ? '新建货架/设备租赁项目' : '编辑项目与双合同绑定'" width="720px">
      <el-form :model="form" label-width="115px" size="small">
        <el-row :gutter="12">
          <el-col :span="12">
            <el-form-item label="项目名称" required>
              <el-input v-model="form.name" placeholder="如：东莞A仓2279货位重型货架项目" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="资产建档形态">
              <el-radio-group v-model="form.assetMode">
                <el-radio-button value="工程套装">工程套装（货架整套）</el-radio-button>
                <el-radio-button value="单机设备">单机设备</el-radio-button>
              </el-radio-group>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="承租客户">
              <el-select v-model="form.customerId" filterable clearable style="width: 100%" placeholder="选择客户">
                <el-option v-for="c in customers" :key="c.id" :label="c.name" :value="c.id" />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="货架/设备供应商">
              <el-select v-model="form.supplierId" filterable clearable style="width: 100%" placeholder="选择供应商">
                <el-option v-for="s in suppliers" :key="s.id" :label="s.name" :value="s.id" />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="绑定租赁合同">
              <el-select v-model="form.rentContractId" filterable clearable style="width: 100%" placeholder="可选，先采后签可后补">
                <el-option v-for="ct in contracts" :key="ct.id" :label="`${ct.no} · ${ct.customerName || ''}`" :value="ct.id" />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="绑定采购合同">
              <el-select v-model="form.purchaseContractId" filterable clearable style="width: 100%" placeholder="可选，绑定后自动对齐双合同">
                <el-option v-for="pc in purchaseContracts" :key="pc.id" :label="`${pc.contractNo} · ${pc.supplierName || ''}`" :value="pc.id" />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :span="24">
            <el-form-item label="绑定工程套装/资产">
              <el-select v-model="form.primaryAssetId" filterable clearable style="width: 100%" placeholder="可选，绑定已有工程套装/主设备台账">
                <el-option
                  v-for="a in assets"
                  :key="a.id"
                  :label="`${a.serialNo} · ${a.assetMode || '单机设备'} · ${a.model || a.category}`"
                  :value="a.id"
                />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :span="8">
            <el-form-item label="规划货位数">
              <el-input-number v-model="form.palletSlots" :min="0" :precision="0" style="width: 100%" placeholder="如 2279" />
            </el-form-item>
          </el-col>
          <el-col :span="8">
            <el-form-item label="设计吨数(t)">
              <el-input-number v-model="form.plannedTons" :min="0" :precision="2" style="width: 100%" placeholder="如 45.00" />
            </el-form-item>
          </el-col>
          <el-col :span="8">
            <el-form-item label="质保年限(年)">
              <el-input-number v-model="form.warrantyYears" :min="0" :max="20" style="width: 100%" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="安装库区/楼层">
              <el-input v-model="form.warehouseZone" placeholder="如：B栋二楼东区" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="直发安装地址">
              <el-input v-model="form.deliveryAddress" placeholder="供应商直发客户仓地址" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="现场对接人">
              <el-input v-model="form.deliveryContact" placeholder="姓名 + 电话" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="报价本金(元)">
              <el-input-number v-model="form.quotePrincipal" :min="0" :precision="2" style="width: 100%" />
            </el-form-item>
          </el-col>
          <el-col :span="8">
            <el-form-item label="租期(月)">
              <el-input-number v-model="form.quoteTermMonths" :min="1" :max="120" style="width: 100%" />
            </el-form-item>
          </el-col>
          <el-col :span="8">
            <el-form-item label="测算月租(元)">
              <el-input-number v-model="form.quoteMonthRent" :min="0" :precision="2" style="width: 100%" />
            </el-form-item>
          </el-col>
          <el-col :span="8">
            <el-form-item label="期末优先购买价(元)">
              <el-input-number v-model="form.quoteBuyoutPrice" :min="0" :precision="2" placeholder="默认按评估原值 5%" style="width: 100%" />
            </el-form-item>
          </el-col>
          <el-col :span="24">
            <el-form-item label="项目备注">
              <el-input v-model="form.remark" type="textarea" :rows="2" />
            </el-form-item>
          </el-col>
        </el-row>
      </el-form>
      <template #footer>
        <el-button @click="formVisible = false">取消</el-button>
        <el-button type="primary" :loading="formSaving" @click="submitForm">保存</el-button>
      </template>
    </el-dialog>

    <!-- 项目全生命周期抽屉 -->
    <QuickPurchaseContractDialog v-model="quickPcVisible" :seed="quickPcSeed" @created="onQuickPcCreated" />
    <el-drawer v-model="drawerVisible" :title="detail ? `${detail.projectNo} · ${detail.name}` : '项目详情'" size="78%">
      <div v-if="detail" v-loading="detailLoading" class="drawer-body">
        <!-- 顶部快捷联动栏 -->
        <div class="action-bar">
          <el-tag :type="stageTagType(detail.stage)">{{ detail.stage }}（第 {{ detail.currentStepNo }}/7 步）</el-tag>
          <el-tag type="warning" effect="plain">{{ detail.assetMode || '工程套装' }}</el-tag>
          <div style="flex: 1" />
          <el-button v-if="canWrite" size="small" @click="openEdit(detail)">✏️ 编辑 / 绑双合同</el-button>
          <el-button
            v-if="canWrite && !detail.primaryAssetId"
            size="small"
            type="warning"
            :loading="kitCreating"
            @click="handleCreateKitAsset"
          >
            📦 一键建工程套装资产
          </el-button>
          <el-button size="small" @click="router.push('/quote')">🧮 报价测算</el-button>
          <el-button v-if="detail.rentContractId" size="small" type="primary" plain @click="router.push('/contract')">
            📄 租赁合同 {{ detail.rentContractNo }}
          </el-button>
          <el-button v-if="detail.purchaseContractId" size="small" type="success" plain @click="router.push({ path: '/purchase-contract', query: { id: String(detail.purchaseContractId) } })">
            📑 采购合同 {{ detail.purchaseContractNo }}
          </el-button>
          <el-button v-else-if="canWrite && detail.rentContractId" size="small" type="success" @click="openQuickPcForProject(detail)">
            📑 一键生成采购合同
          </el-button>
          <el-button size="small" @click="router.push('/rent')">🧾 收租开票</el-button>
          <el-button v-if="canWrite" size="small" type="danger" plain @click="handleDeleteProject()">🗑️ 删除项目</el-button>
        </div>

        <!-- 7步全生命周期可视化进度条 -->
        <el-card shadow="never" class="sec-card">
          <template #header><b>7 步全生命周期追踪（报价 → 双合同 → 排产 → 过磅验收 → 收租开票 → 5年质保 → 留购结项）</b></template>
          <el-steps :active="Math.max(0, detail.currentStepNo - 1)" align-center finish-status="success">
            <el-step
              v-for="s in detail.steps"
              :key="s.stepNo"
              :title="`${s.stepNo}. ${s.title}`"
              :status="s.status === 'done' ? 'success' : s.status === 'active' ? 'process' : 'wait'"
              :description="s.summary + (s.dateText ? ` (${s.dateText})` : '')"
            />
          </el-steps>
        </el-card>

        <!-- V140: 物权风控四件套进度卡（0/4 -> 4/4） -->
        <el-card shadow="never" class="sec-card">
          <template #header>
            <div style="display: flex; justify-content: space-between; align-items: center">
              <div>
                <b>🛡️ 物权风控四件套（融资租赁核心资产保障）</b>
                <el-tag
                  :type="(detail.rightsScore ?? 0) >= 4 ? 'success' : (detail.rightsScore ?? 0) >= 2 ? 'warning' : 'danger'"
                  size="small"
                  style="margin-left: 8px"
                >
                  已完成 {{ detail.rightsScore ?? 0 }} / 4
                </el-tag>
                <el-tag v-if="detail.rentContractPendingSign" type="warning" size="small" effect="plain" style="margin-left: 6px">
                  合同已投产待签章
                </el-tag>
              </div>
              <el-button v-if="canWrite" type="primary" size="small" plain @click="openRightsDlg(detail)">
                ✏️ 登记 / 更新物权四件套
              </el-button>
            </div>
          </template>
          <el-row :gutter="10">
            <el-col :span="6" v-for="ri in (detail.rightsItems || [])" :key="ri.code">
              <div class="rights-box" :class="{ done: ri.done, warn: !ri.done || !!ri.warning }">
                <div class="rights-head">
                  <span class="rights-title">{{ ri.done ? '✅' : '⚠️' }} {{ ri.title }}</span>
                </div>
                <div class="rights-detail">{{ ri.detail }}</div>
                <div v-if="ri.warning" class="rights-warn">{{ ri.warning }}</div>
              </div>
            </el-col>
          </el-row>
        </el-card>

        <!-- V140: 项目财务一页办结（在抽屉内直接收租核销 / 3%开票 / 合并FIFO / 采购付款 / 13%收票） -->
        <el-card v-if="canFinance && (detail.rentContractId || detail.purchaseContractId)" shadow="never" class="sec-card">
          <template #header>
            <div style="display: flex; justify-content: space-between; align-items: center">
              <b>⚡ 项目财务一页办结（免跳转多页，同屏完成收款/付款与发票核销）</b>
              <span class="sub-line">操作完成后自动生成双账凭证并实时刷新本页利润全景</span>
            </div>
          </template>
          <el-row :gutter="12">
            <el-col :span="detail.purchaseContractId && !isLp ? 12 : 24" v-if="detail.rentContractId">
              <div class="onepage-box">
                <div class="onepage-head">
                  <b>💰 承租客户侧（{{ detail.rentContractNo }}）</b>
                  <span class="sub-line">
                    待收 {{ unpaidProjectBills.length }} 期 · 待开3%票 {{ pendingInvoiceBills.length }} 笔
                  </span>
                </div>
                <div class="onepage-actions">
                  <el-button size="small" type="success" :disabled="!unpaidProjectBills.length" @click="openQuickRentMatch()">
                    💰 收租核销（含3%开票）
                  </el-button>
                  <el-button size="small" type="warning" plain @click="openQuickFifo">
                    ⚡ 合并/预收多期 FIFO
                  </el-button>
                  <el-button size="small" type="primary" plain :disabled="!pendingInvoiceBills.length" @click="openQuickSalesInvoice()">
                    🧾 补登 3% 销项票
                  </el-button>
                </div>
              </div>
            </el-col>
            <el-col :span="detail.rentContractId ? 12 : 24" v-if="detail.purchaseContractId && !isLp">
              <div class="onepage-box">
                <div class="onepage-head">
                  <b>📑 供应商采购侧（{{ detail.purchaseContractNo }}）</b>
                  <span class="sub-line" v-if="projectPcDetail">
                    待付 {{ fmtMoney(projectPcDetail.contract.summary.unpaid) }} · 未收13%票 {{ fmtMoney(projectPcDetail.contract.summary.uninvoiced) }}
                  </span>
                </div>
                <div class="onepage-actions">
                  <el-button
                    size="small"
                    type="primary"
                    :disabled="!projectPcDetail || (projectPcDetail.contract.summary.unpaid ?? 0) <= 0"
                    @click="openQuickPcPay"
                  >
                    💳 登记采购付款
                  </el-button>
                  <el-button
                    size="small"
                    type="success"
                    plain
                    :disabled="!projectPcDetail || (projectPcDetail.contract.summary.uninvoiced ?? 0) <= 0"
                    @click="openQuickPcInvoice"
                  >
                    📑 登记 13% 进项票
                  </el-button>
                </div>
              </div>
            </el-col>
          </el-row>
        </el-card>

        <!-- 真实账利润与回本概览（已绑租赁合同时展示） -->
        <el-card v-if="detail.panorama" shadow="never" class="sec-card">
          <template #header>
            <div style="display: flex; justify-content: space-between; align-items: center">
              <b>项目真实账利润全景（含双合同实收实付、回本进度与税负估算）</b>
              <span class="sub-line" v-if="detail.panorama.paybackPeriodNo">
                预计第 {{ detail.panorama.paybackPeriodNo }} 期回本 · 峰值资金占用 {{ fmtMoney(detail.panorama.peakCapitalOutlay) }}
              </span>
            </div>
          </template>
          <el-row :gutter="12" class="kpi-grid">
            <el-col :span="4" v-if="detail.costVisible">
              <div class="kpi-box">
                <div class="kpi-label">采购总投入</div>
                <div class="kpi-val">{{ fmtMoney(detail.panorama.purchaseTotal) }}</div>
                <div class="kpi-sub">已付 {{ fmtMoney(detail.panorama.purchasePaid) }}</div>
              </div>
            </el-col>
            <el-col :span="4">
              <div class="kpi-box">
                <div class="kpi-label">合同租金+留购</div>
                <div class="kpi-val">{{ fmtMoney(detail.panorama.plannedCustomerTotal) }}</div>
                <div class="kpi-sub">已收 {{ fmtMoney(detail.panorama.receivedRent) }}</div>
              </div>
            </el-col>
            <el-col :span="4" v-if="detail.costVisible">
              <div class="kpi-box">
                <div class="kpi-label">实际净现金流</div>
                <div class="kpi-val" :style="{ color: (detail.panorama.actualNetCashflow ?? 0) >= 0 ? '#16a34a' : '#d97706' }">
                  {{ fmtMoney(detail.panorama.actualNetCashflow) }}
                </div>
                <div class="kpi-sub">实收 − 实付</div>
              </div>
            </el-col>
            <el-col :span="4" v-if="detail.costVisible">
              <div class="kpi-box">
                <div class="kpi-label">全期预计毛利</div>
                <div class="kpi-val" style="color: #16a34a">{{ fmtMoney(detail.panorama.expectedGrossProfit) }}</div>
                <div class="kpi-sub">毛利率 {{ fmtPct(detail.panorama.expectedGrossMargin) }}</div>
              </div>
            </el-col>
            <el-col :span="4" v-if="detail.costVisible">
              <div class="kpi-box">
                <div class="kpi-label">税后净利(估)</div>
                <div class="kpi-val">{{ fmtMoney(detail.panorama.estimatedAfterTaxProfit) }}</div>
                <div class="kpi-sub">销项3%−进项13%</div>
              </div>
            </el-col>
            <el-col :span="4">
              <div class="kpi-box">
                <div class="kpi-label">回本进度</div>
                <div class="kpi-val">{{ fmtPct(detail.panorama.paybackProgress) }}</div>
                <div class="kpi-sub">已结 {{ detail.panorama.settledPeriods }}/{{ detail.panorama.totalPeriods }} 期</div>
              </div>
            </el-col>
          </el-row>
        </el-card>

        <!-- 现场交付、过磅、安装、三方验收与资料留档（Step 2 & 3 核心） -->
        <el-card shadow="never" class="sec-card">
          <template #header>
            <div style="display: flex; justify-content: space-between; align-items: center">
              <b>现场交付、过磅称重与三方验收工作台（保存后自动重算采购月结账期 + 5年质保 + 工程套装台账）</b>
              <div v-if="detail.weighDiffPct != null">
                <el-tag :type="detail.weighWithinTolerance ? 'success' : 'danger'" size="small">
                  过磅偏差 {{ detail.weighDiffPct > 0 ? '+' : '' }}{{ detail.weighDiffPct }}%
                  （{{ detail.weighWithinTolerance ? '±3% 允差内 ✓' : '超 ±3% 允差，需核对！' }}）
                </el-tag>
              </div>
            </div>
          </template>
          <el-form :model="deliveryForm" label-width="110px" size="small" :disabled="!canWrite">
            <el-row :gutter="12">
              <el-col :span="6">
                <el-form-item label="排产开始日">
                  <el-date-picker v-model="deliveryForm.productionStartDate" type="date" value-format="YYYY-MM-DD" style="width: 100%" />
                </el-form-item>
              </el-col>
              <el-col :span="6">
                <el-form-item label="工厂发货日">
                  <el-date-picker v-model="deliveryForm.shippedDate" type="date" value-format="YYYY-MM-DD" style="width: 100%" />
                </el-form-item>
              </el-col>
              <el-col :span="6">
                <el-form-item label="安装完工日">
                  <el-date-picker v-model="deliveryForm.installDoneDate" type="date" value-format="YYYY-MM-DD" style="width: 100%" />
                </el-form-item>
              </el-col>
              <el-col :span="6">
                <el-form-item label="载荷检测日">
                  <el-date-picker v-model="deliveryForm.loadTestDate" type="date" value-format="YYYY-MM-DD" style="width: 100%" />
                </el-form-item>
              </el-col>
              <el-col :span="6">
                <el-form-item label="三方验收合格">
                  <el-date-picker v-model="deliveryForm.acceptanceDate" type="date" value-format="YYYY-MM-DD" style="width: 100%" />
                </el-form-item>
              </el-col>
              <el-col :span="6">
                <el-form-item label="结算审核通过">
                  <el-date-picker v-model="deliveryForm.auditPassDate" type="date" value-format="YYYY-MM-DD" style="width: 100%" />
                </el-form-item>
              </el-col>
              <el-col :span="6">
                <el-form-item label="实际过磅(吨)">
                  <el-input-number v-model="deliveryForm.actualWeighTons" :min="0" :precision="2" style="width: 100%" />
                </el-form-item>
              </el-col>
              <el-col :span="6">
                <el-form-item label="实装货位数">
                  <el-input-number v-model="deliveryForm.palletSlots" :min="0" :precision="0" style="width: 100%" />
                </el-form-item>
              </el-col>
              <el-col :span="6">
                <el-form-item label="质保年限(年)">
                  <el-input-number v-model="deliveryForm.warrantyYears" :min="0" :max="20" style="width: 100%" />
                </el-form-item>
              </el-col>
              <el-col :span="6">
                <el-form-item label="质保到期日">
                  <el-input :model-value="detail.warrantyEndDate || '验收后自动推算'" disabled />
                </el-form-item>
              </el-col>
              <el-col :span="6">
                <el-form-item label="安装库区">
                  <el-input v-model="deliveryForm.warehouseZone" placeholder="如 B栋二楼东区" />
                </el-form-item>
              </el-col>
              <el-col :span="6">
                <el-form-item label="现场联系人">
                  <el-input v-model="deliveryForm.deliveryContact" />
                </el-form-item>
              </el-col>
            </el-row>
            <div style="text-align: right; margin-top: 4px" v-if="canWrite">
              <el-button type="primary" size="small" :loading="deliverySaving" @click="submitDelivery">
                💾 保存交付验收并自动级联账期与质保
              </el-button>
            </div>
          </el-form>

          <!-- 验收资料凭证上传（过磅单/送货单/安装现场照/载荷检测报告/三方验收单） -->
          <el-divider content-position="left">现场交付与验收资料留档（过磅单 / 送货单 / 安装照 / 载荷报告 / 三方验收单）</el-divider>
          <div style="display: flex; align-items: center; gap: 10px; margin-bottom: 10px" v-if="canWrite">
            <label class="upload-btn">
              <span>{{ fileUploading ? '上传中...' : '📎 上传交付/验收资料（图片/PDF/Office，≤20MB）' }}</span>
              <input type="file" style="display: none" :disabled="fileUploading" @change="handleDeliveryUpload" />
            </label>
          </div>
          <el-table :data="deliveryFiles" size="small" border v-if="deliveryFiles.length">
            <el-table-column prop="fileName" label="文件名" min-width="240" />
            <el-table-column prop="uploaderName" label="上传人" width="100" />
            <el-table-column prop="createTime" label="上传时间" width="160" />
            <el-table-column label="操作" width="140">
              <template #default="{ row }">
                <el-button link type="primary" size="small" @click="downloadBizFile(row.id, row.fileName)">下载</el-button>
                <el-button v-if="canWrite" link type="danger" size="small" @click="handleDeleteFile(row)">删除</el-button>
              </template>
            </el-table-column>
          </el-table>
          <div v-else class="sub-line">暂无验收资料，建议上传过磅单、安装现场照与三方竣工验收单。</div>
        </el-card>
      </div>
    </el-drawer>

    <!-- V140: 物权风控四件套登记弹窗 -->
    <el-dialog v-model="rightsDlg" title="🛡️ 登记 / 更新物权风控四件套" width="660px" destroy-on-close>
      <el-form :model="rightsForm" label-width="135px" size="small">
        <el-divider content-position="left">① 正式签章《设备租赁合同》原件 & ② 交付验收铭牌</el-divider>
        <el-row :gutter="12">
          <el-col :span="12">
            <el-form-item label="正式签章合同归档">
              <el-switch v-model="rightsForm.signedContractVerified" active-text="已归档原件" inactive-text="未归档" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="书面签章日期">
              <el-date-picker v-model="rightsForm.signedContractDate" type="date" value-format="YYYY-MM-DD" style="width: 100%" />
            </el-form-item>
          </el-col>
          <el-col :span="24" v-if="detail?.rentContractPendingSign && rightsForm.signedContractVerified">
            <el-form-item label="同步解除待签章">
              <el-checkbox v-model="rightsForm.clearPendingSign">
                同时将关联租赁合同 {{ detail.rentContractNo }} 从「已投产待签章」转为正常履约计息
              </el-checkbox>
            </el-form-item>
          </el-col>
          <el-col :span="24">
            <el-form-item label="验收确认书+铭牌照">
              <el-switch v-model="rightsForm.deliveryNameplateVerified" active-text="已核对交付验收单与现场铭牌实拍" inactive-text="待补齐" />
            </el-form-item>
          </el-col>
        </el-row>

        <el-divider content-position="left">③ 中登网动产融资统一登记</el-divider>
        <el-row :gutter="12">
          <el-col :span="24">
            <el-form-item label="中登网登记证明编号">
              <el-input v-model="rightsForm.zhongdengRegNo" placeholder="人民银行征信中心中登网动产融资统一登记编号" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="登记日期">
              <el-date-picker v-model="rightsForm.zhongdengRegDate" type="date" value-format="YYYY-MM-DD" style="width: 100%" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="登记到期日">
              <el-date-picker v-model="rightsForm.zhongdengExpireDate" type="date" value-format="YYYY-MM-DD" style="width: 100%" />
            </el-form-item>
          </el-col>
        </el-row>

        <el-divider content-position="left">④ 设备财产保险（到期前 30 天自动企微续保预警）</el-divider>
        <el-row :gutter="12">
          <el-col :span="12">
            <el-form-item label="财产保险单号">
              <el-input v-model="rightsForm.insurancePolicyNo" placeholder="设备财产一切险/机器损坏险保单号" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="保险保额(元)">
              <el-input-number v-model="rightsForm.insuranceAmount" :min="0" :precision="2" style="width: 100%" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="第一受益人">
              <el-input v-model="rightsForm.insuranceBeneficiary" placeholder="广州市曜石智能科技有限公司" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="保险到期日">
              <el-date-picker v-model="rightsForm.insuranceExpireDate" type="date" value-format="YYYY-MM-DD" style="width: 100%" />
            </el-form-item>
          </el-col>
        </el-row>
      </el-form>
      <template #footer>
        <el-button @click="rightsDlg = false">取消</el-button>
        <el-button type="primary" :loading="rightsSaving" @click="submitPropertyRights">保存物权四件套</el-button>
      </template>
    </el-dialog>

    <!-- V140: 抽屉内快捷收租核销（含同窗 3% 开票） -->
    <el-dialog v-model="quickRentDlg" title="💰 一页办结 · 收租核销（含同窗 3% 开票）" width="540px" destroy-on-close>
      <el-form label-width="115px" size="small">
        <el-form-item label="选择待收期次" required>
          <el-select v-model="quickRentForm.billId" style="width: 100%" @change="onQuickRentBillChange">
            <el-option
              v-for="b in unpaidProjectBills"
              :key="b.id"
              :label="`第${b.periodNo}期 (${b.dueDate}) · 应收 ${fmtMoney(b.amount)} · 剩 ${fmtMoney((b.amount || 0) - (b.receivedAmount || 0))}`"
              :value="b.id"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="本次实收(元)" required>
          <el-input-number v-model="quickRentForm.receivedAmount" :min="0.01" :precision="2" style="width: 210px" />
        </el-form-item>
        <el-form-item label="银行流水号">
          <el-input v-model="quickRentForm.bankSerial" placeholder="流水号或下方回单图片二选一" />
        </el-form-item>
        <el-form-item label="收款回单图片">
          <ProofUploader v-model="quickRentForm.proofFileIds" recognize-kind="receipt" />
        </el-form-item>
        <el-divider content-position="left" style="margin: 10px 0">同窗顺手登记 3% 销项票（可选）</el-divider>
        <el-form-item label="3% 销项发票号">
          <el-input v-model="quickRentForm.invoiceNo" placeholder="留空则核销后进入待开票队列" />
        </el-form-item>
        <el-form-item v-if="quickRentForm.invoiceNo.trim()" label="开票日期">
          <el-date-picker v-model="quickRentForm.invoiceDate" type="date" value-format="YYYY-MM-DD" style="width: 180px" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="quickRentDlg = false">取消</el-button>
        <el-button type="primary" :loading="quickRentSaving" @click="submitQuickRentMatch">确认核销过账</el-button>
      </template>
    </el-dialog>

    <!-- V140: 抽屉内快捷合并/预收多期 FIFO -->
    <el-dialog v-model="quickFifoDlg" title="⚡ 一页办结 · 合并打款 / 预收多期 FIFO 核销" width="540px" destroy-on-close>
      <el-form label-width="120px" size="small">
        <el-form-item label="承租客户"><b>{{ detail?.customerName }}</b>（自动覆盖该客户全部生效合同按到期日 FIFO 拆单）</el-form-item>
        <el-form-item label="合并实收(元)" required>
          <el-input-number v-model="quickFifoForm.receivedAmount" :min="0.01" :precision="2" style="width: 210px" />
        </el-form-item>
        <el-form-item label="银行流水号">
          <el-input v-model="quickFifoForm.bankSerial" placeholder="流水号或下方回单图片二选一" />
        </el-form-item>
        <el-form-item label="收款回单图片">
          <ProofUploader v-model="quickFifoForm.proofFileIds" recognize-kind="receipt" />
        </el-form-item>
        <el-form-item label="预收穿透未生单">
          <el-switch v-model="quickFifoForm.includeUnbilledSchedules" active-text="余款自动生成后续期次收租单并核销" />
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="quickFifoForm.remark" placeholder="如：合并缴纳多期租金" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="quickFifoDlg = false">取消</el-button>
        <el-button type="primary" :loading="quickFifoSaving" @click="submitQuickFifo">确认 FIFO 拆单核销</el-button>
      </template>
    </el-dialog>

    <!-- V140: 抽屉内快捷补登 3% 销项票 -->
    <el-dialog v-model="quickSalesInvDlg" title="🧾 一页办结 · 补登 3% 销项专票" width="500px" destroy-on-close>
      <el-form label-width="110px" size="small">
        <el-form-item label="选择收租单" required>
          <el-select v-model="quickSalesInvForm.billId" style="width: 100%" @change="onQuickSalesInvBillChange">
            <el-option
              v-for="b in pendingInvoiceBills"
              :key="b.id"
              :label="`${b.billNo} · 第${b.periodNo}期 · 已收 ${fmtMoney(b.receivedAmount)}`"
              :value="b.id"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="发票号码" required>
          <el-input v-model="quickSalesInvForm.invoiceNo" placeholder="20位电子专票号码" />
        </el-form-item>
        <el-form-item label="开票日期">
          <el-date-picker v-model="quickSalesInvForm.invoiceDate" type="date" value-format="YYYY-MM-DD" style="width: 180px" />
        </el-form-item>
        <el-form-item label="开票金额(元)">
          <el-input-number v-model="quickSalesInvForm.invoiceAmount" :min="0.01" :precision="2" style="width: 180px" />
        </el-form-item>
        <el-form-item label="税率(%)">
          <el-input-number v-model="quickSalesInvForm.invoiceTaxPct" :min="0" :max="100" :precision="2" style="width: 140px" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="quickSalesInvDlg = false">取消</el-button>
        <el-button type="primary" :loading="quickSalesInvSaving" @click="submitQuickSalesInvoice">确认登记</el-button>
      </template>
    </el-dialog>

    <!-- V140: 抽屉内快捷登记采购付款 -->
    <el-dialog v-model="quickPcPayDlg" title="💳 一页办结 · 登记供应商采购付款" width="540px" destroy-on-close>
      <el-form label-width="115px" size="small">
        <el-form-item label="付款节点">
          <el-select v-model="quickPcPayForm.termId" clearable placeholder="留空按节点顺序自动分摊" style="width: 100%" @change="onQuickPcTermChange">
            <el-option
              v-for="t in unpaidPcTerms"
              :key="t.id"
              :label="`${t.stageName}（到期 ${t.dueDate || '未定'}）· 待付 ${fmtMoney(t.unpaid)}`"
              :value="t.id"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="本次实付(元)" required>
          <el-input-number v-model="quickPcPayForm.amount" :min="0.01" :precision="2" style="width: 210px" />
        </el-form-item>
        <el-form-item label="付款日期" required>
          <el-date-picker v-model="quickPcPayForm.paidDate" type="date" value-format="YYYY-MM-DD" style="width: 180px" />
        </el-form-item>
        <el-form-item label="银行流水号">
          <el-input v-model="quickPcPayForm.bankSerial" placeholder="流水号或下方付款回单二选一" />
        </el-form-item>
        <el-form-item label="付款回单图片">
          <ProofUploader v-model="quickPcPayForm.proofFileIds" recognize-kind="receipt" />
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="quickPcPayForm.remark" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="quickPcPayDlg = false">取消</el-button>
        <el-button type="primary" :loading="quickPcPaySaving" @click="submitQuickPcPay">确认登记付款</el-button>
      </template>
    </el-dialog>

    <!-- V140: 抽屉内快捷登记 13% 采购进项票 -->
    <el-dialog v-model="quickPcInvDlg" title="📑 一页办结 · 登记 13% 采购进项专票" width="500px" destroy-on-close>
      <el-form label-width="110px" size="small">
        <el-form-item label="发票号码" required>
          <el-input v-model="quickPcInvForm.invoiceNo" placeholder="供应商开具的 13% 增值税专票号码" />
        </el-form-item>
        <el-form-item label="票种">
          <el-radio-group v-model="quickPcInvForm.invoiceType">
            <el-radio-button value="专票">13% 专票</el-radio-button>
            <el-radio-button value="普票">普票</el-radio-button>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="开票日期" required>
          <el-date-picker v-model="quickPcInvForm.issueDate" type="date" value-format="YYYY-MM-DD" style="width: 180px" />
        </el-form-item>
        <el-form-item label="价税合计(元)" required>
          <el-input-number v-model="quickPcInvForm.totalAmount" :min="0.01" :precision="2" style="width: 200px" />
        </el-form-item>
        <el-form-item label="税率(%)">
          <el-input-number v-model="quickPcInvForm.taxRatePct" :min="0" :max="100" :precision="2" style="width: 140px" />
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="quickPcInvForm.remark" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="quickPcInvDlg = false">取消</el-button>
        <el-button type="primary" :loading="quickPcInvSaving" @click="submitQuickPcInvoice">确认登记进项票</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.project-page { padding: 4px 0; }
.toolbar { display: flex; justify-content: space-between; align-items: center; flex-wrap: wrap; gap: 10px; margin-bottom: 12px; }
.toolbar-left { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; }
.toolbar-right { display: flex; gap: 8px; }
.sub-line { font-size: 12px; color: #6b7280; margin-top: 2px; }
.drawer-body { padding: 0 4px; }
.action-bar { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; margin-bottom: 12px; }
.sec-card { margin-bottom: 14px; }
.kpi-grid { margin-top: 4px; }
.kpi-box { background: #f8fafc; border: 1px solid #e5e7eb; border-radius: 6px; padding: 10px 12px; }
.kpi-label { font-size: 12px; color: #6b7280; }
.kpi-val { font-size: 17px; font-weight: 700; margin: 4px 0 2px; color: #111827; }
.kpi-sub { font-size: 11px; color: #6b7280; }
.upload-btn {
  display: inline-block; padding: 6px 12px; background: #eff6ff; color: #1d4ed8;
  border: 1px dashed #93c5fd; border-radius: 6px; cursor: pointer; font-size: 12px;
}
.upload-btn:hover { background: #dbeafe; }
.rights-box { border: 1px solid #e5e7eb; border-radius: 6px; padding: 10px 12px; background: #f8fafc; min-height: 92px; }
.rights-box.done { border-color: #bbf7d0; background: #f0fdf4; }
.rights-box.warn { border-color: #fde68a; background: #fffbeb; }
.rights-head { font-weight: 600; font-size: 13px; color: #111827; margin-bottom: 4px; }
.rights-detail { font-size: 12px; color: #374151; line-height: 1.5; }
.rights-warn { font-size: 11.5px; color: #b45309; margin-top: 4px; line-height: 1.4; }
.onepage-box { border: 1px solid #e5e7eb; border-radius: 6px; padding: 10px 12px; background: #f8fafc; }
.onepage-head { display: flex; justify-content: space-between; align-items: center; margin-bottom: 8px; font-size: 13px; }
.onepage-actions { display: flex; flex-wrap: wrap; gap: 8px; }
</style>
