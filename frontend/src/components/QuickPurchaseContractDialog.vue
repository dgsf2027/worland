<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { fetchSupplierPool } from '@/api/supplier'
import { createPurchaseContract } from '@/api/purchaseContract'

export interface QuickPcSeed {
  rentContractId: number
  rentContractNo: string
  customerName?: string
  defaultAmount?: number
  defaultSupplierId?: number
  defaultWarrantyYears?: number
  defaultAddress?: string
  defaultContact?: string
}

const props = defineProps<{
  modelValue: boolean
  seed: QuickPcSeed | null
}>()

const emit = defineEmits<{
  (e: 'update:modelValue', v: boolean): void
  (e: 'created', pcId: number): void
}>()

const router = useRouter()
const suppliers = ref<{ id: number; name: string }[]>([])
const saving = ref(false)

interface QuickTerm {
  stageName: string
  ratioPct: number
  triggerPoint: string
  dueRule: string
  dueDays: number
  conditionText: string
}

const form = reactive({
  contractNo: '',
  supplierId: undefined as number | undefined,
  totalAmount: undefined as number | undefined,
  taxPct: 13,
  signedDate: new Date().toISOString().slice(0, 10),
  warrantyYears: 5,
  deliveryAddress: '',
  deliveryContact: '',
  preset: '40-30-30' as '40-30-30' | '30-60-10',
  remark: '',
  terms: [] as QuickTerm[],
})

function applyPreset(mode: '40-30-30' | '30-60-10') {
  form.preset = mode
  if (mode === '40-30-30') {
    form.terms = [
      { stageName: '首笔验收款', ratioPct: 40, triggerPoint: '审核通过', dueRule: 'month_end_days', dueDays: 30, conditionText: '验收且资料审核通过后当月月结30天付40%' },
      { stageName: '次月进度款', ratioPct: 30, triggerPoint: '审核通过', dueRule: 'next_month_day', dueDays: 30, conditionText: '次月月结30天付30%' },
      { stageName: '次次月尾款', ratioPct: 30, triggerPoint: '审核通过', dueRule: 'next_2_month_day', dueDays: 30, conditionText: '次次月月结30天付尾款30%' },
    ]
  } else {
    form.terms = [
      { stageName: '签约预付款', ratioPct: 30, triggerPoint: '下单签约', dueRule: 'after_days', dueDays: 3, conditionText: '采购合同签订后3日内付30%' },
      { stageName: '验收进度款', ratioPct: 60, triggerPoint: '验收合格', dueRule: 'after_days', dueDays: 7, conditionText: '货架安装验收合格后7日内付60%' },
      { stageName: '质保尾款', ratioPct: 10, triggerPoint: '验收合格', dueRule: 'after_days', dueDays: 365, conditionText: '质保满一年无异常付尾款10%' },
    ]
  }
}

const round2 = (v: number) => Math.round(v * 100) / 100
const termAmounts = computed(() => {
  const total = Number(form.totalAmount || 0)
  if (!total || !form.terms.length) return form.terms.map(() => 0)
  let acc = 0
  return form.terms.map((t, i) => {
    if (i === form.terms.length - 1) return round2(Math.max(0, total - acc))
    const v = round2(total * t.ratioPct / 100)
    acc = round2(acc + v)
    return v
  })
})

watch(
  () => [props.modelValue, props.seed] as const,
  async ([visible, seed]) => {
    if (!visible || !seed) return
    if (!suppliers.value.length) {
      try {
        const res = await fetchSupplierPool({ page: 1, size: 500 })
        suppliers.value = (res.records || []).map((x) => ({ id: x.id, name: x.name }))
      } catch { /* ignore */ }
    }
    const cleanNo = (seed.rentContractNo || '').replace(/^CT-?/i, '')
    form.contractNo = `PC-${cleanNo || Date.now()}`
    form.supplierId = seed.defaultSupplierId
    form.totalAmount = seed.defaultAmount && seed.defaultAmount > 0 ? seed.defaultAmount : undefined
    form.taxPct = 13
    form.signedDate = new Date().toISOString().slice(0, 10)
    form.warrantyYears = seed.defaultWarrantyYears ?? 5
    form.deliveryAddress = seed.defaultAddress || ''
    form.deliveryContact = seed.defaultContact || ''
    form.remark = `由租赁合同 ${seed.rentContractNo} 一键联单生成`
    applyPreset('40-30-30')
  },
  { immediate: true },
)

async function submit() {
  if (!props.seed) return
  if (!form.contractNo.trim()) { ElMessage.warning('请填写采购合同号'); return }
  if (!form.supplierId) { ElMessage.warning('请选择供应商'); return }
  if (!form.totalAmount || form.totalAmount <= 0) { ElMessage.warning('请填写大于 0 的采购含税总价'); return }
  saving.value = true
  try {
    const pcId = await createPurchaseContract({
      contractNo: form.contractNo.trim(),
      supplierId: form.supplierId,
      rentContractId: props.seed.rentContractId,
      totalAmount: form.totalAmount,
      taxRate: form.taxPct / 100,
      signedDate: form.signedDate || undefined,
      warrantyYears: form.warrantyYears,
      deliveryAddress: form.deliveryAddress.trim() || undefined,
      deliveryContact: form.deliveryContact.trim() || undefined,
      remark: form.remark.trim() || undefined,
      terms: form.terms.map((t, idx) => ({
        stageName: t.stageName,
        ratio: t.ratioPct / 100,
        amount: termAmounts.value[idx],
        triggerPoint: t.triggerPoint,
        dueRule: t.dueRule,
        dueDays: t.dueDays,
        conditionText: t.conditionText,
      })),
    })
    ElMessage.success('采购合同已生成，并自动回绑至租赁项目与成本核算')
    emit('update:modelValue', false)
    emit('created', pcId)
  } finally {
    saving.value = false
  }
}

function goDetail(pcId: number) {
  router.push({ path: '/purchase-contract', query: { id: String(pcId) } })
}
defineExpose({ goDetail })
</script>

<template>
  <el-dialog
    :model-value="modelValue"
    title="📑 租采一键联单 · 生成配套采购合同"
    width="620px"
    @update:model-value="(v: boolean) => emit('update:modelValue', v)"
  >
    <el-alert
      v-if="seed"
      type="info"
      :closable="false"
      show-icon
      style="margin-bottom: 12px"
      :title="`已自动锁定主租赁合同：${seed.rentContractNo}${seed.customerName ? `（${seed.customerName}）` : ''}；创建后自动回写项目中心与 40/30/30 应付计划。`"
    />
    <el-form :model="form" label-width="105px" size="small">
      <el-row :gutter="12">
        <el-col :span="12">
          <el-form-item label="采购合同号" required>
            <el-input v-model="form.contractNo" placeholder="自动生成，可按供应商合同号修改" />
          </el-form-item>
        </el-col>
        <el-col :span="12">
          <el-form-item label="供应商" required>
            <el-select v-model="form.supplierId" filterable placeholder="选择货架/设备供应商" style="width: 100%">
              <el-option v-for="s in suppliers" :key="s.id" :label="s.name" :value="s.id" />
            </el-select>
          </el-form-item>
        </el-col>
        <el-col :span="12">
          <el-form-item label="采购含税总价" required>
            <el-input-number v-model="form.totalAmount" :min="0.01" :precision="2" :controls="false" style="width: 100%" placeholder="单位：元" />
          </el-form-item>
        </el-col>
        <el-col :span="6">
          <el-form-item label="进项税率">
            <el-input-number v-model="form.taxPct" :min="0" :max="17" :controls="false" style="width: 100%" />
          </el-form-item>
        </el-col>
        <el-col :span="6">
          <el-form-item label="质保(年)">
            <el-input-number v-model="form.warrantyYears" :min="0" :max="20" :controls="false" style="width: 100%" />
          </el-form-item>
        </el-col>
        <el-col :span="12">
          <el-form-item label="签约日期">
            <el-date-picker v-model="form.signedDate" type="date" value-format="YYYY-MM-DD" style="width: 100%" />
          </el-form-item>
        </el-col>
        <el-col :span="12">
          <el-form-item label="付款节点模板">
            <el-radio-group :model-value="form.preset" @change="(v: any) => applyPreset(v)">
              <el-radio-button value="40-30-30">40/30/30 月结</el-radio-button>
              <el-radio-button value="30-60-10">30/60/10 常规</el-radio-button>
            </el-radio-group>
          </el-form-item>
        </el-col>
      </el-row>

      <div class="term-preview">
        <div v-for="(t, i) in form.terms" :key="i" class="tp-row">
          <span class="tp-name">{{ i + 1 }}. {{ t.stageName }}（{{ t.ratioPct }}%）</span>
          <span class="tp-amt">¥{{ termAmounts[i].toLocaleString('zh-CN', { minimumFractionDigits: 2 }) }}</span>
          <span class="tp-desc">{{ t.conditionText }}</span>
        </div>
      </div>

      <el-row :gutter="12" style="margin-top: 10px">
        <el-col :span="12">
          <el-form-item label="直发地址">
            <el-input v-model="form.deliveryAddress" placeholder="可选，自动带入项目地址" />
          </el-form-item>
        </el-col>
        <el-col :span="12">
          <el-form-item label="现场联系人">
            <el-input v-model="form.deliveryContact" placeholder="可选" />
          </el-form-item>
        </el-col>
      </el-row>
    </el-form>
    <template #footer>
      <el-button @click="emit('update:modelValue', false)">取消</el-button>
      <el-button type="primary" :loading="saving" @click="submit">确认生成采购合同</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.term-preview {
  background: #f8fafc;
  border: 1px solid #e2e8f0;
  border-radius: 6px;
  padding: 8px 12px;
  font-size: 12px;
}
.tp-row {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 3px 0;
  flex-wrap: wrap;
}
.tp-name { font-weight: 600; color: #1e293b; min-width: 145px; }
.tp-amt { font-weight: 700; color: #0369a1; min-width: 95px; text-align: right; }
.tp-desc { color: #64748b; flex: 1; }
</style>
