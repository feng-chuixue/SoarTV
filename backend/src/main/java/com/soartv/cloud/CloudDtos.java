package com.soartv.cloud;

import java.time.LocalDateTime;

public final class CloudDtos {

    private CloudDtos() {
    }

    /** 客户端上传整图。version 必须与本地 canvas.version 一致，云端据此去重。 */
    public record SnapshotPush(Integer version, String payload, Integer nodeCount, Integer baseVersion) {
    }

    /** 换机恢复时拉最新一版，带全文。 */
    public record SnapshotView(Integer version, String payload, Integer nodeCount, Integer byteSize,
                               Long uploadedBy, LocalDateTime createdAt) {
    }

    /** 版本列表，不含 payload，用于「找回某一版」。 */
    public record SnapshotBrief(Integer version, Integer nodeCount, Integer byteSize,
                                Long uploadedBy, LocalDateTime createdAt) {
    }

    /** 分页的版本列表：历史版本多时按页取，前端一次只渲染一页。 */
    public record SnapshotPage(java.util.List<SnapshotBrief> records, long total, int page, int size) {
    }

    public record SnapshotPushResult(Integer version, boolean accepted, String reason) {
    }
}
