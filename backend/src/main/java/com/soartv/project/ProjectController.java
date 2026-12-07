package com.soartv.project;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.soartv.cloud.client.CloudCanvasSyncService;
import com.soartv.collab.CanvasCollabHub;
import com.soartv.common.ApiResponse;
import com.soartv.common.PageResult;
import com.soartv.project.entity.Canvas;
import com.soartv.project.entity.CanvasEdge;
import com.soartv.project.entity.CanvasNode;
import com.soartv.project.entity.Project;
import com.soartv.project.mapper.CanvasEdgeMapper;
import com.soartv.project.mapper.CanvasMapper;
import com.soartv.project.mapper.CanvasNodeMapper;
import com.soartv.security.SecurityUtils;
import jakarta.validation.Valid;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.net.URLEncoder;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import java.util.List;

@RestController
@RequestMapping("/api")
public class ProjectController {

    private final ProjectService projectService;
    private final ProjectMemberService memberService;
    private final CanvasExportService exportService;
    /** 后台导出任务：前端轮询进度用。 */
    private final CanvasExportTaskService exportTaskService;
    private final CanvasMapper canvasMapper;
    private final CanvasNodeMapper nodeMapper;
    private final CanvasEdgeMapper edgeMapper;
    private final CanvasCollabHub collabHub;
    /** 云端画布列表同步按条件装配（服务端部署/未开云同步时不存在），延迟取。 */
    private final ObjectProvider<CloudCanvasSyncService> cloudCanvasSyncProvider;
    /** 云桥接：删除画布时要停掉它的连接，否则桥接会一直重连、房间也回收不了。 */
    private final ObjectProvider<com.soartv.cloud.client.CloudBridgeService> cloudBridgeProvider;

    public ProjectController(ProjectService projectService, ProjectMemberService memberService,
                             CanvasExportService exportService, CanvasExportTaskService exportTaskService,
                             CanvasMapper canvasMapper,
                             CanvasNodeMapper nodeMapper, CanvasEdgeMapper edgeMapper,
                             CanvasCollabHub collabHub,
                             ObjectProvider<CloudCanvasSyncService> cloudCanvasSyncProvider,
                             ObjectProvider<com.soartv.cloud.client.CloudBridgeService> cloudBridgeProvider) {
        this.projectService = projectService;
        this.memberService = memberService;
        this.exportService = exportService;
        this.exportTaskService = exportTaskService;
        this.canvasMapper = canvasMapper;
        this.nodeMapper = nodeMapper;
        this.edgeMapper = edgeMapper;
        this.collabHub = collabHub;
        this.cloudCanvasSyncProvider = cloudCanvasSyncProvider;
        this.cloudBridgeProvider = cloudBridgeProvider;
    }

    @GetMapping("/projects")
    public ApiResponse<PageResult<ProjectDtos.ProjectView>> list(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String folder,
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "20") long size) {
        return ApiResponse.ok(projectService.list(SecurityUtils.currentUserId(), keyword, folder, page, size));
    }

    @PostMapping("/projects")
    public ApiResponse<ProjectDtos.ProjectView> create(@Valid @RequestBody ProjectDtos.CreateProjectRequest req) {
        return ApiResponse.ok(projectService.create(SecurityUtils.currentUserId(), req));
    }

    @PatchMapping("/projects/{id}")
    public ApiResponse<ProjectDtos.ProjectView> update(@PathVariable Long id,
                                                      @Valid @RequestBody ProjectDtos.UpdateProjectRequest req) {
        return ApiResponse.ok(projectService.update(SecurityUtils.currentUserId(), id, req));
    }

    @DeleteMapping("/projects/{id}")
    public ApiResponse<Void> delete(@PathVariable Long id) {
        Long userId = SecurityUtils.currentUserId();
        // 先校验权限再做级联清理：否则非 owner 也能触发踢人和停桥接
        projectService.requireProject(userId, id, ProjectService.ROLE_OWNER);
        List<Canvas> canvases = canvasMapper.selectList(
                new LambdaQueryWrapper<Canvas>().eq(Canvas::getProjectId, id));
        for (Canvas canvas : canvases) {
            // 项目要删了：先把这些画布的在线成员踢掉、桥接停掉，
            // 否则删库后连接还在广播、桥接还会一直重连（房间也回收不了）。
            collabHub.closeRoom(canvas.getId(), "项目已被删除");
            com.soartv.cloud.client.CloudBridgeService bridge = cloudBridgeProvider.getIfAvailable();
            if (bridge != null) {
                bridge.stopBridge(canvas.getId());
            }
        }
        projectService.delete(userId, id);
        return ApiResponse.ok();
    }

    /** 记录这个项目最后打开的画布。 */
    @PutMapping("/projects/{id}/last-canvas")
    public ApiResponse<Void> setLastCanvas(@PathVariable Long id, @RequestBody java.util.Map<String, Object> body) {
        Object raw = body == null ? null : body.get("canvasId");
        Long canvasId = raw == null ? null : Long.valueOf(String.valueOf(raw));
        projectService.setLastCanvas(SecurityUtils.currentUserId(), id, canvasId);
        return ApiResponse.ok(null);
    }

    /** 项目下所有画布的媒体节点（@ 引用用），不查素材库。 */
    @GetMapping("/projects/{id}/media")
    public ApiResponse<List<java.util.Map<String, Object>>> media(@PathVariable Long id) {
        return ApiResponse.ok(projectService.listProjectMedia(SecurityUtils.currentUserId(), id));
    }

    @GetMapping("/projects/{id}/canvases")
    public ApiResponse<List<ProjectDtos.CanvasView>> canvases(@PathVariable Long id) {
        Long userId = SecurityUtils.currentUserId();
        // 协同项目：先把云端新出现的画布补到本地（别人新建的那张），否则列表永远只有绑定时那几张
        Project project = projectService.requireProject(userId, id, ProjectService.ROLE_VIEWER);
        CloudCanvasSyncService cloudSync = cloudCanvasSyncProvider.getIfAvailable();
        if (cloudSync != null) {
            cloudSync.syncFromCloud(project);
        }
        return ApiResponse.ok(projectService.listCanvases(userId, id));
    }

    @PostMapping("/projects/{id}/canvases")
    public ApiResponse<ProjectDtos.CanvasView> createCanvas(@PathVariable Long id,
                                                           @RequestBody(required = false) CanvasNameRequest req) {
        Long userId = SecurityUtils.currentUserId();
        Project project = projectService.requireProject(userId, id, ProjectService.ROLE_EDITOR);
        ProjectDtos.CanvasView view = projectService.createCanvas(userId, id,
                req == null ? null : req.name());
        // 协同项目：新建的画布立刻在云端建一张同名画布并起桥接，否则协作者看不到这张
        CloudCanvasSyncService cloudSync = cloudCanvasSyncProvider.getIfAvailable();
        if (cloudSync != null) {
            cloudSync.publishNewCanvas(project, view.id());
        }
        return ApiResponse.ok(view);
    }

    @GetMapping("/canvases/{id}")
    public ApiResponse<ProjectDtos.CanvasDetail> canvas(@PathVariable Long id) {
        return ApiResponse.ok(projectService.getCanvas(SecurityUtils.currentUserId(), id));
    }

    @PatchMapping("/canvases/{id}")
    public ApiResponse<ProjectDtos.CanvasView> renameCanvas(@PathVariable Long id,
                                                           @RequestBody ProjectDtos.RenameCanvasRequest req) {
        return ApiResponse.ok(projectService.renameCanvas(SecurityUtils.currentUserId(), id, req.name()));
    }

    /** 视口位置轻量更新：只记位置，不 bump 版本、不推云端快照。 */
    @PatchMapping("/canvases/{id}/viewport")
    public ApiResponse<Void> updateViewport(@PathVariable Long id, @RequestBody java.util.Map<String, Object> req) {
        Object viewport = req == null ? null : req.get("viewport");
        projectService.updateViewport(SecurityUtils.currentUserId(), id,
                viewport == null ? null : String.valueOf(viewport));
        return ApiResponse.ok();
    }

    @PutMapping("/canvases/{id}/graph")
    public ApiResponse<ProjectDtos.SaveGraphResult> saveGraph(@PathVariable Long id,
                                                              @RequestBody ProjectDtos.SaveGraphRequest req) {
        Long userId = SecurityUtils.currentUserId();
        int version = projectService.saveGraph(userId, id, req);
        // 同一张画布的其他人跟着抬高版本号，否则他们下一次保存会误判成冲突；
        // 节点数一并带下去，对端据此判断是否需要整图对齐
        collabHub.publishSaved(id, version, userId, req.nodes() == null ? 0 : req.nodes().size());
        return ApiResponse.ok(new ProjectDtos.SaveGraphResult(version));
    }

    @DeleteMapping("/canvases/{id}")
    public ApiResponse<Void> deleteCanvas(@PathVariable Long id) {
        Long userId = SecurityUtils.currentUserId();
        Canvas canvas = projectService.requireCanvas(userId, id, ProjectService.ROLE_EDITOR);
        Long cloudCanvasId = canvas.getCloudCanvasId();
        nodeMapper.delete(new LambdaQueryWrapper<CanvasNode>().eq(CanvasNode::getCanvasId, canvas.getId()));
        edgeMapper.delete(new LambdaQueryWrapper<CanvasEdge>().eq(CanvasEdge::getCanvasId, canvas.getId()));
        canvasMapper.deleteById(canvas.getId());
        // 先停协同：踢掉在线成员、停桥接，否则已删画布的连接还会继续收发 op，
        // 桥接也会一直重连、把这张房间永远挂住。
        collabHub.closeRoom(canvas.getId(), "画布已被删除");
        com.soartv.cloud.client.CloudBridgeService bridge = cloudBridgeProvider.getIfAvailable();
        if (bridge != null) {
            bridge.stopBridge(canvas.getId());
        }
        // 协同画布：云端同步删，否则下次拉列表又会把这张补建回本地
        if (cloudCanvasId != null) {
            CloudCanvasSyncService cloudSync = cloudCanvasSyncProvider.getIfAvailable();
            if (cloudSync != null) {
                cloudSync.deleteCloudCanvas(cloudCanvasId);
            }
        }
        return ApiResponse.ok();
    }

    // ---------- 成员 ----------

    @GetMapping("/projects/{id}/members")
    public ApiResponse<List<ProjectDtos.MemberView>> members(@PathVariable Long id) {
        return ApiResponse.ok(memberService.list(SecurityUtils.currentUserId(), id));
    }

    @PostMapping("/projects/{id}/members")
    public ApiResponse<ProjectDtos.MemberView> addMember(@PathVariable Long id,
                                                         @Valid @RequestBody ProjectDtos.AddMemberRequest req) {
        return ApiResponse.ok(memberService.add(SecurityUtils.currentUserId(), id, req));
    }

    @PatchMapping("/projects/{id}/members/{memberUserId}")
    public ApiResponse<ProjectDtos.MemberView> updateMember(@PathVariable Long id,
                                                            @PathVariable Long memberUserId,
                                                            @RequestBody ProjectDtos.UpdateMemberRoleRequest req) {
        return ApiResponse.ok(memberService.updateRole(SecurityUtils.currentUserId(), id, memberUserId, req));
    }

    @DeleteMapping("/projects/{id}/members/{memberUserId}")
    public ApiResponse<Void> removeMember(@PathVariable Long id, @PathVariable Long memberUserId) {
        memberService.remove(SecurityUtils.currentUserId(), id, memberUserId);
        return ApiResponse.ok();
    }

    /**
     * 导出画布为 zip：canvas.json + assets/，素材随包一起走。
     * 图数据在服务端直接读库，前端点导出前会先保存一次。
     */
    @GetMapping("/canvases/{id}/export")
    public ResponseEntity<StreamingResponseBody> exportCanvas(@PathVariable Long id) {
        Long userId = SecurityUtils.currentUserId();
        Canvas canvas = projectService.requireCanvas(userId, id);
        String fileName = exportService.fileName(canvas.getName());
        String encoded = URLEncoder.encode(fileName, StandardCharsets.UTF_8).replace("+", "%20");
        StreamingResponseBody body = outputStream -> exportService.writeZip(userId, id, outputStream);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_TYPE, "application/zip")
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"canvas-export.zip\"; filename*=UTF-8''" + encoded)
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(body);
    }

    /**
     * 开始一个导出任务（异步打包），返回 taskId。前端据此轮询进度。
     *
     * @param types 只要这些类别：image / video / audio；为空表示全部
     */
    @PostMapping("/canvases/{id}/export/task")
    public ApiResponse<java.util.Map<String, Object>> startExportTask(@PathVariable Long id,
                                                                     @RequestBody(required = false)
                                                                     java.util.Map<String, Object> body) {
        Long userId = SecurityUtils.currentUserId();
        java.util.Set<String> types = new java.util.LinkedHashSet<>();
        Object raw = body == null ? null : body.get("types");
        if (raw instanceof java.util.List<?> list) {
            for (Object item : list) {
                String value = String.valueOf(item).trim().toLowerCase(java.util.Locale.ROOT);
                if (CanvasExportService.ALL_TYPES.contains(value)) {
                    types.add(value);
                }
            }
        }
        String taskId = exportTaskService.start(userId, id, types);
        CanvasExportTaskService.Task task = exportTaskService.require(taskId, userId);
        return ApiResponse.ok(java.util.Map.of("taskId", taskId, "filename", task.filename));
    }

    /** 轮询导出进度。 */
    @GetMapping("/export/tasks/{taskId}")
    public ApiResponse<java.util.Map<String, Object>> exportTaskProgress(@PathVariable String taskId) {
        Long userId = SecurityUtils.currentUserId();
        CanvasExportTaskService.Task task = exportTaskService.require(taskId, userId);
        java.util.Map<String, Object> data = new java.util.LinkedHashMap<>();
        data.put("state", task.state.name());
        data.put("phase", task.phase);
        data.put("done", task.done);
        data.put("total", task.total);
        data.put("filename", task.filename);
        data.put("error", task.error);
        return ApiResponse.ok(data);
    }

    /** 下载导出结果（必须等任务 DONE）。 */
    @GetMapping("/export/tasks/{taskId}/file")
    public ResponseEntity<StreamingResponseBody> downloadExportTask(@PathVariable String taskId) {
        Long userId = SecurityUtils.currentUserId();
        CanvasExportTaskService.Task task = exportTaskService.requireFile(taskId, userId);
        // 文件在流式响应开始前就得确认还在：否则响应头已经发出去（200），
        // 流里才抛异常，浏览器只会看到「下载到一半中断」，拿不到真实原因
        long size;
        try {
            size = java.nio.file.Files.size(task.file);
        } catch (java.io.IOException e) {
            throw new com.soartv.common.BizException(com.soartv.common.ErrorCode.NOT_FOUND,
                    "导出文件已被清理，请重新导出");
        }
        String encoded = URLEncoder.encode(task.filename, StandardCharsets.UTF_8).replace("+", "%20");
        StreamingResponseBody body = outputStream -> Files.copy(task.file, outputStream);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_TYPE, "application/zip")
                .header(HttpHeaders.CONTENT_LENGTH, String.valueOf(size))
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"canvas-export.zip\"; filename*=UTF-8''" + encoded)
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(body);
    }

    public record CanvasNameRequest(String name) {
    }
}
