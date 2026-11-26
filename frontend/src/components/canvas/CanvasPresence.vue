<template>
  <div class="presence-layer" aria-hidden="true">
    <!-- 对方选中的节点：描边 + 名字牌，和自己选中（蓝色）区分开 -->
    <div
      v-for="box in selectionBoxes"
      :key="`sel-${box.clientId}-${box.id}`"
      class="peer-select"
      :style="{
        left: `${box.left}px`,
        top: `${box.top}px`,
        width: `${box.width}px`,
        height: `${box.height}px`,
        borderColor: box.color
      }"
    >
      <span class="peer-select-tag" :style="{ background: box.color }">{{ box.name }}</span>
    </div>

    <!-- 光标 -->
    <div
      v-for="cursor in cursors"
      :key="`cur-${cursor.clientId}`"
      class="peer-cursor"
      :style="{ left: `${cursor.left}px`, top: `${cursor.top}px`, color: cursor.color }"
    >
      <svg viewBox="0 0 16 20" width="16" height="20">
        <path
          d="M1 1l12.2 8.4-5.1.7 2.8 5.3-2.2 1.2-2.8-5.3L1 14.6z"
          fill="currentColor"
          stroke="#fff"
          stroke-width="1"
        />
      </svg>
      <span class="peer-cursor-name" :style="{ background: cursor.color }">{{ cursor.name }}</span>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import type { CollabPeer } from '@/utils/collab'

const props = defineProps<{
  peers: CollabPeer[]
  viewport: { x: number; y: number; zoom: number }
  pane: { left: number; top: number }
  nodeBoxes: Record<string, { x: number; y: number; width: number; height: number }>
}>()

const zoom = computed(() => (props.viewport.zoom > 0 ? props.viewport.zoom : 1))

function toScreen(x: number, y: number) {
  return {
    left: props.pane.left + x * zoom.value + props.viewport.x,
    top: props.pane.top + y * zoom.value + props.viewport.y
  }
}

const cursors = computed(() =>
  props.peers
    .filter((peer) => peer.cursor)
    .map((peer) => {
      const point = toScreen(peer.cursor!.x, peer.cursor!.y)
      return { clientId: peer.clientId, color: peer.color, name: peer.nickname, ...point }
    })
)

const selectionBoxes = computed(() => {
  const boxes: Array<{
    clientId: string
    id: string
    color: string
    name: string
    left: number
    top: number
    width: number
    height: number
  }> = []
  for (const peer of props.peers) {
    for (const id of peer.selection) {
      const box = props.nodeBoxes[id]
      if (!box) {
        continue
      }
      const point = toScreen(box.x, box.y)
      boxes.push({
        clientId: peer.clientId,
        id,
        color: peer.color,
        name: peer.nickname,
        left: point.left,
        top: point.top,
        width: box.width * zoom.value,
        height: box.height * zoom.value
      })
    }
  }
  return boxes
})
</script>

<style scoped>
.presence-layer {
  position: absolute;
  inset: 0;
  pointer-events: none;
  z-index: 6;
  overflow: hidden;
}

.peer-select {
  position: absolute;
  border: 1.5px solid;
  border-radius: 10px;
  box-sizing: border-box;
  opacity: 0.9;
}

.peer-select-tag {
  position: absolute;
  top: -19px;
  left: -1px;
  padding: 1px 6px;
  border-radius: 5px 5px 5px 0;
  color: #fff;
  font-size: 10px;
  line-height: 15px;
  white-space: nowrap;
}

.peer-cursor {
  position: absolute;
  display: flex;
  align-items: flex-start;
  transform: translate(-1px, -1px);
  transition: left 60ms linear, top 60ms linear;
}

.peer-cursor svg {
  filter: drop-shadow(0 2px 4px rgba(0, 0, 0, 0.35));
}

.peer-cursor-name {
  margin: 12px 0 0 2px;
  padding: 1px 6px;
  border-radius: 6px;
  color: #fff;
  font-size: 10px;
  line-height: 15px;
  white-space: nowrap;
}
</style>
