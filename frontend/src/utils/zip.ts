/**
 * 极简 ZIP 读取器（只读、零依赖）。
 *
 * 用途：导入画布压缩包（canvas.json + assets/*）。压缩包由后端用
 * java.util.zip 生成，条目可能是 STORED(0) 或 DEFLATED(8)；
 * 解压走浏览器原生 DecompressionStream('deflate-raw')。
 */

export interface ZipEntryRecord {
  name: string
  data: Uint8Array
}

const EOCD_SIG = 0x06054b50
const CEN_SIG = 0x02014b50
const LOC_SIG = 0x04034b50
const MAX_COMMENT = 0xffff

function findEocd(view: DataView): number {
  const min = Math.max(0, view.byteLength - 22 - MAX_COMMENT)
  for (let offset = view.byteLength - 22; offset >= min; offset -= 1) {
    if (view.getUint32(offset, true) === EOCD_SIG) {
      return offset
    }
  }
  return -1
}

async function inflateRaw(data: Uint8Array): Promise<Uint8Array> {
  if (typeof DecompressionStream === 'undefined') {
    throw new Error('当前浏览器不支持解压，请升级到新版 Chrome / Edge / Safari')
  }
  const raw = data.buffer.slice(data.byteOffset, data.byteOffset + data.byteLength) as ArrayBuffer
  const stream = new Blob([raw]).stream().pipeThrough(new DecompressionStream('deflate-raw'))
  return new Uint8Array(await new Response(stream).arrayBuffer())
}

/** 解出压缩包里所有文件；条目名保留目录层级（如 assets/001-a.png）。 */
export async function unzip(buffer: ArrayBuffer): Promise<Map<string, Uint8Array>> {
  const bytes = new Uint8Array(buffer)
  const view = new DataView(buffer)
  const eocd = findEocd(view)
  if (eocd < 0) {
    throw new Error('不是有效的压缩包（缺少 ZIP 目录）')
  }
  const count = view.getUint16(eocd + 10, true)
  const cenOffset = view.getUint32(eocd + 16, true)
  if (count === 0xffff || cenOffset === 0xffffffff) {
    throw new Error('暂不支持 ZIP64 压缩包')
  }

  const decoder = new TextDecoder('utf-8')
  const entries = new Map<string, Uint8Array>()
  let cursor = cenOffset
  for (let i = 0; i < count; i += 1) {
    if (cursor + 46 > view.byteLength || view.getUint32(cursor, true) !== CEN_SIG) {
      break
    }
    const method = view.getUint16(cursor + 10, true)
    const compressedSize = view.getUint32(cursor + 20, true)
    const nameLength = view.getUint16(cursor + 28, true)
    const extraLength = view.getUint16(cursor + 30, true)
    const commentLength = view.getUint16(cursor + 32, true)
    const localOffset = view.getUint32(cursor + 42, true)
    const name = decoder.decode(bytes.subarray(cursor + 46, cursor + 46 + nameLength))
    cursor += 46 + nameLength + extraLength + commentLength

    if (name.endsWith('/')) {
      continue
    }
    if (localOffset + 30 > view.byteLength || view.getUint32(localOffset, true) !== LOC_SIG) {
      continue
    }
    const localNameLength = view.getUint16(localOffset + 26, true)
    const localExtraLength = view.getUint16(localOffset + 28, true)
    const start = localOffset + 30 + localNameLength + localExtraLength
    if (start + compressedSize > view.byteLength) {
      continue
    }
    const raw = bytes.subarray(start, start + compressedSize)
    if (method === 0) {
      entries.set(name, raw.slice())
    } else if (method === 8) {
      entries.set(name, await inflateRaw(raw))
    }
    // 其他压缩方式（bzip2/lzma…）极少见，直接跳过
  }
  if (entries.size === 0) {
    throw new Error('压缩包是空的，或格式不被支持')
  }
  return entries
}
