package com.soartv.asset;

/**
 * 素材落盘事件（上传 / 生成结果下载 / 截帧写入）。
 *
 * <p>只作内部用途：让 {@link ThumbnailService} 在后台把画布预览缩略图提前生成好，
 * 用户第一次在画布上看到这张图时就不用等解码。上传与生成请求本身不等它。
 */
public record MediaStoredEvent(String url, String mime) {
}
