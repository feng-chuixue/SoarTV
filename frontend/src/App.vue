<template>
  <router-view />
</template>

<script setup lang="ts">
import { onBeforeUnmount, onMounted } from 'vue'
import { desktopApi } from '@/api'

/**
 * 重启即更新：后端启动后会后台检查并应用热更，这里盯着「当前生效版本」，
 * 一旦发现变了就刷新一次，让页面用上新产物。
 *
 * 只在启动后 60 秒内轮询：过了这段时间还在变，多半是手动点「检查更新」，
 * 那条路径自己会刷新，不需要这里重复触发。
 */
let timer: number | undefined
let ticks = 0

async function watchUiVersion() {
  let baseline = ''
  try {
    baseline = (await desktopApi.updateCurrent()).version || ''
  } catch {
    return
  }
  if (!baseline) {
    return
  }
  timer = window.setInterval(async () => {
    ticks += 1
    if (ticks > 20) {
      stopWatching()
      return
    }
    try {
      const current = (await desktopApi.updateCurrent()).version || ''
      if (current && current !== baseline) {
        stopWatching()
        const url = new URL(window.location.href)
        url.searchParams.set('_v', String(Date.now()))
        window.location.replace(url.toString())
      }
    } catch {
      // 接口偶发失败继续等
    }
  }, 3000)
}

function stopWatching() {
  if (timer !== undefined) {
    window.clearInterval(timer)
    timer = undefined
  }
}

/**
 * macOS 桌面端按焦点切换编辑菜单（解决 ⌘C / ⌘V 的两难）。
 *
 * 菜单里有 Edit 时，⌘C / ⌘V 会被系统菜单先吃掉，画布的节点复制粘贴收不到 keydown；
 * 菜单里没有 Edit 时，输入框的文本复制粘贴又失去系统响应者。
 * 所以按焦点切换：输入框聚焦时挂 Edit，回到画布时卸掉。
 *
 * 桌面端窗口加载的是后端托管的 http://127.0.0.1 页面，Tauri IPC 不会注入，
 * 前端只能把焦点状态写进本地后端，由 Tauri 外壳轮询后切换菜单。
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
    // 浏览器直接访问（没有桌面前端）/旧服务端没有这个接口：忽略，菜单保持默认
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
  void watchUiVersion()
  reportFocus()
  document.addEventListener('focusin', onFocusIn)
  document.addEventListener('focusout', onFocusOut)
})

onBeforeUnmount(() => {
  stopWatching()
  document.removeEventListener('focusin', onFocusIn)
  document.removeEventListener('focusout', onFocusOut)
})
</script>
