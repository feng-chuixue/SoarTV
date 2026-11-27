/**
 * 画布节点预览图地址。
 *
 * 生成 / 导入的图片多为 3840×2160、4~6MB：单张解码就要 200~500ms（实测 Chrome 上
 * 6.3MB PNG 首次 205ms、并发时 578ms），而节点卡片只有 352px 宽。画布上几十张一起铺，
 * 光解码就是十几秒，滚动和缩放必然一卡一卡。
 *
 * 所以节点不再直接吃原图，而是取后端生成的小图：
 * - 本站素材 → `/files/thumb/**?w=N`（后端按宽度分档缓存）；
 * - 外链素材 → `/files/thumb-remote?url=…&w=N`（后端代下并缓存，避免跨域/防盗链 4~5MB 原图）；
 * - 其它（data: / blob:）原样返回。
 *
 * 宽度按「节点在屏幕上的实际像素 × DPR」量化到固定档位：全览时几十像素就取 128，
 * 放大到 100% 再取 512/1024。libTV 的画布图就是 100px 级的 WebP，这是它丝滑的根本原因。
 *
 * 后端还是旧版本（没有这些接口）时，<img> 会 404，节点卡片自动回退到原图地址，
 * 行为与改动前一致，不会出现空白。
 */

/** 预览图档位：节点屏显宽度 × DPR 之后向上取最接近的一档。 */
export const PREVIEW_STEPS = [128, 256, 512, 1024, 1600] as const

/** 默认档位（拿不到节点尺寸时的兜底，约等于 352px 卡片在 1.4x 屏上的大小）。 */
export const DEFAULT_PREVIEW_STEP = 512

/** 按「屏幕像素 × DPR」挑一档。 */
export function previewStepFor(screenWidth: number, dpr: number): number {
  const need = Math.max(1, screenWidth * (dpr > 0 ? dpr : 1))
  for (const step of PREVIEW_STEPS) {
    if (step >= need) {
      return step
    }
  }
  return PREVIEW_STEPS[PREVIEW_STEPS.length - 1]
}

const LOCAL_FILE = /^https?:\/\/(?:localhost|127\.0\.0\.1|\[::1\])(?::\d+)?(\/files\/.*)$/i

/**
 * 把素材地址换成缩略图地址。
 *
 * @param width 目标宽度（会被后端 clamp 到 64~1600），按缩放档位传入
 */
export function previewUrl(url: string, width: number = DEFAULT_PREVIEW_STEP): string {
  if (!url) {
    return url
  }
  // 老数据可能把本机绝对地址整串存下来，先归一回 /files/ 相对地址，走本地缩略图
  const localAbsolute = LOCAL_FILE.exec(url)
  const normalized = localAbsolute ? `/files/${localAbsolute[1].replace(/^\/files\//, '')}` : url

  if (normalized.startsWith('/files/')) {
    const rest = normalized.slice('/files/'.length)
    if (!rest || rest.startsWith('thumb/') || rest.startsWith('thumb-remote')) {
      return url
    }
    const separator = rest.includes('?') ? '&' : '?'
    return `/files/thumb/${rest}${separator}w=${width}`
  }
  if (/^https?:\/\//i.test(normalized)) {
    return `/files/thumb-remote?w=${width}&url=${encodeURIComponent(normalized)}`
  }
  return url
}

/** 同步取预览地址。 */
export function cachedPreview(url: string, width: number = DEFAULT_PREVIEW_STEP): string {
  return previewUrl(url, width)
}

/** 兼容旧调用。 */
export function previewSrc(url: string, width: number = DEFAULT_PREVIEW_STEP): Promise<string> {
  return Promise.resolve(previewUrl(url, width))
}
