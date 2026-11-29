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

onMounted(() => {
  void watchUiVersion()
})

onBeforeUnmount(stopWatching)
</script>
