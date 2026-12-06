package com.soartv.cloud;

import com.soartv.common.ApiResponse;
import com.soartv.security.SecurityUtils;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 云端快照接口。只在 app.cloud.enabled=true（云端 profile）时存在。
 *
 * <p>桌面端本地后端通过 HTTP 调用它：保存后异步推一版，换机时拉最新一版写回本地库。
 */
@RestController
@RequestMapping("/api/cloud/canvas")
@ConditionalOnProperty(name = "app.cloud.enabled", havingValue = "true")
public class CloudSnapshotController {

    private final CanvasSnapshotService snapshotService;

    public CloudSnapshotController(CanvasSnapshotService snapshotService) {
        this.snapshotService = snapshotService;
    }

    @PutMapping("/{canvasId}/snapshot")
    public ApiResponse<CloudDtos.SnapshotPushResult> push(@PathVariable Long canvasId,
                                                          @RequestBody CloudDtos.SnapshotPush req) {
        return ApiResponse.ok(snapshotService.push(SecurityUtils.currentUserId(), canvasId, req));
    }

    /** 推送语义上幂等，POST 也放开，方便客户端重试时不区分方法。 */
    @PostMapping("/{canvasId}/snapshot")
    public ApiResponse<CloudDtos.SnapshotPushResult> pushPost(@PathVariable Long canvasId,
                                                              @RequestBody CloudDtos.SnapshotPush req) {
        return ApiResponse.ok(snapshotService.push(SecurityUtils.currentUserId(), canvasId, req));
    }

    @GetMapping("/{canvasId}/snapshot/latest")
    public ApiResponse<CloudDtos.SnapshotView> latest(@PathVariable Long canvasId) {
        return ApiResponse.ok(snapshotService.latest(SecurityUtils.currentUserId(), canvasId));
    }

    @GetMapping("/{canvasId}/snapshot/{version}")
    public ApiResponse<CloudDtos.SnapshotView> byVersion(@PathVariable Long canvasId, @PathVariable int version) {
        return ApiResponse.ok(snapshotService.byVersion(SecurityUtils.currentUserId(), canvasId, version));
    }

    @GetMapping("/{canvasId}/snapshots")
    public ApiResponse<List<CloudDtos.SnapshotBrief>> list(@PathVariable Long canvasId,
                                                           @RequestParam(defaultValue = "20") int limit) {
        return ApiResponse.ok(snapshotService.list(SecurityUtils.currentUserId(), canvasId, limit));
    }

    /** 分页版本列表：历史版本多时按页取，第 1 页是最新的一批。 */
    @GetMapping("/{canvasId}/snapshots/page")
    public ApiResponse<CloudDtos.SnapshotPage> page(@PathVariable Long canvasId,
                                                    @RequestParam(defaultValue = "1") int page,
                                                    @RequestParam(defaultValue = "10") int size) {
        return ApiResponse.ok(snapshotService.page(SecurityUtils.currentUserId(), canvasId, page, size));
    }
}
