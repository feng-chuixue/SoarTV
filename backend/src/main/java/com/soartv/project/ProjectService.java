package com.soartv.project;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.soartv.common.BizException;
import com.soartv.common.ErrorCode;
import com.soartv.cloud.client.CloudSyncService;
import com.soartv.common.BizException;
import com.soartv.common.ErrorCode;
import com.soartv.common.PageResult;
import com.soartv.project.entity.Canvas;
import com.soartv.project.entity.CanvasEdge;
import com.soartv.project.entity.CanvasNode;
import com.soartv.project.entity.Project;
import com.soartv.project.entity.ProjectMember;
import com.soartv.project.mapper.CanvasEdgeMapper;
import com.soartv.project.mapper.CanvasMapper;
import com.soartv.project.mapper.CanvasNodeMapper;
import com.soartv.project.mapper.ProjectMapper;
import com.soartv.project.mapper.ProjectMemberMapper;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class ProjectService {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(ProjectService.class);

    /** 角色从高到低，数值越大权限越大。 */
    public static final String ROLE_OWNER = "OWNER";
    public static final String ROLE_EDITOR = "EDITOR";
    public static final String ROLE_VIEWER = "VIEWER";

    private final ProjectMapper projectMapper;
    private final ProjectMemberMapper memberMapper;
    private final CanvasMapper canvasMapper;
    private final CanvasNodeMapper nodeMapper;
    private final CanvasEdgeMapper edgeMapper;
    private final ObjectMapper objectMapper;
    /** 保存画布时把节点里的本地素材地址纠正成资产表里的云端地址。 */
    private final com.soartv.asset.mapper.AssetMapper assetMapper;
    private final ApplicationEventPublisher eventPublisher;
    /** 删除墓碑：删掉的节点/连线留痕，云端对齐时不再补回来。 */
    private final CanvasTombstoneService tombstoneService;
    /** 云端同步器：保存路径要同步推送，缺省（未配置云端）时跳过。 */
    private final ObjectProvider<CloudSyncService> cloudSyncProvider;

    public ProjectService(ProjectMapper projectMapper, ProjectMemberMapper memberMapper, CanvasMapper canvasMapper,
                          com.soartv.asset.mapper.AssetMapper assetMapper,
                          CanvasNodeMapper nodeMapper, CanvasEdgeMapper edgeMapper, ObjectMapper objectMapper,
                          ApplicationEventPublisher eventPublisher, CanvasTombstoneService tombstoneService,
                          ObjectProvider<CloudSyncService> cloudSyncProvider) {
        this.projectMapper = projectMapper;
        this.memberMapper = memberMapper;
        this.canvasMapper = canvasMapper;
        this.nodeMapper = nodeMapper;
        this.edgeMapper = edgeMapper;
        this.assetMapper = assetMapper;
        this.objectMapper = objectMapper;
        this.eventPublisher = eventPublisher;
        this.tombstoneService = tombstoneService;
        this.cloudSyncProvider = cloudSyncProvider;
    }

    public static int roleRank(String role) {
        if (ROLE_OWNER.equals(role)) {
            return 3;
        }
        if (ROLE_EDITOR.equals(role)) {
            return 2;
        }
        if (ROLE_VIEWER.equals(role)) {
            return 1;
        }
        return 0;
    }

    public static boolean isValidRole(String role) {
        return roleRank(role) > 0;
    }

    // ---------- 项目 ----------

    /** 自己的项目 + 别人共享给我的项目，按更新时间倒序。 */
    public PageResult<ProjectDtos.ProjectView> list(Long userId, String keyword, String folder, long page, long size) {
        List<Long> joined = memberMapper.selectList(new LambdaQueryWrapper<ProjectMember>()
                        .eq(ProjectMember::getUserId, userId))
                .stream().map(ProjectMember::getProjectId).toList();

        LambdaQueryWrapper<Project> query = new LambdaQueryWrapper<>();
        query.and(w -> {
            w.eq(Project::getUserId, userId);
            if (!joined.isEmpty()) {
                w.or().in(Project::getId, joined);
            }
        });
        if (keyword != null && !keyword.isBlank()) {
            query.like(Project::getName, keyword.trim());
        }
        if (folder != null && !folder.isBlank()) {
            query.eq(Project::getFolder, folder.trim());
        }
        query.orderByDesc(Project::getUpdatedAt);
        Page<Project> result = projectMapper.selectPage(new Page<>(page, Math.min(size, 100)), query);

        List<Long> ids = result.getRecords().stream().map(Project::getId).toList();
        Map<Long, Long> counts = new HashMap<>();
        Map<Long, String> roles = new HashMap<>();
        if (!ids.isEmpty()) {
            List<Canvas> canvases = canvasMapper.selectList(
                    new LambdaQueryWrapper<Canvas>().in(Canvas::getProjectId, ids));
            counts = canvases.stream().collect(Collectors.groupingBy(Canvas::getProjectId, Collectors.counting()));
            memberMapper.selectList(new LambdaQueryWrapper<ProjectMember>()
                            .in(ProjectMember::getProjectId, ids)
                            .eq(ProjectMember::getUserId, userId))
                    .forEach(m -> roles.put(m.getProjectId(), m.getRole()));
        }
        Map<Long, Long> finalCounts = counts;
        Map<Long, String> finalRoles = roles;
        return PageResult.of(result, p -> new ProjectDtos.ProjectView(p.getId(), p.getName(), p.getDescription(),
                p.getCoverUrl(), p.getFolder(), p.getStatus(), finalCounts.getOrDefault(p.getId(), 0L),
                roleOfMember(p, userId, finalRoles), p.getCreatedAt(), p.getUpdatedAt(), p.getCloudProjectId(), p.getLastCanvasId()));
    }

    /** 记录这个项目最后打开的画布（存在后端，App 重启/换端口也不会丢）。 */
    public void setLastCanvas(Long userId, Long projectId, Long canvasId) {
        requireProject(userId, projectId, ROLE_VIEWER);
        if (canvasId == null) {
            return;
        }
        Canvas canvas = canvasMapper.selectById(canvasId);
        if (canvas == null || !projectId.equals(canvas.getProjectId())) {
            return;
        }
        Project project = projectMapper.selectById(projectId);
        if (project == null) {
            return;
        }
        project.setLastCanvasId(canvasId);
        projectMapper.updateById(project);
    }

    public ProjectDtos.ProjectView create(Long userId, ProjectDtos.CreateProjectRequest req) {
        Project project = new Project();
        project.setUserId(userId);
        project.setName(req.name().trim());
        project.setDescription(req.description());
        project.setFolder(req.folder() == null || req.folder().isBlank() ? "默认" : req.folder().trim());
        project.setStatus("ACTIVE");
        projectMapper.insert(project);

        ProjectMember member = new ProjectMember();
        member.setProjectId(project.getId());
        member.setUserId(userId);
        member.setRole(ROLE_OWNER);
        memberMapper.insert(member);

        Canvas canvas = new Canvas();
        canvas.setProjectId(project.getId());
        canvas.setName("画布 1");
        canvas.setSort(0);
        canvas.setViewport("{\"x\":0,\"y\":0,\"zoom\":1}");
        canvas.setVersion(1);
        canvasMapper.insert(canvas);

        return new ProjectDtos.ProjectView(project.getId(), project.getName(), project.getDescription(),
                project.getCoverUrl(), project.getFolder(), project.getStatus(), 1, ROLE_OWNER,
                project.getCreatedAt(), project.getUpdatedAt(), project.getCloudProjectId(), project.getLastCanvasId());
    }

    public ProjectDtos.ProjectView update(Long userId, Long projectId, ProjectDtos.UpdateProjectRequest req) {
        Project project = requireProject(userId, projectId, ROLE_EDITOR);
        if (req.name() != null && !req.name().isBlank()) {
            project.setName(req.name().trim());
        }
        if (req.description() != null) {
            project.setDescription(req.description());
        }
        if (req.folder() != null && !req.folder().isBlank()) {
            project.setFolder(req.folder().trim());
        }
        if (req.coverUrl() != null) {
            project.setCoverUrl(req.coverUrl());
        }
        if (req.status() != null && Set.of("ACTIVE", "ARCHIVED").contains(req.status())) {
            if (roleRank(roleOf(userId, project)) < roleRank(ROLE_OWNER)) {
                throw new BizException(ErrorCode.FORBIDDEN, "只有项目所有者可以归档/恢复项目");
            }
            project.setStatus(req.status());
        }
        projectMapper.updateById(project);
        long canvasCount = canvasMapper.selectCount(new LambdaQueryWrapper<Canvas>()
                .eq(Canvas::getProjectId, projectId));
        return new ProjectDtos.ProjectView(project.getId(), project.getName(), project.getDescription(),
                project.getCoverUrl(), project.getFolder(), project.getStatus(), canvasCount,
                roleOf(userId, project), project.getCreatedAt(), project.getUpdatedAt(), project.getCloudProjectId(),
                project.getLastCanvasId());
    }

    @Transactional
    public void delete(Long userId, Long projectId) {
        requireProject(userId, projectId, ROLE_OWNER);
        List<Canvas> canvases = canvasMapper.selectList(new LambdaQueryWrapper<Canvas>()
                .eq(Canvas::getProjectId, projectId));
        for (Canvas canvas : canvases) {
            nodeMapper.delete(new LambdaQueryWrapper<CanvasNode>().eq(CanvasNode::getCanvasId, canvas.getId()));
            edgeMapper.delete(new LambdaQueryWrapper<CanvasEdge>().eq(CanvasEdge::getCanvasId, canvas.getId()));
            canvasMapper.deleteById(canvas.getId());
        }
        memberMapper.delete(new LambdaQueryWrapper<ProjectMember>().eq(ProjectMember::getProjectId, projectId));
        projectMapper.deleteById(projectId);
    }

    public Project requireProject(Long userId, Long projectId) {
        return requireProject(userId, projectId, ROLE_VIEWER);
    }

    /** 至少要达到 minRole 才放行：viewer 只看、editor 改画布、owner 管成员与删除。 */
    public Project requireProject(Long userId, Long projectId, String minRole) {
        Project project = projectMapper.selectById(projectId);
        if (project == null) {
            throw BizException.notFound("项目");
        }
        String role = roleOf(userId, project);
        if (roleRank(role) <= 0) {
            throw new BizException(ErrorCode.FORBIDDEN, "无权访问该项目");
        }
        if (roleRank(role) < roleRank(minRole)) {
            throw new BizException(ErrorCode.FORBIDDEN, "当前角色无权执行该操作");
        }
        return project;
    }

    public String roleOf(Long userId, Project project) {
        if (project.getUserId() != null && project.getUserId().equals(userId)) {
            return ROLE_OWNER;
        }
        ProjectMember member = memberMapper.selectOne(new LambdaQueryWrapper<ProjectMember>()
                .eq(ProjectMember::getProjectId, project.getId())
                .eq(ProjectMember::getUserId, userId)
                .last("limit 1"));
        return member == null ? null : member.getRole();
    }

    private String roleOfMember(Project project, Long userId, Map<Long, String> roles) {
        if (project.getUserId() != null && project.getUserId().equals(userId)) {
            return ROLE_OWNER;
        }
        return roles.getOrDefault(project.getId(), ROLE_VIEWER);
    }

    // ---------- 画板 ----------

    public List<ProjectDtos.CanvasView> listCanvases(Long userId, Long projectId) {
        requireProject(userId, projectId, ROLE_VIEWER);
        return canvasMapper.selectList(new LambdaQueryWrapper<Canvas>()
                        .eq(Canvas::getProjectId, projectId).orderByAsc(Canvas::getSort))
                .stream().map(this::toCanvasView).toList();
    }

    public ProjectDtos.CanvasView createCanvas(Long userId, Long projectId, String name) {
        requireProject(userId, projectId, ROLE_EDITOR);
        long count = canvasMapper.selectCount(new LambdaQueryWrapper<Canvas>().eq(Canvas::getProjectId, projectId));
        Canvas canvas = new Canvas();
        canvas.setProjectId(projectId);
        canvas.setName(name == null || name.isBlank() ? "画布 " + (count + 1) : name.trim());
        canvas.setSort((int) count);
        canvas.setViewport("{\"x\":0,\"y\":0,\"zoom\":1}");
        canvas.setVersion(1);
        canvasMapper.insert(canvas);
        return toCanvasView(canvas);
    }

    /** 画布重命名（顶栏画布名与画布列表共用）。 */
    public ProjectDtos.CanvasView renameCanvas(Long userId, Long canvasId, String name) {
        Canvas canvas = requireCanvas(userId, canvasId, ROLE_EDITOR);
        if (name == null || name.isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "画布名称不能为空");
        }
        canvas.setName(name.trim());
        canvasMapper.updateById(canvas);
        return toCanvasView(canvas);
    }

    public ProjectDtos.CanvasDetail getCanvas(Long userId, Long canvasId) {
        Canvas canvas = canvasMapper.selectById(canvasId);
        if (canvas == null) {
            throw BizException.notFound("画布");
        }
        Project project = requireProject(userId, canvas.getProjectId(), ROLE_VIEWER);
        String role = roleOf(userId, project);
        List<ProjectDtos.NodeView> nodes = nodeMapper.selectList(new LambdaQueryWrapper<CanvasNode>()
                        .eq(CanvasNode::getCanvasId, canvasId).orderByAsc(CanvasNode::getZIndex))
                .stream().map(n -> new ProjectDtos.NodeView(n.getNodeKey(), n.getType(), n.getTitle(),
                        n.getX() == null ? 0 : n.getX(), n.getY() == null ? 0 : n.getY(), n.getWidth(), n.getHeight(),
                        n.getZIndex() == null ? 0 : n.getZIndex(), n.getStatus(), readJson(n.getData())))
                .toList();
        List<ProjectDtos.EdgeView> edges = edgeMapper.selectList(new LambdaQueryWrapper<CanvasEdge>()
                        .eq(CanvasEdge::getCanvasId, canvasId))
                .stream().map(e -> new ProjectDtos.EdgeView(e.getEdgeKey(), e.getSourceKey(), e.getTargetKey(),
                        e.getSourceHandle(), e.getTargetHandle(), e.getLabel(), readJson(e.getData())))
                .toList();
        return new ProjectDtos.CanvasDetail(toCanvasView(canvas), nodes, edges, role);
    }

    /**
     * 同一个素材（assetId 相同）已经在服务端存了云端地址时，拒绝被本地路径覆盖。
     *
     * <p>各端协同保存都是整图覆盖，而别的机器手里仍是 /files/ 本机路径；
     * 不拦一下，谁后保存谁把云端地址冲掉，对端就一直是空图。
     * 只有 assetId 相同才拦——换了素材就该用新地址。
     */
    private Object keepCloudAssetUrl(String existingJson, Object incoming) {
        if (!(incoming instanceof Map<?, ?> data) || existingJson == null || existingJson.isBlank()) {
            return incoming;
        }
        Object incomingUrl = data.get("url");
        Object incomingAsset = data.get("assetId");
        if (!(incomingUrl instanceof String url) || !(url.startsWith("/files/") || url.startsWith("/uploads/"))
                || !(incomingAsset instanceof Number assetId)) {
            return incoming;
        }
        try {
            JsonNode old = objectMapper.readTree(existingJson);
            if (!old.isObject()) {
                return incoming;
            }
            JsonNode oldUrl = old.get("url");
            JsonNode oldAsset = old.get("assetId");
            if (oldUrl == null || !oldUrl.isTextual()
                    || !(oldUrl.asText().startsWith("http://") || oldUrl.asText().startsWith("https://"))) {
                return incoming;
            }
            if (oldAsset == null || !oldAsset.canConvertToLong() || oldAsset.asLong() != assetId.longValue()) {
                return incoming;
            }
            Map<String, Object> patched = new LinkedHashMap<>();
            data.forEach((key, value) -> patched.put(String.valueOf(key), value));
            patched.put("url", oldUrl.asText());
            log.debug("拒绝用本地路径覆盖云端地址 node assetId={}", assetId);
            return patched;
        } catch (Exception e) {
            return incoming;
        }
    }

    /**
     * 节点里写的是 /files/ 本地地址、资产表里却已经是云端地址时，以资产表为准。
     *
     * <p>上传是「先本地返回、后台上云」，如果上云比节点入库还快，
     * 回写时节点还不存在，节点就会一直停在本地路径 —— 协作者打不开。
     * 这里在每次保存时按 assetId 对齐一次，把这个窗口补上。
     */
    private List<ProjectDtos.NodeView> resolveCloudAssetUrls(List<ProjectDtos.NodeView> nodes) {
        Map<Long, String> cloudUrls = new LinkedHashMap<>();
        for (ProjectDtos.NodeView node : nodes) {
            if (!(node.data() instanceof Map<?, ?> data)) {
                continue;
            }
            Object assetId = data.get("assetId");
            if (assetId instanceof Number number) {
                cloudUrls.putIfAbsent(number.longValue(), null);
            }
        }
        if (cloudUrls.isEmpty()) {
            return nodes;
        }
        List<com.soartv.asset.entity.Asset> assets = assetMapper.selectBatchIds(cloudUrls.keySet());
        for (com.soartv.asset.entity.Asset asset : assets) {
            String url = asset.getUrl();
            if (url != null && (url.startsWith("http://") || url.startsWith("https://"))) {
                cloudUrls.put(asset.getId(), url);
            }
        }
        List<ProjectDtos.NodeView> out = new ArrayList<>(nodes.size());
        for (ProjectDtos.NodeView node : nodes) {
            if (!(node.data() instanceof Map<?, ?> data)) {
                out.add(node);
                continue;
            }
            Object url = data.get("url");
            Object assetId = data.get("assetId");
            if (!(url instanceof String local) || !(assetId instanceof Number id)) {
                out.add(node);
                continue;
            }
            String cloud = cloudUrls.get(id.longValue());
            if (cloud == null || !(local.startsWith("/files/") || local.startsWith("/uploads/"))) {
                out.add(node);
                continue;
            }
            Map<String, Object> patched = new LinkedHashMap<>();
            data.forEach((key, value) -> patched.put(String.valueOf(key), value));
            patched.put("url", cloud);
            out.add(new ProjectDtos.NodeView(node.key(), node.type(), node.title(), node.x(), node.y(),
                    node.width(), node.height(), node.zIndex(), node.status(), patched));
        }
        return out;
    }

    /**
     * 项目下所有画布的图片/视频/音频节点，供提示词条 @ 引用。
     * 只读画布节点，不查素材库——@ 引用的是画布里的素材。
     */
    public List<Map<String, Object>> listProjectMedia(Long userId, Long projectId) {
        requireProject(userId, projectId, ROLE_VIEWER);
        List<Canvas> canvases = canvasMapper.selectList(
                new LambdaQueryWrapper<Canvas>().eq(Canvas::getProjectId, projectId));
        if (canvases.isEmpty()) {
            return List.of();
        }
        Map<Long, Canvas> byId = new LinkedHashMap<>();
        for (Canvas canvas : canvases) {
            byId.put(canvas.getId(), canvas);
        }
        List<com.soartv.project.entity.CanvasNode> nodes = nodeMapper.selectList(
                new LambdaQueryWrapper<com.soartv.project.entity.CanvasNode>()
                        .in(com.soartv.project.entity.CanvasNode::getCanvasId, byId.keySet())
                        .in(com.soartv.project.entity.CanvasNode::getType, List.of("IMAGE", "VIDEO", "AUDIO")));
        List<Map<String, Object>> out = new ArrayList<>();
        for (com.soartv.project.entity.CanvasNode node : nodes) {
            try {
                JsonNode data = objectMapper.readTree(node.getData() == null ? "{}" : node.getData());
                String url = data.path("url").asText("");
                if (url.isBlank()) {
                    continue;
                }
                Canvas canvas = byId.get(node.getCanvasId());
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", node.getNodeKey());
                item.put("canvasId", node.getCanvasId());
                item.put("canvasName", canvas == null ? "" : canvas.getName());
                item.put("type", node.getType());
                item.put("url", url);
                item.put("title", data.path("title").asText(node.getTitle() == null ? "" : node.getTitle()));
                out.add(item);
            } catch (Exception ignored) {
                // 单条数据坏了不影响整张清单
            }
        }
        return out;
    }

    /** 只更新视口位置：不产生版本、不推云端快照（滑动/缩放不该被当成内容变更）。 */
    public void updateViewport(Long userId, Long canvasId, String viewport) {
        requireCanvas(userId, canvasId, ROLE_EDITOR);
        // 只写 viewport 一列：整行 updateById 会把并发保存刚写进去的 version/cloud_* 盖回旧值，
        // 而且写整行更容易和保存事务撞锁。
        canvasMapper.update(null, com.baomidou.mybatisplus.core.toolkit.Wrappers.<Canvas>lambdaUpdate()
                .eq(Canvas::getId, canvasId)
                .set(Canvas::getViewport, viewport == null || viewport.isBlank() ? null : viewport));
    }

    @Transactional
    public int saveGraph(Long userId, Long canvasId, ProjectDtos.SaveGraphRequest req) {
        return saveGraph(userId, canvasId, req, true);
    }

    /**
     * @param pushCloud 是否把这次保存同步推到云端。
     *                  普通保存是 true；「从云端拉取/恢复覆盖本地」是 false——
     *                  拉取本身不该再触发推云（否则会拿旧 base 撞上云端最新版本，误报冲突）。
     *
     * <p>事务必须开在这一层：推送失败要连同节点/连线/版本号/墓碑一起回滚，
     * 保证本地不会出现「已落库、云端没有」的半张图（见 AGENTS.md 第 3 条）。
     * 三参重载也标了注解：外部从 Controller 进来时由它开启事务，内部自调用沿用它。
     */
    @Transactional
    public int saveGraph(Long userId, Long canvasId, ProjectDtos.SaveGraphRequest req, boolean pushCloud) {
        Canvas canvas = requireCanvas(userId, canvasId, ROLE_EDITOR);
        String viewport = req.viewport() == null || req.viewport().isBlank() ? null : req.viewport();

        int nextVersion;
        if (req.baseVersion() == null) {
            if (viewport != null) {
                canvasMapper.bumpVersionUncheckedWithViewport(canvasId, viewport);
            } else {
                canvasMapper.bumpVersionUnchecked(canvasId);
            }
            Integer current = canvasMapper.selectVersion(canvasId);
            nextVersion = current == null ? 1 : current;
        } else {
            int rows = viewport != null
                    ? canvasMapper.bumpVersionWithViewport(canvasId, req.baseVersion(), viewport)
                    : canvasMapper.bumpVersion(canvasId, req.baseVersion());
            if (rows == 0) {
                throw new BizException(ErrorCode.CANVAS_VERSION_CONFLICT);
            }
            nextVersion = req.baseVersion() + 1;
        }
        canvas.setVersion(nextVersion);

        List<ProjectDtos.NodeView> nodes = resolveCloudAssetUrls(req.nodes() == null ? List.of() : req.nodes());
        List<ProjectDtos.EdgeView> edges = req.edges() == null ? List.of() : req.edges();

        Map<String, CanvasNode> existing = nodeMapper.selectList(new LambdaQueryWrapper<CanvasNode>()
                        .eq(CanvasNode::getCanvasId, canvasId))
                .stream().collect(Collectors.toMap(CanvasNode::getNodeKey, Function.identity(), (a, b) -> a));
        Set<String> incoming = new HashSet<>();
        List<CanvasNode> touches = new ArrayList<>();

        for (ProjectDtos.NodeView node : nodes) {
            incoming.add(node.key());
            CanvasNode entity = existing.get(node.key());
            boolean insert = entity == null;
            if (insert) {
                entity = new CanvasNode();
                entity.setCanvasId(canvasId);
                entity.setNodeKey(node.key());
                entity.setStatus("IDLE");
            }
            entity.setType(node.type());
            entity.setTitle(node.title());
            entity.setX(node.x());
            entity.setY(node.y());
            entity.setWidth(node.width());
            entity.setHeight(node.height());
            entity.setZIndex(node.zIndex());
            if (node.status() != null) {
                entity.setStatus(node.status());
            }
            // 以云存储地址为准：别的机器保存时还拿着本机 /files/ 路径，
            // 不能让它把已经上云的地址覆盖回本地（否则对端永远是空图）。
            entity.setData(writeJson(keepCloudAssetUrl(entity.getData(), node.data())));
            if (insert) {
                nodeMapper.insert(entity);
            } else {
                nodeMapper.updateById(entity);
            }
            touches.add(entity);
        }
        List<String> removedNodeKeys = existing.values().stream()
                .filter(n -> !incoming.contains(n.getNodeKey()))
                .map(CanvasNode::getNodeKey)
                .toList();
        existing.values().stream().filter(n -> !incoming.contains(n.getNodeKey()))
                .forEach(n -> nodeMapper.hardDelete(n.getId()));
        // 删除留痕：云端快照里可能还留着这些节点，不加墓碑就会被「云端对齐」补回来
        if (!removedNodeKeys.isEmpty()) {
            tombstoneService.recordDeleted(canvasId, CanvasTombstoneService.KIND_NODE, removedNodeKeys);
        }
        // 节点还在（撤销删除、重新粘贴）就把墓碑清掉，对齐时可以正常补
        tombstoneService.clearDeleted(canvasId, CanvasTombstoneService.KIND_NODE, incoming);

        Map<String, CanvasEdge> existingEdges = edgeMapper.selectList(new LambdaQueryWrapper<CanvasEdge>()
                        .eq(CanvasEdge::getCanvasId, canvasId))
                .stream().collect(Collectors.toMap(CanvasEdge::getEdgeKey, Function.identity(), (a, b) -> a));
        Set<String> incomingEdges = new HashSet<>();
        for (ProjectDtos.EdgeView edge : edges) {
            incomingEdges.add(edge.key());
            CanvasEdge entity = existingEdges.get(edge.key());
            boolean insert = entity == null;
            if (insert) {
                entity = new CanvasEdge();
                entity.setCanvasId(canvasId);
                entity.setEdgeKey(edge.key());
            }
            entity.setSourceKey(edge.source());
            entity.setTargetKey(edge.target());
            entity.setSourceHandle(edge.sourceHandle());
            entity.setTargetHandle(edge.targetHandle());
            entity.setLabel(edge.label());
            entity.setData(writeJson(edge.data()));
            if (insert) {
                edgeMapper.insert(entity);
            } else {
                edgeMapper.updateById(entity);
            }
        }
        List<String> removedEdgeKeys = existingEdges.values().stream()
                .filter(e -> !incomingEdges.contains(e.getEdgeKey()))
                .map(CanvasEdge::getEdgeKey)
                .toList();
        existingEdges.values().stream().filter(e -> !incomingEdges.contains(e.getEdgeKey()))
                .forEach(e -> edgeMapper.hardDelete(e.getId()));
        if (!removedEdgeKeys.isEmpty()) {
            tombstoneService.recordDeleted(canvasId, CanvasTombstoneService.KIND_EDGE, removedEdgeKeys);
        }
        tombstoneService.clearDeleted(canvasId, CanvasTombstoneService.KIND_EDGE, incomingEdges);

        // 云端权威：先把本次保存同步推送到云端，成功才允许事务提交；失败抛异常回滚本地。
        // 拉取/恢复（pushCloud=false）只写本地，绝不能反向推云：否则会把刚拉下来的内容
        // 再当成一次新版本推上去，云端版本号被无意义抬高、历史版本被挤掉。
        CloudSyncService sync = cloudSyncProvider.getIfAvailable();
        if (pushCloud && sync != null) {
            // 只推「内容真的变了」的保存：只改视口/状态这类无内容变化的保存不再白增云端版本
            sync.pushNowSyncIfChanged(canvasId);
        }
        // 推云前的云端分叉融合会在同一个事务里再写一次库（并 bump 一次版本）。
        // 如果这里仍返回第一次 bump 的 nextVersion，前端的版本基准就比库落后 1，
        // 下一次保存必然 CAS 不匹配 —— 单人也照样弹「画布已被其他成员修改」。
        // 因此以库里当前版本为准返回（融合没发生时它就等于 nextVersion）。
        Integer currentVersion = canvasMapper.selectVersion(canvasId);
        int finalVersion = currentVersion == null || currentVersion <= 0 ? nextVersion : currentVersion;
        // 同步推送已覆盖本次保存；这里的事件仍保留，用于本地未绑定云端时的一致性通知。
        eventPublisher.publishEvent(new com.soartv.cloud.client.CanvasSavedEvent(canvasId, userId, finalVersion));
        return finalVersion;
    }

    public Canvas requireCanvas(Long userId, Long canvasId) {
        return requireCanvas(userId, canvasId, ROLE_VIEWER);
    }

    public Canvas requireCanvas(Long userId, Long canvasId, String minRole) {
        Canvas canvas = canvasMapper.selectById(canvasId);
        if (canvas == null) {
            throw BizException.notFound("画布");
        }
        requireProject(userId, canvas.getProjectId(), minRole);
        return canvas;
    }

    /** 画布 → 项目 → 当前用户角色，一次问清楚，协同握手时用。 */
    public String roleForCanvas(Long userId, Long canvasId) {
        Canvas canvas = requireCanvas(userId, canvasId, ROLE_VIEWER);
        Project project = projectMapper.selectById(canvas.getProjectId());
        if (project == null) {
            throw BizException.notFound("项目");
        }
        return roleOf(userId, project);
    }

    private ProjectDtos.CanvasView toCanvasView(Canvas canvas) {
        return new ProjectDtos.CanvasView(canvas.getId(), canvas.getProjectId(), canvas.getName(),
                canvas.getViewport(), canvas.getSort(), canvas.getVersion() == null ? 1 : canvas.getVersion(),
                canvas.getCloudCanvasId());
    }

    private Object readJson(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(json, Object.class);
        } catch (JsonProcessingException e) {
            return null;
        }
    }

    private String writeJson(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw BizException.badRequest("节点数据格式不合法");
        }
    }
}
