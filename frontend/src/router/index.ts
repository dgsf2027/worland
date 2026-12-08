import { createRouter, createWebHistory } from 'vue-router'
import { isLoggedIn } from '@/utils/session'

const router = createRouter({
  history: createWebHistory(),
  routes: [
    { path: '/', redirect: '/workbench' },
    { path: '/login', name: 'login', meta: { title: '登录 / 注册', public: true }, component: () => import('@/views/Login.vue') },
    // 平台门户 SSO 落地页(后端 /api/v1/sso/callback 302 过来,token 在 hash 里);public 放行,页内整页强刷 '/'
    { path: '/sso/callback', name: 'sso-callback', meta: { title: '平台门户登录', public: true }, component: () => import('@/views/SsoCallback.vue') },
    { path: '/workbench', name: 'workbench', meta: { title: '工作台 · 各角色驾驶舱首页' }, component: () => import('@/views/Workbench.vue') },
    { path: '/project', name: 'project', meta: { title: '项目中心 · 货架采购与出租一单到底' }, component: () => import('@/views/Project.vue') },
    { path: '/purchase', name: 'purchase', meta: { title: '采购入库 · 应付' }, component: () => import('@/views/Purchase.vue') },
    { path: '/purchase-contract', name: 'purchase-contract', meta: { title: '采购合同 · 付款 · 进项发票' }, component: () => import('@/views/PurchaseContract.vue') },
    { path: '/task', name: 'task', meta: { title: '任务 · 审批' }, component: () => import('@/views/Task.vue') },
    { path: '/roster', name: 'roster', meta: { title: '花名册 · 权限 · 提成' }, component: () => import('@/views/Roster.vue') },
    { path: '/dashboard', name: 'dashboard', meta: { title: '地基自检' }, component: () => import('@/views/Dashboard.vue') },
    { path: '/quote', name: 'quote', meta: { title: '报价测算器' }, component: () => import('@/views/Quote.vue') },
    { path: '/supplier-inspection', name: 'supplier-inspection', meta: { title: '供应商 · 考察 · 合格入库/不合格不入' }, component: () => import('@/views/SupplierInspection.vue') },
    { path: '/supplier', name: 'supplier', meta: { title: '供应商 · 上游' }, component: () => import('@/views/Supplier.vue') },
    { path: '/customer', name: 'customer', meta: { title: '客户 · CRM' }, component: () => import('@/views/Customer.vue') },
    { path: '/asset', name: 'asset', meta: { title: '资产管理中心 · 长租设备台账' }, component: () => import('@/views/Asset.vue') },
    { path: '/contract', name: 'contract', meta: { title: '合同 · 签约与租金计划' }, component: () => import('@/views/Contract.vue') },
    { path: '/rent', name: 'rent', meta: { title: '收租 · 收租单与逾期' }, component: () => import('@/views/Rent.vue') },
    { path: '/transfer', name: 'transfer', meta: { title: '转让·处置 · 到期转让/复投飞轮' }, component: () => import('@/views/Transfer.vue') },
    // 维保工单已移到「服务」模块(10-07 纪要);保留旧路径重定向,避免旧书签 404
    { path: '/maintenance', redirect: { path: '/service', query: { tab: 'maintenance' } } },
    { path: '/inventory', name: 'inventory', meta: { title: '资产管理中心 · 全景/长租/库房短租' }, component: () => import('@/views/Inventory.vue') },
    { path: '/service', name: 'service', meta: { title: '服务 · 维保/损坏赔偿/设置' }, component: () => import('@/views/Service.vue') },
    // 资产二维码扫码页(手机):public 放行,未登录只见企业信息与名称规格,登录后可出库/归还
    { path: '/scan/:token', name: 'inventory-scan', meta: { title: '资产扫码', public: true }, component: () => import('@/views/InventoryScan.vue') },
    // 原「盘点」入口已替换为资产管理,旧书签跳转过去
    { path: '/stocktake', redirect: '/inventory' },
    { path: '/voucher', name: 'voucher', meta: { title: '会计凭证与税务 · 双账/折旧/500万红线' }, component: () => import('@/views/Voucher.vue') },
    { path: '/expense', name: 'expense', meta: { title: '运营费用与关联分摊 · 双账隔离 / 2241往来台账' }, component: () => import('@/views/OperatingExpense.vue') },
    { path: '/cashflow', name: 'cashflow', meta: { title: '资金计划与分红 · 银行水位/采购应付/分红' }, component: () => import('@/views/Cashflow.vue') },
    { path: '/monthly', name: 'monthly', meta: { title: '月度经营报表 · 利润/现金流/期末家底' }, component: () => import('@/views/Monthly.vue') },
    { path: '/bi-pdca', name: 'bi-pdca', meta: { title: 'BI 多维矩阵 · PDCA 改进循环' }, component: () => import('@/views/BiPdca.vue') },
    { path: '/automation', name: 'automation', meta: { title: '自动化中心 · 总控台 / 推送 / 银行流水核销' }, component: () => import('@/views/Automation.vue') },
    { path: '/import', name: 'import', meta: { title: '导入中心 · 映射/预览/去重' }, component: () => import('@/views/ImportCenter.vue') },
  ],
})

// 2026-08-19 邀请码注册上线:未登录一律去 /login
router.beforeEach((to) => {
  if (!to.meta.public && !isLoggedIn()) return { path: '/login', query: { redirect: to.fullPath } }
  if (to.path === '/login' && isLoggedIn()) return '/workbench'
  return true
})

router.afterEach((to) => {
  document.title = to.meta.title ? `${to.meta.title} · 曜石智能` : '曜石智能 · 租赁板块'
})

export default router
