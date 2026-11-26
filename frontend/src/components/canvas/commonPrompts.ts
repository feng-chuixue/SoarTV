export interface CommonPromptItem {
  label: string
  text: string
}

export type CommonPromptMap = Record<string, CommonPromptItem[]>

export const COMMON_PROMPT_CAPABILITIES = ['TEXT', 'IMAGE', 'VIDEO', 'AUDIO'] as const

export const DEFAULT_COMMON_PROMPTS: CommonPromptMap = {
  TEXT: [],
  IMAGE: [
    {
      label: '三视图',
      text: '三视图设定。布局：单张横向16:9，纯中灰色无缝影棚背景，干净极简，除人物外无任何物体。画面左侧约1/4区域为面部正面头肩特写，五官清晰完整；右侧约3/4区域从左至右整齐排布三张全身站姿视图：正面、全侧面、背面。四个视图为同一人，脸型、五官、发型、胡须、肤色、体型、服装款式与配色完全一致。细节清晰，光影柔和自然，皮肤保留真实纹理，西装与衬衫可见织物纹理，无描边、无色块分割、无卡通渲染。无文字，无水印，无特效。不要动漫、不要插画。'
    },
    {
      label: '无头三视图',
      text: '无头三视图设定。布局：单张横向16:9，纯中灰色无缝影棚背景，干净极简，除人物外无任何物体。画面从左到右整齐排布三张无头全身站姿视图：正面、全侧面、背面，头部与面部完全不出现，从颈部以下开始。三个视图为同一人，颈部、肩宽、体型、服装款式与配色完全一致。细节清晰，光影柔和自然，手部皮肤保留真实纹理，西装与衬衫可见织物纹理，无描边、无色块分割、无卡通渲染。无文字，无水印，无特效。不要动漫、不要插画。'
    }
  ],
  VIDEO: [],
  AUDIO: []
}

/** 读取某项能力的通用提示词；没配过就退回内置默认。 */
export function promptsForCapability(map: CommonPromptMap | null | undefined, capability: string): CommonPromptItem[] {
  const list = map?.[capability]
  return Array.isArray(list) && list.length
    ? list.filter((item) => item && typeof item.label === 'string' && typeof item.text === 'string' && item.text.trim())
    : (DEFAULT_COMMON_PROMPTS[capability] ?? [])
}
