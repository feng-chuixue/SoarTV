package com.soartv.cloud.client;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.soartv.common.ApiResponse;
import com.soartv.common.BizException;
import com.soartv.common.ErrorCode;
import com.soartv.project.entity.Canvas;
import com.soartv.project.entity.Project;
import com.soartv.project.mapper.CanvasMapper;
import com.soartv.project.mapper.ProjectMapper;
import com.soartv.security.SecurityUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Conditional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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

    private final ProjectMapper projectMapper;
    private final CanvasMapper canvasMapper;
    private final CloudSyncClient client;
    private final CloudSyncService syncService;
    private final CloudBridgeService bridgeService;
    private final CloudSyncSettings settings;
    private final ObjectMapper objectMapper;

    public CloudBindController(ProjectMapper projectMapper, CanvasMapper canvasMapper,
                               CloudSyncClient client, CloudSyncService syncService,
                               CloudBridgeService bridgeService, CloudSyncSettings settings,
                               ObjectMapper objectMapper) {
        this.projectMapper = projectMapper;
        this.canvasMapper = canvasMapper;
        this.client = client;
        this.syncService = syncService;
        this.bridgeService = bridgeService;
        this.settings = settings;
        this.objectMapper = objectMapper;
    }

    public record BindRequest(Long projectId, Long cloudProjectId) {
    }

    public record UnbindRequest(Long projectId) {
    }

    public record CloudConfigRequest(String url, String username, String password) {
    }

    public record QuickConnectRequest(Long projectId, String url) {
    }

    /** 默认云端地址：用户已部署的官方云端，前端可不传 url。 */
    private static final String DEFAULT_CLOUD_URL = "https://soarapi.nmhmt.com";

    /**
     * 为「本地用户名」派生一个稳定的云端密码：同一用户名在任意机器上都得到同一密码，
     * 使得两台机器用同一本地账号即可自动登录同一云端账号、进入同一项目（无需邀请码）。
     * 仅用于云端静默建号，不是高安全场景；用户也可在设置页改成自己的账号密码。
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
     * 一键云端协同：用本地用户名静默注册/登录云端，保存连接配置，并把当前项目同步到云端。
     *
     * <p>账号规则：云端用户名 = 本地用户名，密码由用户名派生（见 {@link #derivedPassword}）。
     * 因此两台机器用同一本地账号即可落到同一云端账号，看到同一批云端项目，同名画布按名称对齐后
     * 自动桥接——用户全程不用注册、不用填账号密码、不用邀请码。
     */
    @PostMapping("/quick-connect")
    public ApiResponse<Map<String, Object>> quickConnect(@RequestBody QuickConnectRequest req) {
        String localUsername = SecurityUtils.currentUser().username();
        if (localUsername == null || localUsername.isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "本地账号无用户名，无法启用云端协同");
        }
        String url = (req.url() == null || req.url().isBlank()) ? DEFAULT_CLOUD_URL : req.url().trim();
        String cloudPassword = derivedPassword(localUsername);

        // 先把配置切到目标账号（清掉旧 token），随后验证账号是否可用
        try {
            settings.update(url, localUsername, cloudPassword);
        } catch (Exception ex) {
            throw new BizException(ErrorCode.BAD_REQUEST, "保存云端连接失败：" + ex.getMessage());
        }

        if (!client.canLogin()) {
            // 登录不上：可能是没注册，也可能是同名账号用了别的密码。先尝试静默注册
            try {
                client.register(localUsername, cloudPassword, localUsername);
            } catch (Exception regEx) {
                throw new BizException(ErrorCode.BAD_REQUEST,
                        "云端账号「" + localUsername + "」已存在但密码不匹配，无法自动接入。"
                                + "请先在云端用该账号登录确认，或联系管理员。详情：" + regEx.getMessage());
            }
            if (!client.canLogin()) {
                throw new BizException(ErrorCode.BAD_REQUEST, "云端账号注册成功但登录失败，请稍后重试");
            }
        }

        // 账号就绪：绑定当前项目（内部会建云端项目/画布、推首版快照、拉起实时桥接）
        if (req.projectId() == null) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("configured", true);
            out.put("cloudUsername", localUsername);
            out.put("projectId", null);
            return ApiResponse.ok(out);
        }
        Project localProject = projectMapper.selectById(req.projectId());
        if (localProject == null) {
            throw BizException.notFound("项目");
        }
        // 复用云端同名项目：第二台机器用同账号进来时，落到同一个云端项目，同名画布才能桥接
        Long cloudProjectId = null;
        try {
            JsonNode projects = client.listProjects();
            if (projects != null && projects.path("records").isArray()) {
                for (JsonNode item : projects.path("records")) {
                    if (localProject.getName().equals(item.path("name").asText())) {
                        cloudProjectId = item.path("id").asLong();
                        break;
                    }
                }
            }
        } catch (Exception ex) {
            log.warn("查询云端同名项目失败，将新建: {}", ex.getMessage());
        }
        Map<String, Object> bound = bind(new BindRequest(req.projectId(), cloudProjectId)).data();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("configured", true);
        out.put("cloudUsername", localUsername);
        out.putAll(bound);
        return ApiResponse.ok(out);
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
        try {
            JsonNode cloudCanvases = client.listCanvases(cloudProjectId);
            if (cloudCanvases != null && cloudCanvases.isArray()) {
                for (JsonNode item : cloudCanvases) {
                    cloudCanvasIds.put(item.path("name").asText(""), item.path("id").asLong());
                }
            }
        } catch (Exception ex) {
            throw new BizException(ErrorCode.BAD_REQUEST, "读取云端画布列表失败: " + ex.getMessage());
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

        // 绑定完成：立即推初始快照 + 拉起实时桥接（失败不回滚绑定，桥接会自动重连）
        for (Map<String, Object> cv : result) {
            long canvasId = ((Number) cv.get("canvasId")).longValue();
            long cloudCanvasId = ((Number) cv.get("cloudCanvasId")).longValue();
            syncService.pushImmediately(canvasId);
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
                canvas.setCloudCanvasId(null);
                canvasMapper.updateById(canvas);
            }
        }
        project.setCloudProjectId(null);
        projectMapper.updateById(project);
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
                log.info("启动时恢复云桥接 {} 张画布", pairs.size());
            }
        } catch (Exception ex) {
            log.warn("启动恢复云桥接失败: {}", ex.getMessage());
        }
    }
}
