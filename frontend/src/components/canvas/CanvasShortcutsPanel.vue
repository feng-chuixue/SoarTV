<template>
  <div class="shortcuts">
    <header>画布快捷键</header>
    <section v-for="group in GROUPS" :key="group.title">
      <p class="group-title">{{ group.title }}</p>
      <div v-for="item in group.items" :key="item.label" class="row">
        <span>{{ item.label }}</span>
        <kbd>{{ item.keys }}</kbd>
      </div>
    </section>
  </div>
</template>

<script setup lang="ts">
const GROUPS = [
  {
    title: '画布',
    items: [
      { label: '移动工具', keys: 'V' },
      { label: '拖动空白框选', keys: '拖拽空白' },
      { label: '点选多选 / 取消', keys: '⇧ / ⌘ 点击' },
      { label: '抓手工具平移', keys: 'H' },
      { label: '临时平移', keys: '空格 + 左键拖拽' },
      { label: '上下平移画布', keys: '滚轮' },
      { label: '左右平移画布', keys: '⇧ + 滚轮' },
      { label: '缩放画布', keys: '⌘ + 滚轮' },
      { label: '适应全部节点', keys: '⌘ 0' }
    ]
  },
  {
    title: '编辑',
    items: [
      { label: '撤销', keys: '⌥ ⌘ Z' },
      { label: '重做', keys: '⇧ ⌥ ⌘ Z' },
      { label: '原地创建副本', keys: '⌘ D' },
      { label: '复制节点到剪贴板', keys: '⌥ ⌘ C' },
      { label: '粘贴节点', keys: '⌥ ⌘ V' },
      { label: '全选', keys: '⌥ ⌘ A' },
      { label: '取消选择', keys: 'Esc' },
      { label: '删除选中', keys: 'Delete' }
    ]
  },
  {
    title: '节点',
    items: [
      { label: '搜索节点', keys: '⌘ F' },
      { label: '生成选中节点', keys: '⌘ ↵' },
      { label: '添加节点', keys: '双击空白' },
      { label: '右键菜单', keys: '右键画布/节点' },
      { label: '连接节点', keys: '拖拽端口' }
    ]
  }
]
</script>

<style scoped>
.shortcuts {
  width: 268px;
  padding: 10px 12px 12px;
  border: 1px solid var(--cv-node-border);
  border-radius: 14px;
  background: var(--cv-popover);
  box-shadow: 0 18px 44px rgba(0, 0, 0, 0.42);
  backdrop-filter: blur(18px);
  color: var(--cv-text);
}

header {
  padding-bottom: 8px;
  border-bottom: 1px solid var(--cv-divider);
  font-size: 12px;
  font-weight: 600;
}

section {
  padding-top: 8px;
}

.group-title {
  padding-bottom: 4px;
  color: var(--cv-faint);
  font-size: 10px;
  letter-spacing: 0.08em;
  text-transform: uppercase;
}

.row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  height: 24px;
  color: var(--cv-muted);
  font-size: 11px;
}

kbd {
  padding: 1px 5px;
  border: 1px solid var(--cv-node-border);
  border-radius: 4px;
  background: var(--cv-surface);
  color: var(--cv-text);
  font-family: inherit;
  font-size: 10px;
}
</style>
