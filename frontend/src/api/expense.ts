import request from '@/utils/request'

export interface OperatingExpense {
  id: number
  expenseNo: string
  category: string
  accountCode: string
  bearMode: 'RELATED_ALLOC' | 'COMPANY_PAID'
  sourceParty: string
  period: string
  bizDate: string
  amount: number
  settledAmount: number
  projectId?: number | null
  hasInvoice: number
  invoiceNo?: string
  allocBasis?: string
  proofFileId?: number | null
  status: '草稿' | '已入账' | '已结清' | '已作废'
  opsVoucherId?: number | null
  taxVoucherId?: number | null
  templateId?: number | null
  operatorName?: string
  remark?: string
  createTime?: string
}

export interface ExpenseTemplate {
  id: number
  name: string
  category: string
  bearMode: 'RELATED_ALLOC' | 'COMPANY_PAID'
  sourceParty: string
  defaultAmount: number
  allocBasis?: string
  dayOfMonth: number
  includeInWaterline: number
  enabled: number
}

export interface RelatedSettlement {
  id: number
  settlementNo: string
  sourceParty: string
  settleDate: string
  amount: number
  settleMethod: string
  opsVoucherId?: number | null
  operatorName?: string
  remark?: string
}

export interface ExpenseSummary {
  period: string
  periodTotal: number
  periodRelatedAlloc: number
  periodCompanyPaid: number
  periodBookTaxDiff: number
  draftCount: number
  draftAmount: number
  relatedPartyBalanceTotal: number
  byCategory: {
    category: string
    accountCode: string
    totalAmount: number
    relatedAllocAmount: number
    companyPaidAmount: number
    count: number
  }[]
  relatedBalances: {
    sourceParty: string
    totalAllocated: number
    totalSettled: number
    balance: number
    openItemCount: number
  }[]
}

export function fetchExpenses(params?: {
  period?: string
  category?: string
  bearMode?: string
  status?: string
}): Promise<OperatingExpense[]> {
  return request.get('/rent/expenses', { params })
}

export function fetchExpenseSummary(period?: string): Promise<ExpenseSummary> {
  return request.get('/rent/expenses/summary', { params: period ? { period } : undefined })
}

export function saveExpense(body: Record<string, any>): Promise<OperatingExpense> {
  return request.post('/rent/expenses', body)
}

export function confirmExpense(id: number, body?: Record<string, any>): Promise<OperatingExpense> {
  return request.post(`/rent/expenses/${id}/confirm`, body || {})
}

export function voidExpense(id: number, reason: string): Promise<OperatingExpense> {
  return request.post(`/rent/expenses/${id}/void`, { reason })
}

export function deleteExpenseDraft(id: number): Promise<void> {
  return request.delete(`/rent/expenses/${id}`)
}

export function fetchRelatedSettlements(): Promise<RelatedSettlement[]> {
  return request.get('/rent/expenses/settlements')
}

export function createRelatedSettlement(body: Record<string, any>): Promise<RelatedSettlement> {
  return request.post('/rent/expenses/settlements', body)
}

export function fetchExpenseTemplates(): Promise<ExpenseTemplate[]> {
  return request.get('/rent/expenses/templates')
}

export function saveExpenseTemplate(body: Record<string, any>): Promise<ExpenseTemplate> {
  return request.post('/rent/expenses/templates', body)
}

export function generateMonthlyExpenseDrafts(period?: string): Promise<{
  period: string
  createdCount: number
  skippedCount: number
  createdNos: string[]
}> {
  return request.post('/rent/expenses/generate-drafts', null, { params: period ? { period } : undefined })
}
