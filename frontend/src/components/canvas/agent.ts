/** Agent 返回的画布动作。字段随动作不同，执行器按 action 分派。 */
export interface AgentAction {
  action: string
  [key: string]: unknown
}

export interface AgentTurn {
  id: string
  role: 'user' | 'assistant'
  text: string
  actions?: AgentAction[]
  status?: 'loading' | 'running' | 'done' | 'error'
  result?: string
  error?: string
}

export const AGENT_STARTERS = [
  '把这段脚本拆成三张分镜图',
  '给选中的图片配一段旁白',
  '检查画布，缺提示词的节点帮我补上',
  '把这张图做成 5 秒镜头'
]

export const ACTION_LABEL: Record<string, string> = {
  add_node: '新建节点',
  update_node: '修改节点',
  delete_nodes: '删除节点',
  connect_nodes: '连线',
  disconnect_edges: '断开连线',
  move_nodes: '移动节点',
  duplicate_node: '复制节点',
  generate: '发起生成',
  save_to_assets: '存入资产库',
  select_nodes: '选中节点',
  focus_node: '定位节点'
}

export function typeLabel(type: unknown) {
  switch (String(type ?? '').toUpperCase()) {
    case 'TEXT':
      return '文本'
    case 'IMAGE':
      return '图片'
    case 'VIDEO':
      return '视频'
    case 'AUDIO':
      return '音频'
    case 'SCRIPT':
      return '分镜脚本'
    case 'SKILL':
      return '技能'
    case 'CONFIG':
      return '生成配置'
    case 'FRAME':
      return '背板'
    case 'FOLDER':
      return '文件夹'
    default:
      return String(type ?? '节点')
  }
}

/** 动作卡片上的第二行：尽量说清「动的是哪个东西」，不把整包参数摊给用户。 */
export function actionDetail(action: AgentAction) {
  const id = action.id ? `#${String(action.id)}` : ''
  const ids = Array.isArray(action.ids) ? action.ids.length : 0
  switch (action.action) {
    case 'add_node':
      return [typeLabel(action.type), action.title].filter(Boolean).join(' · ')
    case 'update_node':
      return [id, action.title ? `标题改为「${action.title}」` : '', action.prompt ? '更新提示词' : '']
        .filter(Boolean)
        .join(' · ')
    case 'delete_nodes':
      return `${ids} 个节点`
    case 'connect_nodes':
      return `#${String(action.sourceId)} → #${String(action.targetId)}`
    case 'disconnect_edges':
      return `${ids} 条连线`
    case 'move_nodes': {
      const moves = Array.isArray(action.moves) ? action.moves.length : 0
      return `${moves} 个节点换位置`
    }
    case 'duplicate_node':
      return id
    case 'generate':
      return `${ids} 个节点`
    case 'save_to_assets':
      return `${ids} 个节点`
    case 'select_nodes':
      return `${ids} 个节点`
    case 'focus_node':
      return id
    default:
      return ''
  }
}
