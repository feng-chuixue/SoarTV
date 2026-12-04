package com.soartv.cloud.client;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.soartv.common.ApiResponse;
import com.soartv.common.BizException;
import com.soartv.common.ErrorCode;
import com.soartv.asset.AssetService;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.soartv.asset.FileStorageService;
import com.soartv.project.CanvasTombstoneService;
import com.soartv.project.ProjectDtos;
import com.soartv.project.ProjectService;
import com.soartv.project.entity.Canvas;
import com.soartv.project.entity.Project;
import com.soartv.project.entity.ProjectMember;
import com.soartv.project.mapper.CanvasMapper;
import com.soartv.project.mapper.ProjectMapper;
import com.soartv.project.mapper.ProjectMemberMapper;
import com.soartv.security.SecurityUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Conditional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 桌面端的项目 ↔ 云端绑定接口。
 *
 * <p>绑定就是建立两条映射：project.cloud_project_id（按云端项目 id 或自动创建）与
 * canvas.cloud_canvas_id（按画布【名称】对齐——两台机器各自有同名画布，映射到云端同一张，
 * 桥接才有意义）。绑定完成立即推一版初始快照并拉起实时桥接。
 *
 * <p>前提：设置里已配置 app.cloud-sync.*（云端地址 + 账号）；云端账号必须是该项目的
 * 所有者或成员，否则云端接口会 403，这里原样把错误抛给前端。
 */
@RestController
@RequestMapping("/api/cloud")
@Conditional(CloudSyncAvailable.class)
public class CloudBindController {

    private static final Logger log = LoggerFactory.getLogger(CloudBindController.class);

    /** 云端对齐时合并最近几版快照：latest 只代表最后写入，可能是缺节点的机器推的。 */
    private static final int SNAPSHOT_MERGE_VERSIONS = 6;

    /** 一次对齐最多补下载多少个云端素材（大画布分批，下次对齐继续）。 */
    private static final int ASSET_WARMUP_LIMIT = 20;

    /** 补下载走后台线程：大视频同步拉会把对齐接口卡住。 */
    private static final java.util.concurrent.ExecutorService ASSET_WARMUP_POOL =
            java.util.concurrent.Executors.newFixedThreadPool(2, r -> {
                Thread thread = new Thread(r, "cloud-asset-warmup");
                thread.setDaemon(true);
                return thread;
            });

    private final ProjectMapper projectMapper;
    private final CanvasMapper canvasMapper;
    private final CloudSyncClient client;
    private final CloudSyncService syncService;
    private final CloudBridgeService bridgeService;
    private final CloudSyncSettings settings;
    private final ObjectMapper objectMapper;
    private final ProjectService projectService;
    private final ProjectMemberMapper memberMapper;
    private final AssetService assetService;
    /** 删除墓碑：对齐补节点时跳过用户删掉的东西。 */
    private final CanvasTombstoneService tombstoneService;
    /** 判断本地 /files 地址在本机是否真的有文件（没有就是对方机器路径，必须用云端地址）。 */
    private final FileStorageService storageService;

    public CloudBindController(ProjectMapper projectMapper, CanvasMapper canvasMapper,
                               CloudSyncClient client, CloudSyncService syncService,
                               CloudBridgeService bridgeService, CloudSyncSettings settings,
                               ObjectMapper objectMapper, ProjectService projectService,
                               ProjectMemberMapper memberMapper, AssetService assetService,
                               CanvasTombstoneService tombstoneService, FileStorageService storageService) {
        this.projectMapper = projectMapper;
        this.canvasMapper = canvasMapper;
        this.client = client;
        this.syncService = syncService;
        this.bridgeService = bridgeService;
        this.settings = settings;
        this.objectMapper = objectMapper;
        this.projectService = projectService;
        this.memberMapper = memberMapper;
        this.assetService = assetService;
        this.tombstoneService = tombstoneService;
        this.storageService = storageService;
    }

    public record BindRequest(Long projectId, Long cloudProjectId) {
    }

    public record UnbindRequest(Long projectId) {
    }

    public record CloudConfigRequest(String url, String username, String password) {
    }

    /** 默认云端地址：用户已部署的官方云端，前端可不传 url。 */
    private static final String DEFAULT_CLOUD_URL = "https://soarapi.nmhmt.com";

    /**
     * 为云端账号派生一个稳定的密码：同一账号在任意机器上都得到同一密码，
     * 使得本机重启后仍能登录自己之前静默注册的云端账号。仅用于云端静默建号，不是高安全场景。
     */
    private static String derivedPassword(String username) {
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(("soartv-cloud::" + username).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 8; i++) {
                sb.append(String.format("%02x", digest[i] & 0xff));
            }
            return "St@" + sb + "9x"; // 19 位，含大小写/数字/符号，满足云端 8-64 位要求
        } catch (Exception ex) {
            // SHA-256 必然可用；兜底用用户名拼固定串，保证长度合规
            return "St@" + Math.abs(username.hashCode()) + "soartv9x";
        }
    }

    /** 云端连接配置（设置页 → 共享 → 云端连接）。密码不回传。 */
    @GetMapping("/config")
    public ApiResponse<Map<String, Object>> config() {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("configured", settings.configured());
        view.put("url", nullToEmpty(settings.url()));
        view.put("username", nullToEmpty(settings.username()));
        return ApiResponse.ok(view);
    }

    /**
     * 保存云端连接配置并立即试登录。失败抛 400 把原因带回前端（配置已保存，
     * 用户改对地址/密码再保存一次即可，不用回滚）。
     */
    @PostMapping("/config")
    public ApiResponse<Map<String, Object>> saveConfig(@RequestBody CloudConfigRequest req) {
        if (req.url() == null || req.url().isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "云端地址不能为空");
        }
        if (req.username() == null || req.username().isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "云端账号不能为空");
        }
        try {
            settings.update(req.url(), req.username(), req.password());
            client.testLogin();
        } catch (Exception ex) {
            throw new BizException(ErrorCode.BAD_REQUEST, "云端连接失败：" + ex.getMessage());
        }
        // 配置变了：桥接已被清空，重新按绑定关系拉起
        resumeBridgesOnBoot();
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("configured", settings.configured());
        view.put("url", nullToEmpty(settings.url()));
        view.put("username", nullToEmpty(settings.username()));
        return ApiResponse.ok(view);
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    /**
     * 确保本机有一个可用的云端账号（各机器各自独立，不共用）。
     *
     * <p>账号规则：若本机已配置云端账号则直接复用；否则静默生成一个唯一账号
     * {@code stv_<本地用户名>_<随机码>}（随机码持久存在本机 cloud-sync.json），密码由账号派生。
     * 这样即使两台机器的本地用户名相同也不会撞号——不同账号靠「邀请码」加入同一个云端项目协同。
     * 用户全程不用注册、不用填账号密码。
     */
    private String ensureCloudAccount(String url) {
        String localUsername = SecurityUtils.currentUser().username();
        if (localUsername == null || localUsername.isBlank()) {
            localUsername = "user";
        }
        // 已配置账号：切到目标 url 后直接验证；能用就复用
        if (settings.username() != null && !settings.username().isBlank() && settings.password() != null) {
            if (url.equals(settings.url())) {
                if (client.canLogin()) {
                    return settings.username();
                }
            }
        }
        // 未配置或账号失效：生成新的独立账号
        String suffix = java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        String account = "stv_" + localUsername + "_" + suffix;
        String password = derivedPassword(account);
        try {
            settings.update(url, account, password);
        } catch (Exception ex) {
            throw new BizException(ErrorCode.BAD_REQUEST, "保存云端连接失败：" + ex.getMessage());
        }
        if (!client.canLogin()) {
            try {
                client.register(account, password, localUsername);
            } catch (Exception regEx) {
                throw new BizException(ErrorCode.BAD_REQUEST, "云端账号注册失败：" + regEx.getMessage());
            }
            if (!client.canLogin()) {
                throw new BizException(ErrorCode.BAD_REQUEST, "云端账号注册成功但登录失败，请稍后重试");
            }
        }
        return account;
    }

    public record StartInviteRequest(Long projectId, String url) {
    }

    public record JoinInviteRequest(String code, Long projectId, String url) {
    }

    /**
     * 创建协作：确保本机云端账号 → 把当前项目同步到云端（建自己的云端项目）→ 生成邀请码。
     * 邀请码锁定这个云端项目；把码发给别人，别人用各自的云端账号凭码即可加入。
     */
    @PostMapping("/start-invite")
    public ApiResponse<Map<String, Object>> startInvite(@RequestBody StartInviteRequest req) {
        String url = (req.url() == null || req.url().isBlank()) ? DEFAULT_CLOUD_URL : req.url().trim();
        String account = ensureCloudAccount(url);
        if (req.projectId() == null) {
            throw BizException.badRequest("请先打开一个项目再创建协作");
        }
        Project localProject = projectMapper.selectById(req.projectId());
        if (localProject == null) {
            throw BizException.notFound("项目");
        }
        // 已绑定过云端项目：复用它出码（重进协作面板不用重复建项目）
        Long cloudProjectId = localProject.getCloudProjectId();
        if (cloudProjectId == null || cloudProjectId <= 0) {
            Map<String, Object> bound = bind(new BindRequest(req.projectId(), null)).data();
            cloudProjectId = ((Number) bound.get("cloudProjectId")).longValue();
        } else {
            // 项目已绑定：确保桥接仍在（重启等场景）
            resumeBridgesOnBoot();
        }
        // 生成邀请码（已有则复用）
        String code = null;
        try {
            JsonNode inv = client.createInvite(cloudProjectId, "EDITOR", false);
            if (inv != null && inv.hasNonNull("code")) {
                code = inv.path("code").asText();
            }
        } catch (Exception ex) {
            throw new BizException(ErrorCode.BAD_REQUEST, "生成邀请码失败：" + ex.getMessage());
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("code", code);
        out.put("cloudProjectId", cloudProjectId);
        out.put("cloudUsername", account);
        out.put("projectId", req.projectId());
        return ApiResponse.ok(out);
    }

    /**
     * 加入协作：确保本机云端账号 → 凭邀请码加入对方的云端项目 → 把本地当前项目绑定到该项目，
     * 之后同名画布自动桥接、改动自动同步。
     */
    @PostMapping("/join-invite")
    public ApiResponse<Map<String, Object>> joinInvite(@RequestBody JoinInviteRequest req) {
        if (req.code() == null || req.code().isBlank()) {
            throw BizException.badRequest("邀请码不能为空");
        }
        long userId = SecurityUtils.currentUserId();
        String url = (req.url() == null || req.url().isBlank()) ? DEFAULT_CLOUD_URL : req.url().trim();
        String account = ensureCloudAccount(url);

        // 先凭码加入云端项目，拿到对方的项目 id / 名称 / 角色
        long cloudProjectId;
        String remoteName;
        String role;
        try {
            JsonNode joined = client.joinInvite(req.code().trim());
            if (joined == null || !joined.hasNonNull("projectId")) {
                throw new IllegalStateException("云端未返回项目信息");
            }
            cloudProjectId = joined.path("projectId").asLong();
            remoteName = joined.path("projectName").asText("云端项目");
            role = joined.path("role").asText("EDITOR");
            // 邀请码只提交申请：不建承接项目、不拉数据，等创建者批准后由前端再走一次完整加入
            if ("PENDING".equalsIgnoreCase(joined.path("status").asText("JOINED"))) {
                Map<String, Object> waiting = new LinkedHashMap<>();
                waiting.put("configured", true);
                waiting.put("status", "PENDING");
                waiting.put("cloudProjectId", cloudProjectId);
                waiting.put("cloudProjectName", remoteName);
                waiting.put("role", role);
                waiting.put("cloudUsername", account);
                return ApiResponse.ok(waiting);
            }
        } catch (Exception ex) {
            throw new BizException(ErrorCode.BAD_REQUEST, "加入失败：" + ex.getMessage());
        }

        // 本地承接项目：显式传了 projectId 就用它；否则按「云端项目 id + 云端项目名」找已有承接项目，
        // 找不到才新建（同一邀请码重复加入不会产生多份副本）。
        // 名字也要对上：旧版「加入协作 = 把云端画布塞进当前本地画布」留下的项目名是本地的，
        // 复用它的话，加入方永远看不到一个独立的协同项目。
        Project localProject;
        boolean autoCreated = false;
        if (req.projectId() != null) {
            localProject = projectMapper.selectById(req.projectId());
            if (localProject == null) {
                throw BizException.notFound("项目");
            }
        } else {
            // 去重条件放在 SQL 里：同名 + 同一云端项目才算承接项目。
            // 只在查出来之后再判名字会踩到 limit 1 随机命中旧项目的坑，连续加入会各建一个。
            LambdaQueryWrapper<Project> reuseQuery = new LambdaQueryWrapper<Project>()
                    .eq(Project::getUserId, userId)
                    .eq(Project::getCloudProjectId, cloudProjectId)
                    .eq(Project::getDeleted, 0);
            if (remoteName != null && !remoteName.isBlank()) {
                reuseQuery.eq(Project::getName, remoteName);
            }
            localProject = projectMapper.selectOne(reuseQuery.last("limit 1"));
            if (localProject == null) {
                Project created = new Project();
                created.setUserId(userId);
                created.setName(remoteName == null || remoteName.isBlank() ? "协作项目" : remoteName);
                created.setDescription("通过邀请码加入的协作项目");
                created.setFolder("默认");
                created.setStatus("ACTIVE");
                created.setDeleted(0);
                created.setCloudProjectId(cloudProjectId);
                projectMapper.insert(created);
                localProject = created;
                autoCreated = true;
                log.info("加入协作：本地新建承接项目 projectId={} cloudProjectId={} name={}",
                        created.getId(), cloudProjectId, created.getName());
            }
        }

        Map<String, Object> bound;
        try {
            // bind 内部会按云端画布列表补齐本地画布，并「先拉后推」，不会用空画布覆盖云端
            bound = bind(new BindRequest(localProject.getId(), cloudProjectId)).data();
        } catch (RuntimeException ex) {
            if (autoCreated) {
                // 自动建的项目失败了要清掉，不然项目库里会留下一个空壳
                localProject.setDeleted(1);
                projectMapper.updateById(localProject);
            }
            throw ex;
        }

        // 旧版「加入协作 = 把云端内容塞进当前画布」会给本地项目也绑上同一个云端项目。
        // 新建承接项目后不清掉它，两个本地项目会同时桥接同一张云端画布，互相覆盖。
        if (autoCreated) {
            List<Project> staleBindings = projectMapper.selectList(new LambdaQueryWrapper<Project>()
                    .eq(Project::getUserId, userId)
                    .eq(Project::getCloudProjectId, cloudProjectId)
                    .eq(Project::getDeleted, 0)
                    .ne(Project::getId, localProject.getId()));
            for (Project stale : staleBindings) {
                for (Canvas canvas : canvasesOf(stale.getId())) {
                    bridgeService.stopBridge(canvas.getId());
                    if (canvas.getCloudCanvasId() != null) {
                        // updateById 会忽略 null 字段，清空绑定必须显式 set
                        canvasMapper.update(null, Wrappers.<Canvas>lambdaUpdate()
                                .eq(Canvas::getId, canvas.getId())
                                .set(Canvas::getCloudCanvasId, null));
                    }
                }
                projectMapper.update(null, Wrappers.<Project>lambdaUpdate()
                        .eq(Project::getId, stale.getId())
                        .set(Project::getCloudProjectId, null));
                log.info("加入协作：解除旧承接项目误绑 projectId={} cloudProjectId={}",
                        stale.getId(), cloudProjectId);
            }
        }

        // 本地成员表补一行，加入方才能在项目列表里看到这个项目（owner 自己不写）
        if (!java.util.Objects.equals(localProject.getUserId(), userId)) {
            ProjectMember existing = memberMapper.selectOne(new LambdaQueryWrapper<ProjectMember>()
                    .eq(ProjectMember::getProjectId, localProject.getId())
                    .eq(ProjectMember::getUserId, userId)
                    .last("limit 1"));
            if (existing == null) {
                ProjectMember member = new ProjectMember();
                member.setProjectId(localProject.getId());
                member.setUserId(userId);
                member.setRole(role == null || role.isBlank() ? "EDITOR" : role);
                memberMapper.insert(member);
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("configured", true);
        out.put("cloudUsername", account);
        out.put("cloudProjectName", remoteName);
        out.put("role", role);
        out.putAll(bound);
        out.put("status", "JOINED");
        out.put("projectId", localProject.getId());
        out.put("projectName", localProject.getName());
        return ApiResponse.ok(out);
    }

    /** 协作面板一次拿齐：云端成员、邀请码、待审批申请。 */
    @GetMapping("/collab")
    public ApiResponse<Map<String, Object>> collab(@RequestParam Long projectId) {
        long userId = SecurityUtils.currentUserId();
        Project project = requireLocalProject(userId, projectId);
        Long cloudProjectId = project.getCloudProjectId();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("configured", settings.configured());
        out.put("cloudProjectId", cloudProjectId);
        out.put("isOwner", false);
        out.put("inviteCode", null);
        out.put("members", List.of());
        out.put("pending", List.of());
        if (cloudProjectId == null || cloudProjectId <= 0 || !settings.configured()) {
            return ApiResponse.ok(out);
        }
        try {
            JsonNode members = client.projectMembers(cloudProjectId);
            out.put("members", members);
            // 云端成员表里按用户名找到「我」，面板据此显示自己的角色（加入方只看不管理）
            String cloudUsername = settings.username();
            if (members != null && members.isArray()) {
                for (JsonNode member : members) {
                    if (cloudUsername != null && cloudUsername.equals(member.path("username").asText())) {
                        out.put("myRole", member.path("role").asText("EDITOR"));
                        break;
                    }
                }
            }
        } catch (Exception ex) {
            throw new BizException(ErrorCode.BAD_REQUEST, "读取云端成员失败：" + ex.getMessage());
        }
        // 邀请码与待审申请只有云端项目所有者能取；非所有者会被云端 403，这里按「不是所有者」处理
        try {
            JsonNode invite = client.currentInvite(cloudProjectId);
            out.put("isOwner", true);
            if (invite != null && !invite.isNull() && invite.hasNonNull("code")) {
                out.put("inviteCode", invite.path("code").asText());
                out.put("inviteRole", invite.path("role").asText("EDITOR"));
            }
        } catch (Exception ignore) {
            // 不是所有者：面板只展示成员
        }
        if (Boolean.TRUE.equals(out.get("isOwner"))) {
            try {
                out.put("pending", client.joinRequests(cloudProjectId));
            } catch (Exception ignore) {
                // 云端还是旧版本（没有审批接口）：当作没有待审
            }
        }
        return ApiResponse.ok(out);
    }

    public record DecideJoinRequest(Boolean approve) {
    }

    /** 批准或拒绝一条加入申请（只有项目所有者能操作，云端二次校验）。 */
    @PostMapping("/join-requests/{requestId}/decide")
    public ApiResponse<JsonNode> decideJoinRequest(@PathVariable Long requestId, @RequestBody DecideJoinRequest req) {
        try {
            return ApiResponse.ok(client.decideJoinRequest(requestId, Boolean.TRUE.equals(req.approve())));
        } catch (Exception ex) {
            throw new BizException(ErrorCode.BAD_REQUEST, "处理加入申请失败：" + ex.getMessage());
        }
    }

    /** 踢出协作成员：删除云端项目里的成员行，对方立刻失去项目访问权。 */
    @DeleteMapping("/members/{memberUserId}")
    public ApiResponse<Void> removeCloudMember(@PathVariable Long memberUserId, @RequestParam Long projectId) {
        long userId = SecurityUtils.currentUserId();
        Project project = requireLocalProject(userId, projectId);
        Long cloudProjectId = project.getCloudProjectId();
        if (cloudProjectId == null || cloudProjectId <= 0) {
            throw new BizException(ErrorCode.BAD_REQUEST, "这个项目还没有绑定云端协作");
        }
        try {
            client.removeProjectMember(cloudProjectId, memberUserId);
        } catch (Exception ex) {
            throw new BizException(ErrorCode.BAD_REQUEST, "移除成员失败：" + ex.getMessage());
        }
        return ApiResponse.ok();
    }

    /** 申请人轮询自己的加入状态：JOINED / PENDING / REJECTED / NONE。 */
    @GetMapping("/join-status")
    public ApiResponse<JsonNode> joinStatus(@RequestParam String code) {
        try {
            return ApiResponse.ok(client.joinStatus(code));
        } catch (Exception ex) {
            throw new BizException(ErrorCode.BAD_REQUEST, "查询加入状态失败：" + ex.getMessage());
        }
    }

    private Project requireLocalProject(long userId, Long projectId) {
        if (projectId == null) {
            throw BizException.badRequest("缺少项目 id");
        }
        Project project = projectMapper.selectById(projectId);
        if (project == null || project.getDeleted() != null && project.getDeleted() == 1
                || !java.util.Objects.equals(project.getUserId(), userId)) {
            throw BizException.notFound("项目");
        }
        return project;
    }

    /** 已绑定的项目与画布映射，附带桥接实时状态。 */
    @GetMapping("/bindings")
    public ApiResponse<List<Map<String, Object>>> bindings() {
        long userId = SecurityUtils.currentUserId();
        List<Project> projects = projectMapper.selectList(new LambdaQueryWrapper<Project>()
                .eq(Project::getUserId, userId)
                .eq(Project::getDeleted, 0)
                .isNotNull(Project::getCloudProjectId));
        List<Map<String, Object>> out = new ArrayList<>();
        for (Project project : projects) {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("projectId", project.getId());
            view.put("name", project.getName());
            view.put("cloudProjectId", project.getCloudProjectId());
            List<Map<String, Object>> canvases = new ArrayList<>();
            for (Canvas canvas : canvasesOf(project.getId())) {
                if (canvas.getCloudCanvasId() == null) {
                    continue;
                }
                Map<String, Object> cv = new LinkedHashMap<>();
                cv.put("canvasId", canvas.getId());
                cv.put("name", canvas.getName());
                cv.put("cloudCanvasId", canvas.getCloudCanvasId());
                CloudBridgeService.BridgeStatus status = bridgeService.statusOf(canvas.getId());
                cv.put("bridging", status.bridging());
                cv.put("bridgeError", status.lastError());
                canvases.add(cv);
            }
            view.put("canvases", canvases);
            out.add(view);
        }
        return ApiResponse.ok(out);
    }

    /** 云端项目列表（绑定选择用）。 */
    @GetMapping("/remote-projects")
    public ApiResponse<JsonNode> remoteProjects() {
        try {
            return ApiResponse.ok(client.listProjects());
        } catch (Exception ex) {
            throw new BizException(com.soartv.common.ErrorCode.BAD_REQUEST, "读取云端项目失败: " + ex.getMessage());
        }
    }

    /**
     * 绑定：云端项目可传 id（绑定已有）或不传（按本地项目名新建）。
     * 刻意不开事务——方法里要做多次云端网络调用，网络失败随时可重试，
     * 本地映射落库逐条提交，半途失败重绑一次即可收敛。
     */
    @PostMapping("/bind")
    public ApiResponse<Map<String, Object>> bind(@RequestBody BindRequest req) {
        long userId = SecurityUtils.currentUserId();
        Project project = projectMapper.selectById(req.projectId());
        if (project == null || project.getDeleted() != null && project.getDeleted() == 1) {
            throw BizException.notFound("项目");
        }
        if (project.getUserId() == null || userId != project.getUserId()) {
            throw new BizException(ErrorCode.FORBIDDEN, "只能绑定自己的项目");
        }

        long cloudProjectId = req.cloudProjectId() != null ? req.cloudProjectId() : 0;
        if (cloudProjectId <= 0) {
            try {
                cloudProjectId = client.createProject(project.getName(), "");
            } catch (Exception ex) {
                throw new BizException(ErrorCode.BAD_REQUEST, "云端建项目失败: " + ex.getMessage());
            }
        }

        // 云端画布按名称对齐：同名画布映射到云端同一张，两台机器各自绑定同名画布即可桥接
        Map<String, Long> cloudCanvasIds = new HashMap<>();
        List<JsonNode> cloudCanvasList = new ArrayList<>();
        try {
            JsonNode cloudCanvases = client.listCanvases(cloudProjectId);
            if (cloudCanvases != null && cloudCanvases.isArray()) {
                for (JsonNode item : cloudCanvases) {
                    cloudCanvasIds.put(item.path("name").asText(""), item.path("id").asLong());
                    cloudCanvasList.add(item);
                }
            }
        } catch (Exception ex) {
            throw new BizException(ErrorCode.BAD_REQUEST, "读取云端画布列表失败: " + ex.getMessage());
        }

        // 加入协作时本地项目是刚建的、一张画布都没有：按云端画布列表补齐本地画布，
        // 否则 bind 的循环体不执行，也就拉不到对方的任何内容。
        if (canvasesOf(project.getId()).isEmpty() && !cloudCanvasList.isEmpty()) {
            int sort = 0;
            for (JsonNode item : cloudCanvasList) {
                Canvas canvas = new Canvas();
                canvas.setProjectId(project.getId());
                canvas.setName(item.path("name").asText("画布 " + (sort + 1)));
                canvas.setSort(sort++);
                canvas.setViewport("{\"x\":0,\"y\":0,\"zoom\":1}");
                canvas.setVersion(1);
                canvas.setCloudCanvasId(item.path("id").asLong());
                canvasMapper.insert(canvas);
            }
        }

        List<Map<String, Object>> result = new ArrayList<>();
        for (Canvas canvas : canvasesOf(project.getId())) {
            Long cloudCanvasId = canvas.getCloudCanvasId();
            if (cloudCanvasId == null) {
                cloudCanvasId = cloudCanvasIds.get(canvas.getName());
                if (cloudCanvasId == null) {
                    try {
                        cloudCanvasId = client.createCanvas(cloudProjectId, canvas.getName());
                    } catch (Exception ex) {
                        throw new BizException(ErrorCode.BAD_REQUEST,
                                "云端建画布「" + canvas.getName() + "」失败: " + ex.getMessage());
                    }
                }
                canvas.setCloudCanvasId(cloudCanvasId);
                canvasMapper.updateById(canvas);
            }
            Map<String, Object> cv = new LinkedHashMap<>();
            cv.put("canvasId", canvas.getId());
            cv.put("name", canvas.getName());
            cv.put("cloudCanvasId", cloudCanvasId);
            result.add(cv);
        }

        project.setCloudProjectId(cloudProjectId);
        projectMapper.updateById(project);

        // 绑定完成：先看云端有没有内容——有就拉下来覆盖本地（加入方场景），
        // 没有才把本地推上去。否则加入方的空画布会把邀请方的数据覆盖掉。
        for (Map<String, Object> cv : result) {
            long canvasId = ((Number) cv.get("canvasId")).longValue();
            long cloudCanvasId = ((Number) cv.get("cloudCanvasId")).longValue();
            if (!pullFromCloud(project, canvasId, cloudCanvasId)) {
                syncService.pushImmediately(canvasId);
            }
            bridgeService.startBridge(canvasId, cloudCanvasId);
        }

        log.info("项目绑定云端 projectId={} cloudProjectId={} canvases={}",
                project.getId(), cloudProjectId, result.size());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("projectId", project.getId());
        out.put("cloudProjectId", cloudProjectId);
        out.put("canvases", result);
        return ApiResponse.ok(out);
    }

    /**
     * 把云端最新快照拉到本地画布。
     *
     * @return true = 云端有内容且已覆盖本地；false = 云端空快照，调用方应改走「推送」
     */
    private boolean pullFromCloud(Project project, long canvasId, long cloudCanvasId) {
        JsonNode snapshot;
        try {
            snapshot = client.latestSnapshot(cloudCanvasId);
        } catch (Exception ex) {
            log.warn("读取云端快照失败 cloudCanvasId={}，退回推送本地: {}", cloudCanvasId, ex.getMessage());
            return false;
        }
        if (snapshot == null) {
            return false;
        }
        JsonNode payload = snapshot.path("payload");
        try {
            if (payload.isTextual() && !payload.asText().isBlank()) {
                payload = objectMapper.readTree(payload.asText());
            }
        } catch (Exception ex) {
            log.warn("云端快照 payload 解析失败 cloudCanvasId={}: {}", cloudCanvasId, ex.getMessage());
            return false;
        }
        JsonNode nodesNode = payload.path("nodes");
        if (!nodesNode.isArray() || nodesNode.isEmpty()) {
            return false;
        }
        try {
            List<ProjectDtos.NodeView> nodes = objectMapper.convertValue(
                    nodesNode, new TypeReference<List<ProjectDtos.NodeView>>() { });
            List<ProjectDtos.EdgeView> edges = objectMapper.convertValue(
                    payload.path("edges"), new TypeReference<List<ProjectDtos.EdgeView>>() { });
            JsonNode viewportNode = payload.path("viewport");
            String viewport = viewportNode.isMissingNode() || viewportNode.isNull() ? null
                    : (viewportNode.isValueNode() ? viewportNode.asText() : objectMapper.writeValueAsString(viewportNode));
            // 初始化拉取不做冲突检测：baseVersion 传 null，也不推云
            projectService.saveGraph(project.getUserId(), canvasId,
                    new ProjectDtos.SaveGraphRequest(nodes, edges, viewport, null), false);
            // 拉完立刻对齐基线：版本号 + 内容指纹 + 节点级基线。
            // 少了这一步，新成员第一次保存会走「无基线融合」，并让冲突判断把所有云端节点
            // 都算成「被改过」，409 自动合并永远判成交叉。
            syncService.alignAfterPull(canvasId, snapshot.path("version").asInt(0));
            log.info("已从云端拉取画布 {}：{} 个节点，基线对齐到云端 version={}",
                    canvasId, nodes.size(), snapshot.path("version").asInt(0));
            return true;
        } catch (Exception ex) {
            log.warn("云端快照写入本地失败 canvasId={}: {}", canvasId, ex.getMessage());
            return false;
        }
    }

    // ---------- 云端历史版本 ----------

    public record RestoreVersionRequest(Integer version) {
    }

    /** 协同画布的云端历史版本（最近 20 版，兼容旧前端，按新到旧，不含快照正文）。 */
    @GetMapping("/canvases/{canvasId}/versions")
    public ApiResponse<JsonNode> canvasVersions(@PathVariable Long canvasId) {
        long userId = SecurityUtils.currentUserId();
        Canvas canvas = projectService.requireCanvas(userId, canvasId, ProjectService.ROLE_VIEWER);
        Long cloudCanvasId = canvas.getCloudCanvasId();
        if (cloudCanvasId == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "这张画布没有绑定云端，没有历史版本");
        }
        try {
            JsonNode list = client.listSnapshots(cloudCanvasId, 20);
            JsonNode records = list == null || list.isNull() ? objectMapper.createArrayNode() : list;
            fillUploaderNames(records, cloudProjectIdOf(canvas));
            return ApiResponse.ok(records);
        } catch (Exception ex) {
            throw new BizException(ErrorCode.BAD_REQUEST, "读取云端历史版本失败: " + ex.getMessage());
        }
    }

    /**
     * 协同画布的云端历史版本（分页，第 1 页最新）。
     *
     * <p>版本面板要往回翻更早的快照（找回被覆盖的节点），固定只取 20 版不够用；
     * 这里按页取，返回 { records, total, page, size }。
     */
    @GetMapping("/canvases/{canvasId}/versions/page")
    public ApiResponse<JsonNode> canvasVersionsPage(@PathVariable Long canvasId,
                                                    @RequestParam(defaultValue = "1") int page,
                                                    @RequestParam(defaultValue = "10") int size) {
        long userId = SecurityUtils.currentUserId();
        Canvas canvas = projectService.requireCanvas(userId, canvasId, ProjectService.ROLE_VIEWER);
        Long cloudCanvasId = canvas.getCloudCanvasId();
        if (cloudCanvasId == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "这张画布没有绑定云端，没有历史版本");
        }
        try {
            JsonNode data = client.listSnapshotsPage(cloudCanvasId, Math.max(1, page), Math.max(1, size));
            JsonNode result = data == null || data.isNull() ? objectMapper.createObjectNode() : data;
            fillUploaderNames(result.path("records"), cloudProjectIdOf(canvas));
            return ApiResponse.ok(result);
        } catch (Exception ex) {
            throw new BizException(ErrorCode.BAD_REQUEST, "读取云端历史版本失败: " + ex.getMessage());
        }
    }

    /** 画布所属项目的云端项目 id；未绑定返回 null。 */
    private Long cloudProjectIdOf(Canvas canvas) {
        if (canvas == null || canvas.getProjectId() == null) {
            return null;
        }
        Project project = projectMapper.selectById(canvas.getProjectId());
        return project == null ? null : project.getCloudProjectId();
    }

    /** 云端成员 userId → 显示名（昵称优先，其次用户名）。读不到就返回空表，前端回退显示 id。 */
    private Map<Long, String> cloudMemberNames(Long cloudProjectId) {
        Map<Long, String> names = new HashMap<>();
        if (cloudProjectId == null || cloudProjectId <= 0) {
            return names;
        }
        try {
            JsonNode members = client.projectMembers(cloudProjectId);
            if (members != null && members.isArray()) {
                for (JsonNode member : members) {
                    long id = member.path("userId").asLong(0);
                    String nickname = member.path("nickname").asText("");
                    String username = member.path("username").asText("");
                    String display = !nickname.isBlank() ? nickname : username;
                    if (id > 0 && !display.isBlank()) {
                        names.put(id, display);
                    }
                }
            }
        } catch (Exception ignored) {
            // 读不到成员列表就只显示 id
        }
        return names;
    }

    /** 给版本列表补上操作人名字（uploadedByName）。 */
    private void fillUploaderNames(JsonNode records, Long cloudProjectId) {
        if (records == null || !records.isArray()) {
            return;
        }
        Map<Long, String> names = cloudMemberNames(cloudProjectId);
        for (JsonNode item : records) {
            if (!(item instanceof com.fasterxml.jackson.databind.node.ObjectNode row)) {
                continue;
            }
            long uploader = row.path("uploadedBy").asLong(0);
            if (uploader > 0) {
                String name = names.get(uploader);
                row.put("uploadedByName", name != null ? name : ("协作者 #" + uploader));
            }
        }
    }

    /** 把云端某一版快照写回本地画布（覆盖当前内容，恢复前会先把当前状态推一版留底）。 */
    /** 同步状态：云端最新版本 / 本地基础版本 / 两边节点数，版本面板据此提示「已同步 / 云端有更新 / 分叉」。 */
    @GetMapping("/canvases/{canvasId}/sync-status")
    public ApiResponse<Map<String, Object>> syncStatus(@PathVariable Long canvasId) {
        long userId = SecurityUtils.currentUserId();
        Canvas canvas = projectService.requireCanvas(userId, canvasId, ProjectService.ROLE_VIEWER);
        if (canvas.getCloudCanvasId() == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "这张画布没有绑定云端");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("cloudCanvasId", canvas.getCloudCanvasId());
        out.put("localBase", canvas.getCloudVersion() == null ? 0 : canvas.getCloudVersion());
        ProjectDtos.CanvasDetail local = projectService.getCanvas(userId, canvasId);
        out.put("localNodeCount", local.nodes().size());
        try {
            JsonNode latest = client.latestSnapshot(canvas.getCloudCanvasId());
            if (latest != null) {
                out.put("cloudLatest", latest.path("version").asInt());
                out.put("cloudLatestAt", latest.path("createdAt").asText(null));
                out.put("cloudLatestBy", latest.path("uploadedBy").asLong());
                out.put("cloudNodeCount", latest.path("nodeCount").asInt());
                // 内容判据：版本号只用来显示「第几版」，有没有真实改动只看规范化内容指纹。
                // contentDiffers=false 时前端不该拉取，哪怕云端版本号更大。
                String localFingerprint = syncService.localContentFingerprint(canvasId);
                String cloudFingerprint = SnapshotFingerprint.ofSnapshot(objectMapper, latest);
                boolean contentDiffers = localFingerprint != null && cloudFingerprint != null
                        && !localFingerprint.equals(cloudFingerprint);
                out.put("localFingerprint", localFingerprint);
                out.put("cloudFingerprint", cloudFingerprint);
                out.put("contentDiffers", contentDiffers);
                // 本地是否有「还没推上去」的真实改动（整图指纹 ≠ 上次推送成功的指纹）
                out.put("localDirty", localFingerprint != null
                        && !localFingerprint.equals(canvas.getContentHash()));
                // 分叉判断：比较云端快照与本地节点 key 集合，两边都各有对方没有的内容 = 分叉
                try {
                    JsonNode payloadNode = latest.path("payload");
                    JsonNode payload = payloadNode.isTextual()
                            ? objectMapper.readTree(payloadNode.asText()) : payloadNode;
                    java.util.Set<String> cloudKeys = new java.util.HashSet<>();
                    for (JsonNode n : payload.path("nodes")) {
                        String key = n.path("key").asText(null);
                        if (key != null && !key.isBlank()) {
                            cloudKeys.add(key);
                        }
                    }
                    // 云端相对「上次同步基线」改过的节点 key：前端 409 时用它判断
                    // 「两边改的是不是同一批节点」，不相交就自动合并，相交才提示冲突。
                    // 只传 key、不传指纹：跨机器/跨语言比较指纹不可靠，key 是最小公约数。
                    java.util.Map<String, String> baseNodeFps = new java.util.HashMap<>();
                    if (canvas.getSyncBase() != null && !canvas.getSyncBase().isBlank()) {
                        try {
                            objectMapper.readTree(canvas.getSyncBase()).fields().forEachRemaining(entry -> {
                                if (entry.getValue().isTextual()) {
                                    baseNodeFps.put(entry.getKey(), entry.getValue().asText());
                                }
                            });
                        } catch (Exception ignored) {
                            // 基线解析失败：按「没有基线」处理，交集会偏保守
                        }
                    }
                    java.util.List<String> cloudChangedNodeKeys = new java.util.ArrayList<>();
                    if (!baseNodeFps.isEmpty()) {
                        for (JsonNode n : payload.path("nodes")) {
                            String key = n.path("key").asText(null);
                            if (key == null || key.isBlank()) {
                                continue;
                            }
                            String fingerprint = SnapshotFingerprint.ofNode(objectMapper, n);
                            String baseFingerprint = baseNodeFps.get(key);
                            if (fingerprint != null && (baseFingerprint == null || !baseFingerprint.equals(fingerprint))) {
                                cloudChangedNodeKeys.add(key); // 云端新增或改过
                            }
                        }
                        for (String key : baseNodeFps.keySet()) {
                            if (!cloudKeys.contains(key)) {
                                cloudChangedNodeKeys.add(key); // 云端删掉了
                            }
                        }
                    }
                    // 基线为空（老数据 / 刚承接还没对齐）时返回空列表：
                    // 不能把所有云端节点都算成「改过」，否则 409 自动合并永远判成交叉、
                    // 每次都弹「画布已被其他成员修改」。内容安全由后端融合（无基线云端优先）兜底。
                    out.put("cloudChangedNodeKeys", cloudChangedNodeKeys);
                    java.util.Set<String> localKeys = new java.util.HashSet<>();
                    for (ProjectDtos.NodeView n : local.nodes()) {
                        if (n.key() != null) {
                            localKeys.add(n.key());
                        }
                    }
                    java.util.Set<String> cloudOnly = new java.util.HashSet<>(cloudKeys);
                    cloudOnly.removeAll(localKeys);
                    java.util.Set<String> localOnly = new java.util.HashSet<>(localKeys);
                    localOnly.removeAll(cloudKeys);
                    out.put("cloudOnly", cloudOnly.size());
                    out.put("localOnly", localOnly.size());
                    out.put("diverged", !cloudOnly.isEmpty() && !localOnly.isEmpty());
                } catch (Exception ignored) {
                    // 快照解析失败就不给分叉结论
                }
            } else {
                out.put("cloudLatest", null);
            }
        } catch (Exception ex) {
            out.put("cloudError", ex.getMessage());
        }
        return ApiResponse.ok(out);
    }

    /** 覆盖推送：把本地整图推成云端最新（用户确认「以本地为准」时用，会更新本地基础版本）。 */
    /**
     * 离开画布时的兜底推送：只有本地内容相对上次成功推送真的变了才推。
     * 与 /push（手动强制覆盖）区分：这个不会在没改动时白增云端版本。
     */
    @PostMapping("/canvases/{canvasId}/sync-if-changed")
    public ApiResponse<Map<String, Object>> syncIfChanged(@PathVariable Long canvasId) {
        long userId = SecurityUtils.currentUserId();
        Canvas canvas = projectService.requireCanvas(userId, canvasId, ProjectService.ROLE_EDITOR);
        if (canvas.getCloudCanvasId() == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "这张画布没有绑定云端");
        }
        syncService.pushNowSyncIfChanged(canvasId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("synced", true);
        return ApiResponse.ok(out);
    }

    @PostMapping("/canvases/{canvasId}/push")
    public ApiResponse<Map<String, Object>> push(@PathVariable Long canvasId) {
        long userId = SecurityUtils.currentUserId();
        Canvas canvas = projectService.requireCanvas(userId, canvasId, ProjectService.ROLE_EDITOR);
        if (canvas.getCloudCanvasId() == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "这张画布没有绑定云端");
        }
        // 不强制覆盖：pushNowSync 内部会先做云端分叉融合，再推合并结果
        syncService.pushNowSync(canvasId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("pushed", true);
        out.put("localBase", canvas.getCloudVersion());
        return ApiResponse.ok(out);
    }

    /**
     * 打开画布时的自动补绑：本地画布没绑云端、但项目已绑云端项目时，
     * 按「同名且未被其他画布占用」的云端画布补绑一次，解决同名副本打不开的问题。
     */
    @PostMapping("/canvases/{canvasId}/auto-bind")
    public ApiResponse<Map<String, Object>> autoBind(@PathVariable Long canvasId) {
        long userId = SecurityUtils.currentUserId();
        Canvas canvas = projectService.requireCanvas(userId, canvasId, ProjectService.ROLE_EDITOR);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("bound", false);
        if (canvas.getCloudCanvasId() != null) {
            out.put("bound", true);
            out.put("cloudCanvasId", canvas.getCloudCanvasId());
            return ApiResponse.ok(out);
        }
        Project project = projectMapper.selectById(canvas.getProjectId());
        if (project == null || project.getCloudProjectId() == null) {
            out.put("reason", "项目未绑定云端");
            return ApiResponse.ok(out);
        }
        try {
            JsonNode list = client.listCanvases(project.getCloudProjectId());
            if (list == null || !list.isArray()) {
                out.put("reason", "读取云端画布失败");
                return ApiResponse.ok(out);
            }
            java.util.Set<Long> used = new java.util.HashSet<>();
            for (Canvas other : canvasesOf(project.getId())) {
                if (other.getId() != null && !other.getId().equals(canvasId) && other.getCloudCanvasId() != null) {
                    used.add(other.getCloudCanvasId());
                }
            }
            Long matched = null;
            for (JsonNode item : list) {
                String name = item.path("name").asText("");
                long id = item.path("id").asLong(0);
                if (id > 0 && !used.contains(id) && name.equals(canvas.getName())) {
                    matched = id;
                    break;
                }
            }
            if (matched == null) {
                out.put("reason", "云端找不到同名且未绑定的画布");
                return ApiResponse.ok(out);
            }
            canvas.setCloudCanvasId(matched);
            canvasMapper.updateById(canvas);
            bridgeService.startBridge(canvasId, matched);
            out.put("bound", true);
            out.put("cloudCanvasId", matched);
            log.info("画布 {} 自动补绑云端画布 {}", canvasId, matched);
        } catch (Exception ex) {
            out.put("reason", "自动绑定失败: " + ex.getMessage());
        }
        return ApiResponse.ok(out);
    }

    @PostMapping("/canvases/{canvasId}/restore")
    public ApiResponse<Map<String, Object>> restoreCanvas(@PathVariable Long canvasId,
                                                          @RequestBody RestoreVersionRequest req) {
        long userId = SecurityUtils.currentUserId();
        Canvas canvas = projectService.requireCanvas(userId, canvasId, ProjectService.ROLE_EDITOR);
        Long cloudCanvasId = canvas.getCloudCanvasId();
        if (cloudCanvasId == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "这张画布没有绑定云端，没有历史版本");
        }
        if (req == null || req.version() == null || req.version() < 1) {
            throw new BizException(ErrorCode.BAD_REQUEST, "请选择要恢复的版本");
        }
        // 恢复前不再把「当前状态」推一版：恢复时当前多半正是被污染的状态，
        // 推上去会让云端 latest 变成污染版，恢复后的干净版反而被盖住，
        // 对端一「云端对齐」又把污染拉回来（历史事故根因）。历史版本本身就在云端，不需要备份。
        JsonNode payload = readSnapshotPayload(cloudCanvasId, req.version());
        try {
            List<ProjectDtos.NodeView> nodes = objectMapper.convertValue(
                    payload.path("nodes"), new TypeReference<List<ProjectDtos.NodeView>>() { });
            List<ProjectDtos.EdgeView> edges = objectMapper.convertValue(
                    payload.path("edges"), new TypeReference<List<ProjectDtos.EdgeView>>() { });
            JsonNode viewportNode = payload.path("viewport");
            String viewport = viewportNode.isMissingNode() || viewportNode.isNull() ? null
                    : (viewportNode.isValueNode() ? viewportNode.asText() : objectMapper.writeValueAsString(viewportNode));
            // baseVersion 传 null：恢复是明确覆盖，不做冲突检测，也不在保存里推云（下面单独推）
            int newVersion = projectService.saveGraph(userId, canvasId,
                    new ProjectDtos.SaveGraphRequest(nodes, edges, viewport, null), false);
            // 恢复是明确覆盖：把本地基础版本对到当前云端最新，再推成新版本，避免被条件推送拦下
            try {
                JsonNode latestNow = client.latestSnapshot(canvas.getCloudCanvasId());
                if (latestNow != null && latestNow.hasNonNull("version")) {
                    canvas.setCloudVersion(latestNow.path("version").asInt());
                    canvasMapper.updateById(canvas);
                }
            } catch (Exception ignored) {
                // 拉不到最新版本时按原样推送，条件校验失败会明确报错
            }
            // 立刻把恢复结果推成云端最新：保证对端再对齐时拿到的是干净版，而不是恢复前的污染版
            syncService.pushImmediately(canvasId);
            log.info("画布 {} 已从云端 version={} 恢复，新版本 {}，已推送干净版", canvasId, req.version(), newVersion);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("version", newVersion);
            out.put("restoredVersion", req.version());
            out.put("nodeCount", nodes.size());
            return ApiResponse.ok(out);
        } catch (BizException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new BizException(ErrorCode.BAD_REQUEST, "恢复失败: " + ex.getMessage());
        }
    }

    /** 读云端某一版快照的 payload（统一成对象，兼容 payload 是 JSON 字符串的情况）。 */
    private JsonNode readSnapshotPayload(long cloudCanvasId, int version) {
        JsonNode view;
        try {
            view = client.snapshotVersion(cloudCanvasId, version);
        } catch (Exception ex) {
            throw new BizException(ErrorCode.BAD_REQUEST, "读取云端快照失败: " + ex.getMessage());
        }
        if (view == null || view.path("payload").isMissingNode()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "云端没有第 " + version + " 版快照");
        }
        JsonNode payload = view.path("payload");
        try {
            if (payload.isTextual() && !payload.asText().isBlank()) {
                payload = objectMapper.readTree(payload.asText());
            }
        } catch (Exception ex) {
            throw new BizException(ErrorCode.BAD_REQUEST, "快照内容解析失败: " + ex.getMessage());
        }
        if (!payload.path("nodes").isArray()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "这一版快照里没有节点内容");
        }
        return payload;
    }

    /**
     * 云端权威对齐：以云端最新快照为准，整图覆盖本地。
     *
     * <p>本地只是云端的一份副本：打开画布时自动执行，把本机与云端拉齐。
     * 空快照一定拒绝；云端节点更少时，只有「云端版本确实比本地基础版本新」才允许覆盖——
     * 那是对方删过节点，必须跟着删，否则删除永远传不过来。
     * 覆盖前还要剔掉本地墓碑里的 key，避免把本机刚删的节点又补回来。
     */
    @PostMapping("/canvases/{canvasId}/merge-snapshot")
    public ApiResponse<Map<String, Object>> mergeCloudSnapshot(@PathVariable Long canvasId) {
        long userId = SecurityUtils.currentUserId();
        Canvas canvas = projectService.requireCanvas(userId, canvasId, ProjectService.ROLE_EDITOR);
        Long cloudCanvasId = canvas.getCloudCanvasId();
        if (cloudCanvasId == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "这张画布没有绑定云端");
        }
        JsonNode latest;
        try {
            latest = client.latestSnapshot(cloudCanvasId);
        } catch (Exception ex) {
            throw new BizException(ErrorCode.BAD_REQUEST, "读取云端快照失败: " + ex.getMessage());
        }
        if (latest == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "云端还没有这张画布的快照");
        }
        JsonNode payload = latest.path("payload");
        try {
            if (payload.isTextual() && !payload.asText().isBlank()) {
                payload = objectMapper.readTree(payload.asText());
            }
        } catch (Exception ex) {
            throw new BizException(ErrorCode.BAD_REQUEST, "云端快照解析失败: " + ex.getMessage());
        }
        if (!payload.path("nodes").isArray()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "云端快照里没有节点内容");
        }
        List<ProjectDtos.NodeView> nodes;
        List<ProjectDtos.EdgeView> edges;
        try {
            nodes = objectMapper.convertValue(payload.path("nodes"),
                    new TypeReference<List<ProjectDtos.NodeView>>() { });
            edges = objectMapper.convertValue(payload.path("edges"),
                    new TypeReference<List<ProjectDtos.EdgeView>>() { });
        } catch (Exception ex) {
            throw new BizException(ErrorCode.BAD_REQUEST, "云端快照节点解析失败: " + ex.getMessage());
        }
        ProjectDtos.CanvasDetail local = projectService.getCanvas(userId, canvasId);
        // 覆盖前先记下云端这一版有多少内容，用来给前端报「真正补进来多少 / 被墓碑挡掉多少」：
        // 之前这里直接报覆盖后的总数，用户看到「补入 181 个节点」但画布没变化，完全无法判断拉取到底做了什么。
        int cloudNodesInSnapshot = nodes.size();
        int cloudEdgesInSnapshot = edges.size();
        // 本地已删的节点/连线（墓碑）：云端版本里可能还留着（删除还没推上去），
        // 覆盖前先剔掉，否则「删掉 → 云端对齐 → 又回来」。被删节点两端的连线一并剔除。
        // 只用「比云端这一版更新」的墓碑：删除早于快照的旧墓碑不能再删云端节点，
        // 否则一端旧墓碑会把另一端恢复/新建的节点删掉，两端来回覆盖、版本膨胀。
        java.time.LocalDateTime snapshotAt = syncService.snapshotTime(latest);
        java.util.Set<String> deletedNodes =
                syncService.activeTombstones(canvasId, CanvasTombstoneService.KIND_NODE, snapshotAt);
        java.util.Set<String> deletedEdges =
                syncService.activeTombstones(canvasId, CanvasTombstoneService.KIND_EDGE, snapshotAt);
        if (!deletedNodes.isEmpty()) {
            nodes = nodes.stream().filter(node -> !deletedNodes.contains(node.key())).toList();
            edges = edges.stream()
                    .filter(edge -> !deletedNodes.contains(edge.source()) && !deletedNodes.contains(edge.target()))
                    .toList();
        }
        if (!deletedEdges.isEmpty()) {
            edges = edges.stream().filter(edge -> !deletedEdges.contains(edge.key())).toList();
        }
        int skippedDeleted = (cloudNodesInSnapshot - nodes.size()) + (cloudEdgesInSnapshot - edges.size());
        // 内容判据先行：云端最新一版与本地内容的规范化指纹一致时，什么都不用写——
        // 既不覆盖本地、也不 bump 本地版本，只把「本地基础版本」对齐到云端。
        // 版本号更大不代表内容不同（对齐/融合/恢复都会抬版本号），拿版本号判会白写库、白抬版本。
        String cloudFingerprint = SnapshotFingerprint.of(objectMapper, payload);
        String localFingerprint = syncService.localContentFingerprint(canvasId);
        if (localFingerprint != null && localFingerprint.equals(cloudFingerprint)) {
            int sameVersion = latest.path("version").asInt(0);
            // 只记内容基线，不推进 cloudVersion：判据误判时保留「下次保存再融合」的机会
            syncService.alignContentBaseline(canvasId);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("mode", "identical");
            out.put("cloudVersion", sameVersion);
            out.put("localVersion", canvas.getVersion());
            out.put("nodeCount", local.nodes().size());
            out.put("addedNodes", 0);
            out.put("addedEdges", 0);
            out.put("removedNodes", 0);
            out.put("fixedNodes", 0);
            out.put("skippedDeleted", skippedDeleted);
            out.put("needsPublisher", 0);
            out.put("assetsQueued", 0);
            log.info("云端最新版与本地内容一致，跳过覆盖 canvas={} version={}", canvasId, sameVersion);
            return ApiResponse.ok(out);
        }
        // 防误清空：云端最新版是空图、本地还有节点时拒绝覆盖（历史事故：0 节点快照清空了画布）
        if (nodes.isEmpty() && !local.nodes().isEmpty()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "云端最新快照为空，拒绝用它覆盖本地画布（可能是异常版本）");
        }
        // 防误覆盖：云端快照节点比本地少时，只有当云端版本不比本地基础新才拒绝——
        // 云端更新（别人删过/清理过）时必须允许覆盖，否则删除永远传不过来。
        int latestVersion = latest.path("version").asInt(0);
        int localBaseVersion = canvas.getCloudVersion() == null ? 0 : canvas.getCloudVersion();
        if (nodes.size() < local.nodes().size() && latestVersion <= localBaseVersion) {
            throw new BizException(ErrorCode.BAD_REQUEST,
                    "云端最新快照（" + nodes.size() + " 个节点）比本地（" + local.nodes().size()
                            + " 个节点）少，已拒绝覆盖；请先保存本地内容，或确认后手动覆盖");
        }
        JsonNode viewportNode = payload.path("viewport");
        String viewport;
        try {
            viewport = viewportNode.isMissingNode() || viewportNode.isNull() ? null
                    : (viewportNode.isValueNode() ? viewportNode.asText()
                    : objectMapper.writeValueAsString(viewportNode));
        } catch (Exception ex) {
            throw new BizException(ErrorCode.BAD_REQUEST, "云端快照视口解析失败: " + ex.getMessage());
        }
        try {
            // 真正新增 / 被覆盖掉的节点与连线（按本地已有 key 对比），前端据此提示拉取结果
            java.util.Set<String> localNodeKeys = new java.util.HashSet<>();
            for (ProjectDtos.NodeView node : local.nodes()) {
                if (node.key() != null) {
                    localNodeKeys.add(node.key());
                }
            }
            java.util.Set<String> localEdgeKeys = new java.util.HashSet<>();
            for (ProjectDtos.EdgeView edge : local.edges()) {
                if (edge.key() != null) {
                    localEdgeKeys.add(edge.key());
                }
            }
            int addedNodes = (int) nodes.stream().filter(node -> !localNodeKeys.contains(node.key())).count();
            int addedEdges = (int) edges.stream().filter(edge -> !localEdgeKeys.contains(edge.key())).count();
            java.util.Set<String> cloudNodeKeys = new java.util.HashSet<>();
            for (ProjectDtos.NodeView node : nodes) {
                cloudNodeKeys.add(node.key());
            }
            int removedNodes = (int) localNodeKeys.stream().filter(key -> !cloudNodeKeys.contains(key)).count();
            int version = projectService.saveGraph(userId, canvasId,
                    new ProjectDtos.SaveGraphRequest(nodes, edges, viewport, null), false);
            // 合并云端墓碑：拉取只搬节点/连线，不搬墓碑的话两端指纹永远不同，
            // 会每隔几分钟互相推一版（版本膨胀），必须先并集收敛。
            syncService.mergeCloudTombstones(canvasId, payload);
            // 拉取后把「本地基础版本」记成云端这版：下次保存推云时云端最新与它一致才接受
            canvas.setCloudVersion(latest.path("version").asInt(0));
            canvasMapper.updateById(canvas);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("mode", "authoritative");
            out.put("cloudVersion", latest.path("version").asInt(0));
            out.put("localVersion", version);
            out.put("nodeCount", nodes.size());
            out.put("addedNodes", addedNodes);
            out.put("addedEdges", addedEdges);
            out.put("removedNodes", removedNodes);
            out.put("fixedNodes", 0);
            out.put("skippedDeleted", skippedDeleted);
            out.put("needsPublisher", 0);
            out.put("assetsQueued", scheduleCloudAssetWarmup(userId, nodes));
            log.info("画布 {} 已按云端权威快照覆盖：{} 节点 / {} 连线（新增 {} 节点、{} 连线；云端 version={}；墓碑挡掉 {}）",
                    canvasId, nodes.size(), edges.size(), addedNodes, addedEdges, latest.path("version").asInt(0),
                    skippedDeleted);
            return ApiResponse.ok(out);
        } catch (BizException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new BizException(ErrorCode.BAD_REQUEST, "覆盖本地失败: " + ex.getMessage());
        }
    }

    /**
     * 读取云端「最新一版 + 最近几版」的快照 payload（按新到旧，去重）。
     *
     * <p>两个用途：补节点只认最新一版的 key 集合（历史版本的已删节点不能补）；
     * 媒体地址回填用最近几版里最新出现的那份（另一台机器生成的视频常常在更早的版本里，
     * 最新一版可能是缺产物的机器推的）。
     */
    private List<JsonNode> loadSnapshotPayloads(long cloudCanvasId, JsonNode latest) {
        List<JsonNode> payloads = new ArrayList<>();
        Set<Integer> seen = new HashSet<>();
        addPayload(payloads, latest, seen);
        if (payloads.size() >= SNAPSHOT_MERGE_VERSIONS) {
            return payloads;
        }
        try {
            JsonNode list = client.listSnapshots(cloudCanvasId, SNAPSHOT_MERGE_VERSIONS);
            if (list != null && list.isArray()) {
                for (JsonNode item : list) {
                    if (payloads.size() >= SNAPSHOT_MERGE_VERSIONS) {
                        break;
                    }
                    int version = item.path("version").asInt(0);
                    if (version <= 0 || seen.contains(version)) {
                        continue;
                    }
                    try {
                        addPayload(payloads, client.snapshotVersion(cloudCanvasId, version), seen);
                    } catch (Exception ex) {
                        log.debug("读取云端历史快照失败 canvas={} version={}: {}",
                                cloudCanvasId, version, ex.getMessage());
                    }
                }
            }
        } catch (Exception ex) {
            log.warn("读取云端快照列表失败 canvas={}: {}", cloudCanvasId, ex.getMessage());
        }
        return payloads;
    }

    private void addPayload(List<JsonNode> payloads, JsonNode snapshot, Set<Integer> seen) {
        if (snapshot == null) {
            return;
        }
        int version = snapshot.path("version").asInt(0);
        if (version > 0 && !seen.add(version)) {
            return;
        }
        try {
            JsonNode payload = snapshot.path("payload");
            if (payload.isTextual()) {
                payload = objectMapper.readTree(payload.asText());
            }
            if (payload.isObject() && payload.path("nodes").isArray()) {
                payloads.add(payload);
            }
        } catch (Exception ex) {
            log.warn("云端快照解析失败 version={}: {}", version, ex.getMessage());
        }
    }

    /**
     * 本地 /files 或 /uploads 地址在本机是否根本不存在。
     *
     * <p>协作者对齐后拿到的节点常常还写着生成方机器的本机路径——在本机当然打不开。
     * 这种地址必须换成云端公网地址，哪怕云端那版是旧产物（版本列表里还能切回去）。
     */
    private boolean localMediaMissing(ProjectDtos.NodeView node) {
        if (!isLocalAssetUrl(node)) {
            return false;
        }
        String url = nodeUrl(node);
        if (url == null) {
            return false;
        }
        try {
            String rel = url.startsWith("/files/")
                    ? url.substring("/files/".length())
                    : url.substring("/uploads/".length());
            java.nio.file.Path root = storageService.root();
            java.nio.file.Path file = root.resolve(rel).normalize();
            return !file.startsWith(root) || !java.nio.file.Files.isRegularFile(file);
        } catch (Exception ex) {
            return false;
        }
    }

    /**
     * 对齐后把云端画布引用、但本地素材库没有的素材补下载一份（后台异步）。
     *
     * <p>协作者本机缺源文件时播放没问题，但音视频分离、截帧、裁剪这些本地处理拿不到文件。
     * 每次最多排 {@link #ASSET_WARMUP_LIMIT} 个，剩下的下次对齐继续；
     * 只处理节点当前版本，历史版本等用户真的切过去再按需补。
     */
    private int scheduleCloudAssetWarmup(long userId, java.util.Collection<ProjectDtos.NodeView> nodes) {
        List<String[]> pending = new ArrayList<>();
        for (ProjectDtos.NodeView node : nodes) {
            if ("RUNNING".equals(node.status()) || !isRemoteAssetUrl(node)) {
                continue;
            }
            String type = node.type() == null ? "" : node.type();
            if (!"VIDEO".equals(type) && !"IMAGE".equals(type) && !"AUDIO".equals(type)) {
                continue;
            }
            String url = nodeUrl(node);
            if (url == null || url.isBlank()
                    || url.startsWith("http://127.0.0.1") || url.startsWith("http://localhost")) {
                continue;
            }
            if (assetService.hasCloudAsset(userId, url)) {
                continue;
            }
            String name = node.title() == null || node.title().isBlank()
                    ? url.substring(url.lastIndexOf('/') + 1) : node.title();
            pending.add(new String[]{url, name});
        }
        if (pending.isEmpty()) {
            return 0;
        }
        List<String[]> batch = new ArrayList<>(pending.subList(0, Math.min(pending.size(), ASSET_WARMUP_LIMIT)));
        ASSET_WARMUP_POOL.execute(() -> {
            for (String[] item : batch) {
                try {
                    assetService.ensureCloudAsset(userId, item[0], item[1]);
                } catch (Exception ex) {
                    log.warn("云端素材补下载失败 url={}: {}", item[0], ex.getMessage());
                }
            }
        });
        return batch.size();
    }

    /** 节点 data.url 是不是本机素材路径（/files/ 或 /uploads/）。 */
    private boolean isLocalAssetUrl(ProjectDtos.NodeView node) {
        String url = nodeUrl(node);
        return url != null && (url.startsWith("/files/") || url.startsWith("/uploads/"));
    }

    /** 节点 data.url 是不是公网地址。 */
    private boolean isRemoteAssetUrl(ProjectDtos.NodeView node) {
        String url = nodeUrl(node);
        return url != null && (url.startsWith("http://") || url.startsWith("https://"));
    }

    /** 对齐时只回填这些媒体字段，节点位置/标题/提示词等本地编辑保持不动。 */
    private static final List<String> MEDIA_FIELDS =
            List.of("url", "versions", "assetId", "mediaSize", "thumbUrl", "status");

    /**
     * 同 key 节点两边地址不同时，判断云端的媒体产物是否比本地新。
     *
     * <p>判定顺序（宁可不动，也不覆盖本地刚生成、还没上云的产物）：
     * <ol>
     *   <li>云端必须是公网地址，且与本地地址不同；</li>
     *   <li>同一份素材（assetId 相同）而本地还是 /files 路径 → 用云端公网地址补上；</li>
     *   <li>本地有版本列表、云端版本列表更长、当前地址就是云端序列最后一项、且本地序列是云端前缀
     *       → 云端确实多出了新产物（另一台机器重新生成并上云）；</li>
     *   <li>两边都没有版本列表、本地还是 /files → 仍按老规则用云端公网地址修掉。</li>
     * </ol>
     * 本地刚生成还没上云的视频会带自己的 versions（或 assetId 不同），不会被云端旧地址盖回去。
     */
    private boolean shouldTakeRemote(ProjectDtos.NodeView local, ProjectDtos.NodeView remote) {
        // 本地正在生成的节点不动：新产物还没落库，替换地址会打断它自己的回填
        if ("RUNNING".equals(local.status())) {
            return false;
        }
        String remoteUrl = nodeUrl(remote);
        String localUrl = nodeUrl(local);
        if (remoteUrl == null || remoteUrl.isBlank() || !isRemoteAssetUrl(remote)) {
            return false;
        }
        if (remoteUrl.equals(localUrl)) {
            return false;
        }
        Long remoteAsset = nodeAssetId(remote);
        Long localAsset = nodeAssetId(local);
        if (remoteAsset != null && remoteAsset.equals(localAsset) && isLocalAssetUrl(local)) {
            return true;
        }
        List<String> remoteVersions = nodeVersionUrls(remote);
        List<String> localVersions = nodeVersionUrls(local);
        if (!localVersions.isEmpty()
                && remoteVersions.size() > localVersions.size()
                && remoteUrl.equals(remoteVersions.get(remoteVersions.size() - 1))
                && isUrlPrefix(localVersions, remoteVersions)) {
            return true;
        }
        return localVersions.isEmpty() && remoteVersions.isEmpty() && isLocalAssetUrl(local);
    }

    /** 只把云端的媒体字段并到本地节点上，其余字段（位置、标题、提示词）沿用本地。 */
    private ProjectDtos.NodeView withRemoteMedia(ProjectDtos.NodeView local, ProjectDtos.NodeView remote) {
        if (!(local.data() instanceof java.util.Map<?, ?> localData)
                || !(remote.data() instanceof java.util.Map<?, ?> remoteData)) {
            return remote;
        }
        Map<String, Object> data = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : localData.entrySet()) {
            if (entry.getKey() instanceof String key) {
                data.put(key, entry.getValue());
            }
        }
        for (String field : MEDIA_FIELDS) {
            if (remoteData.containsKey(field)) {
                data.put(field, remoteData.get(field));
            }
        }
        // 有些老快照只把状态放在节点顶层，data 里没有：补一份，保持卡片状态与产物一致
        if (!remoteData.containsKey("status") && remote.status() != null && !remote.status().isBlank()) {
            data.put("status", remote.status());
        }
        String status = remote.status() == null || remote.status().isBlank() ? local.status() : remote.status();
        return new ProjectDtos.NodeView(local.key(), local.type(), local.title(), local.x(), local.y(),
                local.width(), local.height(), local.zIndex(), status, data);
    }

    /** 节点 data.versions 里的地址列表（多版本），按画布顺序返回。 */
    private List<String> nodeVersionUrls(ProjectDtos.NodeView node) {
        if (!(node.data() instanceof java.util.Map<?, ?> data)
                || !(data.get("versions") instanceof List<?> items)) {
            return List.of();
        }
        List<String> urls = new ArrayList<>(items.size());
        for (Object item : items) {
            String url = item instanceof java.util.Map<?, ?> map && map.get("url") instanceof String text
                    ? text : "";
            urls.add(url);
        }
        return urls;
    }

    /** 节点 data.assetId（素材入库后的 id），没有或解析不出来返回 null。 */
    private Long nodeAssetId(ProjectDtos.NodeView node) {
        if (!(node.data() instanceof java.util.Map<?, ?> data)) {
            return null;
        }
        Object raw = data.get("assetId");
        if (raw instanceof Number number) {
            return number.longValue();
        }
        if (raw instanceof String text) {
            try {
                return Long.valueOf(text.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    /** local 是否是 remote 的前缀（按版本地址逐项比）。 */
    private boolean isUrlPrefix(List<String> local, List<String> remote) {
        if (local.size() > remote.size()) {
            return false;
        }
        for (int i = 0; i < local.size(); i++) {
            if (!local.get(i).equals(remote.get(i))) {
                return false;
            }
        }
        return true;
    }

    private String nodeUrl(ProjectDtos.NodeView node) {
        if (!(node.data() instanceof java.util.Map<?, ?> data)) {
            return null;
        }
        Object url = data.get("url");
        return url instanceof String text ? text : null;
    }

    /** 解绑：清掉映射、停掉桥接。云端项目与快照保留不动。 */
    @PostMapping("/unbind")
    public ApiResponse<Void> unbind(@RequestBody UnbindRequest req) {
        long userId = SecurityUtils.currentUserId();
        Project project = projectMapper.selectById(req.projectId());
        if (project == null || !String.valueOf(userId).equals(String.valueOf(project.getUserId()))) {
            throw BizException.notFound("项目");
        }
        for (Canvas canvas : canvasesOf(project.getId())) {
            bridgeService.stopBridge(canvas.getId());
            if (canvas.getCloudCanvasId() != null) {
                // updateById 会忽略 null 字段，清空绑定必须显式 set
                canvasMapper.update(null, Wrappers.<Canvas>lambdaUpdate()
                        .eq(Canvas::getId, canvas.getId())
                        .set(Canvas::getCloudCanvasId, null));
            }
        }
        projectMapper.update(null, Wrappers.<Project>lambdaUpdate()
                .eq(Project::getId, project.getId())
                .set(Project::getCloudProjectId, null));
        return ApiResponse.ok();
    }

    private List<Canvas> canvasesOf(Long projectId) {
        return canvasMapper.selectList(new LambdaQueryWrapper<Canvas>()
                .eq(Canvas::getProjectId, projectId)
                .eq(Canvas::getDeleted, 0)
                .orderByAsc(Canvas::getId));
    }

    /** 启动时扫描已绑定的画布，自动恢复桥接（断电重启后不用重新绑定）。 */
    @org.springframework.context.event.EventListener(
            org.springframework.boot.context.event.ApplicationReadyEvent.class)
    public void resumeBridgesOnBoot() {
        if (!client.configured()) {
            return; // 云端还没配：不拉桥接，避免空转重试；配置保存成功后会再次调用
        }
        try {
            List<Project> projects = projectMapper.selectList(new LambdaQueryWrapper<Project>()
                    .eq(Project::getDeleted, 0)
                    .isNotNull(Project::getCloudProjectId));
            List<long[]> pairs = new ArrayList<>();
            for (Project project : projects) {
                for (Canvas canvas : canvasesOf(project.getId())) {
                    if (canvas.getCloudCanvasId() != null) {
                        pairs.add(new long[]{canvas.getId(), canvas.getCloudCanvasId()});
                    }
                }
            }
            if (!pairs.isEmpty()) {
                bridgeService.startAll(pairs);
                // 进入协同（op 在线）时固定「先拉云端、再推本地」：启动恢复不能先推，
                // 否则断线期间别人推到云端的内容会被本机的旧整图盖掉。
                // 放后台执行：拉取走 HTTP，不能卡住应用启动。
                for (long[] pair : pairs) {
                    try {
                        syncService.pullThenPushAsync(pair[0]);
                    } catch (Exception ignored) {
                        // 单张画布失败不影响其它画布
                    }
                }
                log.info("启动时恢复云桥接 {} 张画布，按「先拉后推」对齐", pairs.size());
            }
        } catch (Exception ex) {
            log.warn("启动恢复云桥接失败: {}", ex.getMessage());
        }
    }
}
