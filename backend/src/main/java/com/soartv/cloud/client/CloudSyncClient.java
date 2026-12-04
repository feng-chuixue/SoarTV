package com.soartv.cloud.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Conditional;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * 本地后端 → 云端的 HTTP 客户端。
 *
 * <p>只封装四个动作：登录、推快照、拉快照、列云端项目。认证用云端账号换 access token，
 * 过期就重新登录（桌面端把账号密码放在本机配置里，浏览器标签页登录的是本地系统，两者互不相干）。
 */
@Component
@Conditional(CloudSyncAvailable.class)
public class CloudSyncClient {

    private static final Logger log = LoggerFactory.getLogger(CloudSyncClient.class);

    private final CloudSyncSettings settings;
    private final ObjectMapper objectMapper;
    private final HttpClient http;

    private volatile String accessToken;
    private volatile long tokenExpiresAt;

    public CloudSyncClient(CloudSyncSettings settings, ObjectMapper objectMapper) {
        this.settings = settings;
        this.objectMapper = objectMapper;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
        // 账号/地址被改：旧 token 作废，下次请求用新凭据重登
        settings.addListener(() -> {
            accessToken = null;
            tokenExpiresAt = 0;
        });
    }

    /** 云端连接是否已配置（设置页保存或启动配置注入）。 */
    public boolean configured() {
        return settings.configured();
    }

    /** 保存配置后立刻试登录，失败把原因抛给上层展示。 */
    public void testLogin() throws Exception {
        accessToken = null;
        tokenExpiresAt = 0;
        ensureToken();
    }

    /**
     * 静默注册云端账号（一键云端协同用）。注册接口公开、不校验身份，成功后云端即返回会话 token。
     * 用户名撞名时云端返回 4xx，由上层判断是「已注册可直接登录」还是真失败。
     */
    public void register(String username, String password, String nickname) throws Exception {
        String base = settings.url();
        if (base == null || base.isBlank()) {
            throw new CloudSyncException("云端地址未配置");
        }
        String body = objectMapper.writeValueAsString(java.util.Map.of(
                "username", username,
                "password", password,
                "nickname", nickname == null || nickname.isBlank() ? username : nickname));
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(base + "/api/auth/register"))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        JsonNode root = objectMapper.readTree(response.body());
        if (response.statusCode() >= 400 || root.path("code").asInt(-1) != 0) {
            throw new CloudSyncException("云端注册失败：" + root.path("message").asText("HTTP " + response.statusCode()));
        }
        // 注册成功：云端直接返回会话，缓存 token 省一次登录往返
        JsonNode session = root.path("data");
        if (session != null && !session.isMissingNode() && session.has("accessToken")) {
            accessToken = session.path("accessToken").asText();
            tokenExpiresAt = System.currentTimeMillis()
                    + Math.max(60, session.path("expiresIn").asLong(1800) - 60) * 1000L;
            log.info("云端静默注册成功 user={}", username);
        }
    }

    /** 尝试用当前配置登录；能登录返回 true，账号/密码不对返回 false（不抛异常）。 */
    public boolean canLogin() {
        try {
            testLogin();
            return true;
        } catch (Exception ex) {
            return false;
        }
    }

    /** 推一版快照。返回 true 表示云端确认写入（含重复跳过）。 */
    /** 推送结果：reason 里 stale:版本号 表示云端已有更新版本、duplicate 表示同版本已存在。 */
    public record PushResult(int version, boolean accepted, String reason) {
        public boolean stale() {
            return reason != null && reason.startsWith("stale:");
        }

        /** 版本号已被占用（内容不同）：换一个更大的版本号重推即可。 */
        public boolean duplicate() {
            return "duplicate".equals(reason);
        }
    }

    public boolean pushSnapshot(long cloudCanvasId, int version, String payload, int nodeCount) throws Exception {
        return pushSnapshotWithBase(cloudCanvasId, version, payload, nodeCount, null).accepted();
    }

    /** 条件推送：baseVersion = 本地记录的上次同步版本，云端最新不一致时拒绝（防静默覆盖）。 */
    public PushResult pushSnapshotWithBase(long cloudCanvasId, int version, String payload, int nodeCount,
                                           Integer baseVersion) throws Exception {
        java.util.Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("version", version);
        body.put("payload", payload);
        body.put("nodeCount", nodeCount);
        if (baseVersion != null) {
            body.put("baseVersion", baseVersion);
        }
        JsonNode data = call("PUT", "/api/cloud/canvas/" + cloudCanvasId + "/snapshot",
                objectMapper.writeValueAsString(body));
        if (data == null || data.isNull()) {
            return new PushResult(version, true, null);
        }
        return new PushResult(version, data.path("accepted").asBoolean(true),
                data.path("reason").isMissingNode() ? null : data.path("reason").asText(null));
    }

    /** 拉最新快照，换机恢复 / 新设备初始化用。云端没有快照时返回 null。 */
    public JsonNode latestSnapshot(long cloudCanvasId) throws Exception {
        JsonNode data = call("GET", "/api/cloud/canvas/" + cloudCanvasId + "/snapshot/latest", null);
        return data == null || data.isNull() || data.isMissingNode() ? null : data;
    }

    /** 云端历史版本列表（不含 payload），按新到旧。 */
    public JsonNode listSnapshots(long cloudCanvasId, int limit) throws Exception {
        return call("GET", "/api/cloud/canvas/" + cloudCanvasId + "/snapshots?limit=" + limit, null);
    }

    /** 云端历史版本分页列表（不含 payload），第 1 页是最新的一批。 */
    public JsonNode listSnapshotsPage(long cloudCanvasId, int page, int size) throws Exception {
        return call("GET", "/api/cloud/canvas/" + cloudCanvasId
                + "/snapshots/page?page=" + Math.max(1, page) + "&size=" + Math.max(1, size), null);
    }

    /** 云端某一版快照（含 payload），用于恢复历史版本。 */
    public JsonNode snapshotVersion(long cloudCanvasId, int version) throws Exception {
        return call("GET", "/api/cloud/canvas/" + cloudCanvasId + "/snapshot/" + version, null);
    }

    /** 云端项目列表（自己的），绑定 / 恢复入口用。 */
    public JsonNode listProjects() throws Exception {
        return call("GET", "/api/projects?page=1&size=100", null);
    }

    /** 在云端建项目（绑定「本地已有项目」时用），返回云端项目 id。 */
    public long createProject(String name, String description) throws Exception {
        String body = objectMapper.writeValueAsString(java.util.Map.of(
                "name", name,
                "description", description == null ? "" : description));
        JsonNode data = call("POST", "/api/projects", body);
        if (data == null || data.path("id").isMissingNode()) {
            throw new IllegalStateException("云端建项目失败：" + data);
        }
        return data.path("id").asLong();
    }

    /** 在云端建画布，返回云端画布 id。 */
    public long createCanvas(long cloudProjectId, String name) throws Exception {
        String body = objectMapper.writeValueAsString(java.util.Map.of("name", name));
        JsonNode data = call("POST", "/api/projects/" + cloudProjectId + "/canvases", body);
        if (data == null || data.path("id").isMissingNode()) {
            throw new IllegalStateException("云端建画布失败：" + data);
        }
        return data.path("id").asLong();
    }

    /** 云端画布列表（绑定时按名称对齐用）。 */
    public JsonNode listCanvases(long cloudProjectId) throws Exception {
        return call("GET", "/api/projects/" + cloudProjectId + "/canvases", null);
    }

    /** 云端画布改名：尽量同步，云端不支持时由调用方忽略。 */
    public JsonNode renameCanvas(long cloudCanvasId, String name) throws Exception {
        return call("PATCH", "/api/canvases/" + cloudCanvasId,
                objectMapper.writeValueAsString(java.util.Map.of("name", name)));
    }

    /** 删除云端画布（本地删画布时同步，避免下次列表同步又把它补回来）。 */
    public void deleteCanvas(long cloudCanvasId) throws Exception {
        call("DELETE", "/api/canvases/" + cloudCanvasId, null);
    }

    /** 项目所有者生成/重置邀请码（云端 /api/invites/create）。 */
    public JsonNode createInvite(long cloudProjectId, String role, boolean reset) throws Exception {
        String body = objectMapper.writeValueAsString(java.util.Map.of(
                "projectId", cloudProjectId,
                "role", role == null ? "EDITOR" : role,
                "reset", reset));
        return call("POST", "/api/invites/create", body);
    }

    /** 查询项目当前邀请码（云端 /api/invites/current），没有返回 null。 */
    public JsonNode currentInvite(long cloudProjectId) throws Exception {
        return call("GET", "/api/invites/current?projectId=" + cloudProjectId, null);
    }

    /** 用自己的云端账号凭邀请码申请加入项目（云端 /api/invites/join，返回 status=JOINED/PENDING）。 */
    public JsonNode joinInvite(String code) throws Exception {
        String body = objectMapper.writeValueAsString(java.util.Map.of("code", code));
        return call("POST", "/api/invites/join", body);
    }

    /** 申请人轮询自己的加入状态（云端 /api/invites/join-status）。 */
    public JsonNode joinStatus(String code) throws Exception {
        String encoded = java.net.URLEncoder.encode(code, java.nio.charset.StandardCharsets.UTF_8);
        return call("GET", "/api/invites/join-status?code=" + encoded, null);
    }

    /** 项目所有者查看待审批的加入申请（云端 /api/invites/requests）。 */
    public JsonNode joinRequests(long cloudProjectId) throws Exception {
        return call("GET", "/api/invites/requests?projectId=" + cloudProjectId, null);
    }

    /** 批准 / 拒绝一条加入申请（云端 /api/invites/requests/{id}/approve|reject）。 */
    public JsonNode decideJoinRequest(long requestId, boolean approve) throws Exception {
        return call("POST", "/api/invites/requests/" + requestId + (approve ? "/approve" : "/reject"), "{}");
    }

    /** 云端项目成员列表（成员面板用）。 */
    public JsonNode projectMembers(long cloudProjectId) throws Exception {
        return call("GET", "/api/projects/" + cloudProjectId + "/members", null);
    }

    /** 把某个成员移出云端项目（踢出协作）。 */
    public void removeProjectMember(long cloudProjectId, long memberUserId) throws Exception {
        call("DELETE", "/api/projects/" + cloudProjectId + "/members/" + memberUserId, null);
    }

    /** 云端协同票据（桥接 WS 握手用），绑定了 canvasId 的短时 token。 */
    public JsonNode collabTicket(long cloudCanvasId) throws Exception {
        JsonNode data = call("POST", "/api/canvases/" + cloudCanvasId + "/collab-ticket", "{}");
        if (data == null || data.path("ticket").isMissingNode()) {
            throw new CloudSyncException("云端协同票据获取失败：" + data);
        }
        return data;
    }

    private JsonNode call(String method, String path, String body) throws Exception {
        String base = settings.url();
        if (base == null || base.isBlank()) {
            throw new IllegalStateException("云端地址未配置（设置 → 共享 → 云端连接）");
        }
        String url = base.endsWith("/") ? base.substring(0, base.length() - 1) + path : base + path;
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(url))
                // 保存路径在事务里同步推云，这个超时直接决定数据库写锁会被占多久：
                // 60 秒太长，会把并发的保存/任务状态更新一起拖成锁超时。
                .timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/json");
        if (body != null) {
            builder.method(method, HttpRequest.BodyPublishers.ofString(body));
        } else {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        }

        HttpResponse<String> response = sendWithAuth(builder);
        if (response.statusCode() == 401) {
            // token 过期：强制重登一次再试，仍失败就把错误抛出去（上层退避重试）
            accessToken = null;
            response = sendWithAuth(builder);
        }
        if (response.statusCode() >= 400) {
            throw new CloudSyncException("云端请求失败 " + response.statusCode() + " " + path
                    + ": " + truncate(response.body()));
        }
        JsonNode root = objectMapper.readTree(response.body());
        if (root.path("code").asInt(-1) != 0) {
            throw new CloudSyncException("云端返回错误 " + root.path("code").asInt() + ": " + root.path("message").asText());
        }
        return root.path("data");
    }

    private HttpResponse<String> sendWithAuth(HttpRequest.Builder builder) throws Exception {
        String token = ensureToken();
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private synchronized String ensureToken() throws Exception {
        if (accessToken != null && System.currentTimeMillis() < tokenExpiresAt) {
            return accessToken;
        }
        String url = settings.url();
        String username = settings.username();
        if (url == null || url.isBlank() || username == null || username.isBlank()) {
            throw new CloudSyncException("云端连接未配置（地址/账号为空）");
        }
        String body = objectMapper.writeValueAsString(java.util.Map.of(
                "username", username,
                "password", settings.password() == null ? "" : settings.password()));
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url + "/api/auth/login"))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        JsonNode root = objectMapper.readTree(response.body());
        if (response.statusCode() != 200 || root.path("code").asInt(-1) != 0) {
            throw new CloudSyncException("云端登录失败：" + root.path("message").asText("HTTP " + response.statusCode()));
        }
        JsonNode session = root.path("data");
        accessToken = session.path("accessToken").asText();
        // 提前 60 秒过期，避免边界竞态
        tokenExpiresAt = System.currentTimeMillis()
                + Math.max(60, session.path("expiresIn").asLong(1800) - 60) * 1000L;
        log.info("云端登录成功 user={}", session.path("user").path("username").asText(""));
        return accessToken;
    }

    private String truncate(String value) {
        if (value == null) {
            return "";
        }
        return value.length() > 200 ? value.substring(0, 200) + "…" : value;
    }

    /** 让上层能区分「云端的问题」和「本地的问题」，决定要不要退避重试。 */
    public static class CloudSyncException extends RuntimeException {
        public CloudSyncException(String message) {
            super(message);
        }
    }
}
