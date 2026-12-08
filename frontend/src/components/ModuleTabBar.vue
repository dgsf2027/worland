<script setup lang="ts">
import { useRoute, useRouter } from 'vue-router'

export interface ModuleTabItem {
  label: string
  path: string
  query?: Record<string, string>
  match: (route: ReturnType<typeof useRoute>) => boolean
}

defineProps<{
  items: ModuleTabItem[]
  hint?: string
}>()

const route = useRoute()
const router = useRouter()

function go(item: ModuleTabItem) {
  router.push(item.query ? { path: item.path, query: item.query } : { path: item.path })
}
</script>

<template>
  <div class="module-tab-bar">
    <div class="mtb-tabs">
      <button
        v-for="item in items"
        :key="item.label"
        type="button"
        class="mtb-btn"
        :class="{ active: item.match(route) }"
        @click="go(item)"
      >
        {{ item.label }}
      </button>
    </div>
    <span v-if="hint" class="mtb-hint">{{ hint }}</span>
  </div>
</template>

<style scoped>
.module-tab-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  margin-bottom: 12px;
  padding: 6px 10px;
  background: #f8fafc;
  border: 1px solid #e2e8f0;
  border-radius: 8px;
}
.mtb-tabs {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}
.mtb-btn {
  border: 1px solid transparent;
  background: transparent;
  color: #475569;
  font-size: 13px;
  font-weight: 500;
  padding: 6px 14px;
  border-radius: 6px;
  cursor: pointer;
  transition: all 0.15s ease;
}
.mtb-btn:hover {
  background: #ffffff;
  color: #0f172a;
  border-color: #cbd5e1;
}
.mtb-btn.active {
  background: #1e293b;
  color: #f8e3a3;
  border-color: #1e293b;
  font-weight: 600;
}
.mtb-hint {
  font-size: 12px;
  color: #64748b;
}
</style>
