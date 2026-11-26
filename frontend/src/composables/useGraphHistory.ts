import { computed, ref } from 'vue'

/**
 * 画布快照历史。画布的每次结构变化都存一份完整快照（节点 + 连线），
 * 撤销就是把快照整体还原，比记录差量更不容易和 Vue Flow 的内部状态打架。
 */
export function useGraphHistory(limit = 60) {
  const stack = ref<string[]>([])
  const index = ref(-1)

  const canUndo = computed(() => index.value > 0)
  const canRedo = computed(() => index.value >= 0 && index.value < stack.value.length - 1)

  function reset(snapshot: string) {
    stack.value = [snapshot]
    index.value = 0
  }

  function push(snapshot: string) {
    if (index.value >= 0 && stack.value[index.value] === snapshot) {
      return
    }
    // 在历史中间做了新操作，后续的重做分支就作废
    stack.value = stack.value.slice(0, index.value + 1)
    stack.value.push(snapshot)
    if (stack.value.length > limit + 1) {
      stack.value.shift()
    }
    index.value = stack.value.length - 1
  }

  function undo(): string | null {
    if (!canUndo.value) {
      return null
    }
    index.value -= 1
    return stack.value[index.value]
  }

  function redo(): string | null {
    if (!canRedo.value) {
      return null
    }
    index.value += 1
    return stack.value[index.value]
  }

  return { canUndo, canRedo, depth: computed(() => stack.value.length), reset, push, undo, redo }
}
