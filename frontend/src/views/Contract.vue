<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  fetchContracts, fetchContractDetail, deleteContract, setContractPendingSign, signContract, voidContract, renewContract, changeContract,
  editContract, fetchContractFiles, uploadContractFile, CONTRACT_ATTACHMENT_EXTS, CONTRACT_ATTACHMENT_MAX_MB,
  saveContractBoq, importContractBoq, exportContractBoq, generateAssetsFromBoq, BOQ_ASSET_CATEGORIES,
  fetchContractPaymentTerms, saveContractPaymentTerms,
  fetchEarlyBuyoutPreview, executeEarlyBuyout,
  type ContractListItem, type ContractDetail, type ContractFile, type BoqLine, type BoqImportResult,
  type ContractPaymentTermView, type EarlyBuyoutPreview,
} from '@/api/contract'
import { fetchCustomerPool, type CustomerPoolItem } from '@/api/customer'
import { fetchAssets, checkUploadFile, saveFile, toTermRows, toTermInputs, checkTermRows,
  type AssetListItem, type TermRow } from '@/api/asset'
import PaymentTermsEditor from '@/components/PaymentTermsEditor.vue'
import ProjectPanoramaDrawer from '@/components/ProjectPanoramaDrawer.vue'
import QuickPurchaseContractDialog, { type QuickPcSeed } from '@/components/QuickPurchaseContractDialog.vue'
import { sessionRole } from '@/utils/session'

const route = useRoute()
const router = useRouter()
const canCreatePc = computed(() => ['老板', '财务', '供应链', '销售'].includes(sessionRole.value || localStorage.getItem('rent_user_role') || ''))
const quickPcVisible = ref(false)
const quickPcSeed = ref<QuickPcSeed | null>(null)
function openQuickPcFromContract(c: { id: number; no: string; customerName?: string; equipmentTotal?: number | null }) {
  quickPcSeed.value = {
    rentContractId: c.id,
    rentContractNo: c.no,
    customerName: c.customerName,
    defaultAmount: c.equipmentTotal || undefined,
    defaultWarrantyYears: 5,
  }
  quickPcVisible.value = true
}
function onQuickPcCreated(pcId: number) {
  ElMessageBox.confirm('配套采购合同已生成并自动关联至项目中心，是否立即前往查看采购付款节点？', '租采联单成功', {
    type: 'success',
    confirmButtonText: '前往查看采购合同',
    cancelButtonText: '留在合同页',
  })
    .then(() => router.push({ path: '/purchase-contract', query: { id: String(pcId) } }))
    .catch(() => {})
}

// ---- 客户(客户 CRM) / 设备(设备租赁台账) 选项 ----
const customers = ref<CustomerPoolItem[]>([])
const customersLoading = ref(false)
async function loadCustomers() {
  customersLoading.value = true
  try {
    customers.value = (await fetchCustomerPool({ page: 1, size: 1000 })).records
  } finally {
    customersLoading.value = false
  }
}
const assetOptions = ref<AssetListItem[]>([])
const assetsLoading = ref(false)
async function loadAssets() {
  assetsLoading.value = true
  try {
    assetOptions.value = (await fetchAssets({ page: 1, size: 1000 })).records
  } finally {
    assetsLoading.value = false
  }
}
/** 可签约设备:台账状态为 采购/投放(未在租) */
const signableAssets = computed(() => assetOptions.value.filter((a) => a.status === '采购' || a.status === '投放'))
function goCustomer(id?: number) {
  if (id) router.push({ path: '/customer', query: { id: String(id) } })
}
function goAsset(id?: number) {
  if (id) router.push({ path: '/asset', query: { id: String(id) } })
}

// ---- 列表 ----
const filters = reactive<{ status: string; keyword: string; customerId?: number }>({ status: '', keyword: '' })
const statuses = ['草稿', '生效', '到期转让', '关闭', '已作废']
const list = ref<ContractListItem[]>([])
const total = ref(0)
const loading = ref(false)
async function loadList() {
  loading.value = true
  try {
    const params: Record<string, any> = { page: 1, size: 200 }
    if (filters.status) params.status = filters.status
    if (filters.keyword) params.keyword = filters.keyword
    if (filters.customerId) params.customerId = filters.customerId
    const res = await fetchContracts(params)
    list.value = res.records
    total.value = res.total
  } finally {
    loading.value = false
  }
}
const statusType: Record<string, string> = { 草稿: 'info', 生效: 'success', 到期转让: 'primary', 关闭: 'warning', 已作废: 'danger' }
function money(v?: number | null) {
  if (v === null || v === undefined) return '🔒'
  return v >= 10000 ? (v / 10000).toFixed(2) + '万' : '¥' + v.toLocaleString()
}

// ---- 详情 ----
const detail = ref<ContractDetail | null>(null)
const drawer = ref(false)
const panoramaDrawer = ref(false)
const panoramaContractId = ref<number | null>(null)
function openPanorama(id: number) {
  panoramaContractId.value = id
  panoramaDrawer.value = true
}
async function openDetail(id: number) {
  detail.value = await fetchContractDetail(id)
  drawer.value = true
  loadFiles()
  loadPaymentTerms(id)
}

// ---- 签约 ----
const signVisible = ref(false)
const signSaving = ref(false)
const signForm = reactive<Record<string, any>>({})
const signScheduleItems = ref<any[]>([])
function resetSign() {
  Object.keys(signForm).forEach((k) => delete signForm[k])
  signScheduleItems.value = []
  Object.assign(signForm, {
    no: '', customerId: filters.customerId, nature: '有形动产经营租赁',
    termMonths: undefined, monthRent: undefined, deposit: 0,
    endTransferPrice: undefined, targetIrrPct: undefined, leaseAnnualRate: undefined,
    interestMode: 'd', finalDealPrice: undefined,
    signDate: '', startDate: '', firstPayDate: '', payDayOfMonth: 15,
    invoiceTaxPct: 3, invoiceDeadlineDays: 10, overdueDailyPct: 0.05,
    remark: '',
    pendingSign: false,
    assetBindMode: 'auto',
    autoAssetCategory: '货架',
    autoAssetModel: '',
    autoAssetPurchasePrice: undefined,
    assets: [{ assetId: undefined, allocRent: undefined }],
  })
}
async function openSign(quoteDraft?: any) {
  resetSign()
  if (quoteDraft) {
    signForm.nature = quoteDraft.nature || '有形动产经营租赁'
    signForm.termMonths = quoteDraft.termMonths
    signForm.monthRent = quoteDraft.monthRent
    signForm.deposit = quoteDraft.deposit ?? 0
    signForm.endTransferPrice = quoteDraft.endTransferPrice ?? undefined
    signForm.leaseAnnualRate = quoteDraft.leaseAnnualRate
    signForm.interestMode = quoteDraft.interestMode || 'd'
    signForm.finalDealPrice = quoteDraft.finalDealPrice ?? quoteDraft.equipmentTotal
    signForm.autoAssetPurchasePrice = quoteDraft.purchasePrice ?? undefined
    if (quoteDraft.targetIrr != null) signForm.targetIrrPct = Math.round(quoteDraft.targetIrr * 10000) / 100
    signForm.startDate = quoteDraft.startDate || ''
    signForm.firstPayDate = quoteDraft.firstPayDate || ''
    signForm.payDayOfMonth = quoteDraft.payDayOfMonth ?? 15
    signScheduleItems.value = Array.isArray(quoteDraft.scheduleItems) ? quoteDraft.scheduleItems : []
  }
  signVisible.value = true
  await Promise.all([customers.value.length ? null : loadCustomers(), loadAssets()])
}
function addAssetRow() { signForm.assets.push({ assetId: undefined, allocRent: undefined }) }
function removeAssetRow(i: number) { signForm.assets.splice(i, 1) }
function assetLabel(a: AssetListItem) {
  return `${a.serialNo} · ${a.category}${a.model ? ' · ' + a.model : ''} · ${a.status}`
    + (a.intendedCustomerName ? ` · 意向:${a.intendedCustomerName}` : '')
}
async function submitSign() {
  const autoMode = signForm.assetBindMode === 'auto'
  const assets = autoMode ? [] : signForm.assets.filter((a: any) => a.assetId)
  if (!signForm.no || !signForm.customerId) {
    ElMessage.warning('合同编号、客户必填'); return
  }
  if (autoMode) {
    if (!signForm.monthRent || signForm.monthRent <= 0) {
      ElMessage.warning('自动建档模式需填写月租合计'); return
    }
  } else {
    if (!assets.length) { ElMessage.warning('请至少选择 1 台已有设备，或切换为「签约自动建档设备」'); return }
    if (new Set(assets.map((a: any) => a.assetId)).size !== assets.length) {
      ElMessage.warning('同一台设备不能重复挂载'); return
    }
  }
  const body: Record<string, any> = {
    no: signForm.no,
    customerId: signForm.customerId,
    pendingSign: Boolean(signForm.pendingSign),
  }
  if (autoMode) {
    body.autoAssetCategory = signForm.autoAssetCategory || '货架'
    if (signForm.autoAssetModel?.trim()) body.autoAssetModel = signForm.autoAssetModel.trim()
    if (signForm.autoAssetPurchasePrice != null) body.autoAssetPurchasePrice = signForm.autoAssetPurchasePrice
  } else {
    body.assets = assets
  }
  for (const k of ['nature', 'termMonths', 'monthRent', 'deposit', 'endTransferPrice', 'leaseAnnualRate',
    'interestMode', 'finalDealPrice', 'signDate', 'startDate', 'firstPayDate', 'payDayOfMonth',
    'invoiceDeadlineDays', 'remark']) {
    if (signForm[k] !== undefined && signForm[k] !== '' && signForm[k] !== null) body[k] = signForm[k]
  }
  if (signForm.targetIrrPct != null) body.targetIrr = Math.round(Number(signForm.targetIrrPct) * 100) / 10000
  if (signForm.invoiceTaxPct != null) body.invoiceTaxRate = Math.round(Number(signForm.invoiceTaxPct) * 10000) / 1000000
  if (signForm.overdueDailyPct != null) body.overdueDailyRate = Math.round(Number(signForm.overdueDailyPct) * 10000) / 1000000
  if (signScheduleItems.value.length) body.scheduleItems = signScheduleItems.value
  signSaving.value = true
  try {
    const id = await signContract(body)
    ElMessage.success('签约成功 · 已自动生成 N 期租金计划，可在详情里上传合同压缩包')
    signVisible.value = false
    await loadList()
    openDetail(id)
  } finally {
    signSaving.value = false
  }
}

// ---- 合同付款方式(V118:唯一真相源,该合同下设备与采购单全部继承) ----
const payView = ref<ContractPaymentTermView | null>(null)
const payEditing = ref(false)
const paySaving = ref(false)
const payRows = ref<TermRow[]>([])
async function loadPaymentTerms(id: number) {
  payView.value = await fetchContractPaymentTerms(id)
  payEditing.value = false
}
function startPayEdit() {
  const v = payView.value
  if (!v) return
  payRows.value = toTermRows(v.terms.length ? v.terms : v.defaultTemplate)
  payEditing.value = true
}
function pctText(r?: number) {
  if (r == null) return '—'
  return (r * 100).toFixed(2).replace(/\.?0+$/, '') + '%'
}
async function submitPaymentTerms() {
  const v = payView.value
  if (!v) return
  const err = checkTermRows(payRows.value)
  if (err) { ElMessage.warning('付款方式：' + err); return }
  const lockedNames = v.terms.filter((t) => t.locked).map((t) => t.stageName)
  if (lockedNames.length) {
    try {
      await ElMessageBox.confirm(
        `阶段 ${lockedNames.join('、')} 已有付款，比例不能改、段不能删。其余改动保存后会重算该合同下 ${v.assets.length} 台设备的「待付」应付。确认保存？`,
        '保存合同付款方式', { type: 'warning', confirmButtonText: '确认保存' },
      )
    } catch { return }
  }
  paySaving.value = true
  try {
    payView.value = await saveContractPaymentTerms(v.contractId, toTermInputs(payRows.value))
    payEditing.value = false
    ElMessage.success('付款方式已保存，该合同下设备的待付应付已重算')
  } finally {
    paySaving.value = false
  }
}

// ---- 合同清单(《工程量清单计价表》;合计 = 设备总价) ----
const boqRows = ref<BoqLine[]>([])
const boqDiscountAmount = ref<number>(0)
const BOQ_ITEM_KINDS = ['实物配件', '安装运输', '检测等费用']
const boqEditing = ref(false)
const boqSaving = ref(false)
const boqImporting = ref(false)
const boqExporting = ref(false)
const boqGenerating = ref(false)
const boqImportResult = ref<BoqImportResult | null>(null)
const boqImportVisible = ref(false)

function rowAmount(r: BoqLine): number | null {
  if (r.amountManual) return r.amount ?? null
  if (r.qty == null || r.unitPrice == null) return null
  return Math.round(Number(r.qty) * Number(r.unitPrice) * 100) / 100
}
const boqDetailSubtotal = computed(() => Math.round(boqRows.value.reduce((sum, r) => sum + Number(rowAmount(r) ?? 0), 0) * 100) / 100)
const boqTotal = computed(() => Math.max(0, Math.round((boqDetailSubtotal.value - Number(boqDiscountAmount.value || 0)) * 100) / 100))
const boqTaxRate = computed(() => Number(detail.value?.taxRate ?? 0))
const boqWithoutTax = computed(() => (boqTaxRate.value > 0 ? Math.round((boqTotal.value / (1 + boqTaxRate.value)) * 100) / 100 : null))
const boqTaxAmount = computed(() => (boqWithoutTax.value == null ? null : Math.round((boqTotal.value - boqWithoutTax.value) * 100) / 100))

function startBoqEdit() {
  boqRows.value = (detail.value?.boq?.lines || []).map((l) => ({ ...l, itemKind: l.itemKind || '实物配件' }))
  boqDiscountAmount.value = Number(detail.value?.boq?.discountAmount ?? detail.value?.boqDiscountAmount ?? 0)
  if (!boqRows.value.length) addBoqRow()
  boqEditing.value = true
}
function cancelBoqEdit() {
  boqEditing.value = false
  boqRows.value = []
}
function addBoqRow() {
  boqRows.value.push({ name: '', model: null, spec: null, unit: '台', qty: 1, unitPrice: null, amount: null, amountManual: false, assetCategory: null, itemKind: '实物配件', remark: null })
}
function removeBoqRow(i: number) {
  const row = boqRows.value[i]
  if (row.generatedCount) {
    ElMessage.warning(`「${row.name}」已生成 ${row.generatedCount} 台设备，请先在设备台账里删除这些设备`)
    return
  }
  boqRows.value.splice(i, 1)
}
async function submitBoq() {
  const d = detail.value
  if (!d) return
  if (boqRows.value.some((r) => !String(r.name || '').trim())) {
    ElMessage.warning('清单每行都要填名称')
    return
  }
  boqSaving.value = true
  try {
    await saveContractBoq(d.id, boqRows.value, boqDiscountAmount.value || 0)
    ElMessage.success('合同清单已保存，最终成交价已同步为设备总价')
    boqEditing.value = false
    await openDetail(d.id)
    loadList()
  } finally {
    boqSaving.value = false
  }
}
function beforeBoqImport(file: File) {
  const err = checkUploadFile(file, ['xls', 'xlsx'], 10)
  if (err) {
    ElMessage.warning(err)
    return false
  }
  return true
}
async function boqImportRequest(options: any) {
  const d = detail.value
  if (!d) return
  const file = options.file as File
  try {
    await ElMessageBox.confirm(
      `导入「${file.name}」会整表替换本合同的清单（原有清单行删除；已生成设备的行会拦下来），合计将同步为合同设备总价。确认导入？`,
      '导入合同清单', { type: 'warning', confirmButtonText: '确认导入' },
    )
  } catch {
    return
  }
  boqImporting.value = true
  try {
    boqImportResult.value = await importContractBoq(d.id, file)
    boqImportVisible.value = true
    boqEditing.value = false
    await openDetail(d.id)
    loadList()
  } finally {
    boqImporting.value = false
  }
}
async function onExportBoq(template = false) {
  const d = detail.value
  if (!d) return
  boqExporting.value = true
  try {
    await exportContractBoq(d.id, d.no, template)
    ElMessage.success(template ? '模板已下载' : '已导出，可修改后再导入回系统')
  } finally {
    boqExporting.value = false
  }
}
async function onGenerateAssets() {
  const d = detail.value
  if (!d) return
  const pending = d.boq?.pendingAssets || 0
  if (!pending) {
    ElMessage.warning('没有待生成的设备：请在清单行的「生成设备品类」里选好品类，数量要大于已生成台数')
    return
  }
  try {
    await ElMessageBox.confirm(
      `按清单行数量生成 ${pending} 台设备，挂到本合同下（状态=采购，合同价取该行单价）。确认生成？`,
      '按清单生成设备', { type: 'warning', confirmButtonText: '确认生成' },
    )
  } catch {
    return
  }
  boqGenerating.value = true
  try {
    const res = await generateAssetsFromBoq(d.id)
    ElMessage.success(`已生成 ${res.created} 台设备` + (res.messages.length ? `：${res.messages.join('；')}` : ''))
    await openDetail(d.id)
    loadList()
  } finally {
    boqGenerating.value = false
  }
}
function goAssetsOfContract() {
  if (detail.value) router.push({ path: '/asset', query: { contractId: String(detail.value.id) } })
}

// ---- 编辑合同要素 ----
const editVisible = ref(false)
const editSaving = ref(false)
const editForm = reactive<Record<string, any>>({})
const canEdit = computed(() => !!detail.value && !detail.value.sensitiveMasked
  && (detail.value.status === '草稿' || detail.value.status === '生效'))
async function openEdit() {
  const d = detail.value
  if (!d) return
  Object.keys(editForm).forEach((k) => delete editForm[k])
  Object.assign(editForm, {
    customerId: d.customerId,
    nature: d.nature || '分期收款销售',
    targetIrrPct: d.targetIrr == null ? null : Math.round(d.targetIrr * 10000) / 100,
    leaseAnnualRate: d.leaseAnnualRate ?? null,
    interestMode: d.interestMode || 'b',
    taxRatePct: d.taxRate == null ? null : Math.round(d.taxRate * 1000000) / 10000,
    invoiceTaxPct: d.invoiceTaxRate == null ? 3 : Math.round(d.invoiceTaxRate * 10000) / 100,
    invoiceDeadlineDays: d.invoiceDeadlineDays ?? 10,
    payDayOfMonth: d.payDayOfMonth ?? null,
    firstPayDate: d.firstPayDate || '',
    termMonths: d.termMonths,
    monthRent: d.monthRent,
    endTransferPrice: d.endTransferPrice,
    deposit: d.deposit,
    startDate: d.startDate,
    signDate: d.signDate,
    remark: d.remark || '',
    detail: '',
  })
  editVisible.value = true
  if (!customers.value.length) await loadCustomers()
}
const billedPeriods = computed(() => detail.value?.schedule.filter((s) => s.planStatus === '已生成单').length || 0)
async function submitEdit() {
  const d = detail.value
  if (!d) return
  if (!editForm.customerId || !editForm.termMonths || editForm.monthRent == null || !editForm.startDate) {
    ElMessage.warning('客户、租期、月租、起租日必填'); return
  }
  if (d.status === '生效') {
    try {
      await ElMessageBox.confirm(
        `生效合同的修改会：保留已生成收租单的 ${billedPeriods.value} 期，其余期次按新租期、月租、起租日重新生成；押金有变化时自动记补收或退回；改客户会同步在租设备的承租客户。全部写入变更留痕。确认保存？`,
        '修改生效合同', { type: 'warning', confirmButtonText: '确认修改' },
      )
    } catch {
      return
    }
  }
  editSaving.value = true
  try {
    await editContract(d.id, {
      customerId: editForm.customerId,
      nature: editForm.nature,
      targetIrr: editForm.targetIrrPct == null ? null : Math.round(Number(editForm.targetIrrPct) * 100) / 10000,
      leaseAnnualRate: editForm.leaseAnnualRate ?? null,
      interestMode: editForm.interestMode || null,
      taxRate: editForm.taxRatePct == null ? null : Math.round(Number(editForm.taxRatePct) * 1000000) / 100000000,
      invoiceTaxRate: editForm.invoiceTaxPct == null ? null : Math.round(Number(editForm.invoiceTaxPct) * 10000) / 1000000,
      invoiceDeadlineDays: editForm.invoiceDeadlineDays ?? null,
      payDayOfMonth: editForm.payDayOfMonth ?? null,
      firstPayDate: editForm.firstPayDate || null,
      termMonths: editForm.termMonths,
      monthRent: editForm.monthRent,
      endTransferPrice: editForm.endTransferPrice ?? null,
      deposit: editForm.deposit ?? null,
      startDate: editForm.startDate,
      signDate: editForm.signDate || null,
      remark: editForm.remark,
      detail: editForm.detail,
    })
    editVisible.value = false
    ElMessage.success('合同已更新')
    await openDetail(d.id)
    loadList()
  } finally {
    editSaving.value = false
  }
}

// ---- 合同附件(压缩文件) ----
const files = ref<ContractFile[]>([])
const filesLoading = ref(false)
const uploading = ref(false)
const uploadPercent = ref(0)
const fileAccept = CONTRACT_ATTACHMENT_EXTS.map((e) => '.' + e).join(',')
async function loadFiles() {
  if (!detail.value || detail.value.sensitiveMasked) {
    files.value = []
    return
  }
  filesLoading.value = true
  try {
    files.value = await fetchContractFiles(detail.value.id)
  } catch {
    files.value = []
  } finally {
    filesLoading.value = false
  }
}
function beforeUpload(file: File) {
  const err = checkUploadFile(file, CONTRACT_ATTACHMENT_EXTS, CONTRACT_ATTACHMENT_MAX_MB)
  if (err) {
    ElMessage.warning(err)
    return false
  }
  return true
}
async function uploadRequest(options: any) {
  if (!detail.value) return
  uploading.value = true
  uploadPercent.value = 0
  try {
    await uploadContractFile(detail.value.id, options.file as File, (p) => { uploadPercent.value = p })
    ElMessage.success('合同附件已上传')
    await loadFiles()
  } finally {
    uploading.value = false
  }
}
function fileSize(bytes: number) {
  return bytes >= 1024 * 1024 ? (bytes / 1024 / 1024).toFixed(1) + ' MB' : Math.max(1, Math.round(bytes / 1024)) + ' KB'
}

// ---- 逆向操作 ----
async function doVoid() {
  if (!detail.value) return
  const { value } = await ElMessageBox.prompt('作废原因(整份红冲,限未采购)', '合同作废', { inputType: 'textarea' })
  await voidContract(detail.value.id, { detail: value })
  ElMessage.success('已作废(整份红冲)')
  openDetail(detail.value.id); loadList()
}
async function doRenew() {
  if (!detail.value) return
  const { value } = await ElMessageBox.prompt('续租追加期数(月)', '续租', { inputPattern: /^\d+$/, inputErrorMessage: '请输入正整数' })
  await renewContract(detail.value.id, { renewMonths: Number(value), detail: '续租' })
  ElMessage.success(`已续租 +${value} 期`)
  openDetail(detail.value.id); loadList()
}
async function doChange() {
  if (!detail.value) return
  await ElMessageBox.confirm('提前结清:截断剩余未到期计划,合同关闭,押金期末抵?', '提前结清', { type: 'warning' })
  await changeContract(detail.value.id, { detail: '提前结清' })
  ElMessage.success('已提前结清')
  openDetail(detail.value.id); loadList()
}

// ---- 租中提前买断试算与办理（V131） ----
const buyoutVisible = ref(false)
const buyoutLoading = ref(false)
const buyoutExecuting = ref(false)
const buyoutPreview = ref<EarlyBuyoutPreview | null>(null)
const buyoutForm = reactive({
  buyoutDate: new Date().toISOString().slice(0, 10),
  penaltyPct: 3,
  negotiatedAmount: undefined as number | undefined,
  remark: '',
})
async function loadBuyoutPreview() {
  if (!detail.value) return
  buyoutLoading.value = true
  try {
    buyoutPreview.value = await fetchEarlyBuyoutPreview(detail.value.id, {
      buyoutDate: buyoutForm.buyoutDate || undefined,
      penaltyRate: Number(buyoutForm.penaltyPct ?? 3) / 100,
    })
  } finally {
    buyoutLoading.value = false
  }
}
async function openEarlyBuyout() {
  if (!detail.value) return
  buyoutForm.buyoutDate = new Date().toISOString().slice(0, 10)
  buyoutForm.penaltyPct = 3
  buyoutForm.negotiatedAmount = undefined
  buyoutForm.remark = ''
  buyoutVisible.value = true
  await loadBuyoutPreview()
}
async function submitEarlyBuyout() {
  if (!detail.value || !buyoutPreview.value) return
  const amt = buyoutForm.negotiatedAmount ?? buyoutPreview.value.netBuyoutPayable
  try {
    await ElMessageBox.confirm(
      `确认对合同 ${detail.value.no} 办理提前买断？\n实付买断额：${money(amt)}；将截断未来未到期租金计划、押金期末抵扣并将挂账设备过户给客户。`,
      '确认提前买断',
      { type: 'warning', confirmButtonText: '确认办理' },
    )
  } catch { return }
  buyoutExecuting.value = true
  try {
    const res = await executeEarlyBuyout(detail.value.id, {
      buyoutDate: buyoutForm.buyoutDate || undefined,
      penaltyRate: Number(buyoutForm.penaltyPct ?? 3) / 100,
      negotiatedAmount: buyoutForm.negotiatedAmount ?? null,
      remark: buyoutForm.remark || undefined,
    })
    ElMessage.success(`提前买断已办结：实付 ${money(res.finalBuyoutAmount)}，截断 ${res.truncatedPeriods} 期，过户 ${res.transferredAssets} 套/台`)
    buyoutVisible.value = false
    await openDetail(detail.value.id)
    await loadList()
  } finally {
    buyoutExecuting.value = false
  }
}

const filterCustomerName = computed(() =>
  filters.customerId ? (customers.value.find((c) => c.id === filters.customerId)?.name || `客户#${filters.customerId}`) : '')
async function togglePendingSign() {
  if (!detail.value) return
  const nextPending = !detail.value.pendingSign
  const msg = nextPending
    ? `将合同「${detail.value.no}」标为「已投产待签章」？期间正常保留应收与折旧，暂停逾期告警与罚息，未收逾期单自动回退为待收。`
    : `确认合同「${detail.value.no}」已正式盖章签署？将立即恢复正常履约与逾期监控。`
  try {
    await ElMessageBox.confirm(msg, nextPending ? '标为已投产待签章' : '确认已正式签章', { type: nextPending ? 'warning' : 'success' })
  } catch { return }
  await setContractPendingSign(detail.value.id, nextPending)
  ElMessage.success(nextPending ? '已标为已投产待签章（已暂缓逾期与罚息）' : '已确认正式签章，恢复正常履约')
  await openDetail(detail.value.id)
  await loadList()
}
async function doDeleteContract() {
  if (!detail.value) return
  try {
    await ElMessageBox.confirm(
      `确认安全删除租赁合同「${detail.value.no}」？将自动释放挂载设备回「采购」态并清理未核销租金计划（已有收款核销的合同禁止直接删除）。`,
      '安全删除合同',
      { type: 'warning', confirmButtonText: '确认删除' },
    )
  } catch { return }
  await deleteContract(detail.value.id)
  ElMessage.success('租赁合同已安全删除，挂载设备已释放')
  drawer.value = false
  detail.value = null
  await loadList()
}
function clearCustomerFilter() {
  filters.customerId = undefined
  router.replace({ path: '/contract' })
  loadList()
}

// 从客户详情跳转过来:?id= 打开合同详情;?customerId= 只看该客户的合同;?fromQuote=1 从报价测算一键创建合同
onMounted(() => {
  const cid = Number(route.query.customerId)
  if (cid) filters.customerId = cid
  loadList()
  loadCustomers()
  const id = Number(route.query.id)
  if (id) openDetail(id)
  if (route.query.fromQuote === '1') {
    const raw = sessionStorage.getItem('worland_quote_draft')
    if (raw) {
      sessionStorage.removeItem('worland_quote_draft')
      try {
        openSign(JSON.parse(raw))
      } catch {
        openSign()
      }
    }
    router.replace({ path: '/contract' })
  }
})
</script>

<template>
  <div class="contract-page">
    <div class="toolbar">
      <span class="hint">租赁合同签约后自动生成租金计划、项目卡与工程套装资产（集采成本对 LP 自动打码 🔒）</span>
      <el-button type="primary" size="small" style="margin-left:auto" @click="openSign">+ 签约</el-button>
    </div>

    <el-card shadow="never" class="filter-card">
      <el-select v-model="filters.status" placeholder="状态" clearable size="small" style="width:130px" @change="loadList">
        <el-option v-for="s in statuses" :key="s" :label="s" :value="s" />
      </el-select>
      <el-select v-model="filters.customerId" placeholder="客户" clearable filterable size="small" style="width:200px;margin-left:8px"
        :loading="customersLoading" @change="loadList" @clear="clearCustomerFilter">
        <el-option v-for="c in customers" :key="c.id" :label="c.name" :value="c.id" />
      </el-select>
      <el-input v-model="filters.keyword" placeholder="合同编号" clearable size="small" style="width:180px;margin-left:8px" @keyup.enter="loadList" />
      <el-button size="small" style="margin-left:8px" @click="loadList">查询</el-button>
      <el-tag v-if="filters.customerId" size="small" closable style="margin-left:8px" @close="clearCustomerFilter">只看：{{ filterCustomerName }}</el-tag>
      <span class="total">共 {{ total }} 份</span>
    </el-card>

    <el-table :data="list" v-loading="loading" size="small" @row-click="(r:any) => openDetail(r.id)" style="cursor:pointer">
      <el-table-column prop="no" label="合同编号" width="150" />
      <el-table-column label="客户" min-width="140">
        <template #default="{ row }"><a class="lnk" @click.stop="goCustomer(row.customerId)">{{ row.customerName }}</a></template>
      </el-table-column>
      <el-table-column label="状态" width="165"><template #default="{ row }">
        <el-tag :type="statusType[row.status] || 'info'" size="small">{{ row.status }}</el-tag>
        <el-tag v-if="row.pendingSign" type="warning" size="small" effect="plain" style="margin-left:4px">已投产待签章</el-tag>
      </template></el-table-column>
      <el-table-column prop="termMonths" label="租期(月)" width="90" />
      <el-table-column label="月租" width="100"><template #default="{ row }">{{ money(row.monthRent) }}</template></el-table-column>
      <el-table-column label="转让价" width="100"><template #default="{ row }">{{ money(row.endTransferPrice) }}</template></el-table-column>
      <el-table-column prop="assetCount" label="设备(台)" width="90" />
      <el-table-column label="回款进度" width="130"><template #default="{ row }">
        <el-progress v-if="row.repaymentRatio != null" :percentage="Math.round(row.repaymentRatio * 100)" :stroke-width="12" />
        <span v-else>暂无实收数据</span>
      </template></el-table-column>
      <el-table-column label="快捷操作" width="180" fixed="right">
        <template #default="{ row }">
          <el-button link type="primary" size="small" @click.stop="openPanorama(row.id)">📊 全景</el-button>
          <el-button
            v-if="canCreatePc && row.status === '生效'"
            link
            type="success"
            size="small"
            @click.stop="openQuickPcFromContract(row)"
          >
            📑 一键采购
          </el-button>
        </template>
      </el-table-column>
    </el-table>

    <!-- 详情抽屉 -->
    <QuickPurchaseContractDialog v-model="quickPcVisible" :seed="quickPcSeed" @created="onQuickPcCreated" />
    <el-drawer v-model="drawer" :title="detail ? `合同 ${detail.no} · ${detail.status}` : '合同详情'" size="66%">
      <div v-if="detail" class="detail">
        <el-alert v-if="detail.sensitiveMasked" type="info" :closable="false" show-icon
          title="投资人视角:单笔P&L/每期构成/集采成本已打码 🔒(勾稽与客户总付仍可见)" style="margin-bottom:12px" />

        <el-alert v-if="detail.pendingSign" type="warning" :closable="false" show-icon
          title="已投产待签章：设备在租与应收账款正常保留，当前已暂缓逾期违约告警与罚息；正式盖章后请点下方「确认已正式签章」。" style="margin-bottom:12px" />

        <!-- 操作 -->
        <div style="margin-bottom:12px;display:flex;gap:6px;flex-wrap:wrap">
          <el-button size="small" type="success" @click="openPanorama(detail.id)">📊 项目真实利润全景</el-button>
          <el-button v-if="canEdit && detail.status === '生效'" size="small" :type="detail.pendingSign ? 'success' : 'warning'" plain @click="togglePendingSign">
            {{ detail.pendingSign ? '✅ 确认已正式签章' : '⏸ 标为待签章(免罚息)' }}
          </el-button>
          <el-button v-if="canCreatePc && detail.status === '生效'" size="small" type="success" plain @click="openQuickPcFromContract(detail)">📑 一键生成采购合同</el-button>
          <el-button size="small" type="primary" :disabled="!canEdit" @click="openEdit">编辑合同</el-button>
          <el-button size="small" :disabled="detail.status !== '生效'" @click="doRenew">续租</el-button>
          <el-button size="small" type="warning" plain :disabled="detail.status !== '生效'" @click="openEarlyBuyout">💰 提前买断</el-button>
          <el-button size="small" :disabled="detail.status !== '生效'" @click="doChange">提前结清</el-button>
          <el-button size="small" type="danger" :disabled="detail.status === '已作废' || detail.status === '关闭'" @click="doVoid">作废(红冲)</el-button>
          <el-button size="small" type="danger" plain @click="doDeleteContract">🗑️ 删除合同</el-button>
        </div>

        <!-- 要点 -->
        <el-descriptions :column="3" border size="small">
          <el-descriptions-item label="客户"><a class="lnk" @click="goCustomer(detail.customerId)">{{ detail.customerName }}</a></el-descriptions-item>
          <el-descriptions-item label="性质">{{ detail.nature }}</el-descriptions-item>
          <el-descriptions-item label="名义年利率 / 目标IRR">
            {{ detail.leaseAnnualRate != null ? detail.leaseAnnualRate + '%' : '—' }}
            <span v-if="detail.targetIrr != null" class="mini-note">IRR {{ (detail.targetIrr * 100).toFixed(2).replace(/\.?0+$/, '') }}%</span>
          </el-descriptions-item>
          <el-descriptions-item label="租期">{{ detail.termMonths }} 月</el-descriptions-item>
          <el-descriptions-item label="月租">{{ money(detail.monthRent) }}</el-descriptions-item>
          <el-descriptions-item label="期末留购/转让价">{{ money(detail.endTransferPrice) }}</el-descriptions-item>
          <el-descriptions-item label="押金">{{ money(detail.deposit) }}</el-descriptions-item>
          <el-descriptions-item label="设备总价(含税)">{{ detail.equipmentTotal == null ? '—' : money(detail.equipmentTotal) }}</el-descriptions-item>
          <el-descriptions-item label="销项票率 / 期限">
            {{ detail.invoiceTaxRate != null ? (detail.invoiceTaxRate * 100).toFixed(1).replace(/\.0$/, '') + '%' : '3%' }}
            · 收款后 {{ detail.invoiceDeadlineDays ?? 10 }} 工作日
          </el-descriptions-item>
          <el-descriptions-item label="起租日">{{ detail.startDate || '—' }}</el-descriptions-item>
          <el-descriptions-item label="首期/固定付款日">
            {{ detail.firstPayDate || '—' }}<span v-if="detail.payDayOfMonth">（每月 {{ detail.payDayOfMonth }} 日）</span>
          </el-descriptions-item>
          <el-descriptions-item label="签约日">{{ detail.signDate || '—' }}</el-descriptions-item>
          <el-descriptions-item v-if="detail.remark" label="备注" :span="3">{{ detail.remark }}</el-descriptions-item>
        </el-descriptions>

        <!-- 合同附件 -->
        <div class="block-title block-title-row">
          <span>合同附件（压缩文件）</span>
          <el-upload v-if="!detail.sensitiveMasked" :http-request="uploadRequest" :before-upload="beforeUpload" :accept="fileAccept"
            :show-file-list="false" :disabled="uploading">
            <el-button type="primary" link size="small" :loading="uploading">上传压缩包</el-button>
          </el-upload>
        </div>
        <div v-if="detail.sensitiveMasked" class="sub">当前角色不可查看合同附件 🔒</div>
        <template v-else>
          <div class="sub">仅支持 {{ CONTRACT_ATTACHMENT_EXTS.join('/') }}，单个不超过 {{ CONTRACT_ATTACHMENT_MAX_MB / 1024 }}GB。</div>
          <el-progress v-if="uploading" :percentage="uploadPercent" :stroke-width="10" style="margin:6px 0" />
          <el-table v-loading="filesLoading" :data="files" size="small" border style="margin-top:6px">
            <el-table-column prop="fileName" label="文件" min-width="200" show-overflow-tooltip />
            <el-table-column label="大小" width="90"><template #default="{ row }">{{ fileSize(row.size) }}</template></el-table-column>
            <el-table-column label="上传人" width="90"><template #default="{ row }">{{ row.uploaderName || '—' }}</template></el-table-column>
            <el-table-column label="" width="70">
              <template #default="{ row }"><el-button link type="primary" size="small" @click="saveFile(row.id, row.fileName)">下载</el-button></template>
            </el-table-column>
          </el-table>
        </template>

        <!-- 勾稽校验行 -->
        <div class="block-title">勾稽校验(期数×月租 + 转让价 = 客户总付,不含押金)</div>
        <div class="recon" :class="{ ok: detail.reconciliation.balanced && detail.reconciliation.scheduleBalanced }">
          <span>{{ detail.reconciliation.periods }} 期 × {{ money(detail.reconciliation.monthRent) }}</span>
          <span>= {{ money(detail.reconciliation.rentTotal) }}</span>
          <span>+ 转让 {{ money(detail.reconciliation.endTransferPrice) }}</span>
          <span class="eq">= 客户总付 {{ money(detail.reconciliation.customerTotal) }}</span>
          <el-tag :type="detail.reconciliation.balanced && detail.reconciliation.scheduleBalanced ? 'success' : 'danger'" size="small">
            {{ detail.reconciliation.balanced && detail.reconciliation.scheduleBalanced ? '✓ 勾稽对平' : '✗ 不平' }}
          </el-tag>
          <span class="deposit">押金(单列不进总付) {{ money(detail.reconciliation.deposit) }}</span>
        </div>

        <!-- 回款进度 -->
        <div class="block-title">回款进度（实际收租）</div>
        <el-progress v-if="detail.repayment.collectedRent != null" :percentage="Math.round(detail.repayment.progressRatio * 100)" :stroke-width="16" />
        <div class="sub" v-if="detail.repayment.collectedRent != null">实际净收租 {{ money(detail.repayment.collectedRent) }} / 全期租金 {{ money(detail.repayment.totalRent) }}（不含押金、留购价和罚息）</div>
        <div class="sub">租期时间进度：已过 {{ detail.repayment.elapsedPeriods }} / {{ detail.repayment.totalPeriods }} 期 · 已生成收租单 {{ detail.repayment.billedPeriods }} 期</div>

        <!-- 每期租金构成 -->
        <div class="block-title" v-if="detail.rentComposition">每期租金构成</div>
        <el-descriptions v-if="detail.rentComposition" :column="5" border size="small">
          <el-descriptions-item label="月租">{{ money(detail.rentComposition.monthRent) }}</el-descriptions-item>
          <el-descriptions-item label="本金摊">{{ money(detail.rentComposition.principal) }}</el-descriptions-item>
          <el-descriptions-item label="资金成本">{{ money(detail.rentComposition.capitalCost) }}</el-descriptions-item>
          <el-descriptions-item label="残值预留">{{ money(detail.rentComposition.residualReserve) }}</el-descriptions-item>
          <el-descriptions-item label="差价(毛利)">{{ money(detail.rentComposition.margin) }}</el-descriptions-item>
        </el-descriptions>

        <!-- 单笔 P&L -->
        <div class="block-title" v-if="detail.pnl">单笔 P&amp;L(按合同归集 · 经营口径简化)</div>
        <el-descriptions v-if="detail.pnl" :column="3" border size="small">
          <el-descriptions-item label="收租总额">{{ money(detail.pnl.rentTotal) }}</el-descriptions-item>
          <el-descriptions-item label="+ 期末转让">{{ money(detail.pnl.transferPrice) }}</el-descriptions-item>
          <el-descriptions-item label="− 集采成本">{{ money(detail.pnl.purchaseCost) }}</el-descriptions-item>
          <el-descriptions-item label="− 资金成本">{{ money(detail.pnl.capitalCost) }}</el-descriptions-item>
          <el-descriptions-item label="− 坏账拨备">{{ money(detail.pnl.badDebtReserve) }}</el-descriptions-item>
          <el-descriptions-item label="= 税后净利"><strong style="color:#67c23a">{{ money(detail.pnl.netProfit) }}</strong> ({{ (detail.pnl.netMargin * 100).toFixed(1) }}%)</el-descriptions-item>
        </el-descriptions>

        <!-- 合同付款方式(V118:设备与采购单全部继承) -->
        <div class="block-title block-title-row">
          <span>付款方式（该合同下的设备与采购单全部继承；预计付款 = 设备合同价 × 比例）</span>
          <span v-if="payView">
            <el-button v-if="!payEditing && !payView.sensitiveMasked" type="primary" link size="small" @click="startPayEdit">
              {{ payView.terms.length ? '编辑' : '设置付款方式' }}
            </el-button>
            <template v-if="payEditing">
              <el-button link size="small" @click="payEditing = false">取消</el-button>
              <el-button type="primary" link size="small" :loading="paySaving" @click="submitPaymentTerms">保存</el-button>
            </template>
          </span>
        </div>
        <template v-if="payView">
          <div class="pay-sum">
            <span>{{ payView.describe || '尚未设置' }}</span>
            <span>覆盖设备 <b>{{ payView.assets.length }}</b> 台</span>
            <span>设备合同价合计 <b>{{ money(payView.equipmentTotal) }}</b></span>
          </div>
          <PaymentTermsEditor v-if="payEditing" v-model="payRows" :base-price="payView.equipmentTotal || null" />
          <el-table v-else-if="payView.terms.length" :data="payView.terms" size="small" border>
            <el-table-column label="阶段" width="110">
              <template #default="{ row }">
                {{ row.stageName }}
                <el-tag v-if="row.locked" size="small" type="success" effect="plain">已付</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="比例" width="80" align="right">
              <template #default="{ row }">{{ pctText(row.ratio) }}</template>
            </el-table-column>
            <el-table-column label="触发 / 到期规则" min-width="170">
              <template #default="{ row }">{{ row.ruleDesc || `${row.triggerPoint} + ${row.dueDays} 天` }}</template>
            </el-table-column>
            <el-table-column label="预计付款合计" width="140" align="right">
              <template #default="{ row }">{{ money(row.expectedTotal) }}</template>
            </el-table-column>
            <el-table-column label="已生成应付" min-width="220">
              <template #default="{ row }">
                <span>{{ money(row.payableTotal) }}</span>
                <span v-if="row.paidTotal" class="mini-note">已付 {{ money(row.paidTotal) }}</span>
                <span v-if="row.pendingTotal" class="mini-note pay-warn">待付 {{ money(row.pendingTotal) }}</span>
              </template>
            </el-table-column>
          </el-table>
          <el-empty v-else description="尚未设置付款方式，点右上「设置付款方式」" :image-size="50" />
          <div v-if="payView.assets.length" class="pay-assets">
            <span class="mini-note">覆盖的台账设备：</span>
            <el-tag v-for="a in payView.assets" :key="a.assetId" size="small" effect="plain" class="pay-asset-tag">
              {{ a.label }} · {{ money(a.purchasePrice) }}<span v-if="a.pendingTotal"> · 待付 {{ money(a.pendingTotal) }}</span>
            </el-tag>
          </div>
          <div v-if="payView.note" class="mini-note">{{ payView.note }}</div>
        </template>

        <!-- 合同清单(《工程量清单计价表》) -->
        <div class="block-title block-title-row">
          <span>合同清单（工程量清单计价表）</span>
          <span v-if="!detail.sensitiveMasked" class="boq-actions">
            <el-button link type="primary" size="small" :loading="boqExporting" @click="onExportBoq(false)">⬇ 导出</el-button>
            <el-button link type="primary" size="small" :loading="boqExporting" @click="onExportBoq(true)">下载模板</el-button>
            <el-upload :http-request="boqImportRequest" :before-upload="beforeBoqImport" accept=".xls,.xlsx"
              :show-file-list="false" :disabled="boqImporting" style="display:inline-block">
              <el-button link type="primary" size="small" :loading="boqImporting">⬆ 导入</el-button>
            </el-upload>
            <el-button v-if="!boqEditing" link type="primary" size="small" @click="startBoqEdit">编辑</el-button>
            <template v-else>
              <el-button link type="primary" size="small" @click="addBoqRow">+ 加一行</el-button>
              <el-button link type="primary" size="small" :loading="boqSaving" @click="submitBoq">保存</el-button>
              <el-button link size="small" :disabled="boqSaving" @click="cancelBoqEdit">取消</el-button>
            </template>
            <el-button v-if="!boqEditing" link type="success" size="small" :loading="boqGenerating" @click="onGenerateAssets">
              一键生成设备{{ detail.boq?.pendingAssets ? `（待生成 ${detail.boq.pendingAssets} 台）` : '' }}
            </el-button>
          </span>
        </div>
        <div v-if="detail.sensitiveMasked" class="sub">当前角色不可查看清单金额 🔒</div>
        <template v-else>
          <el-table v-if="!boqEditing" :data="detail.boq?.lines || []" size="small" border>
            <el-table-column label="序号" width="55" align="center"><template #default="{ $index }">{{ $index + 1 }}</template></el-table-column>
            <el-table-column prop="name" label="名称" min-width="130" show-overflow-tooltip />
            <el-table-column label="分类" width="95">
              <template #default="{ row }"><el-tag size="small" :type="row.itemKind && row.itemKind !== '实物配件' ? 'warning' : 'info'" effect="plain">{{ row.itemKind || '实物配件' }}</el-tag></template>
            </el-table-column>
            <el-table-column prop="model" label="型号" min-width="100" show-overflow-tooltip />
            <el-table-column prop="spec" label="规格" min-width="150" show-overflow-tooltip />
            <el-table-column prop="unit" label="单位" width="60" align="center" />
            <el-table-column prop="qty" label="数量" width="80" align="right" />
            <el-table-column label="单价🔒" width="110" align="right"><template #default="{ row }">{{ row.unitPrice == null ? '—' : money(row.unitPrice) }}</template></el-table-column>
            <el-table-column label="金额🔒" width="120" align="right"><template #default="{ row }">{{ row.amount == null ? '-' : money(row.amount) }}</template></el-table-column>
            <el-table-column prop="remark" label="备注" min-width="150" show-overflow-tooltip />
            <el-table-column label="生成设备" width="120">
              <template #default="{ row }">
                <span v-if="!row.assetCategory" class="sub">—</span>
                <template v-else>
                  {{ row.assetCategory }}
                  <div class="sub">已生成 {{ row.generatedCount || 0 }}{{ row.pendingCount ? ` · 待 ${row.pendingCount}` : '' }}</div>
                </template>
              </template>
            </el-table-column>
          </el-table>
          <el-table v-else :data="boqRows" size="small" border>
            <el-table-column label="序号" width="50" align="center"><template #default="{ $index }">{{ $index + 1 }}</template></el-table-column>
            <el-table-column label="名称" min-width="120"><template #default="{ row }"><el-input v-model="row.name" size="small" maxlength="128" /></template></el-table-column>
            <el-table-column label="分类" width="115">
              <template #default="{ row }">
                <el-select v-model="row.itemKind" size="small" placeholder="实物配件">
                  <el-option v-for="k in BOQ_ITEM_KINDS" :key="k" :label="k" :value="k" />
                </el-select>
              </template>
            </el-table-column>
            <el-table-column label="型号" min-width="95"><template #default="{ row }"><el-input v-model="row.model" size="small" maxlength="128" /></template></el-table-column>
            <el-table-column label="规格" min-width="120"><template #default="{ row }"><el-input v-model="row.spec" size="small" maxlength="255" /></template></el-table-column>
            <el-table-column label="单位" width="70"><template #default="{ row }"><el-input v-model="row.unit" size="small" maxlength="16" /></template></el-table-column>
            <el-table-column label="数量" width="95"><template #default="{ row }"><el-input-number v-model="row.qty" size="small" :min="0" :precision="2" :controls="false" style="width:100%" /></template></el-table-column>
            <el-table-column label="单价" width="105"><template #default="{ row }"><el-input-number v-model="row.unitPrice" size="small" :precision="2" :controls="false" style="width:100%" /></template></el-table-column>
            <el-table-column label="金额" width="145">
              <template #default="{ row }">
                <el-input-number v-if="row.amountManual" v-model="row.amount" size="small" :precision="2" :controls="false" style="width:100%" />
                <span v-else>{{ rowAmount(row) == null ? '-' : money(rowAmount(row)) }}</span>
                <el-checkbox v-model="row.amountManual" size="small">手填</el-checkbox>
              </template>
            </el-table-column>
            <el-table-column label="备注" min-width="120"><template #default="{ row }"><el-input v-model="row.remark" size="small" maxlength="500" /></template></el-table-column>
            <el-table-column label="生成设备品类" width="130">
              <template #default="{ row }">
                <el-select v-model="row.assetCategory" size="small" clearable placeholder="不生成">
                  <el-option v-for="c in BOQ_ASSET_CATEGORIES" :key="c" :label="c" :value="c" />
                </el-select>
                <div v-if="row.generatedCount" class="sub">已生成 {{ row.generatedCount }}</div>
              </template>
            </el-table-column>
            <el-table-column label="" width="50">
              <template #default="{ $index }"><el-button link type="danger" size="small" @click="removeBoqRow($index)">删</el-button></template>
            </el-table-column>
          </el-table>
          <div class="boq-total">
            <template v-if="boqEditing">
              明细原价 <b>{{ money(boqDetailSubtotal) }}</b>
              <span>− 整单优惠/抹零</span>
              <el-input-number v-model="boqDiscountAmount" size="small" :min="0" :precision="2" :controls="false" style="width:110px" />
              <span>= 最终成交价(含税) <b>{{ money(boqTotal) }}</b></span>
              <span v-if="boqWithoutTax != null" class="sub">不含税 {{ money(boqWithoutTax) }} · 税额 {{ money(boqTaxAmount) }}</span>
            </template>
            <template v-else-if="detail.boq?.linked">
              <span v-if="detail.boq.discountAmount">明细原价 {{ money(detail.boq.detailSubtotal) }} − 优惠 {{ money(detail.boq.discountAmount) }} = </span>
              最终成交价(含税) <b>{{ money(detail.boq.finalDealPrice ?? detail.boq.totalWithTax) }}</b>
              <span v-if="detail.boq.serviceSubtotal" class="sub">（实物 {{ money(detail.boq.physicalSubtotal) }} + 安装/检测等 {{ money(detail.boq.serviceSubtotal) }}）</span>
              <span v-if="detail.boq.totalWithoutTax != null" class="sub">不含税 {{ money(detail.boq.totalWithoutTax) }} · 税额 {{ money(detail.boq.taxAmount) }}（税率 {{ ((detail.boq.taxRate || 0) * 100).toFixed(2).replace(/\.?0+$/, '') }}%）</span>
              <span v-else class="sub">在「修改合同」里填合同税率后可拆出不含税金额与税额</span>
              <span v-if="detail.boq.generatedAssets" class="sub">已按清单生成 {{ detail.boq.generatedAssets }} 台设备 · <a class="lnk" @click="goAssetsOfContract">查看</a></span>
              <div v-if="detail.boq.totalUpper" class="sub">{{ detail.boq.totalUpper }}</div>
            </template>
            <span v-else class="sub">暂无清单：可点「导入」按《工程量清单计价表》导入，或「编辑」手工录入。</span>
          </div>
        </template>

        <!-- 挂设备 -->
        <div class="block-title">挂载设备(单台分摊 · 关联设备租赁台账)</div>
        <el-table :data="detail.assets" size="small" border>
          <el-table-column label="序列号" width="150">
            <template #default="{ row }"><a class="lnk" @click="goAsset(row.assetId)">{{ row.serialNo || ('#' + row.assetId) }}</a></template>
          </el-table-column>
          <el-table-column prop="category" label="品类" width="90" />
          <el-table-column prop="model" label="型号" min-width="140" show-overflow-tooltip />
          <el-table-column prop="assetStatus" label="台账状态" width="100" />
          <el-table-column label="单台月租分摊" width="130"><template #default="{ row }">{{ money(row.allocRent) }}</template></el-table-column>
        </el-table>

        <!-- 租金计划逐期 -->
        <div class="block-title">租金计划表(逐期 · 含本息拆分)</div>
        <el-table :data="detail.schedule" size="small" border max-height="280">
          <el-table-column prop="periodNo" label="期次" width="60" />
          <el-table-column prop="dueDate" label="到期日" width="110" />
          <el-table-column label="应收租金" width="110" align="right"><template #default="{ row }">{{ money(row.amount) }}</template></el-table-column>
          <el-table-column label="归还本金" width="105" align="right"><template #default="{ row }">{{ row.principalAmount == null ? '—' : money(row.principalAmount) }}</template></el-table-column>
          <el-table-column label="当期利息" width="105" align="right"><template #default="{ row }">{{ row.interestAmount == null ? '—' : money(row.interestAmount) }}</template></el-table-column>
          <el-table-column label="期末本金余额" width="120" align="right"><template #default="{ row }">{{ row.closingPrincipal == null ? '—' : money(row.closingPrincipal) }}</template></el-table-column>
          <el-table-column label="计划态" width="90"><template #default="{ row }"><el-tag size="small" :type="row.planStatus === '已生成单' ? 'success' : 'info'">{{ row.planStatus }}</el-tag></template></el-table-column>
          <el-table-column label="到期" width="80"><template #default="{ row }"><el-tag size="small" :type="row.dueState === '已到期' ? 'warning' : 'info'">{{ row.dueState }}</el-tag></template></el-table-column>
        </el-table>

        <!-- 押金台账 + 变更留痕 -->
        <el-row :gutter="12">
          <el-col :span="12">
            <div class="block-title">押金台账</div>
            <el-table :data="detail.depositLedger" size="small" border>
              <el-table-column prop="direction" label="方向" width="80" />
              <el-table-column label="金额"><template #default="{ row }">{{ money(row.amount) }}</template></el-table-column>
              <el-table-column prop="remark" label="备注" show-overflow-tooltip />
            </el-table>
          </el-col>
          <el-col :span="12">
            <div class="block-title">变更留痕</div>
            <el-table :data="detail.changes" size="small" border>
              <el-table-column prop="changeType" label="类型" width="90" />
              <el-table-column label="红冲" width="60"><template #default="{ row }">{{ row.isReverse ? '是' : '否' }}</template></el-table-column>
              <el-table-column prop="detail" label="说明" show-overflow-tooltip />
            </el-table>
          </el-col>
        </el-row>
      </div>
    </el-drawer>

    <!-- 签约弹窗 -->
    <el-dialog v-model="signVisible" title="签约(自动生成 N 期租金计划)" width="680px" :close-on-click-modal="false">
      <el-form :model="signForm" label-width="120px" size="small" :disabled="signSaving">
        <el-form-item label="合同编号" required><el-input v-model="signForm.no" placeholder="HT-2026-0004" /></el-form-item>
        <el-form-item label="客户" required>
          <el-select v-model="signForm.customerId" filterable :loading="customersLoading" placeholder="从客户 CRM 选择" style="width:100%">
            <el-option v-for="c in customers" :key="c.id" :label="c.name + (c.contact ? ' · ' + c.contact : '')" :value="c.id" />
          </el-select>
        </el-form-item>
        <el-alert v-if="signScheduleItems.length" type="success" :closable="false" show-icon style="margin-bottom:10px"
          :title="`已从报价测算带入 ${signScheduleItems.length} 期本息摊还计划（本金/利息/固定付款日将原样写入租金计划表）`" />
        <el-row :gutter="12">
          <el-col :span="12">
            <el-form-item label="合同性质">
              <el-select v-model="signForm.nature" style="width:100%">
                <el-option label="有形动产经营租赁" value="有形动产经营租赁" />
                <el-option label="设备融资租赁" value="设备融资租赁" />
                <el-option label="分期收款销售" value="分期收款销售" />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :span="12"><el-form-item label="租期(月)"><el-input-number v-model="signForm.termMonths" :min="1" placeholder="如 36 或 60" controls-position="right" style="width:100%" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="月租合计(元)"><el-input-number v-model="signForm.monthRent" :min="0" :precision="2" :step="500" placeholder="缺省=Σ单台分摊" controls-position="right" style="width:100%" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="期末优先购买价"><el-input-number v-model="signForm.endTransferPrice" :min="0" :precision="2" :step="100" placeholder="默认按评估原值 5%" controls-position="right" style="width:100%" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="押金(元)"><el-input-number v-model="signForm.deposit" :min="0" :precision="2" :step="1000" placeholder="0 表示免押金" controls-position="right" style="width:100%" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="名义年化利率(%)"><el-input-number v-model="signForm.leaseAnnualRate" :min="0" :max="100" :precision="2" placeholder="如 20" controls-position="right" style="width:100%" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="签约日"><el-date-picker v-model="signForm.signDate" type="date" value-format="YYYY-MM-DD" placeholder="缺省今天" style="width:100%" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="起租日"><el-date-picker v-model="signForm.startDate" type="date" value-format="YYYY-MM-DD" placeholder="缺省签约日" style="width:100%" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="首期付款日"><el-date-picker v-model="signForm.firstPayDate" type="date" value-format="YYYY-MM-DD" placeholder="如 2026-11-15" style="width:100%" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="每月固定付款日"><el-input-number v-model="signForm.payDayOfMonth" :min="1" :max="31" :precision="0" placeholder="如 15" controls-position="right" style="width:100%" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="销项票税率(%)"><el-input-number v-model="signForm.invoiceTaxPct" :min="0" :max="100" :precision="2" controls-position="right" style="width:100%" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="收款后开票(工作日)"><el-input-number v-model="signForm.invoiceDeadlineDays" :min="1" :max="60" :precision="0" controls-position="right" style="width:100%" /></el-form-item></el-col>
        </el-row>
        <el-form-item label="签章状态">
          <el-checkbox v-model="signForm.pendingSign">已投产待签章（设备已交付使用但书面合同尚未盖章，暂缓逾期违约告警与罚息）</el-checkbox>
        </el-form-item>
        <el-form-item label="资产建档方式">
          <el-radio-group v-model="signForm.assetBindMode" size="small">
            <el-radio-button value="auto">⚡ 签约自动建档设备（免前置建资产）</el-radio-button>
            <el-radio-button value="existing">📎 挂载台账已有设备</el-radio-button>
          </el-radio-group>
        </el-form-item>
        <template v-if="signForm.assetBindMode === 'auto'">
          <el-row :gutter="12">
            <el-col :span="8">
              <el-form-item label="标的品类">
                <el-select v-model="signForm.autoAssetCategory" style="width:100%">
                  <el-option label="货架（工程套装·5年质保）" value="货架" />
                  <el-option label="播种墙（单机设备·1年质保）" value="播种墙" />
                  <el-option label="阁楼" value="阁楼" />
                </el-select>
              </el-form-item>
            </el-col>
            <el-col :span="8">
              <el-form-item label="评估原值(元)">
                <el-input-number v-model="signForm.finalDealPrice" :min="0" :precision="2" controls-position="right" placeholder="如 280000" style="width:100%" />
              </el-form-item>
            </el-col>
            <el-col :span="8">
              <el-form-item label="实采成本(可选)">
                <el-input-number v-model="signForm.autoAssetPurchasePrice" :min="0" :precision="2" controls-position="right" placeholder="留空=评估原值" style="width:100%" />
              </el-form-item>
            </el-col>
            <el-col :span="24">
              <el-form-item label="标的型号/规格">
                <el-input v-model="signForm.autoAssetModel" placeholder="如 112格口4层7列立体智能播种墙（留空自动生成）" />
              </el-form-item>
            </el-col>
          </el-row>
        </template>
        <el-form-item v-else label="挂载设备" required>
          <div style="width:100%">
            <div v-for="(a, i) in signForm.assets" :key="i" style="display:flex;gap:8px;margin-bottom:6px">
              <el-select v-model="a.assetId" filterable :loading="assetsLoading" placeholder="按序列号选择设备租赁台账中的设备" style="flex:1">
                <el-option v-for="opt in signableAssets" :key="opt.id" :label="assetLabel(opt)" :value="opt.id" />
              </el-select>
              <el-input-number v-model="a.allocRent" :min="0" :step="500" placeholder="单台分摊(可空)" controls-position="right" style="width:150px" />
              <el-button size="small" @click="removeAssetRow(i)" :disabled="signForm.assets.length === 1">删</el-button>
            </div>
            <el-button size="small" @click="addAssetRow">+ 加一台</el-button>
            <div class="sub">只列出台账状态为「采购」「投放」的设备；单台分摊都留空则按月租均摊。</div>
          </div>
        </el-form-item>
        <el-form-item label="备注"><el-input v-model="signForm.remark" maxlength="255" /></el-form-item>
      </el-form>
      <template #footer><el-button :disabled="signSaving" @click="signVisible = false">取消</el-button><el-button type="primary" :loading="signSaving" @click="submitSign">签约</el-button></template>
    </el-dialog>

    <!-- 合同清单导入结果 -->
    <el-dialog v-model="boqImportVisible" title="导入结果" width="560px">
      <template v-if="boqImportResult">
        <div class="import-kpi">
          <span>导入 <b>{{ boqImportResult.imported }}</b> 行</span>
          <span>设备总价(含税) <b>{{ money(boqImportResult.totalWithTax) }}</b></span>
        </div>
        <ul v-if="boqImportResult.messages.length" class="import-msg">
          <li v-for="(m, i) in boqImportResult.messages" :key="i">{{ m }}</li>
        </ul>
        <div v-else class="sub">没有需要注意的行，清单与表格一致。</div>
      </template>
      <template #footer><el-button type="primary" @click="boqImportVisible = false">知道了</el-button></template>
    </el-dialog>

    <!-- 编辑合同要素 -->
    <el-dialog v-model="editVisible" :title="detail ? `编辑合同 ${detail.no}（${detail.status}）` : '编辑合同'" width="680px" :close-on-click-modal="false">
      <el-alert v-if="detail?.status === '生效'" type="warning" :closable="false" show-icon style="margin-bottom:12px"
        :title="`生效合同：已生成收租单的 ${billedPeriods} 期保留，其余期次按新要素重排；押金变化自动补收或退回；全部写入变更留痕。`" />
      <el-form :model="editForm" label-width="120px" size="small" :disabled="editSaving">
        <el-form-item label="客户" required>
          <el-select v-model="editForm.customerId" filterable :loading="customersLoading" style="width:100%">
            <el-option v-for="c in customers" :key="c.id" :label="c.name + (c.contact ? ' · ' + c.contact : '')" :value="c.id" />
          </el-select>
        </el-form-item>
        <el-row :gutter="12">
          <el-col :span="12">
            <el-form-item label="性质">
              <el-select v-model="editForm.nature" style="width:100%">
                <el-option label="有形动产经营租赁" value="有形动产经营租赁" />
                <el-option label="分期收款销售" value="分期收款销售" />
                <el-option label="设备融资租赁" value="设备融资租赁" />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :span="12"><el-form-item label="名义年利率(%)"><el-input-number v-model="editForm.leaseAnnualRate" :min="0" :max="100" :precision="2" controls-position="right" style="width:100%" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="目标IRR(%)"><el-input-number v-model="editForm.targetIrrPct" :min="0" :max="100" :precision="2" controls-position="right" style="width:100%" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="合同税率(%)"><el-input-number v-model="editForm.taxRatePct" :min="0" :max="100" :precision="2" controls-position="right" style="width:100%" placeholder="如 13" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="销项票率(%)"><el-input-number v-model="editForm.invoiceTaxPct" :min="0" :max="100" :precision="2" controls-position="right" style="width:100%" placeholder="如 3" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="开票期限(工作日)"><el-input-number v-model="editForm.invoiceDeadlineDays" :min="1" :max="60" :precision="0" controls-position="right" style="width:100%" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="租期(月)" required><el-input-number v-model="editForm.termMonths" :min="Math.max(1, billedPeriods)" :precision="0" controls-position="right" style="width:100%" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="月租(元)" required><el-input-number v-model="editForm.monthRent" :min="0" :precision="2" :step="500" controls-position="right" style="width:100%" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="期末留购/转让价"><el-input-number v-model="editForm.endTransferPrice" :min="0" :precision="2" :step="100" controls-position="right" style="width:100%" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="押金(元)"><el-input-number v-model="editForm.deposit" :min="0" :precision="2" :step="1000" controls-position="right" style="width:100%" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="起租日" required><el-date-picker v-model="editForm.startDate" type="date" value-format="YYYY-MM-DD" style="width:100%" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="首期付款日"><el-date-picker v-model="editForm.firstPayDate" type="date" value-format="YYYY-MM-DD" style="width:100%" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="每月固定付款日"><el-input-number v-model="editForm.payDayOfMonth" :min="1" :max="31" :precision="0" controls-position="right" style="width:100%" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="签约日"><el-date-picker v-model="editForm.signDate" type="date" value-format="YYYY-MM-DD" style="width:100%" /></el-form-item></el-col>
        </el-row>
        <el-form-item label="备注"><el-input v-model="editForm.remark" maxlength="255" /></el-form-item>
        <el-form-item label="变更说明"><el-input v-model="editForm.detail" maxlength="255" placeholder="写入变更留痕，如：客户要求延长租期" /></el-form-item>
        <div class="sub edit-tip">月租变化时，挂载设备的单台分摊按原比例重新分配。需要财务或老板角色。</div>
      </el-form>
      <template #footer><el-button :disabled="editSaving" @click="editVisible = false">取消</el-button><el-button type="primary" :loading="editSaving" @click="submitEdit">保存</el-button></template>
    </el-dialog>

    <!-- 租中提前买断试算与办理弹窗 -->
    <el-dialog v-model="buyoutVisible" title="租中提前买断试算与办理" width="640px">
      <div v-loading="buyoutLoading">
        <el-form :model="buyoutForm" label-width="115px" size="small">
          <el-row :gutter="12">
            <el-col :span="12">
              <el-form-item label="买断结算日">
                <el-date-picker v-model="buyoutForm.buyoutDate" type="date" value-format="YYYY-MM-DD" style="width:100%" @change="loadBuyoutPreview" />
              </el-form-item>
            </el-col>
            <el-col :span="12">
              <el-form-item label="违约金比例(%)">
                <el-input-number v-model="buyoutForm.penaltyPct" :min="0" :max="50" :precision="2" style="width:100%" @change="loadBuyoutPreview" />
              </el-form-item>
            </el-col>
          </el-row>
        </el-form>
        <template v-if="buyoutPreview">
          <el-descriptions :column="2" border size="small" style="margin-bottom:12px">
            <el-descriptions-item label="已结 / 剩余期数">{{ buyoutPreview.settledPeriods }} / {{ buyoutPreview.remainingPeriods }} 期（共 {{ buyoutPreview.totalPeriods }} 期）</el-descriptions-item>
            <el-descriptions-item label="剩余未还本金"><b>{{ money(buyoutPreview.remainingPrincipal) }}</b></el-descriptions-item>
            <el-descriptions-item label="逾期未收租金">{{ money(buyoutPreview.overdueUnpaidRent) }}</el-descriptions-item>
            <el-descriptions-item label="提前买断违约金">{{ money(buyoutPreview.penaltyAmount) }}（{{ (buyoutPreview.penaltyRate * 100).toFixed(2) }}%）</el-descriptions-item>
            <el-descriptions-item label="约定期末留购价">{{ money(buyoutPreview.endTransferPrice) }}</el-descriptions-item>
            <el-descriptions-item label="在手押金抵扣">− {{ money(buyoutPreview.depositHeld) }}</el-descriptions-item>
            <el-descriptions-item label="公式应补买断净额" :span="2">
              <b style="font-size:16px;color:#d97706">{{ money(buyoutPreview.netBuyoutPayable) }}</b>
              <span class="mini-note">（= 剩余本金 + 逾期租金 + 违约金 + 留购价 − 在手押金）</span>
            </el-descriptions-item>
            <el-descriptions-item v-if="buyoutPreview.buyoutGrossProfit != null" label="提前买断毛利">
              <b style="color:#16a34a">{{ money(buyoutPreview.buyoutGrossProfit) }}</b>
            </el-descriptions-item>
            <el-descriptions-item v-if="buyoutPreview.fullTermGrossProfit != null" label="原持有到期毛利">
              {{ money(buyoutPreview.fullTermGrossProfit) }}
            </el-descriptions-item>
          </el-descriptions>
          <el-form :model="buyoutForm" label-width="115px" size="small">
            <el-form-item label="协商实付金额">
              <el-input-number v-model="buyoutForm.negotiatedAmount" :min="0" :precision="2" :controls="false" style="width:220px" placeholder="留空按公式净额" />
              <span class="mini-note">如有商务折让可手工覆盖</span>
            </el-form-item>
            <el-form-item label="办理说明">
              <el-input v-model="buyoutForm.remark" maxlength="200" placeholder="如：客户提前一次性买断结清" />
            </el-form-item>
          </el-form>
        </template>
      </div>
      <template #footer>
        <el-button @click="buyoutVisible = false">取消</el-button>
        <el-button type="primary" :loading="buyoutExecuting" :disabled="!buyoutPreview" @click="submitEarlyBuyout">确认办理提前买断</el-button>
      </template>
    </el-dialog>

    <ProjectPanoramaDrawer v-model="panoramaDrawer" :contract-id="panoramaContractId" />
  </div>
</template>

<style scoped>
.boq-actions { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.boq-total { display: flex; align-items: center; gap: 10px; margin-top: 8px; font-size: 13px; flex-wrap: wrap; }
.import-kpi { display: flex; gap: 18px; font-size: 13px; margin-bottom: 8px; }
.import-msg { margin: 0; padding-left: 18px; color: #e6a23c; font-size: 12px; line-height: 1.7; }
.contract-page { padding: 4px; }
.toolbar { display: flex; align-items: center; gap: 12px; margin-bottom: 10px; }
.toolbar .hint { font-size: 12px; color: #999; }
.filter-card { margin-bottom: 10px; }
.filter-card :deep(.el-card__body) { padding: 10px 12px; display: flex; align-items: center; }
.filter-card .total { margin-left: auto; font-size: 12px; color: #666; }
.detail .block-title { font-weight: 600; margin: 16px 0 8px; border-left: 3px solid #409eff; padding-left: 8px; }
.block-title-row { display: flex; align-items: center; justify-content: space-between; }
.pay-sum { display: flex; gap: 18px; align-items: center; flex-wrap: wrap; font-size: 13px; color: #555; margin-bottom: 8px; }
.pay-assets { margin-top: 8px; display: flex; gap: 6px; align-items: center; flex-wrap: wrap; }
.pay-asset-tag { margin: 0; }
.mini-note { color: #909399; font-size: 12px; margin-left: 8px; }
.pay-warn { color: #e8a33d; }
.recon { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; padding: 10px 12px; background: #fef0f0; border-radius: 6px; font-size: 13px; }
.recon.ok { background: #f0f9eb; }
.recon .eq { font-weight: 600; }
.recon .deposit { color: #909399; font-size: 12px; margin-left: auto; }
.sub { font-size: 12px; color: #666; margin-top: 6px; }
.edit-tip { margin-left: 120px; }
.lnk { color: #2e6da4; cursor: pointer; font-weight: 600; }
.lnk:hover { text-decoration: underline; }
</style>
