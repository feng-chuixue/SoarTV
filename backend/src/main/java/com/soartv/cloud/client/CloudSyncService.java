package com.soartv.cloud.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.soartv.config.AppProperties;
import com.soartv.project.CanvasTombstoneService;
import com.soartv.project.ProjectDtos;
import com.soartv.project.ProjectService;
import com.soartv.project.entity.Canvas;
import com.soartv.project.entity.Project;
import com.soartv.project.mapper.CanvasMapper;
import com.soartv.project.mapper.ProjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Conditional;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import jakarta.annotation.PreDestroy;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * 本地 → 云端的快照同步器。
 *
 * <p>纪律只有一条：**本地库先落盘，云端只是迟到几秒的备份**。所以这里是「尽力推送」——
 * 推送失败不报错给用户（编辑不受影响），进退避重试；退避上限 30 秒，避免一次网络抖动被放大。
 *
 * <p>推送时机：
 * <ul>
 *   <li>保存事件（{@link CanvasSavedEvent}）后去抖 8 秒，连续编辑合并成一次快照；</li>
 *   <li>每 5 分钟兜底扫一次 pending 队列（事件丢了也不会永久漏推）。</li>
 * </ul>
 */
@Service
@Conditional(CloudSyncAvailable.class)
public class CloudSyncService {

    private static final Logger log = LoggerFactory.getLogger(CloudSyncService.class);
    private static final long RETRY_BASE_MILLIS = 2000;
    private static final long RETRY_MAX_MILLIS = 30000;
    private static final int MAX_ATTEMPTS = 8;

    private final AppProperties properties;
    private final CloudSyncClient client;
    private final CanvasMapper canvasMapper;
    private final ProjectMapper projectMapper;
    private final ProjectService projectService;
    private final CanvasTombstoneService tombstoneService;
    private final ObjectMapper objectMapper;
    private final ScheduledExecutorService executor;

    /** canvasId → 连续失败次数；成功后清零移除。 */
    private final Map<Long, Integer> failures = new ConcurrentHashMap<>();
    /** canvasId → 去抖任务句柄，重复保存时取消旧任务换新的。 */
    private final Map<Long, ScheduledFuture<?>> pending = new ConcurrentHashMap<>();

    /** 桥接服务：用于保存推快照前等待 op 静默窗口（ObjectProvider 避免与桥接互相依赖）。 */
    private final org.springframework.beans.factory.ObjectProvider<CloudBridgeService> bridgeProvider;

    public CloudSyncService(AppProperties properties, CloudSyncClient client, CanvasMapper canvasMapper,
                            ProjectMapper projectMapper, ProjectService projectService,
                            CanvasTombstoneService tombstoneService, ObjectMapper objectMapper,
                            org.springframework.beans.factory.ObjectProvider<CloudBridgeService> bridgeProvider) {
        this.properties = properties;
        this.client = client;
        this.canvasMapper = canvasMapper;
        this.projectMapper = projectMapper;
        this.projectService = projectService;
        this.tombstoneService = tombstoneService;
        this.objectMapper = objectMapper;
        this.bridgeProvider = bridgeProvider;
        this.executor = new ScheduledThreadPoolExecutor(1, r -> {
            Thread thread = new Thread(r, "cloud-sync");
            thread.setDaemon(true);
            return thread;
        });
    }

    /** 事务提交后才排队：保证推送读到的版本一定已落盘。 */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onCanvasSaved(CanvasSavedEvent event) {
        schedule(event.canvasId(), debounceMillis());
    }

    /** 保存后延迟推送（分钟级）：保存只保证本地落库，云端快照由这里批量合并推送。 */
    public void schedulePushAfterSave(long canvasId) {
        schedule(canvasId, pushDelayMillis());
    }

    private long pushDelayMillis() {
        long minutes = properties.getCloudSync().getPushDelayMinutes();
        return Math.max(60_000L, (minutes <= 0 ? 2 : minutes) * 60_000L);
    }

    /** 兜底扫描：每 2 分钟找一次「本地版本 != 已推云端版本」的画布，补推一版。 */
    @Scheduled(fixedDelay = 120_000L)
    public void sweepDirtyCanvases() {
        try {
            java.util.List<Canvas> canvases = canvasMapper.selectList(
                    new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<Canvas>()
                            .isNotNull(Canvas::getCloudCanvasId)
                            .ne(Canvas::getDeleted, 1));
            for (Canvas canvas : canvases) {
                Integer local = canvas.getVersion();
                Integer pushed = canvas.getCloudPushedVersion();
                if (local != null && !local.equals(pushed == null ? -1 : pushed)) {
                    pushImmediately(canvas.getId());
                }
            }
        } catch (Exception ignored) {
            // 扫描失败下一轮再试
        }
    }

    /** 绑定云端后立即推一版初始快照，不等去抖 / 兜底扫描。 */
    public void pushImmediately(long canvasId) {
        executor.execute(() -> pushNow(canvasId));
    }

    /** 去抖：同一张画布连续保存只推最后一版。 */
    private void schedule(long canvasId, long delayMillis) {
        ScheduledFuture<?> previous = pending.remove(canvasId);
        if (previous != null) {
            previous.cancel(false);
        }
        pending.put(canvasId, executor.schedule(() -> {
            pending.remove(canvasId);
            pushNow(canvasId);
        }, delayMillis, TimeUnit.MILLISECONDS));
    }

    private void pushNow(long canvasId) {
        // 云端连接没配好（设置页还没填地址/账号）：静默跳过，配好后会因新保存事件再次触发
        if (!client.configured()) {
            return;
        }
        Canvas canvas = canvasMapper.selectById(canvasId);
        // 已删除 / 没绑云端 / 关闭了同步：都不推
        if (canvas == null || canvas.getDeleted() != null && canvas.getDeleted() == 1) {
            return;
        }
        if (canvas.getCloudCanvasId() == null) {
            return;
        }
        int attempts = failures.getOrDefault(canvasId, 0);
        try {
            // 云端有别人推过的内容（分叉）：先自动融合，再推合并结果
            mergeWithCloudIfDiverged(canvasId, canvas);
            long cloudCanvasId = canvas.getCloudCanvasId();
            // 云端版本号统一用「云端最新 + 1」生成（单调递增），本地 canvas.version 只做本地乐观锁，
            // 两套编号彻底解耦——不会再出现本地 263 / 云端 264 这种错位导致的假冲突。
            Integer latestVersion = null;
            try {
                com.fasterxml.jackson.databind.JsonNode latest = client.latestSnapshot(cloudCanvasId);
                if (latest != null && latest.hasNonNull("version")) {
                    latestVersion = latest.path("version").asInt();
                }
            } catch (Exception ignored) {
                // 拉不到最新版本（网络问题）按 0 起步，交给推送结果判断
            }
            int latest = latestVersion == null ? 0 : latestVersion;
            int version = latest + 1;
            // 保存瞬间的竞态：本机可能还有刚收到的 op 没应用完，等一个短静默窗口再取整图
            awaitOpQuietWindow(canvasId);
            String payload = buildPayload(canvasId);
            int nodeCount = countNodes(payload);
            CloudSyncClient.PushResult pushed = client.pushSnapshotWithBase(
                    cloudCanvasId, version, payload, nodeCount, latest);
            if (!pushed.accepted() && pushed.stale()) {
                // 云端在检查之后又被别人推过：重新取最新再推一次
                Integer newest = null;
                try {
                    com.fasterxml.jackson.databind.JsonNode latestNow = client.latestSnapshot(cloudCanvasId);
                    if (latestNow != null && latestNow.hasNonNull("version")) {
                        newest = latestNow.path("version").asInt();
                    }
                } catch (Exception ignored) {
                    // 拉不到就按原版本再试
                }
                int retryBase = newest == null ? latest : newest;
                int retryVersion = retryBase + 1;
                CloudSyncClient.PushResult retried = client.pushSnapshotWithBase(
                        cloudCanvasId, retryVersion, payload, nodeCount, retryBase);
                if (!retried.accepted()) {
                    if (retried.stale()) {
                        throw new com.soartv.common.BizException(com.soartv.common.ErrorCode.CANVAS_VERSION_CONFLICT,
                                "云端已有更新的版本（v" + retried.reason().substring(6) + "），请先载入最新再编辑");
                    }
                    throw new IllegalStateException("云端快照推送被拒绝，重推仍失败");
                }
                version = retryVersion;
            } else if (!pushed.accepted()) {
                throw new IllegalStateException("云端快照推送被拒绝：" + pushed.reason());
            }
            failures.remove(canvasId);
            canvas.setCloudVersion(version);
            canvas.setCloudPushedVersion(canvas.getVersion());
            canvasMapper.updateById(canvas);
            log.debug("快照已推送 canvas={} cloudCanvas={} version={}", canvasId, cloudCanvasId, version);
        } catch (Exception ex) {
            int next = attempts + 1;
            failures.put(canvasId, next);
            if (next > MAX_ATTEMPTS) {
                // 8 连败后放弃本次版本，等下一次保存重新开始。本地数据没有丢，只是云端旧了。
                failures.remove(canvasId);
                log.warn("快照推送放弃 canvas={} 等待下次保存: {}", canvasId, ex.getMessage());
                return;
            }
            long delay = Math.min(RETRY_MAX_MILLIS, RETRY_BASE_MILLIS * (1L << Math.min(next, 5)));
            log.info("快照推送失败 canvas={} 第{}次，{}ms 后重试: {}", canvasId, next, delay, ex.getMessage());
            schedule(canvasId, delay);
        }
    }

    /**
     * 同步推送（保存路径调用）：云端已配置且画布已绑定时必须成功。
     *
     * <p>失败直接抛异常，让调用方（saveGraph）的事务回滚——「同步失败不保存」，
     * 本地永远只是云端的一份副本，不会出现本地有、云端没有的内容。
     */
    public void pushNowSync(long canvasId) {
        if (!client.configured()) {
            return;
        }
        Canvas canvas = canvasMapper.selectById(canvasId);
        if (canvas == null || canvas.getDeleted() != null && canvas.getDeleted() == 1) {
            return;
        }
        if (canvas.getCloudCanvasId() == null) {
            return;
        }
        try {
            // 推之前先融合云端分叉（与后台推送同一规则），绝不直接覆盖别人内容
            mergeWithCloudIfDiverged(canvasId, canvas);
            long cloudCanvasId = canvas.getCloudCanvasId();
            // 云端版本号统一用「云端最新 + 1」生成（单调递增），本地 canvas.version 只做本地乐观锁，
            // 两套编号彻底解耦——不会再出现本地 263 / 云端 264 这种错位导致的假冲突。
            Integer latestVersion = null;
            try {
                com.fasterxml.jackson.databind.JsonNode latest = client.latestSnapshot(cloudCanvasId);
                if (latest != null && latest.hasNonNull("version")) {
                    latestVersion = latest.path("version").asInt();
                }
            } catch (Exception ignored) {
                // 拉不到最新版本（网络问题）按 0 起步，交给推送结果判断
            }
            int latest = latestVersion == null ? 0 : latestVersion;
            int version = latest + 1;
            // 保存瞬间的竞态：本机可能还有刚收到的 op 没应用完，等一个短静默窗口再取整图
            awaitOpQuietWindow(canvasId);
            String payload = buildPayload(canvasId);
            int nodeCount = countNodes(payload);
            CloudSyncClient.PushResult pushed = client.pushSnapshotWithBase(
                    cloudCanvasId, version, payload, nodeCount, latest);
            if (!pushed.accepted() && pushed.stale()) {
                // 云端在检查之后又被别人推过：重新取最新再推一次
                Integer newest = null;
                try {
                    com.fasterxml.jackson.databind.JsonNode latestNow = client.latestSnapshot(cloudCanvasId);
                    if (latestNow != null && latestNow.hasNonNull("version")) {
                        newest = latestNow.path("version").asInt();
                    }
                } catch (Exception ignored) {
                    // 拉不到就按原版本再试
                }
                int retryBase = newest == null ? latest : newest;
                int retryVersion = retryBase + 1;
                CloudSyncClient.PushResult retried = client.pushSnapshotWithBase(
                        cloudCanvasId, retryVersion, payload, nodeCount, retryBase);
                if (!retried.accepted()) {
                    if (retried.stale()) {
                        throw new com.soartv.common.BizException(com.soartv.common.ErrorCode.CANVAS_VERSION_CONFLICT,
                                "云端已有更新的版本（v" + retried.reason().substring(6) + "），请先载入最新再编辑");
                    }
                    throw new IllegalStateException("云端快照推送被拒绝，重推仍失败");
                }
                version = retryVersion;
            } else if (!pushed.accepted()) {
                throw new IllegalStateException("云端快照推送被拒绝：" + pushed.reason());
            }
            failures.remove(canvasId);
            canvas.setCloudVersion(version);
            canvas.setCloudPushedVersion(canvas.getVersion());
            canvas.setSyncBase(buildSyncBase(canvasId));
            canvasMapper.updateById(canvas);
            log.debug("保存时同步云端成功 canvas={} cloudCanvas={} version={}", canvasId, cloudCanvasId, version);
        } catch (com.soartv.common.BizException ex) {
            // 业务异常原样抛出：409（云端已有别人新版本）要让前端走冲突流程，
            // 不能被下面的包装吞成 500「服务器开小差了」。
            throw ex;
        } catch (Exception ex) {
            log.warn("保存时同步云端失败 canvas={}: {}", canvasId, ex.getMessage());
            throw new IllegalStateException("同步到云端失败，本次保存已取消：" + ex.getMessage(), ex);
        }
    }

    /** 当前本地各节点的内容时间戳快照（同步成功后存为下一次的基线）。 */
    private String buildSyncBase(long canvasId) {
        try {
            Canvas canvas = canvasMapper.selectById(canvasId);
            ProjectDtos.CanvasDetail detail = projectService.getCanvas(ownerId(canvas), canvasId);
            ObjectNode base = objectMapper.createObjectNode();
            for (ProjectDtos.NodeView node : detail.nodes()) {
                long ts = objectMapper.valueToTree(node.data()).path("updatedAt").asLong(0);
                base.put(node.key(), ts);
            }
            return objectMapper.writeValueAsString(base);
        } catch (Exception ex) {
            return null;
        }
    }

    /** 云房间历史太旧（resync=true）：直接拉云端最新整图覆盖本地，补上漏掉的实时 op。 */
    public void pullLatest(long canvasId) {
        try {
            Canvas canvas = canvasMapper.selectById(canvasId);
            if (canvas == null || canvas.getCloudCanvasId() == null) {
                return;
            }
            JsonNode latest = client.latestSnapshot(canvas.getCloudCanvasId());
            if (latest == null) {
                return;
            }
            JsonNode payloadNode = latest.path("payload");
            JsonNode payload = payloadNode.isTextual() ? objectMapper.readTree(payloadNode.asText()) : payloadNode;
            if (!payload.path("nodes").isArray()) {
                return;
            }
            java.util.List<ProjectDtos.NodeView> nodes = objectMapper.convertValue(
                    payload.path("nodes"), new com.fasterxml.jackson.core.type.TypeReference<java.util.List<ProjectDtos.NodeView>>() { });
            java.util.List<ProjectDtos.EdgeView> edges = objectMapper.convertValue(
                    payload.path("edges"), new com.fasterxml.jackson.core.type.TypeReference<java.util.List<ProjectDtos.EdgeView>>() { });
            Long owner = ownerId(canvas);
            String viewport = payload.path("viewport").isMissingNode() || payload.path("viewport").isNull()
                    ? null : (payload.path("viewport").isValueNode() ? payload.path("viewport").asText()
                    : objectMapper.writeValueAsString(payload.path("viewport")));
            projectService.saveGraph(owner, canvasId,
                    new ProjectDtos.SaveGraphRequest(nodes, edges, viewport, null), false);
            canvas.setCloudVersion(latest.path("version").asInt(0));
            canvasMapper.updateById(canvas);
            log.info("云房间历史过期，已拉取最新整图 canvas={} nodes={}", canvasId, nodes.size());
        } catch (Exception ex) {
            log.warn("拉取最新整图失败 canvas={}: {}", canvasId, ex.getMessage());
        }
    }

    /**
     * 自动融合：云端版本比本地 base 新（说明别人推过内容）时，把本地与云端合并。
     *
     * <p>规则（保守合并，宁多留不误删）：
     * <ul>
     *   <li>两边新增的节点都保留（并集）；</li>
     *   <li>同一个节点两边内容不同 → 保留本地版为主，云端版作为「（云端版）」副本节点；</li>
     *   <li>删除不参与合并：单边删除的节点会保留（避免两边来回删/复活打架）。</li>
     * </ul>
     */
    private void mergeWithCloudIfDiverged(long canvasId, Canvas canvas) {
        if (canvas.getCloudCanvasId() == null) {
            return;
        }
        try {
            JsonNode latest = client.latestSnapshot(canvas.getCloudCanvasId());
            if (latest == null) {
                return;
            }
            int cloudVersion = latest.path("version").asInt(0);
            int baseVersion = canvas.getCloudVersion() == null ? 0 : canvas.getCloudVersion();
            if (cloudVersion <= baseVersion) {
                return;
            }
            JsonNode payloadNode = latest.path("payload");
            JsonNode payload = payloadNode.isTextual() ? objectMapper.readTree(payloadNode.asText()) : payloadNode;
            if (!payload.path("nodes").isArray()) {
                return;
            }
            java.util.List<ProjectDtos.NodeView> cloudNodes = objectMapper.convertValue(
                    payload.path("nodes"), new com.fasterxml.jackson.core.type.TypeReference<java.util.List<ProjectDtos.NodeView>>() { });
            java.util.List<ProjectDtos.EdgeView> cloudEdges = objectMapper.convertValue(
                    payload.path("edges"), new com.fasterxml.jackson.core.type.TypeReference<java.util.List<ProjectDtos.EdgeView>>() { });
            Long owner = ownerId(canvas);
            ProjectDtos.CanvasDetail local = projectService.getCanvas(owner, canvasId);
            // 上次同步时各节点的内容时间戳基线
            java.util.Map<String, Long> syncBase = new java.util.HashMap<>();
            if (canvas.getSyncBase() != null && !canvas.getSyncBase().isBlank()) {
                try {
                    JsonNode baseNode = objectMapper.readTree(canvas.getSyncBase());
                    baseNode.fields().forEachRemaining(e -> syncBase.put(e.getKey(), e.getValue().asLong(0)));
                } catch (Exception ignored) {
                    // 基线解析失败：按“都没改”处理
                }
            }
            java.util.List<ProjectDtos.NodeView> merged = new java.util.ArrayList<>(local.nodes());
            java.util.Map<String, ProjectDtos.NodeView> localByKey = new java.util.HashMap<>();
            java.util.Set<String> keys = new java.util.HashSet<>();
            for (ProjectDtos.NodeView node : local.nodes()) {
                localByKey.put(node.key(), node);
                keys.add(node.key());
            }
            int conflicts = 0;
            for (ProjectDtos.NodeView cloudNode : cloudNodes) {
                if (cloudNode.key() == null) {
                    continue;
                }
                ProjectDtos.NodeView localNode = localByKey.get(cloudNode.key());
                if (localNode == null) {
                    // 云端新增（本地没有）：并集保留
                    merged.add(cloudNode);
                    keys.add(cloudNode.key());
                    continue;
                }
                String a = objectMapper.writeValueAsString(localNode);
                String b = objectMapper.writeValueAsString(cloudNode);
                if (a.equals(b)) {
                    continue;
                }
                JsonNode localData = objectMapper.valueToTree(localNode.data());
                JsonNode cloudData = objectMapper.valueToTree(cloudNode.data());
                long localTs = localData.path("updatedAt").asLong(0);
                long cloudTs = cloudData.path("updatedAt").asLong(0);
                long baseTs = syncBase.getOrDefault(localNode.key(), 0L);
                if (baseTs == 0) {
                    // 没有同步基线（老数据/刚升级/首次同步）：按时间戳直接比，绝不建副本，
                    // 避免把“本地本来就没改”误判成两边都改（历史副本就是这么来的）。
                    if (cloudTs > localTs) {
                        for (int i = 0; i < merged.size(); i++) {
                            if (localNode.key().equals(merged.get(i).key())) {
                                merged.set(i, cloudNode);
                                break;
                            }
                        }
                    }
                    continue;
                }
                boolean localChanged = localTs != baseTs;
                boolean cloudChanged = cloudTs != baseTs;
                if (!localChanged && !cloudChanged) {
                    continue; // 仅位置等非内容差异：保留本地
                }
                if (!localChanged) {
                    // 只有云端改过：用云端覆盖本地
                    for (int i = 0; i < merged.size(); i++) {
                        if (localNode.key().equals(merged.get(i).key())) {
                            merged.set(i, cloudNode);
                            break;
                        }
                    }
                    continue;
                }
                if (!cloudChanged) {
                    // 只有本地改过：保留本地（推送阶段上传云端）
                    continue;
                }
                // 两边都改过：融合——本地保留 + 云端版副本
                String copyKey = cloudNode.key() + "-cloud";
                if (!keys.contains(copyKey)) {
                    String title = (cloudNode.title() == null || cloudNode.title().isBlank()
                            ? cloudNode.type() : cloudNode.title()) + "（云端版）";
                    merged.add(new ProjectDtos.NodeView(copyKey, cloudNode.type(), title,
                            cloudNode.x() + 48, cloudNode.y() + 48, cloudNode.width(), cloudNode.height(),
                            cloudNode.zIndex(), cloudNode.status(), cloudNode.data()));
                    keys.add(copyKey);
                    conflicts++;
                }
            }
            // 边：并集（本地 + 云端）
            java.util.List<ProjectDtos.EdgeView> mergedEdges = new java.util.ArrayList<>(local.edges());
            java.util.Set<String> edgeKeys = new java.util.HashSet<>();
            for (ProjectDtos.EdgeView edge : local.edges()) {
                edgeKeys.add(edge.key());
            }
            for (ProjectDtos.EdgeView edge : cloudEdges) {
                if (edge.key() != null && !edgeKeys.contains(edge.key())) {
                    mergedEdges.add(edge);
                    edgeKeys.add(edge.key());
                }
            }
            if (merged.size() == local.nodes().size() && mergedEdges.size() == local.edges().size()) {
                canvas.setCloudVersion(cloudVersion);
                canvas.setSyncBase(buildSyncBase(canvasId));
                canvasMapper.updateById(canvas);
                return;
            }
            String viewport = local.canvas() == null ? null : local.canvas().viewport();
            projectService.saveGraph(owner, canvasId,
                    new ProjectDtos.SaveGraphRequest(merged, mergedEdges, viewport, null), false);
            canvas.setCloudVersion(cloudVersion);
            canvas.setSyncBase(buildSyncBase(canvasId));
            canvasMapper.updateById(canvas);
            log.info("云端分叉已自动融合 canvas={} 本地节点={} 合并后={} 冲突副本={}",
                    canvasId, local.nodes().size(), merged.size(), conflicts);
        } catch (Exception ex) {
            log.warn("自动融合失败 canvas={}: {}", canvasId, ex.getMessage());
        }
    }

    /**
     * 连接云端/启动时用：本地自上次推送后没改过就不推（避免无意义地不断推进云端版本，
     * 抬高协作者保存时的冲突门槛）。真有改动才走一次异步推送。
     */
    public void pushIfChanged(long canvasId) {
        if (!client.configured()) {
            return;
        }
        Canvas canvas = canvasMapper.selectById(canvasId);
        if (canvas == null || canvas.getCloudCanvasId() == null) {
            return;
        }
        int localVersion = canvas.getVersion() == null ? 0 : canvas.getVersion();
        int pushedVersion = canvas.getCloudPushedVersion() == null ? -1 : canvas.getCloudPushedVersion();
        if (localVersion == pushedVersion) {
            return;
        }
        pushImmediately(canvasId);
    }

    /** 保存推快照前等一个 op 静默窗口（≤600ms）：避免用落后一拍的本地视图覆盖对方刚改的节点。 */
    private void awaitOpQuietWindow(long canvasId) {
        try {
            CloudBridgeService bridge = bridgeProvider.getIfAvailable();
            if (bridge == null) {
                return;
            }
            long last = bridge.lastRemoteOpMillis(canvasId);
            if (last <= 0) {
                return;
            }
            long quiet = System.currentTimeMillis() - last;
            if (quiet < 400) {
                Thread.sleep(Math.min(400 - quiet, 600));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception ignored) {
            // 拿不到桥接状态就正常推
        }
    }

    /** 5 分钟兜底：把所有失败过的画布再排一次队，防事件丢失导致永久漏推。 */
    @Scheduled(fixedDelay = 300000L)
    public void sweepFailures() {
        for (Long canvasId : failures.keySet()) {
            executor.execute(() -> pushNow(canvasId));
        }
    }

    /** 从本地库读整图，形状与 /api/projects/canvas/{id}/graph 的保存入参一致。 */
    private String buildPayload(long canvasId) throws Exception {
        Canvas canvas = canvasMapper.selectById(canvasId);
        ProjectDtos.CanvasDetail detail = projectService.getCanvas(ownerId(canvas), canvasId);
        ObjectNode payload = objectMapper.createObjectNode();
        payload.set("nodes", objectMapper.valueToTree(detail.nodes()));
        payload.set("edges", objectMapper.valueToTree(detail.edges()));
        if (canvas.getViewport() != null && !canvas.getViewport().isBlank()) {
            payload.set("viewport", objectMapper.readTree(canvas.getViewport()));
        }
        // 墓碑随快照一起上云：对端对齐时先删后补，删除才能真正传播，
        // 而不是「一端删掉、另一端对齐又补回来」来回污染（只补不删是历史缺陷）。
        ObjectNode tombstones = objectMapper.createObjectNode();
        tombstones.set("nodes", objectMapper.valueToTree(
                tombstoneService.deletedKeys(canvasId, CanvasTombstoneService.KIND_NODE)));
        tombstones.set("edges", objectMapper.valueToTree(
                tombstoneService.deletedKeys(canvasId, CanvasTombstoneService.KIND_EDGE)));
        payload.set("tombstones", tombstones);
        return objectMapper.writeValueAsString(payload);
    }

    /**
     * getCanvasDetail 需要一个 userId 做权限校验。同步器跑在本地后端进程里，
     * 没有登录上下文，直接用项目 owner 的身份读——绑定云端的项目一定是本机用户自己的。
     */
    private Long ownerId(Canvas canvas) {
        if (canvas == null || canvas.getProjectId() == null) {
            return null;
        }
        Project project = projectMapper.selectById(canvas.getProjectId());
        return project == null ? null : project.getUserId();
    }

    private int countNodes(String payload) {
        try {
            JsonNode nodes = objectMapper.readTree(payload).path("nodes");
            return nodes.isArray() ? nodes.size() : 0;
        } catch (Exception ex) {
            return 0;
        }
    }

    private long debounceMillis() {
        return Math.max(1000, properties.getCloudSync().getPushDebounceMillis());
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdownNow();
    }
}
