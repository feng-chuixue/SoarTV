<template>
  <div class="add-menu" @keydown.esc="close">
    <header>
      <strong>添加节点</strong>
      <button type="button" class="icon" :title="searchOpen ? '关闭搜索' : '搜索节点'" @click="toggleSearch">
        <el-icon :size="13"><component :is="searchOpen ? Close : Search" /></el-icon>
      </button>
    </header>

    <div v-if="searchOpen" class="search">
      <el-icon :size="12"><Search /></el-icon>
      <input ref="searchRef" v-model="query" placeholder="搜索节点" @keydown.esc="toggleSearch" />
    </div>

    <div class="menu-body">
      <template v-for="group in groups" :key="group.title">
        <p v-if="group.items.length" class="group-title">{{ group.title }}</p>
        <button
          v-for="item in group.items"
          :key="item.type"
          type="button"
          class="item"
          @click="create(item.type)"
        >
          <span class="glyph" :style="{ color: item.spec.color }">
            <el-icon :size="14"><component :is="item.spec.icon" /></el-icon>
          </span>
          <span class="label">
            {{ item.spec.label }}
            <em>{{ item.spec.hint }}</em>
          </span>
        </button>
      </template>

      <template v-if="matchedUpcoming.length">
        <p class="group-title">开发中</p>
        <button
          v-for="item in matchedUpcoming"
          :key="item.label"
          type="button"
          class="item disabled"
          :title="item.reason"
          disabled
        >
          <span class="glyph">
            <el-icon :size="14"><component :is="item.icon" /></el-icon>
          </span>
          <span class="label">
            {{ item.label }}
            <em>{{ item.reason }}</em>
          </span>
          <span class="badge">开发中</span>
        </button>
      </template>

      <p v-else-if="!query.trim()" class="coming">
        <b>开发中</b> 智能剪辑 · 逐帧拉片 · 批量创作表 · AI 超分
      </p>

      <p v-if="query.trim() && filtered.length === 0 && matchedUpcoming.length === 0" class="empty">没有匹配的节点</p>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, ref } from 'vue'
import { Close, Search } from '@element-plus/icons-vue'
import { CREATE_GROUPS, NODE_SPECS, UPCOMING_NODES, type NodeKind } from './nodeRegistry'

const emit = defineEmits<{ (e: 'create', type: NodeKind): void; (e: 'close'): void }>()

const query = ref('')
const searchOpen = ref(false)
const searchRef = ref<HTMLInputElement | null>(null)

const filtered = computed(() => {
  const keyword = query.value.trim().toLowerCase()
  if (!keyword) {
    return []
  }
  return CREATE_GROUPS.flatMap((group) => group.items)
    .map((type) => ({ type, spec: NODE_SPECS[type] }))
    .filter((item) => `${item.spec.label}${item.spec.hint}`.toLowerCase().includes(keyword))
})

const matchedUpcoming = computed(() => {
  const keyword = query.value.trim().toLowerCase()
  if (!keyword) {
    return []
  }
  return UPCOMING_NODES.filter((item) => `${item.label}${item.reason}`.toLowerCase().includes(keyword))
})

const groups = computed(() => {
  if (query.value.trim()) {
    return [{ title: '搜索结果', items: filtered.value }]
  }
  return CREATE_GROUPS.map((group) => ({
    title: group.title,
    items: group.items.map((type) => ({ type, spec: NODE_SPECS[type] }))
  }))
})

async function toggleSearch() {
  searchOpen.value = !searchOpen.value
  if (searchOpen.value) {
    await nextTick()
    searchRef.value?.focus()
  } else {
    query.value = ''
  }
}

function create(type: NodeKind) {
  emit('create', type)
}

function close() {
  emit('close')
}
</script>

<style scoped>
.add-menu {
  width: 286px;
  max-height: 66vh;
  overflow: hidden;
  border: 1px solid var(--cv-node-border);
  border-radius: 14px;
  background: var(--cv-popover);
  box-shadow: 0 18px 44px rgba(0, 0, 0, 0.42);
  backdrop-filter: blur(18px);
  color: var(--cv-text);
}

header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  height: 34px;
  padding: 0 10px;
  border-bottom: 1px solid var(--cv-divider);
}

header strong {
  font-size: 12px;
  font-weight: 600;
}

.icon {
  display: grid;
  width: 22px;
  height: 22px;
  place-items: center;
  border: 0;
  border-radius: 5px;
  background: transparent;
  color: var(--cv-muted);
  cursor: pointer;
}

.icon:hover {
  background: var(--cv-surface-3);
  color: var(--cv-text);
}

.search {
  display: flex;
  align-items: center;
  gap: 6px;
  height: 28px;
  margin: 6px 8px 0;
  padding: 0 7px;
  border: 1px solid var(--cv-node-border);
  border-radius: 7px;
  color: var(--cv-faint);
}

.search input {
  flex: 1;
  min-width: 0;
  border: 0;
  background: transparent;
  color: var(--cv-text);
  font-size: 11.5px;
  outline: none;
}

.search input::placeholder {
  color: var(--cv-faint);
}

.menu-body {
  max-height: calc(66vh - 46px);
  overflow-y: auto;
  padding: 4px 6px 8px;
}

.group-title {
  padding: 8px 6px 4px;
  color: var(--cv-faint);
  font-size: 10px;
  letter-spacing: 0.08em;
  text-transform: uppercase;
}

.item {
  display: flex;
  width: 100%;
  align-items: center;
  gap: 9px;
  height: 42px;
  padding: 0 7px;
  border: 0;
  border-radius: 8px;
  background: transparent;
  color: var(--cv-text);
  cursor: pointer;
  text-align: left;
}

.item:hover {
  background: var(--cv-surface-3);
}

.item.disabled {
  color: var(--cv-faint);
  cursor: not-allowed;
}

.item.disabled:hover {
  background: transparent;
}

.glyph {
  display: grid;
  flex: none;
  width: 24px;
  height: 24px;
  place-items: center;
  border-radius: 6px;
  background: var(--cv-surface-2);
  color: var(--cv-muted);
}

.label {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  font-size: 12px;
  line-height: 1.3;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.label em {
  display: block;
  overflow: hidden;
  margin-top: 2px;
  color: var(--cv-faint);
  font-size: 9.5px;
  font-style: normal;
  font-weight: 400;
  text-overflow: ellipsis;
}

.badge {
  flex: none;
  padding: 1px 5px;
  border-radius: 4px;
  background: var(--cv-surface-2);
  color: var(--cv-faint);
  font-size: 9px;
}

.empty {
  padding: 14px 4px;
  color: var(--cv-faint);
  font-size: 11px;
  text-align: center;
}

.coming {
  padding: 8px 7px 2px;
  color: var(--cv-faint);
  font-size: 9.5px;
  line-height: 1.6;
}

.coming b {
  margin-right: 4px;
  font-weight: 500;
}
</style>
