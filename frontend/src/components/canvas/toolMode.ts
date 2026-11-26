/** 画布指针工具：V 移动（点选/框选，默认），H 抓手平移。对齐 libTV 的两种工具。 */
export type CanvasToolMode = 'box-select' | 'move'

export const TOOL_LABEL: Record<CanvasToolMode, string> = {
  'box-select': '移动',
  move: '抓手工具'
}
