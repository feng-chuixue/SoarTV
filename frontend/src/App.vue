<template>
  <router-view />
</template>

<script setup lang="ts">
import { onBeforeUnmount, onMounted } from 'vue'

/**
 * macOS 桌面端按焦点切换编辑菜单（解决 ⌘C / ⌘V 的两难）。
 *
 * 背景：macOS 的 ⌘C / ⌘V / ⌘Z / ⌘A 是菜单快捷键。
 * - 菜单里有 Edit 时，系统菜单先把组合键吃掉，画布节点的复制粘贴收不到 keydown；
 * - 菜单里没有 Edit 时，输入框里的文本复制粘贴又失去系统响应者，只剩一个需要手动确认的粘贴气泡。
 *
 * 所以按焦点切换：输入框聚焦时装 Edit，回到画布时卸掉。
 *
 * 桌面端窗口加载的是后端托管的 http://127.0.0.1 页面，Tauri 的 IPC 脚本不会注入到
 * 这种远程页面，前端调不到外壳命令。因此把焦点状态写进本地后端，
 * 由 Tauri 外壳轮询（GET /api/desktop/edit-menu-focus）后切换菜单。
 */
let lastEditing: boolean | null = null

function editingElement(): HTMLElement | null {
  const active = document.activeElement as HTMLElement | null
  if (!active) {
    return null
  }
  return active.closest('input, textarea, select, [contenteditable="true"]') as HTMLElement | null
}

function reportFocus() {
  const editing = !!editingElement()
  if (editing === lastEditing) {
    return
  }
  lastEditing = editing
  try {
    void fetch('/api/desktop/edit-menu-focus', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ editing }),
      keepalive: true
    }).catch(() => undefined)
  } catch {
    // 离线/接口不存在（浏览器直接访问旧服务端）时忽略，菜单保持默认
  }
}

function onFocusIn() {
  reportFocus()
}

function onFocusOut() {
  // focusout 触发时 activeElement 可能还是旧元素，下一拍再读一次
  setTimeout(reportFocus, 0)
}

onMounted(() => {
  reportFocus()
  document.addEventListener('focusin', onFocusIn)
  document.addEventListener('focusout', onFocusOut)
})

onBeforeUnmount(() => {
  document.removeEventListener('focusin', onFocusIn)
  document.removeEventListener('focusout', onFocusOut)
})
</script>
