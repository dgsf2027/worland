import request from '@/utils/request'

/** 采购合同 → 付款 → 进项发票(与供应商签的合同;V124)。金额单位元。 */
export interface PcSummary {
  total: number
  paid: number
  invoiced: number
  unpaid: number
  uninvoiced: number
  /** 已付但未收票 */
  paidNotInvoiced: number
  /** 已收票但未付款（待安排付款） */
  invoicedNotPaid?: number
}
export interface PcContract {
  id: number
  contractNo: string
  supplierId: number
  supplierName?: string
  rentContractId?: number
  /** 主合同(客户租赁合同)信息 */
  rentContractNo?: string
  customerName?: string
  rentTermMonths?: number
  rentMonthRent?: number
  rentStartDate?: string
  rentStatus?: string
  totalAmount: number
  detailSubtotal?: number
  discountAmount?: number
  taxRate: number
  signedDate?: string
  warrantyYears?: number
  deliveryAddress?: string
  deliveryContact?: string
  shippedDate?: string
  installDoneDate?: string
  loadTestDate?: string
  weighTons?: number
  palletSlots?: number
  acceptanceDate?: string
  auditPassDate?: string
  assetVoucherId?: number
  status: string
  remark?: string
  summary: PcSummary
}
export interface PcTerm {
  id: number
  sortNo: number
  stageName: string
  ratio?: number
  amount: number
  paid: number
  unpaid: number
  triggerPoint?: string
  dueRule?: string
  dueDays?: number
  dueDayOfMonth?: number
  dueDate?: string
  ruleDesc?: string
  conditionText?: string
}
export interface PcPayment {
  id: number
  amount: number
  paidDate: string
  bankSerial?: string
  voucherId?: number
  status: string
  remark?: string
  allocs: { termId: number; amount: number }[]
  proofCount: number
}
export interface PcInvoice {
  id: number
  invoiceNo: string
  invoiceType: string
  issueDate: string
  sellerName?: string
  amountExTax: number
  taxAmount: number
  totalAmount: number
  taxRate: number
  status: string
  remark?: string
}
export interface PcLinkedPurchase {
  id: number
  no: string
  status: string
  totalAmount?: number
  /** 该采购单仍待付的应付合计 */
  pendingPayable: number
}
export interface PcDetail {
  contract: PcContract
  /** 合同原件张数、各发票原件张数 */
  contractProofCount: number
  invoiceProofCounts: Record<number, number>
  purchases: PcLinkedPurchase[]
  terms: PcTerm[]
  payments: PcPayment[]
  invoices: PcInvoice[]
}

/** 拍照识别结果(只用于预填,字段缺失为 null) */
export type RecognizeKind = 'contract' | 'receipt' | 'invoice'
export interface RecognizedContract {
  contractNo?: string | null
  supplierName?: string | null
  mainContractNo?: string | null
  signedDate?: string | null
  totalAmount?: number | null
  taxRate?: number | null
  terms: { stageName?: string | null; ratio?: number | null; amount?: number | null; conditionText?: string | null }[]
}
export interface RecognizedReceipt {
  amount?: number | null
  paidDate?: string | null
  bankSerial?: string | null
  payerName?: string | null
  payeeName?: string | null
  remark?: string | null
}
export interface RecognizedInvoice {
  invoiceNo?: string | null
  invoiceType?: string | null
  issueDate?: string | null
  sellerName?: string | null
  buyerName?: string | null
  amountExTax?: number | null
  taxAmount?: number | null
  totalAmount?: number | null
  taxRate?: number | null
}
/** 识别服务(LLM)是否已配置：未配置时页面提前提示，不必等上传后才失败 */
export function fetchRecognizeStatus(): Promise<{ configured: boolean }> {
  return request.get('/rent/purchase-contracts/recognize/status')
}
/** images=要看图识别的图片；text=从 PDF/文本里提取的文字(可空，二者至少给一项) */
export function recognizePcDoc(kind: RecognizeKind, images: File[], text?: string, silent = false): Promise<any> {
  const fd = new FormData()
  fd.append('kind', kind)
  images.forEach((f) => fd.append('files', f))
  if (text) fd.append('text', text)
  return request.post('/rent/purchase-contracts/recognize', fd,
    { headers: { 'Content-Type': 'multipart/form-data' }, timeout: 120000, silent } as any)
}

/** 营业执照按需复核：最多一张裁剪图，短文本，不影响其他单据的识别类型。 */
export function reviewBusinessLicense(image: File, text: string, signal?: AbortSignal): Promise<Record<string, string | number | null>> {
  const fd = new FormData()
  fd.append('kind', 'business_license')
  fd.append('files', image)
  fd.append('text', text.slice(0, 6000))
  return request.post('/rent/purchase-contracts/recognize', fd,
    { headers: { 'Content-Type': 'multipart/form-data' }, timeout: 90000, silent: true, signal } as any)
}

export function fetchPurchaseContracts(): Promise<PcContract[]> {
  return request.get('/rent/purchase-contracts')
}
export function fetchPurchaseContract(id: number): Promise<PcDetail> {
  return request.get(`/rent/purchase-contracts/${id}`)
}
export function createPurchaseContract(body: Record<string, any>): Promise<number> {
  return request.post('/rent/purchase-contracts', body)
}
export function deletePurchaseContract(id: number): Promise<void> {
  return request.delete(`/rent/purchase-contracts/${id}`)
}
export function payPurchaseContract(id: number, body: Record<string, any>): Promise<number> {
  return request.post(`/rent/purchase-contracts/${id}/payments`, body)
}
export function payPurchaseContractBatch(id: number, payments: Record<string, any>[]): Promise<number[]> {
  return request.post(`/rent/purchase-contracts/${id}/payments/batch`, { payments })
}
export function voidPcPayment(paymentId: number, reason?: string): Promise<void> {
  return request.post(`/rent/purchase-contracts/payments/${paymentId}/void`, { reason })
}
export function linkPcPurchases(id: number, purchaseInIds: number[]): Promise<void> {
  return request.post(`/rent/purchase-contracts/${id}/purchases`, { purchaseInIds })
}
export function unlinkPcPurchase(id: number, purchaseInId: number): Promise<void> {
  return request.post(`/rent/purchase-contracts/${id}/purchases/${purchaseInId}/unlink`)
}
export function addPcInvoice(id: number, body: Record<string, any>): Promise<number> {
  return request.post(`/rent/purchase-contracts/${id}/invoices`, body)
}
export function voidPcInvoice(invoiceId: number, reason?: string): Promise<void> {
  return request.post(`/rent/purchase-contracts/invoices/${invoiceId}/void`, { reason })
}
export function bindPcRentContract(id: number, rentContractId: number | null): Promise<void> {
  return request.put(`/rent/purchase-contracts/${id}/bind-rent-contract`, { rentContractId })
}
export function recordPcAcceptance(
  id: number,
  body: {
    shippedDate?: string
    installDoneDate?: string
    loadTestDate?: string
    weighTons?: number | null
    palletSlots?: number | null
    acceptanceDate?: string
    auditPassDate?: string
    warrantyYears?: number | null
    deliveryAddress?: string
    deliveryContact?: string
  },
): Promise<PcDetail> {
  return request.post(`/rent/purchase-contracts/${id}/acceptance`, body)
}
export function updatePcTerms(id: number, terms: Record<string, any>[]): Promise<PcDetail> {
  return request.put(`/rent/purchase-contracts/${id}/terms`, { terms })
}
