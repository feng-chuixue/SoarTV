package com.soartv.cloud.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.soartv.collab.CanvasCollabHub;
import com.soartv.job.RemoteJobMirror;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Conditional;
import org.springframework.stereotype.Service;

import jakarta.annotation.PreDestroy;
import java.net.URI;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 桌面 ↔ 云实时协同桥接器。
 *
 * <p>让两台互不相通的桌面机，通过云端房间共享同一张画布的实时编辑。设计要点：
 *
 * <ul>
 *   <li><b>双身份</b>：对本机 Hub 是旁听者（{@link CanvasCollabHub.RoomListener}，只收本机成员
 *       产生的事件）；对云端房间是一个普通 WS 客户端（票据登录，clientId = bridge-机器号）。</li>
 *   <li><b>op 流向</b>：本机成员编辑 → Hub 广播 → 监听器 → 转发云端 → 云端定 seq →
 *       广播到所有桥接器/云端浏览器 → 对端桥接器 {@code ingestRemoteOp} 注入本地房间（重拿本地 seq）。
 *       云端 Hub 广播时排除发送者，加上 ingest 不触发监听器，两边都不会形成回环。</li>
 *   <li><b>生成状态</b>：{@code t=node}（开始 / 进度 / 完成 / 失败 / 取消）走同一条桥接，
 *       但进的是云端的 node 通道，不占 op 序号——生成发生在发起端本机后端，
 *       不转发的话对端节点永远等不到产物（本类旧版只转 op/presence，正是漏了这一路）。</li>
 *   <li><b>不做权威</b>：桥接器不理解 op 内容，也不落库——画布真相仍在各自本地库，
 *       由快照同步器兜底收敛。两台机器同时改同一字段，后到云端者胜（字段级 last-write-wins），
 *       和局域网同屏的语义一致。</li>
 *   <li><b>presence 直通</b>：光标/选区转发到云端并注入本地， clientId 加 "cloud:" 前缀
 *       避免和本机标签页冲突；本机的 join/leave 不转发（桥接器本身就代表这台机器在线）。</li>
 *   <li><b>自愈</b>：断线 2s→30s 退避重连，重连带 since=云端 seq 补发；ping 心跳防被
 *       云端 75 秒空闲清扫踢掉。</li>
 * </ul>
 *
 * <p>画布绑定关系存本地库（canvas.cloud_canvas_id / project.cloud_project_id），
 * 由绑定接口维护；应用启动时扫描已绑画布自动拉起桥接。
 */
@Service
@Conditional(CloudSyncAvailable.class)
public class CloudBridgeService {

    private static final Logger log = LoggerFactory.getLogger(CloudBridgeService.class);

    private static final long RETRY_BASE_MILLIS = 2000;
    private static final long RETRY_MAX_MILLIS = 30000;
    private static final long PING_INTERVAL_MILLIS = 20000;

    private final CloudSyncSettings settings;
    private final CloudSyncClient client;
    private final CanvasCollabHub hub;
    private final RemoteJobMirror remoteJobMirror;
    private final ObjectMapper objectMapper;
    /** 快照同步器：桥接连上云端后主动推一次本地快照（条件推送，云端有别人版本会拒绝）。 */
    private final org.springframework.beans.factory.ObjectProvider<CloudSyncService> cloudSyncProvider;
    private final ScheduledExecutorService executor;
    /**
     * 票据请求 + WebSocket 握手都是阻塞 IO（票据超时 60s、握手 15s），必须离开调度线程：
     * 调度线程还要跑所有画布的 ping，被一次慢请求占住就会让全部桥接被云端 75s 空闲清扫踢掉。
     */
    private final java.util.concurrent.ExecutorService ioPool;
    /** 全进程复用同一个 HttpClient：每次重连都 new 会持续泄漏 selector 线程与连接池。 */
    private final java.net.http.HttpClient httpClient;
    private final Path machineIdFile;

    /** localCanvasId → 桥接连接。绑定时创建，解绑时关闭。 */
    private final Map<Long, Bridge> bridges = new ConcurrentHashMap<>();
    /** 本机画布最近一次收到云端 op 的时间：保存推快照前等一个静默窗口，避免用落后一拍的视图覆盖对方刚改的内容。 */
    private final Map<Long, Long> lastRemoteOpMillis = new ConcurrentHashMap<>();

    public CloudBridgeService(CloudSyncSettings settings, CloudSyncClient client,
                              CanvasCollabHub hub, RemoteJobMirror remoteJobMirror,
                              ObjectMapper objectMapper,
                              org.springframework.beans.factory.ObjectProvider<CloudSyncService> cloudSyncProvider) {
        this.settings = settings;
        this.client = client;
        this.hub = hub;
        this.remoteJobMirror = remoteJobMirror;
        this.objectMapper = objectMapper;
        this.cloudSyncProvider = cloudSyncProvider;
        this.executor = Executors.newScheduledThreadPool(1, r -> {
            Thread thread = new Thread(r, "cloud-bridge");
            thread.setDaemon(true);
            return thread;
        });
        this.ioPool = Executors.newFixedThreadPool(2, r -> {
            Thread thread = new Thread(r, "cloud-bridge-io");
            thread.setDaemon(true);
            return thread;
        });
        this.httpClient = java.net.http.HttpClient.newHttpClient();
        String dataDir = System.getenv("SOARTV_DATA_DIR");
        this.machineIdFile = Path.of((dataDir == null || dataDir.isBlank()
                ? System.getProperty("user.home") + "/.soartv" : dataDir), "machine-id");
        // 云端地址/账号被改：断开所有桥接，等待绑定侧的下一次重连（桥接内部自带退避重试）
        settings.addListener(() -> {
            for (Long canvasId : bridges.keySet().toArray(new Long[0])) {
                Bridge bridge = bridges.get(canvasId);
                if (bridge != null) {
                    bridge.stop();
                }
            }
            bridges.clear();
        });
    }

    /** 每台机器一个稳定 id：云端 clientId 用它区分来源，也用于部署侧排查。 */
    public String machineId() {
        try {
            if (Files.exists(machineIdFile)) {
                String id = Files.readString(machineIdFile, StandardCharsets.UTF_8).trim();
                if (!id.isBlank()) {
                    return id;
                }
            }
            String id = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
            Files.createDirectories(machineIdFile.getParent());
            Files.writeString(machineIdFile, id, StandardCharsets.UTF_8);
            return id;
        } catch (Exception e) {
            return "unknown" + Integer.toHexString(hashCode());
        }
    }

    /**
     * 实时协同开关（app.cloud-bridge.enabled，默认关闭）。
     *
     * <p>关闭原因：op 流里不带画布身份，旧客户端把 A 画布的节点 op 发到 B 画布的云端房间时，
     * 本机桥接会如实注入 B 画布，造成跨画布污染（18:00 那次「廖」多出 L33 的 115 个节点）。
     * 关闭后同步只走「保存推云 + 打开拉云」的快照链路，云端快照是唯一权威。
     */
    private volatile boolean bridgeEnabled = true;

    @org.springframework.beans.factory.annotation.Value("${app.cloud-bridge.enabled:true}")
    public void setBridgeEnabled(boolean enabled) {
        this.bridgeEnabled = enabled;
    }

    /** 绑定关系生效后调用：为一张画布拉起桥接（已在桥接中且云端 id 未变则忽略）。 */
    public void startBridge(long localCanvasId, long cloudCanvasId) {
        if (!bridgeEnabled) {
            return;
        }
        bridges.compute(localCanvasId, (id, existing) -> {
            if (existing != null && existing.cloudCanvasId == cloudCanvasId) {
                return existing;
            }
            if (existing != null) {
                // 同一张本地画布改绑到另一张云端画布：旧连接还在按旧 id 收发，
                // 必须停掉重建，否则 op 会被旧桥接按旧画布身份转发。
                existing.stop();
            }
            Bridge bridge = new Bridge(id, cloudCanvasId);
            bridge.start();
            return bridge;
        });
    }

    public void stopBridge(long localCanvasId) {
        Bridge bridge = bridges.remove(localCanvasId);
        if (bridge != null) {
            bridge.stop();
        }
    }

    public boolean isBridging(long localCanvasId) {
        Bridge bridge = bridges.get(localCanvasId);
        return bridge != null && bridge.connected.get();
    }

    /** 本机是否有任意画布桥接在线——素材上云的触发条件之一（协作者要从云存储拉素材）。 */
    public boolean isAnyBridging() {
        for (Bridge bridge : bridges.values()) {
            if (bridge.connected.get()) {
                return true;
            }
        }
        return false;
    }

    /** 最近一次收到云端 op 的时间（毫秒），没有则 0。 */
    public long lastRemoteOpMillis(long localCanvasId) {
        return lastRemoteOpMillis.getOrDefault(localCanvasId, 0L);
    }

    /** 应用启动 / 绑定后扫描：把所有已绑画布拉起来。 */
    public void startAll(java.util.List<long[]> pairs) {
        for (long[] pair : pairs) {
            startBridge(pair[0], pair[1]);
        }
    }

    @PreDestroy
    public void shutdown() {
        for (Bridge bridge : bridges.values()) {
            bridge.stop();
        }
        bridges.clear();
        executor.shutdownNow();
        ioPool.shutdownNow();
    }

    /* ---------------- 单张画布的桥接连接 ---------------- */

    private final class Bridge implements CanvasCollabHub.RoomListener {

        private final long localCanvasId;
        private final long cloudCanvasId;
        private final String clientId;

        private final AtomicBoolean running = new AtomicBoolean(false);
        private final AtomicBoolean connected = new AtomicBoolean(false);
        /** 票据/握手进行中：避免并发建出两条连接（云端会按相同 clientId 互踢）。 */
        private final AtomicBoolean connecting = new AtomicBoolean(false);
        /** java.net.http.WebSocket 同一时刻只允许一个发送，这里把发送串行化。 */
        private final Object sendLock = new Object();
        private final AtomicReference<WebSocket> ws = new AtomicReference<>();
        /** 别人保存后自动同步的节流时间戳：连续 saved 广播只拉一次。 */
        private volatile long lastSavedPullMillis = 0;
        /** 云端房间 seq：重连时带 since 补发错过的 op。 */
        private final AtomicLong cloudSeq = new AtomicLong(-1);
        private volatile ScheduledFuture<?> pingTask;
        private volatile ScheduledFuture<?> retryTask;
        private volatile String lastError = "";
        private int failures = 0;

        private Bridge(long localCanvasId, long cloudCanvasId) {
            this.localCanvasId = localCanvasId;
            this.cloudCanvasId = cloudCanvasId;
            this.clientId = "bridge-" + machineId();
        }

        synchronized void start() {
            if (!running.compareAndSet(false, true)) {
                return;
            }
            failures = 0;
            hub.addListener(localCanvasId, this);
            connect();
        }

        synchronized void stop() {
            if (!running.compareAndSet(true, false)) {
                return;
            }
            hub.removeListener(localCanvasId, this);
            cancel(pingTask);
            cancel(retryTask);
            WebSocket socket = ws.getAndSet(null);
            if (socket != null) {
                try {
                    socket.sendClose(WebSocket.NORMAL_CLOSURE, "unbind");
                } catch (Exception ignored) {
                    // 已经断了
                }
            }
            connected.set(false);
        }

        private void connect() {
            if (!running.get()) {
                return;
            }
            if (!connecting.compareAndSet(false, true)) {
                // 上一次连接还在取票据/握手：稍后再来，不要并发建出两条连接
                cancel(retryTask);
                retryTask = executor.schedule(this::connect, 300, TimeUnit.MILLISECONDS);
                return;
            }
            ioPool.execute(() -> {
                try {
                    doConnect();
                } catch (Exception ex) {
                    scheduleReconnect(ex.getMessage());
                } finally {
                    connecting.set(false);
                }
            });
        }

        private void doConnect() {
            if (!running.get()) {
                return;
            }
            try {
                JsonNode ticket = client.collabTicket(cloudCanvasId);
                String base = settings.url() == null ? "" : settings.url()
                        .replaceFirst("^http", "ws")
                        .replaceAll("/+$", "");
                if (base.isBlank()) {
                    throw new IllegalStateException("云端地址未配置");
                }
                long since = cloudSeq.get();
                String url = base + "/ws/canvas/" + cloudCanvasId
                        + "?ticket=" + ticket.path("ticket").asText()
                        + "&client=" + clientId
                        + (since > 0 ? "&since=" + since : "");
                WebSocket.Listener listener = new WebSocket.Listener() {
                    private final StringBuilder buffer = new StringBuilder();

                    @Override
                    public CompletionStage<?> onText(WebSocket socket, CharSequence data, boolean last) {
                        buffer.append(data);
                        if (last) {
                            String message = buffer.toString();
                            buffer.setLength(0);
                            try {
                                handleCloudMessage(message);
                            } catch (Exception ex) {
                                log.warn("桥接消息处理失败 canvas={} cloudCanvas={}: {}",
                                        localCanvasId, cloudCanvasId, ex.getMessage());
                            }
                        }
                        socket.request(1);
                        return null;
                    }

                    @Override
                    public CompletionStage<?> onClose(WebSocket socket, int statusCode, String reason) {
                        scheduleReconnect("云端关闭连接 " + statusCode + " " + reason);
                        return null;
                    }

                    @Override
                    public void onError(WebSocket socket, Throwable error) {
                        scheduleReconnect("云端连接错误 " + error.getMessage());
                    }
                };
                WebSocket socket = httpClient.newWebSocketBuilder()
                        .connectTimeout(java.time.Duration.ofSeconds(10))
                        .buildAsync(URI.create(url), listener)
                        .get(15, TimeUnit.SECONDS);
                if (!running.get()) {
                    // 握手期间被解绑/删除画布：别把这条连接留下，否则它会一直挂在云端房间
                    try {
                        socket.sendClose(WebSocket.NORMAL_CLOSURE, "unbind");
                    } catch (Exception ignored) {
                        // 已经断了
                    }
                    return;
                }
                ws.set(socket);
                connected.set(true);
                failures = 0;
                lastError = "";
                startPing();
                log.info("云桥接已连接 canvas={} cloudCanvas={} client={}", localCanvasId, cloudCanvasId, clientId);
                // op 在线（云桥接连上）时固定「先拉云端、再推本地」：
                // 先推会把云端别人的改动整图盖掉（无基线/老数据/断线很久时尤其明显）。
                try {
                    CloudSyncService sync = cloudSyncProvider.getIfAvailable();
                    if (sync != null) {
                        sync.pullThenPush(localCanvasId);
                    }
                } catch (Exception ex) {
                    log.warn("连接后先拉后推失败 canvas={}: {}", localCanvasId, ex.getMessage());
                }
            } catch (Exception ex) {
                scheduleReconnect(ex.getMessage());
            }
        }

        private synchronized void scheduleReconnect(String reason) {
            if (!running.get()) {
                return;
            }
            if (connected.getAndSet(false)) {
                log.warn("云桥接断开 canvas={} cloudCanvas={}: {}", localCanvasId, cloudCanvasId, reason);
            }
            lastError = reason;
            cancel(pingTask);
            WebSocket current = ws.getAndSet(null);
            if (current != null) {
                try {
                    current.abort();
                } catch (Exception ignored) {
                    // 已经断了
                }
            }
            failures++;
            long delay = Math.min(RETRY_BASE_MILLIS * (1L << Math.min(failures, 5)), RETRY_MAX_MILLIS);
            cancel(retryTask);
            retryTask = executor.schedule(this::connect, delay, TimeUnit.MILLISECONDS);
        }

        private synchronized void startPing() {
            cancel(pingTask);
            pingTask = executor.scheduleAtFixedRate(() -> {
                WebSocket socket = ws.get();
                if (socket != null && connected.get()) {
                    sendText(socket, "{\"t\":\"ping\"}");
                }
            }, PING_INTERVAL_MILLIS, PING_INTERVAL_MILLIS, TimeUnit.MILLISECONDS);
        }

        /**
         * 所有出站消息都走这里：java.net.http.WebSocket 不允许在上一次发送完成前再次发送，
         * 并发调用会抛 IllegalStateException 把这条 op 直接丢掉。发送失败则触发重连，
         * 而不是只记一行 warn 让连接「假在线」。
         */
        private void sendText(WebSocket socket, String json) {
            try {
                synchronized (sendLock) {
                    socket.sendText(json, true).whenComplete((ignored, ex) -> {
                        if (ex != null) {
                            scheduleReconnect("发送失败 " + ex.getMessage());
                        }
                    });
                }
            } catch (Exception ex) {
                scheduleReconnect("发送失败 " + ex.getMessage());
            }
        }

        private void cancel(ScheduledFuture<?> task) {
            if (task != null) {
                task.cancel(false);
            }
        }

        /* ---- 云端 → 本机 ---- */

        private void handleCloudMessage(String message) throws Exception {
            JsonNode node = objectMapper.readTree(message);
            String type = node.path("t").asText("");
            switch (type) {
                case "welcome" -> {
                    long welcomeSeq = node.path("seq").asLong(0);
                    long previousSeq = cloudSeq.get();
                    cloudSeq.set(welcomeSeq);
                    boolean resync = node.path("resync").asBoolean(false);
                    if (welcomeSeq < previousSeq) {
                        // 云端 seq 回退（云端重启 / 房间被回收后重建）：本机记录的 since
                        // 比服务端还大，云端既不会补发也不会给 resync，只能主动拉一次最新整图。
                        log.warn("云端房间 seq 回退 canvas={} cloudCanvas={} {} -> {}，重新拉取整图",
                                localCanvasId, cloudCanvasId, previousSeq, welcomeSeq);
                        resync = true;
                    }
                    // 云端历史被裁掉/补发不了（resync=true）：直接拉最新整图，补齐漏掉的实时 op
                    if (resync) {
                        try {
                            CloudSyncService sync = cloudSyncProvider.getIfAvailable();
                            if (sync != null) {
                                sync.pullLatest(localCanvasId);
                            }
                        } catch (Exception ex) {
                            log.warn("resync 拉取失败 canvas={}: {}", localCanvasId, ex.getMessage());
                        }
                    }
                }
                case "op" -> {
                    cloudSeq.set(node.path("seq").asLong(cloudSeq.get()));
                    String from = node.path("from").asText("");
                    if (from.equals(clientId)) {
                        // 理论上云端会排除发送者；防万一自家回环
                        return;
                    }
                    lastRemoteOpMillis.put(localCanvasId, System.currentTimeMillis());
                    JsonNode op = node.get("op");
                    if (op == null || !op.isObject()) {
                        return;
                    }
                    // 画布身份校验：op 里带的是"源画布云端 id"。对不上说明别的画布的内容串进了这个房间
                    // （旧客户端把 A 画布的 op 发到 B 房间），直接丢弃，绝不写进本地画布。
                    long opCanvas = op.path("canvasId").asLong(0);
                    if (opCanvas <= 0 || opCanvas != cloudCanvasId) {
                        // 严格模式：不带画布身份（旧客户端）或身份对不上的 op 一律不注入本地画布，
                        // 宁可少收一次实时改动（保存/打开拉快照会补上），也不能让别的画布内容串进来。
                        log.warn("丢弃跨画布 op：桥接画布 cloudCanvasId={} 收到画布 {} 的 op",
                                cloudCanvasId, opCanvas <= 0 ? "未知" : opCanvas);
                        return;
                    }
                    hub.ingestRemoteOp(localCanvasId, op, "cloud:" + from, userBrief(node));
                }
                case "join" -> {
                    if (!isSelfUserEvent(node)) {
                        hub.ingestBroadcast(localCanvasId, prefixedUserEvent(node, "join"));
                    }
                }
                case "leave" -> {
                    if (!isSelfUserEvent(node)) {
                        hub.ingestBroadcast(localCanvasId, prefixedUserEvent(node, "leave"));
                    }
                }
                case "presence" -> {
                    String from = node.path("clientId").asText("");
                    if (!from.isEmpty() && from.equals(clientId)) {
                        // 云端如果没排除发送者，自己的光标会以 cloud:bridge-xx 的身份回显成本机「幽灵成员」
                        return;
                    }
                    JsonNode user = node.path("user").isObject()
                            ? node.path("user")
                            : objectMapper.createObjectNode();
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("t", "presence");
                    out.put("clientId", "cloud:" + from);
                    out.put("userId", user.path("userId").asLong(0));
                    // 把成员的昵称/颜色一起带给前端，远端光标才画得出来
                    out.put("user", user.isObject() ? user : null);
                    out.put("cursor", node.get("cursor"));
                    out.put("selection", node.path("selection").isArray()
                            ? objectMapper.convertValue(node.path("selection"), java.util.List.class)
                            : java.util.List.of());
                    hub.ingestBroadcast(localCanvasId, out);
                }
                case "node" -> {
                    // node 通道和 op 一样带源画布身份（新版本桥接发送时打标）；
                    // 旧版本不带时放行，避免升级期整个生成状态通道失效。
                    long nodeCanvas = node.path("canvasId").asLong(0);
                    if (nodeCanvas > 0 && nodeCanvas != cloudCanvasId) {
                        log.warn("丢弃跨画布 node：桥接画布 cloudCanvasId={} 收到画布 {} 的状态",
                                cloudCanvasId, nodeCanvas);
                        return;
                    }
                    // 别的机器生成的节点状态/结果：注入本地房间，本机前端才看得到
                    @SuppressWarnings("unchecked")
                    Map<String, Object> out = objectMapper.convertValue(node, Map.class);
                    out.put("t", "node");
                    hub.ingestBroadcast(localCanvasId, out);
                    // 顺手镜像成本地一条只读任务：任务胶囊/任务中心里能看到对方在生成什么，
                    // 不必只盯着节点转圈（任务表、资产都在对方机器上，本机拿不到）
                    remoteJobMirror.mirror(localCanvasId, node.path("nodeKey").asText(""),
                            node.path("status").asText(null),
                            node.path("progress").isNumber() ? node.path("progress").asInt() : null,
                            node.get("data"));
                }
                case "saved" -> {
                    // 对方（或别处）刚保存了一版：立刻把本地拉齐，不必等下一次打开画布。
                    // 节流 8 秒，连续保存只同步一次；本地有未推改动时 pullLatest 会跳过覆盖，
                    // 交给 pushIfChanged 走融合推送，不会把本地编辑删掉。
                    schedulePullAfterRemoteSave();
                }
                case "pong", "error", "evicted" -> {
                    if ("evicted".equals(type)) {
                        log.warn("云桥接被踢 canvas={} cloudCanvas={}: {}",
                                localCanvasId, cloudCanvasId, node.path("message").asText(""));
                        lastError = "被云端踢出：" + node.path("message").asText("");
                    }
                }
                default -> {
                    // 未知消息忽略
                }
            }
        }

        /** 别人保存后的自动同步：先拉云端（本地脏则跳过覆盖），再按内容指纹决定要不要推。 */
        private void schedulePullAfterRemoteSave() {
            long now = System.currentTimeMillis();
            if (now - lastSavedPullMillis < 30000) {
                return;
            }
            lastSavedPullMillis = now;
            executor.execute(() -> {
                CloudSyncService sync = cloudSyncProvider.getIfAvailable();
                if (sync == null) {
                    return;
                }
                try {
                    sync.pullThenPush(localCanvasId);
                } catch (Exception ex) {
                    log.warn("别人保存后自动同步失败 canvas={}: {}", localCanvasId, ex.getMessage());
                }
            });
        }

        private Map<String, Object> userBrief(JsonNode envelope) {
            JsonNode user = envelope.path("user");
            Map<String, Object> brief = new LinkedHashMap<>();
            if (user.isObject()) {
                brief.put("clientId", "cloud:" + user.path("clientId").asText(""));
                brief.put("userId", user.path("userId").asLong(0));
                brief.put("username", user.path("username").asText(""));
                brief.put("nickname", user.path("nickname").asText(""));
                brief.put("color", user.path("color").asText(""));
                brief.put("role", user.path("role").asText(""));
            } else {
                brief.put("clientId", "cloud:unknown");
                brief.put("userId", 0L);
                brief.put("nickname", "云端用户");
                brief.put("color", "#7c9cff");
            }
            return brief;
        }

        private boolean isSelfUserEvent(JsonNode node) {
            String from = node.path("clientId").asText("");
            if (from.isEmpty()) {
                from = node.path("user").path("clientId").asText("");
            }
            return !from.isEmpty() && from.equals(clientId);
        }

        private Map<String, Object> prefixedUserEvent(JsonNode node, String type) {
            JsonNode user = node.path("user");
            Map<String, Object> brief = userBrief(node);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("t", type);
            out.put("clientId", "cloud:" + node.path("clientId").asText(
                    user.isObject() ? user.path("clientId").asText("") : ""));
            out.put("user", brief);
            return out;
        }

        /* ---- 本机 → 云端 ---- */

        @Override
        public void onLocalEvent(long canvasId, String json) {
            WebSocket socket = ws.get();
            if (socket == null || !connected.get()) {
                // 桥没通：本机 op 继续在本地生效（Hub 已广播），云端等快照收敛
                return;
            }
            try {
                JsonNode event = objectMapper.readTree(json);
                String type = event.path("t").asText("");
                if ("op".equals(type)) {
                    JsonNode opNode = event.get("op");
                    long opCanvas = opNode == null ? 0 : opNode.path("canvasId").asLong(0);
                    if (opCanvas > 0 && opCanvas != cloudCanvasId) {
                        log.warn("丢弃跨画布 op（发送）：桥接画布 cloudCanvasId={} 的 op 标记为画布 {}",
                                cloudCanvasId, opCanvas);
                        return;
                    }
                    Map<String, Object> out = new HashMap<>();
                    out.put("t", "op");
                    // 给 op 打上云端画布身份（以桥接绑定为准），云端/对端桥接据此拒绝串房间的内容
                    com.fasterxml.jackson.databind.node.ObjectNode stamped =
                            opNode == null ? null : opNode.deepCopy();
                    if (stamped != null) {
                        stamped.put("canvasId", cloudCanvasId);
                    }
                    out.put("op", stamped);
                    sendText(socket, objectMapper.writeValueAsString(out));
                } else if ("presence".equals(type)) {
                    Map<String, Object> out = new HashMap<>();
                    out.put("t", "presence");
                    out.put("cursor", event.get("cursor"));
                    out.put("selection", event.path("selection").isArray()
                            ? objectMapper.convertValue(event.path("selection"), java.util.List.class)
                            : java.util.List.of());
                    sendText(socket, objectMapper.writeValueAsString(out));
                } else if ("node".equals(type)) {
                    // 生成状态/进度/结果：Hub 已按 2.5s 且值变化节流，这里原样送进云端房间，
                    // 由云端扇出给其他机器的桥接器。不转发的话跨机协作者的节点
                    // 会一直转圈，永远等不到产物。
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("t", "node");
                    for (String key : new String[]{"nodeKey", "status", "progress", "data", "by"}) {
                        JsonNode value = event.get(key);
                        if (value != null && !value.isNull()) {
                            out.put(key, objectMapper.convertValue(value, Object.class));
                        }
                    }
                    if (out.containsKey("nodeKey")) {
                        // 和 op 一样打上云端画布身份：对端桥接据此拒绝别的画布的状态，
                        // 否则 nodeKey 撞车会改错节点、还会建出挂在不存在的节点上的镜像任务。
                        out.put("canvasId", cloudCanvasId);
                        sendText(socket, objectMapper.writeValueAsString(out));
                    }
                }
                // join / leave 不转发：云端视角里这台机器的在线状态由桥接连接本身表示
            } catch (Exception ex) {
                log.warn("桥接转发失败 canvas={}: {}", canvasId, ex.getMessage());
            }
        }
    }

    /* ---- 状态查询（绑定接口用） ---- */

    public record BridgeStatus(boolean bridging, String clientId, String lastError) {
    }

    public BridgeStatus statusOf(long localCanvasId) {
        Bridge bridge = bridges.get(localCanvasId);
        if (bridge == null) {
            return new BridgeStatus(false, "", "");
        }
        return new BridgeStatus(bridge.connected.get(), bridge.clientId, bridge.lastError);
    }
}
