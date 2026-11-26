package com.soartv.asset;

import java.time.LocalDateTime;

public final class AssetDtos {

    private AssetDtos() {
    }

    /** 画布素材入库：只传地址，服务端判断本地文件还是外部链接。 */
    public record ImportRequest(String url, String name) {
    }

    /** 从视频节点提取音轨：只传视频地址与产物名称。 */
    public record ExtractAudioRequest(String url, String name) {
    }

    /** 视频关键帧截取：mode=CURRENT/FIRST/LAST，CURRENT 可带 time（秒）。 */
    public record ExtractFrameRequest(String url, String name, String mode, Double time) {
    }

    /** 音视频截取：按 [start, end) 秒区间裁剪，输出与原文件同类型的资产。 */
    public record TrimRequest(String url, String name, String type, Double start, Double end) {
    }

    public record AssetView(Long id, String type, String name, String url, String thumbUrl, String mime,
                            Long sizeBytes, Integer width, Integer height, Integer durationSeconds,
                            String source, LocalDateTime createdAt) {
    }
}
