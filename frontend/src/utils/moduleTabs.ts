import type { ModuleTabItem } from '@/components/ModuleTabBar.vue'

export const ASSET_MODULE_TABS: ModuleTabItem[] = [
  {
    label: '🏢 全公司资产全景与提醒',
    path: '/inventory',
    query: { tab: 'overview' },
    match: (r) => r.path === '/inventory' && (!r.query.tab || r.query.tab === 'overview'),
  },
  {
    label: '📦 长租设备台账（融资租赁）',
    path: '/asset',
    match: (r) => r.path === '/asset',
  },
  {
    label: '🏷️ 库房短租台账与扫码',
    path: '/inventory',
    query: { tab: 'items' },
    match: (r) => r.path === '/inventory' && r.query.tab === 'items',
  },
  {
    label: '🔄 短租出租与出入库',
    path: '/inventory',
    query: { tab: 'rentals' },
    match: (r) => r.path === '/inventory' && (r.query.tab === 'rentals' || r.query.tab === 'movements'),
  },
]

export const SUPPLIER_MODULE_TABS: ModuleTabItem[] = [
  {
    label: '🏭 供应商档案与供货矩阵',
    path: '/supplier',
    match: (r) => r.path === '/supplier',
  },
  {
    label: '🔍 供应商考察入库表',
    path: '/supplier-inspection',
    match: (r) => r.path === '/supplier-inspection',
  },
]

export const PURCHASE_MODULE_TABS: ModuleTabItem[] = [
  {
    label: '📑 采购合同与 40/30/30 付款',
    path: '/purchase-contract',
    match: (r) => r.path === '/purchase-contract',
  },
  {
    label: '🛒 采购入库单（按单入库）',
    path: '/purchase',
    match: (r) => r.path === '/purchase',
  },
]
