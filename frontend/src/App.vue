<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
const route = useRoute()
const mobileMenuOpen = ref(false)
watch(() => route.fullPath, () => { mobileMenuOpen.value = false })

// 2026-08-19 邀请码注册上线:身份来自登录会话(token),不再前端切角色
import { refreshSession } from '@/api/auth'
import { clearSession, getToken, sessionDisplayName, sessionRole } from '@/utils/session'
import CofixDrawer from '@/components/cofix/CofixDrawer.vue'
import { useCofixBridge } from '@/lib/cofix'
import BrandLockup from '@/components/BrandLockup.vue'
import { startHeartbeat } from '@/utils/heartbeat'
const displayName = sessionDisplayName
const current = sessionRole
const isLp = computed(() => (current.value || '').toUpperCase() === 'LP')
const isFinance = computed(() => (current.value || '') === '财务')
const isBossOrAdmin = computed(() => ['老板', '管理员'].includes(current.value || ''))

// 合并同类入口后的高亮映射（旧书签与深链接 100% 保留兼容）
const activeMenu = computed(() => {
  if (route.path === '/asset') return '/inventory'
  if (route.path === '/supplier-inspection') return '/supplier'
  if (route.path === '/purchase') return '/purchase-contract'
  return route.path
})

const defaultOpenedMenus = computed(() => {
  const open = new Set<string>()
  const p = activeMenu.value
  if (isFinance.value) {
    open.add('finance')
  } else {
    open.add('deal')
    if (isBossOrAdmin.value) open.add('finance')
  }
  if (['/purchase-contract', '/inventory', '/supplier', '/service'].includes(p)) open.add('supply')
  if (['/automation', '/expense', '/cashflow', '/voucher', '/monthly'].includes(p)) open.add('finance')
  if (['/task', '/roster', '/bi-pdca', '/import'].includes(p)) open.add('admin')
  return Array.from(open)
})

const cofix = useCofixBridge()

function syncCofixSession() {
  const token = getToken()
  if (token && !route.meta.public) {
    void cofix.initForSession({
      token,
      getActorName: () => sessionDisplayName.value || localStorage.getItem('rent_user_name') || '',
      getLocationLabel: () => (route.meta.title as string) || route.path || '曜石智能 · 租赁板块',
    })
  } else {
    cofix.teardown()
  }
}

function onStorageSync(e: StorageEvent) {
  if (e.key === null || e.key === 'rent_token') {
    syncCofixSession()
  }
}

async function syncProfile() {
  syncCofixSession()
  if (route.meta.public) return
  try {
    const profile = await refreshSession()
    // 平台应用日报的「使用时长」：报本系统账号 id（AI 中台经 yc_rent_auth_user.portal_uid 归人）
    if (profile) startHeartbeat({ id: profile.accountId, name: profile.displayName })
  } catch { /* 登录失效由请求拦截器处理 */ }
}
watch(() => route.fullPath, syncProfile, { immediate: true })
onMounted(() => {
  window.addEventListener('focus', syncProfile)
  window.addEventListener('storage', onStorageSync)
})
onUnmounted(() => {
  window.removeEventListener('focus', syncProfile)
  window.removeEventListener('storage', onStorageSync)
})
function logout() {
  startHeartbeat(null)
  cofix.teardown()
  clearSession()
  window.location.href = '/login'
}

// 侧栏底部「版本 提交号 · 提交时间」:值在构建时注入(见 vite.config.ts),点击新开 GitHub 对应提交
const build = __BUILD_INFO__
const hasCommit = /^[0-9a-f]{7,40}$/i.test(build.commit)
const shortCommit = hasCommit ? build.commit.slice(0, 7) : 'unknown'
const commitUrl = hasCommit ? `${build.repoUrl}/commit/${build.commit}` : build.repoUrl
function fmtTime(iso: string): string {
  const d = new Date(iso)
  if (!iso || Number.isNaN(d.getTime())) return 'unknown'
  const p = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`
}
const commitTimeText = fmtTime(build.commitTime)
const buildTip = `分支 ${build.branch} · 构建于 ${fmtTime(build.buildTime)}`
</script>

<template>
  <router-view v-if="route.meta.public" />
  <el-container v-else class="app-root" :class="{ 'workbench-layout': route.name === 'workbench', 'menu-open': mobileMenuOpen }">
    <div v-if="mobileMenuOpen" class="mobile-backdrop" @click="mobileMenuOpen = false" />
    <el-aside width="220px" class="app-aside">
      <div class="brand">
        <BrandLockup variant="stack" :size="20" en-tracking="tight" />
      </div>
      <el-menu :default-active="activeMenu" :default-openeds="defaultOpenedMenus" router>
        <el-menu-item index="/workbench">🏠 经营驾驶舱</el-menu-item>

        <!-- LP 投资人极简菜单 -->
        <template v-if="isLp">
          <el-menu-item index="/cashflow">💰 资金计划与分红</el-menu-item>
          <el-menu-item index="/monthly">📑 月度经营报表</el-menu-item>
        </template>

        <!-- 财务极简菜单（高频财务与对账置顶，业务台账按需展开） -->
        <template v-else-if="isFinance">
          <el-sub-menu index="finance">
            <template #title><span>💰 财务与自动化对账</span></template>
            <el-menu-item index="/automation">⚡ 银行对账与自动化</el-menu-item>
            <el-menu-item index="/rent">🧾 收租与销项开票</el-menu-item>
            <el-menu-item index="/purchase-contract">📑 采购合同与付款</el-menu-item>
            <el-menu-item index="/expense">🧾 运营费用与关联分摊</el-menu-item>
            <el-menu-item index="/cashflow">💰 资金计划与分红</el-menu-item>
            <el-menu-item index="/voucher">📚 会计凭证与税务</el-menu-item>
            <el-menu-item index="/monthly">📑 月度经营报表</el-menu-item>
          </el-sub-menu>

          <el-sub-menu index="deal">
            <template #title><span>📌 租赁业务查询</span></template>
            <el-menu-item index="/project">🎯 项目中心（一单到底）</el-menu-item>
            <el-menu-item index="/contract">📄 租赁合同与计划</el-menu-item>
            <el-menu-item index="/inventory">📦 资产管理中心</el-menu-item>
            <el-menu-item index="/customer">🤝 客户管理 (CRM)</el-menu-item>
            <el-menu-item index="/supplier">🏭 供应商管理</el-menu-item>
            <el-menu-item index="/transfer">🔁 到期留购与处置</el-menu-item>
          </el-sub-menu>

          <el-sub-menu index="admin">
            <template #title><span>⚙️ 更多工具</span></template>
            <el-menu-item index="/quote">🧮 报价测算器</el-menu-item>
            <el-menu-item index="/task">✅ 任务与审批</el-menu-item>
            <el-menu-item index="/import">📥 数据导入中心</el-menu-item>
          </el-sub-menu>
        </template>

        <!-- 老板 / 业务 / 供应链：精简 4 大业务分组（合并重叠入口，从 23 项压缩至核心入口） -->
        <template v-else>
          <el-sub-menu index="deal">
            <template #title><span>📌 租赁业务主线</span></template>
            <el-menu-item index="/project">🎯 项目中心（一单到底）</el-menu-item>
            <el-menu-item index="/quote">🧮 ① 报价与收益测算</el-menu-item>
            <el-menu-item index="/customer">🤝 ② 客户管理 (CRM)</el-menu-item>
            <el-menu-item index="/contract">📄 ③ 租赁合同与计划</el-menu-item>
            <el-menu-item index="/rent">🧾 ④ 收租与销项开票</el-menu-item>
            <el-menu-item index="/transfer">🔁 ⑤ 到期留购与处置</el-menu-item>
          </el-sub-menu>

          <el-sub-menu index="supply">
            <template #title><span>📦 采购与资产中心</span></template>
            <el-menu-item index="/purchase-contract">📑 采购合同与付款</el-menu-item>
            <el-menu-item index="/inventory">📦 资产管理中心</el-menu-item>
            <el-menu-item index="/supplier">🏭 供应商与考察</el-menu-item>
            <el-menu-item index="/service">🛠️ 维保与服务</el-menu-item>
          </el-sub-menu>

          <el-sub-menu index="finance">
            <template #title><span>💰 财务与自动化</span></template>
            <el-menu-item index="/automation">⚡ 银行对账与自动化</el-menu-item>
            <el-menu-item index="/expense">🧾 运营费用与关联分摊</el-menu-item>
            <el-menu-item index="/cashflow">💰 资金计划与分红</el-menu-item>
            <el-menu-item index="/voucher">📚 会计凭证与税务</el-menu-item>
            <el-menu-item index="/monthly">📑 月度经营报表</el-menu-item>
          </el-sub-menu>

          <el-sub-menu index="admin">
            <template #title><span>⚙️ 组织与高级工具</span></template>
            <el-menu-item index="/task">✅ 任务与审批</el-menu-item>
            <el-menu-item index="/roster">🧑‍💼 花名册与提成</el-menu-item>
            <el-menu-item index="/bi-pdca">📊 BI 分析与 PDCA</el-menu-item>
            <el-menu-item index="/import">📥 数据导入中心</el-menu-item>
          </el-sub-menu>
        </template>
      </el-menu>
      <a class="build-info" :href="commitUrl" target="_blank" rel="noopener" :title="buildTip">
        <span>版本 {{ shortCommit }}</span>
        <span>{{ commitTimeText }}</span>
      </a>
    </el-aside>
    <el-container>
      <el-header class="app-header">
        <button class="mobile-menu-toggle" type="button" :aria-expanded="mobileMenuOpen" @click="mobileMenuOpen = !mobileMenuOpen">{{ mobileMenuOpen ? '✕ 关闭' : '☰ 菜单' }}</button>
        <span class="title">{{ (route.meta.title as string) || '曜石智能 · 租赁板块' }}</span>
        <div class="right">
          <div v-if="cofix.state.enabled" class="rent-cofix-actions" data-screenshot-ignore="true">
            <button
              type="button"
              class="rent-cofix-btn"
              data-testid="cofix-open-submit"
              @click="cofix.openSubmit()"
            >
              <span>问题反馈</span>
            </button>
            <button
              type="button"
              class="rent-cofix-mine"
              data-testid="cofix-open-mine"
              @click="cofix.openMine()"
            >
              <span>我的反馈</span>
              <span
                v-if="cofix.pendingConfirmCount.value > 0"
                class="rent-cofix-badge"
                data-testid="cofix-confirm-badge"
              >{{ cofix.pendingConfirmCount.value }}</span>
            </button>
            <button
              type="button"
              class="rent-cofix-mobile-btn"
              data-testid="cofix-mobile-open-mine"
              title="我的反馈与提报"
              @click="cofix.openMine()"
            >
              <span>反馈</span>
              <b v-if="cofix.pendingConfirmCount.value > 0" class="rent-cofix-dot" data-testid="cofix-mobile-dot" />
            </button>
          </div>
          <span class="env">{{ displayName }}（{{ current }}）</span>
          <el-button size="small" plain @click="logout">退出登录</el-button>
        </div>
      </el-header>
      <el-main>
        <router-view />
      </el-main>
      <CofixDrawer />
    </el-container>
  </el-container>
</template>

<style>
html, body, #app { height: 100%; margin: 0; }
.app-root { height: 100vh; }
/* 侧栏按品牌规范:曜石黑底 + 曜金标志,分隔线走低透明度金线 */
.app-aside { background: var(--brand-obsidian); color: #fff; overflow-y: auto; display: flex; flex-direction: column; }
.brand { padding: 18px 20px 14px; text-align: center; border-bottom: 1px solid var(--brand-gold-line); }
/* 暗色侧栏:el-menu 默认文字色 #303133 压深底看不见,显式设亮色主题变量 */
.app-aside .el-menu {
  background: transparent;
  border: none;
  --el-menu-bg-color: transparent;
  --el-menu-text-color: #c7ccd4;
  --el-menu-hover-text-color: #ffffff;
  --el-menu-hover-bg-color: var(--brand-graphite);
  --el-menu-active-color: var(--brand-gold-bright);
  flex: 1 0 auto;
}
.app-aside .el-sub-menu__title {
  color: var(--brand-gold-dim) !important;
  font-size: 12.5px;
  font-weight: 600;
  height: 40px;
  line-height: 40px;
}
.app-aside .el-sub-menu__title:hover {
  background-color: var(--brand-graphite) !important;
  color: var(--brand-gold-bright) !important;
}
.app-aside .el-sub-menu .el-menu-item {
  height: 38px;
  line-height: 38px;
  font-size: 13px;
  padding-left: 30px !important;
}
/* 侧栏底部构建版本小字 */
.app-aside .build-info {
  display: block;
  flex-shrink: 0;
  margin-top: auto;
  padding: 10px 20px 14px;
  font-size: 11px;
  line-height: 1.7;
  color: #6b6b70;
  text-decoration: none;
  white-space: nowrap;
  overflow: hidden;
}
.app-aside .build-info span { display: block; }
.app-aside .build-info:hover { color: var(--brand-gold-dim); }
.app-aside .el-menu-item { color: #c7ccd4 !important; }
.app-aside .el-menu-item:hover { background-color: var(--brand-graphite) !important; color: #fff !important; }
/* 选中项:亮金字 + 石墨灰底 + 左侧金色指示条 */
.app-aside .el-menu-item.is-active {
  color: var(--brand-gold-bright) !important;
  background-color: var(--brand-graphite) !important;
  box-shadow: inset 3px 0 0 var(--brand-gold);
}
.app-header { display: flex; align-items: center; justify-content: space-between; background: #fff; border-bottom: 1px solid #eee; height: 52px; }
.app-header .title { font-size: 15.5px; font-weight: 600; }
.app-header .right { display: flex; align-items: center; gap: 8px; }
.app-header .env { font-size: 12px; color: #999; }
.mobile-menu-toggle { display: none; }
.mobile-backdrop { display: none; }
/* 全站移动端轻量适配（手机从企微直达链接点开任意页面均可顺畅操作 · P3） */
@media (max-width: 820px) {
  .app-root .app-aside { display: none; }
  .app-root.menu-open .app-aside {
    display: flex;
    position: fixed;
    z-index: 60;
    top: 52px;
    bottom: 0;
    left: 0;
    width: 240px !important;
    box-shadow: 8px 0 24px rgba(0, 0, 0, 0.25);
  }
  .app-root.menu-open .mobile-backdrop {
    display: block;
    position: fixed;
    z-index: 55;
    inset: 52px 0 0 0;
    background: rgba(15, 23, 42, 0.45);
  }
  .app-root .mobile-menu-toggle {
    display: inline-flex;
    align-items: center;
    padding: 5px 10px;
    border: 1px solid #d4c9b5;
    border-radius: 6px;
    background: #fff;
    color: #334155;
    font-size: 13px;
    cursor: pointer;
    flex-shrink: 0;
  }
  .app-root > .el-container { min-width: 0; width: 100%; }
  .app-root .el-main { padding: 10px; overflow-x: hidden; }
  .app-root .app-header {
    flex-shrink: 0;
    height: auto;
    min-height: 52px;
    padding: 8px 12px;
    gap: 8px;
    flex-wrap: wrap;
  }
  .app-root .app-header .title {
    font-size: 13.5px;
    flex: 1;
    min-width: 120px;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  .app-root .app-header .env { color: #666; font-size: 11.5px; }
  .el-dialog { max-width: 94vw !important; }
  .el-drawer { max-width: 96vw !important; }
}

.rent-cofix-actions {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  flex-shrink: 0;
}
.rent-cofix-btn,
.rent-cofix-mine {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 28px;
  padding: 0 10px;
  border-radius: 6px;
  font-size: 12px;
  font-weight: 500;
  cursor: pointer;
  white-space: nowrap;
  transition: background-color 0.15s ease, border-color 0.15s ease;
}
.rent-cofix-btn {
  border: 1px solid var(--brand-obsidian, #1c2434);
  background: var(--brand-obsidian, #1c2434);
  color: var(--brand-gold-bright, #f4d38c);
}
.rent-cofix-btn:hover {
  background: var(--brand-graphite, #2c3548);
}
.rent-cofix-mine {
  border: 1px solid #d4c9b5;
  background: #fff;
  color: #334155;
}
.rent-cofix-mine:hover {
  background: #faf7f0;
  border-color: #bfa77a;
}
.rent-cofix-badge {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 17px;
  height: 17px;
  padding: 0 5px;
  border-radius: 999px;
  background: #dc2626;
  color: #fff;
  font-size: 11px;
  font-weight: 700;
  line-height: 1;
}
.rent-cofix-mobile-btn {
  display: none;
  position: relative;
  align-items: center;
  height: 28px;
  padding: 0 9px;
  border: 1px solid #d4c9b5;
  border-radius: 6px;
  background: #fff;
  color: #334155;
  font-size: 12px;
  font-weight: 500;
  cursor: pointer;
  white-space: nowrap;
}
.rent-cofix-dot {
  position: absolute;
  top: -3px;
  right: -3px;
  width: 8px;
  height: 8px;
  border-radius: 999px;
  background: #dc2626;
}
@media (max-width: 820px) {
  .rent-cofix-btn,
  .rent-cofix-mine {
    display: none;
  }
  .rent-cofix-mobile-btn {
    display: inline-flex;
  }
}
</style>
