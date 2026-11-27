/**
 * 画布节点预览图地址。
 *
 * 生成 / 导入的图片多为 3840×2160、4~6MB：单张解码就要 200~500ms（实测 Chrome 上
 * 6.3MB PNG 首次 205ms、并发时 578ms），而节点卡片只有 352px 宽。画布上几十张一起铺，
 * 光解码就是十几秒，滚动和缩放必然一卡一卡——这是「滚一下卡一下」的根因。
 *
 * 所以节点不再直接吃原图，而是走后端 `/files/thumb/**`：服务端按需把原图缩到 1024 宽
 * 并落盘缓存，浏览器只下载 ~100KB 的小图。下载 / 打开大图 / 导出仍然用原图，画质不受影响。
 *
 * 后端还是旧版本（没有该接口）时，<img> 会 404，节点卡片自动回退到原图地址，
 * 行为与改动前一致，不会出现空白。
 */

/** 节点预览图宽度：1024 覆盖 2.6× 最大缩放下 352px 卡片的显示尺寸。 */
export const PREVIEW_WIDTH = 1024

/**
 * 把 `/files/**` 的原图地址换成缩略图地址。
 * 外链、data: URL、blob: 等非本地素材地址原样返回。
 */
export function previewUrl(url: string, width: number = PREVIEW_WIDTH): string {
  if (!url.startsWith('/files/')) {
    return url
  }
  const rest = url.slice('/files/'.length)
  if (!rest || rest.startsWith('thumb/')) {
    return url
  }
  const separator = rest.includes('?') ? '&' : '?'
  return `/files/thumb/${rest}${separator}w=${width}`
}

/** 同步取预览地址（没有异步解码，命中与否都一样快）。 */
export function cachedPreview(url: string): string {
  return previewUrl(url)
}

/** 兼容旧调用：预览地址是同步就能算出来的。 */
export function previewSrc(url: string): Promise<string> {
  return Promise.resolve(previewUrl(url))
}
