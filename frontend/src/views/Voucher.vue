<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  fetchVouchers, fetchVoucherDetail, reverseVoucher, backfillRentIncome,
  fetchTaxThreshold, fetchTaxOverview, runDepreciation, backfillDepreciation, exportVouchers,
  type VoucherItem, type VoucherDetail, type TaxThreshold, type TaxComplianceOverview,
} from '@/api/voucher'

function money(v?: number | null) {
  if (v === null || v === undefined) return '—'
  return Math.abs(v) >= 10000
    ? (v / 10000).toFixed(2) + '万'
    : '¥' + Number(v).toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
}

const bookLabel: Record<string, string> = { tax: '税务账(报税口径)', ops: '经营账(管理口径)' }
const bookTag: Record<string, string> = { tax: 'warning', ops: '' }
const srcLabel: Record<string, string> = {
  rent_bill: '收租核销',
  purchase_in: '采购入库应付',
  supplier_payment: '供应商付款',
  depreciation: '月度折旧',
  operating_expense: '运营费/关联分摊',
  related_settlement: '关联往来清账',
  transfer_line: '转让/留购残值',
  manual: '手工凭证',
}
const entryLabel: Record<string, string> = {
  revenue: '收入',
  cost: '折旧',
  expense: '期间费用',
  payable: '应付',
  residual: '残值',
  other: '资金往来',
}
const entryTag: Record<string, string> = {
  revenue: 'success',
  cost: 'info',
  expense: 'danger',
  payable: 'warning',
  residual: 'primary',
  other: 'info',
}
const levelTag: Record<string, string> = { 正常: 'success', 预警: 'warning', 超限: 'danger' }

// ---- 500万滚动12月红线 + 票税合规三联卡 ----
const threshold = ref<TaxThreshold | null>(null)
const overview = ref<TaxComplianceOverview | null>(null)
async function loadTaxCards() {
  const [th, ov] = await Promise.all([fetchTaxThreshold(), fetchTaxOverview()])
  threshold.value = th
  overview.value = ov
}
const rollingUsedPct = computed(() => {
  const r = threshold.value?.rolling12UsedRatio ?? threshold.value?.usedRatio ?? 0
  return Math.min(100, Math.round(r * 10000) / 100)
})
const rollingLevel = computed(() => threshold.value?.rolling12Level || threshold.value?.level || '正常')
const barStatus = computed(() => (rollingLevel.value === '超限' ? 'exception' : rollingLevel.value === '预警' ? 'warning' : 'success'))

// ---- 凭证列表 ----
const filters = reactive<{ book: string; sourceDocType: string; period: string; isReversal?: boolean }>(
  { book: '', sourceDocType: '', period: '' },
)
const books = ['tax', 'ops']
const sources = ['rent_bill', 'supplier_payment', 'operating_expense', 'related_settlement', 'depreciation', 'purchase_in', 'transfer_line', 'manual']
const vouchers = ref<VoucherItem[]>([])
const total = ref(0)
const loading = ref(false)
async function loadVouchers() {
  loading.value = true
  try {
    const params: Record<string, any> = { page: 1, size: 200 }
    if (filters.book) params.book = filters.book
    if (filters.sourceDocType) params.sourceDocType = filters.sourceDocType
    if (filters.period) params.period = filters.period
    if (filters.isReversal !== undefined && filters.isReversal !== null) params.isReversal = filters.isReversal
    const res = await fetchVouchers(params)
    vouchers.value = res.records
    total.value = res.total
  } finally {
    loading.value = false
  }
}

const exporting = ref(false)
async function onExport() {
  exporting.value = true
  try {
    const params: Record<string, any> = {}
    if (filters.book) params.book = filters.book
    if (filters.sourceDocType) params.sourceDocType = filters.sourceDocType
    if (filters.period) params.period = filters.period
    if (filters.isReversal !== undefined && filters.isReversal !== null) params.isReversal = filters.isReversal
    await exportVouchers(params)
    ElMessage.success('已导出凭证、分录、折旧与营收红线 Excel')
  } finally {
    exporting.value = false
  }
}

const detailVisible = ref(false)
const detail = ref<VoucherDetail | null>(null)
async function openDetail(id: number) {
  detail.value = await fetchVoucherDetail(id)
  detailVisible.value = true
}

async function doReverse(row: VoucherItem) {
  const { value } = await ElMessageBox.prompt(
    `红冲凭证 ${row.voucherNo}（生成镜像红冲凭证并同步回退总账与 500 万红线），请输入原因：`,
    '凭证红冲', { inputType: 'textarea', inputValue: '错账冲销' },
  )
  const impact = await reverseVoucher(row.id, { reason: value })
  await ElMessageBox.alert(
    impact.items.map((i) => '· ' + i).join('<br/>'),
    `红冲完成（${impact.reversalVoucherNo} · ${row.book} · ${impact.period}）`,
    { dangerouslyUseHTMLString: true },
  )
  await Promise.all([loadVouchers(), loadTaxCards()])
}

async function doBackfill() {
  await ElMessageBox.confirm('扫描历史「已核销但缺少凭证」的收租单并补生成双账收入凭证？', '补全收入凭证', { type: 'warning' })
  const r = await backfillRentIncome()
  ElMessage.success(`扫描 ${r.scanned} 单 · 入账 ${r.posted} 单 · 生成凭证 ${r.voucherCount} 张`)
  await Promise.all([loadVouchers(), loadTaxCards()])
}
async function doDepreciation() {
  await ElMessageBox.confirm('触发本月租赁设备折旧计提（仅记经营账 ops，按品类中长期直线法递减账面净值）？', '月度折旧计提', { type: 'warning' })
  const r = await runDepreciation()
  ElMessage.success(`账期 ${r.period} · 计提 ${r.linesGenerated} 套 · 折旧总额 ${money(r.totalDepr)} · 凭证 ${r.vouchersPosted} 张`)
  await Promise.all([loadVouchers(), loadTaxCards()])
}
const deprBackfilling = ref(false)
async function doBackfillDepreciation() {
  await ElMessageBox.confirm(
    '从所有在租/已投放资产的最早投放月份起，自动扫描并逐月补提截至本月所有历史漏提的直线折旧（仅记经营账 ops，已计提月份自动跳过，绝不重复）。确认执行？',
    '一键补提历史漏提折旧',
    { type: 'warning', confirmButtonText: '立即补提' },
  )
  deprBackfilling.value = true
  try {
    const r = await backfillDepreciation()
    if (r.totalLinesGenerated === 0) {
      ElMessage.info(`已核查至 ${r.upToPeriod}（共 ${r.periodsProcessed} 个月），所有在役资产均已足额计提折旧，无需补提`)
    } else {
      const lines = (r.details || []).slice(0, 12).map((d) => '· ' + d).join('<br/>')
      await ElMessageBox.alert(
        `<div><b>截至 ${r.upToPeriod} 累计补提 ${r.totalLinesGenerated} 期 · 折旧总额 ${money(r.totalDepr)} · 经营账凭证 ${r.totalVouchersPosted} 张</b></div>`
          + (lines ? `<div style="margin-top:8px;font-size:12px;line-height:1.7">${lines}</div>` : ''),
        '历史漏提折旧补提完成',
        { dangerouslyUseHTMLString: true },
      )
    }
    await Promise.all([loadVouchers(), loadTaxCards()])
  } finally {
    deprBackfilling.value = false
  }
}

onMounted(() => { loadTaxCards(); loadVouchers() })
</script>

<template>
  <div class="voucher-page">
    <!-- ============ 顶部：税务合规三联卡 ============ -->
    <el-row :gutter="12" style="margin-bottom: 12px">
      <!-- 卡1：500万连续12个月滚动红线 -->
      <el-col :span="8">
        <el-card shadow="never" class="tax-card" v-if="threshold">
          <div class="th-head">
            <span class="th-title">🚨 500万营收红线（连续12月滚动）</span>
            <el-tag :type="levelTag[rollingLevel]" size="small" effect="dark">{{ rollingLevel }}</el-tag>
          </div>
          <el-progress :percentage="rollingUsedPct" :status="barStatus" :stroke-width="14" :text-inside="true" style="margin: 8px 0" />
          <div class="card-grid">
            <div><span class="muted">滚动12月(税账)</span><b>{{ money(threshold.rolling12Revenue ?? threshold.currentRevenue) }}</b></div>
            <div><span class="muted">剩余安全额度</span><b>{{ money(threshold.rolling12Remaining ?? threshold.remaining) }}</b></div>
            <div><span class="muted">{{ threshold.year }}本年累计</span><span>{{ money(threshold.currentRevenue) }}</span></div>
            <div><span class="muted">统计区间</span><span class="mini">{{ threshold.rollingFrom }} ~ {{ threshold.rollingTo }}</span></div>
          </div>
        </el-card>
      </el-col>

      <!-- 卡2：3% 销项专票台账 -->
      <el-col :span="8">
        <el-card shadow="never" class="tax-card" v-if="overview">
          <div class="th-head">
            <span class="th-title">🧾 3% 销项票与增值税概览</span>
            <el-tag :type="overview.salesOverdueInvoiceCount > 0 ? 'danger' : 'success'" size="small" effect="plain">
              {{ overview.salesOverdueInvoiceCount > 0 ? `超期未开 ${overview.salesOverdueInvoiceCount} 笔` : '开票合规' }}
            </el-tag>
          </div>
          <div class="card-grid" style="margin-top: 8px">
            <div><span class="muted">累计实收租金</span><b>{{ money(overview.totalRentReceived) }}</b></div>
            <div><span class="muted">已开 3% 销项票</span><b class="pos">{{ money(overview.salesInvoicedAmount) }}</b></div>
            <div>
              <span class="muted">待开票 ({{ overview.salesPendingInvoiceCount }}笔)</span>
              <b :class="{ warn: overview.salesPendingInvoiceAmount > 0 }">{{ money(overview.salesPendingInvoiceAmount) }}</b>
            </div>
            <div><span class="muted">按3%估算增值税</span><b>{{ money(overview.estimatedOutputVat3Pct) }}</b></div>
          </div>
        </el-card>
      </el-col>

      <!-- 卡3：13% 采购进项票与缺票风险 -->
      <el-col :span="8">
        <el-card shadow="never" class="tax-card" v-if="overview">
          <div class="th-head">
            <span class="th-title">📑 13% 采购进项票与缺票风险</span>
            <el-tag :type="overview.paidWithoutInvoiceAmount > 0 ? 'warning' : 'success'" size="small" effect="plain">
              {{ overview.paidWithoutInvoiceAmount > 0 ? '存在已付未收票' : '票款齐平' }}
            </el-tag>
          </div>
          <div class="card-grid" style="margin-top: 8px">
            <div><span class="muted">累计已付供应商</span><b>{{ money(overview.totalSupplierPaid) }}</b></div>
            <div><span class="muted">已收 13% 进项票</span><b class="pos">{{ money(overview.inputInvoicedAmount) }}</b></div>
            <div>
              <span class="muted">已付未收票(风险)</span>
              <b :class="overview.paidWithoutInvoiceAmount > 0 ? 'neg' : 'pos'">{{ money(overview.paidWithoutInvoiceAmount) }}</b>
            </div>
            <div><span class="muted">关联无票分摊(税账隔离)</span><b class="warn">{{ money(overview.opsYearRelatedAlloc) }}</b></div>
          </div>
        </el-card>
      </el-col>
    </el-row>

    <!-- ============ 双账税会差异 + 在折资产总览条 ============ -->
    <el-row :gutter="12" style="margin-bottom: 12px" v-if="overview">
      <el-col :span="12">
        <el-card shadow="never" class="strip-card">
          <div class="strip-row">
            <b>⚖️ 双账税会差异（经营账 ops 多扣、不进税务账 tax）</b>
            <span>本年折旧 <b>{{ money(overview.opsYearDepreciation) }}</b></span>
            <span>+ 关联无票分摊 <b>{{ money(overview.opsYearRelatedAlloc) }}</b></span>
            <span>= 合计差异 <b class="warn">{{ money(overview.totalBookTaxDiff) }}</b></span>
          </div>
        </el-card>
      </el-col>
      <el-col :span="12">
        <el-card shadow="never" class="strip-card">
          <div class="strip-row">
            <b>📦 在折资产（{{ overview.depreciableAssetCount }} 套/台）</b>
            <span>原值 <b>{{ money(overview.totalAssetOriginalValue) }}</b></span>
            <span>累计折旧 <b>{{ money(overview.totalAccumulatedDepr) }}</b></span>
            <span>账面净值 <b>{{ money(overview.totalAssetBookValue) }}</b></span>
            <span>预估月折旧 <b>{{ money(overview.estimatedMonthlyDepr) }}</b></span>
          </div>
        </el-card>
      </el-col>
    </el-row>

    <!-- ============ 凭证查询与操作栏 ============ -->
    <div class="toolbar">
      <el-select v-model="filters.book" placeholder="全部账套" clearable size="small" style="width:140px" @change="loadVouchers">
        <el-option v-for="b in books" :key="b" :label="bookLabel[b]" :value="b" />
      </el-select>
      <el-select v-model="filters.sourceDocType" placeholder="全部业务来源" clearable size="small" style="width:145px" @change="loadVouchers">
        <el-option v-for="s in sources" :key="s" :label="srcLabel[s]" :value="s" />
      </el-select>
      <el-input v-model="filters.period" placeholder="记账期 YYYY-MM" clearable size="small" style="width:130px" />
      <el-select v-model="filters.isReversal" placeholder="凭证类型" clearable size="small" style="width:110px" @change="loadVouchers">
        <el-option label="原始凭证" :value="false" /><el-option label="红冲凭证" :value="true" />
      </el-select>
      <el-button size="small" @click="loadVouchers">查询</el-button>
      <el-button size="small" type="primary" plain @click="doBackfill">📥 补全收入凭证</el-button>
      <el-button size="small" type="warning" plain @click="doDepreciation">📉 本月折旧计提</el-button>
      <el-button size="small" type="warning" :loading="deprBackfilling" @click="doBackfillDepreciation">⚙️ 一键补提历史折旧</el-button>
      <el-button size="small" :loading="exporting" @click="onExport">⬇ 导出 Excel</el-button>
      <span class="total">共 {{ total }} 张凭证</span>
    </div>

    <el-table :data="vouchers" v-loading="loading" size="small" border stripe>
      <el-table-column prop="voucherNo" label="凭证号" min-width="230" show-overflow-tooltip />
      <el-table-column label="账套" width="85"><template #default="{ row }">
        <el-tag :type="bookTag[row.book]" size="small">{{ row.book === 'tax' ? '税务账' : '经营账' }}</el-tag>
      </template></el-table-column>
      <el-table-column label="业务来源" width="120"><template #default="{ row }">{{ srcLabel[row.sourceDocType] || row.sourceDocType }}</template></el-table-column>
      <el-table-column label="性质" width="85"><template #default="{ row }">
        <el-tag :type="entryTag[row.entryType] || 'info'" size="small" effect="plain">{{ entryLabel[row.entryType] || row.entryType }}</el-tag>
      </template></el-table-column>
      <el-table-column prop="period" label="记账期" width="85" />
      <el-table-column label="金额" width="110" align="right"><template #default="{ row }"><span :class="{ neg: row.isReversal }">{{ money(row.totalAmount) }}</span></template></el-table-column>
      <el-table-column label="借贷校验" width="75" align="center"><template #default="{ row }">
        <el-tag :type="row.balanced ? 'success' : 'danger'" size="small" effect="plain">{{ row.balanced ? '借=贷' : '不平' }}</el-tag>
      </template></el-table-column>
      <el-table-column label="类型" width="68" align="center"><template #default="{ row }">
        <el-tag v-if="row.isReversal" type="warning" size="small">红冲</el-tag>
        <span v-else class="muted">原始</span>
      </template></el-table-column>
      <el-table-column prop="summary" label="摘要" min-width="220" show-overflow-tooltip />
      <el-table-column label="操作" width="115" fixed="right"><template #default="{ row }">
        <el-button link type="primary" size="small" @click="openDetail(row.id)">详情</el-button>
        <el-button v-if="!row.isReversal" link type="warning" size="small" @click="doReverse(row)">红冲</el-button>
      </template></el-table-column>
    </el-table>

    <!-- ============ 凭证详情弹窗 ============ -->
    <el-dialog v-model="detailVisible" title="凭证详情与双账对照" width="720px">
      <template v-if="detail">
        <el-descriptions :column="2" border size="small">
          <el-descriptions-item label="凭证号">{{ detail.voucher.voucherNo }}</el-descriptions-item>
          <el-descriptions-item label="账套">
            <el-tag :type="bookTag[detail.voucher.book]" size="small">{{ bookLabel[detail.voucher.book] }}</el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="业务来源">{{ srcLabel[detail.voucher.sourceDocType] || detail.voucher.sourceDocType }} #{{ detail.voucher.sourceDocId }}</el-descriptions-item>
          <el-descriptions-item label="记账期">{{ detail.voucher.period }}</el-descriptions-item>
          <el-descriptions-item label="摘要" :span="2">{{ detail.voucher.summary }}</el-descriptions-item>
        </el-descriptions>

        <el-table :data="detail.lines" size="small" border style="margin-top:10px">
          <el-table-column prop="accountCode" label="科目编码" width="90" />
          <el-table-column prop="accountName" label="会计科目" min-width="200" />
          <el-table-column label="借方" width="120" align="right"><template #default="{ row }">
            <span v-if="row.direction === 'dr'">{{ money(row.amount) }}</span><span v-else class="muted">—</span>
          </template></el-table-column>
          <el-table-column label="贷方" width="120" align="right"><template #default="{ row }">
            <span v-if="row.direction === 'cr'">{{ money(row.amount) }}</span><span v-else class="muted">—</span>
          </template></el-table-column>
        </el-table>
        <div class="balance">
          借方合计 <b>{{ money(detail.debitTotal) }}</b> · 贷方合计 <b>{{ money(detail.creditTotal) }}</b>
          <el-tag :type="detail.balanced ? 'success' : 'danger'" size="small" style="margin-left:8px">
            {{ detail.balanced ? '✓ 借贷平衡' : '✗ 不平衡' }}
          </el-tag>
          <el-tag v-if="detail.reversedByVoucherId" type="warning" size="small" style="margin-left:6px">已被红冲(#{{ detail.reversedByVoucherId }})</el-tag>
        </div>

        <div v-if="detail.siblingBooks.length" class="siblings">
          <div class="sib-title">🔁 双账口径对照（同源单据的对家账套）</div>
          <div v-for="s in detail.siblingBooks" :key="s.id" class="sib-row">
            <el-tag :type="bookTag[s.book]" size="small">{{ s.book === 'tax' ? '税务账' : '经营账' }}</el-tag>
            <span class="sib-no">{{ s.voucherNo }}</span>
            <span>{{ money(s.totalAmount) }}</span>
            <el-button link type="primary" size="small" @click="openDetail(s.id)">查看</el-button>
          </div>
        </div>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.voucher-page { padding: 4px; }
.tax-card :deep(.el-card__body) { padding: 12px 14px; }
.strip-card :deep(.el-card__body) { padding: 10px 14px; }
.strip-row { display: flex; flex-wrap: wrap; align-items: center; gap: 12px; font-size: 12.5px; }
.th-head { display: flex; align-items: center; justify-content: space-between; gap: 8px; }
.th-title { font-weight: 700; font-size: 13.5px; }
.card-grid { display: grid; grid-template-columns: 1fr 1fr; gap: 6px 12px; font-size: 12.5px; }
.card-grid > div { display: flex; flex-direction: column; }
.mini { font-size: 11px; color: #6b7280; }
.toolbar { display: flex; align-items: center; gap: 8px; margin-bottom: 10px; flex-wrap: wrap; }
.toolbar .total { margin-left: auto; font-size: 12px; color: #666; }
.pos { color: #16a34a; }
.warn { color: #d97706; }
.neg { color: #dc2626; }
.muted { color: #9ca3af; font-size: 11.5px; }
.balance { margin-top: 10px; font-size: 13px; }
.siblings { margin-top: 14px; border-top: 1px dashed #eee; padding-top: 10px; }
.sib-title { font-weight: 600; font-size: 13px; margin-bottom: 6px; }
.sib-row { display: flex; align-items: center; gap: 10px; font-size: 12.5px; margin-top: 4px; }
</style>
