package com.soartv.asset;

import com.soartv.common.ApiResponse;
import com.soartv.common.PageResult;
import com.soartv.project.ProjectService;
import com.soartv.security.SecurityUtils;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

@RestController
@RequestMapping("/api/assets")
public class AssetController {

    private final AssetService assetService;
    private final ProjectService projectService;

    public AssetController(AssetService assetService, ProjectService projectService) {
        this.assetService = assetService;
        this.projectService = projectService;
    }

    @GetMapping
    public ApiResponse<PageResult<AssetDtos.AssetView>> list(@RequestParam(required = false) String type,
                                                            @RequestParam(required = false) Long projectId,
                                                            @RequestParam(defaultValue = "1") long page,
                                                            @RequestParam(defaultValue = "24") long size) {
        Long userId = SecurityUtils.currentUserId();
        if (projectId != null) {
            // 项目素材是成员共享的：先确认是成员，再按项目维度查（不按上传者过滤）
            projectService.requireProject(userId, projectId, ProjectService.ROLE_VIEWER);
            return ApiResponse.ok(assetService.listInProject(userId, projectId, type, page, size));
        }
        return ApiResponse.ok(assetService.list(userId, type, null, page, size));
    }

    @GetMapping("/batch")
    public ApiResponse<List<AssetDtos.AssetView>> batch(@RequestParam List<Long> ids) {
        return ApiResponse.ok(assetService.listByIds(SecurityUtils.currentUserId(), ids));
    }

    @PostMapping
    public ApiResponse<AssetDtos.AssetView> upload(@RequestParam("file") MultipartFile file,
                                                  @RequestParam(required = false) Long projectId) {
        Long userId = SecurityUtils.currentUserId();
        if (projectId != null) {
            // 往共享项目里传文件属于写操作
            projectService.requireProject(userId, projectId, ProjectService.ROLE_EDITOR);
        }
        return ApiResponse.ok(assetService.upload(userId, projectId, file));
    }

    @PostMapping("/from-url")
    public ApiResponse<AssetDtos.AssetView> importFromUrl(@RequestBody AssetDtos.ImportRequest req) {
        return ApiResponse.ok(assetService.importFromUrl(SecurityUtils.currentUserId(), req.url(), req.name()));
    }

    /** 协同项目：云端素材地址对应的本地副本（有就返回 /files/...，没有返回空对象）。 */
    @GetMapping("/local-copy")
    public ApiResponse<java.util.Map<String, Object>> localCopy(@RequestParam String url) {
        String local = assetService.findLocalCopyUrl(url);
        return ApiResponse.ok(local == null ? java.util.Map.of() : java.util.Map.of("url", local));
    }

    @PostMapping("/extract-audio")
    public ApiResponse<AssetDtos.AssetView> extractAudio(@RequestBody AssetDtos.ExtractAudioRequest req) {
        return ApiResponse.ok(assetService.extractAudio(SecurityUtils.currentUserId(), null, req.url(), req.name()));
    }

    @PostMapping("/extract-frame")
    public ApiResponse<AssetDtos.AssetView> extractFrame(@RequestBody AssetDtos.ExtractFrameRequest req) {
        return ApiResponse.ok(assetService.extractFrame(SecurityUtils.currentUserId(), null,
                req.url(), req.name(), req.mode(), req.time()));
    }

    @PostMapping("/trim")
    public ApiResponse<AssetDtos.AssetView> trim(@RequestBody AssetDtos.TrimRequest req) {
        return ApiResponse.ok(assetService.trim(SecurityUtils.currentUserId(), null,
                req.url(), req.name(), req.type(), req.start(), req.end()));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable Long id) {
        assetService.delete(SecurityUtils.currentUserId(), id);
        return ApiResponse.ok();
    }

    /** 清空公用资产库：只删登记记录，画布节点与素材文件保留。 */
    @PostMapping("/clear")
    public ApiResponse<java.util.Map<String, Object>> clear() {
        int removed = assetService.clearAll(SecurityUtils.currentUserId());
        return ApiResponse.ok(java.util.Map.of("removed", removed));
    }

    /** 手动上云单个素材（本地文件转传七牛并回写公开 URL）。 */
    @PostMapping("/{id}/cloud")
    public ApiResponse<AssetDtos.AssetView> publishCloud(@PathVariable Long id) {
        return ApiResponse.ok(assetService.publishToCloud(SecurityUtils.currentUserId(), id));
    }

    /** 批量上云：自己名下（可按项目过滤）仍是本地地址的素材全部转传七牛。 */
    @PostMapping("/cloud-publish")
    public ApiResponse<java.util.Map<String, Object>> publishAllCloud(
            @org.springframework.web.bind.annotation.RequestBody(required = false) CloudPublishRequest req) {
        Long projectId = req == null ? null : req.projectId();
        return ApiResponse.ok(assetService.publishAllToCloud(SecurityUtils.currentUserId(), projectId));
    }

    public record CloudPublishRequest(Long projectId) {
    }
}
