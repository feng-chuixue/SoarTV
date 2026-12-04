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
    /**
     * canvasId → 推送锁。保存路径（同步推）与后台去抖推送可能同时跑，
     * 两边各自「读云端最新 + 1」会撞出同一个版本号（云端返回 duplicate，保存被回滚）。
     * 同一张画布的推送串行化后，版本号每次都是从真正的最新版推出来的。
     */
    private final Map<Long, Object> pushLocks = new ConcurrentHashMap<>();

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

    /**
     * 兜底扫描：每 2 分钟找一次「本地内容指纹 ≠ 上次已推指纹」的画布，补推一版。
     *
     * <p>刻意不看版本号：{@code canvas.version} 是本地写库次数，云端拉取、融合、撤销恢复
     * 都会把它抬高，内容却可能一字未变；按版本号扫会推出大量内容相同的相邻版本。
     * 这里只认规范化内容指纹（{@link SnapshotFingerprint}）。
     */
    @Scheduled(fixedDelay = 120_000L)
    public void sweepDirtyCanvases() {
        try {
            java.util.List<Canvas> canvases = canvasMapper.selectList(
                    new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<Canvas>()
                            .isNotNull(Canvas::getCloudCanvasId)
                            .ne(Canvas::getDeleted, 1));
            for (Canvas canvas : canvases) {
                if (hasUnpushedContentChanges(canvas)) {
                    pushImmediately(canvas.getId());
                }
            }
        } catch (Exception ignored) {
            // 扫描失败下一轮再试
        }
    }

    /**
     * 本地自上次成功推送后，内容是否真的变了。
     *
     * <p>判据只有一条：本地整图指纹 vs {@code canvas.content_hash}（上次推送成功时记下的指纹）。
     * 算不出指纹（DB 读失败 / 老数据还没算过）时按「有改动」处理——宁可多推一版，
     * 也不能静默漏掉改动。
     */
    private boolean hasUnpushedContentChanges(Canvas canvas) {
        try {
            String payload = buildPayload(canvas.getId());
            String local = SnapshotFingerprint.of(objectMapper, payload);
            if (local == null) {
                return true;
            }
            return !local.equals(canvas.getContentHash());
        } catch (Exception ex) {
            return true;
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
            PushOutcome outcome = pushForCanvas(canvasId, canvas);
            failures.remove(canvasId);
            // 只回写同步相关列：canvas 是几分钟前读出的整对象，
            // updateById 会把并发保存抬高的 version 一起盖回旧值（版本号回退）。
            markSynced(canvasId, outcome.version(), outcome.contentHash(), outcome.payload());
            log.debug("快照已推送 canvas={} cloudCanvas={} version={}", canvasId, canvas.getCloudCanvasId(), outcome.version());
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
            PushOutcome outcome = pushForCanvas(canvasId, canvas);
            failures.remove(canvasId);
            markSynced(canvasId, outcome.version(), outcome.contentHash(), outcome.payload());
            log.debug("保存时同步云端成功 canvas={} cloudCanvas={} version={}", canvasId, canvas.getCloudCanvasId(), outcome.version());
        } catch (com.soartv.common.BizException ex) {
            // 业务异常原样抛出：409（云端已有别人新版本）要让前端走冲突流程，
            // 不能被下面的包装吞成 500「服务器开小差了」。
            throw ex;
        } catch (Exception ex) {
            log.warn("保存时同步云端失败 canvas={}: {}", canvasId, ex.getMessage());
            throw new IllegalStateException("同步到云端失败，本次保存已取消：" + ex.getMessage(), ex);
        }
    }

    /**
     * 一次推送的结果：云端版本号 + 推送 payload 的内容指纹 + payload 本身。
     *
     * <p>payload 必须一起带回来：基线（sync_base）只能用「实际推上去的那一份」构建，
     * 重新读库会和推送期间发生的并发保存错位，融合时就会误判「谁改过」。
     */
    private record PushOutcome(int version, String contentHash, String payload) {
    }

    /**
     * 保存路径的推云入口：只有「本地内容相对上次成功推送真的变了」才推。
     *
     * <p>为什么不能直接 pushNowSync：那是无条件推（保存就推），只靠执行层的
     * 「本地 vs 云端」判重兜底——两端内容分叉时它恒判「不同」，于是只改个视口也会推一版。
     * 这里先用 content_hash（上次推送成功时的内容指纹）判一次，没实质改动直接跳过；
     * 与云端的分叉交给拉取/融合收敛，不由「无改动保存」来推。
     */
    public void pushNowSyncIfChanged(long canvasId) {
        if (!client.configured()) {
            return;
        }
        Canvas canvas = canvasMapper.selectById(canvasId);
        if (canvas == null || canvas.getCloudCanvasId() == null) {
            return;
        }
        if (!hasUnpushedContentChanges(canvas)) {
            log.debug("内容未变化，跳过保存时推云 canvas={}", canvasId);
            return;
        }
        pushNowSync(canvasId);
    }

    /**
     * 真正把当前整图推上去（同一画布串行）。
     *
     * <p>推之前先做**内容判重**：本地整图与云端最新一版的规范化指纹一致时，只回写同步状态，
     * 不升版本、不写库。判据只能是内容——版本号会被对齐/拉取/融合 bump，不代表真实改动；
     * 视口（滚动/缩放）从不参与指纹。
     *
     * @return 云端落库的版本号（跳过推送时是云端最新版本）
     */
    private PushOutcome pushForCanvas(long canvasId, Canvas canvas) throws Exception {
        synchronized (lockFor(canvasId)) {
            // 推之前先融合云端分叉（与后台推送同一规则），绝不直接覆盖别人内容。
            // 融合顺手把「云端最新一版」带回来，后面判重与版本号复用，少一次完整快照往返。
            JsonNode latest = mergeWithCloudIfDiverged(canvasId, canvas);
            long cloudCanvasId = canvas.getCloudCanvasId();
            // 保存瞬间的竞态：本机可能还有刚收到的 op 没应用完，等一个短静默窗口再取整图
            awaitOpQuietWindow(canvasId);
            String payload = buildPayload(canvasId);
            String localHash = SnapshotFingerprint.of(objectMapper, payload);
            Integer latestVersion = latest != null && latest.hasNonNull("version")
                    ? latest.path("version").asInt() : null;
            if (localHash != null && latest != null) {
                String cloudHash = SnapshotFingerprint.ofSnapshot(objectMapper, latest);
                if (localHash.equals(cloudHash)) {
                    int current = latestVersion == null ? 0 : latestVersion;
                    log.debug("内容与云端最新一致，跳过推送 canvas={} cloudVersion={}", canvasId, current);
                    return new PushOutcome(current, localHash, payload);
                }
            }
            int version = pushPayload(cloudCanvasId, payload, countNodes(payload), latestVersion);
            return new PushOutcome(version, localHash, payload);
        }
    }

    private Object lockFor(long canvasId) {
        return pushLocks.computeIfAbsent(canvasId, key -> new Object());
    }

    /** 云端最新版本号：null 表示云端还没有快照；网络问题向上抛（交给重试/回滚处理）。 */
    private Integer readLatestVersion(long cloudCanvasId) throws Exception {
        JsonNode latest = client.latestSnapshot(cloudCanvasId);
        if (latest == null || !latest.hasNonNull("version")) {
            return null;
        }
        return latest.path("version").asInt();
    }

    /**
     * 推整图，自动处理两种版本号竞争：
     *
     * <ul>
     *   <li>stale：云端在检查之后又被别人推过 → 用云端最新版本当 base 重推；</li>
     *   <li>duplicate：这个版本号已经被占用（历史上有晚到的旧版本入库、编号错位）→ 继续往上找空位。</li>
     * </ul>
     *
     * <p>旧逻辑把 duplicate 当致命错误直接抛，导致本地保存被整单回滚：
     * 用户看到「保存失败」、刷新后新节点消失，而云端也永远没有这些节点。
     * 这里改成重试，耗尽仍失败才抛，且失败原因明确。
     */
    private int pushPayload(long cloudCanvasId, String payload, int nodeCount, Integer baseVersionHint) throws Exception {
        // 调用方通常刚读过云端最新版本：直接复用，少一次往返（null 才去重读）
        Integer baseVersion = baseVersionHint != null ? baseVersionHint : readLatestVersion(cloudCanvasId);
        int base = baseVersion == null ? 0 : baseVersion;
        int version = base + 1;
        CloudSyncClient.PushResult last = null;
        for (int attempt = 0; attempt < 5; attempt++) {
            CloudSyncClient.PushResult pushed = client.pushSnapshotWithBase(
                    cloudCanvasId, version, payload, nodeCount, base);
            if (pushed.accepted()) {
                return version;
            }
            last = pushed;
            if (pushed.stale()) {
                Integer newest = readLatestVersion(cloudCanvasId);
                if (newest != null) {
                    base = newest;
                }
                version = base + 1;
                continue;
            }
            if (pushed.duplicate()) {
                // 版本号已被占用（内容不同）：先重读云端最新，直接从最新 + 1 推。
                // 只盲目 +1 的话，云端最新已经比 base 大很多时会连续撞号直到耗尽重试次数
                // （这正是「保存一直失败、云端永远收不到新节点」的现场）。
                Integer newest = readLatestVersion(cloudCanvasId);
                if (newest != null && newest >= version) {
                    base = newest;
                    version = newest + 1;
                } else {
                    version += 1;
                }
                continue;
            }
            break;
        }
        String reason = last == null ? "未知原因" : last.reason();
        if (last != null && last.stale()) {
            // 兼容 "stale:123" 与裸 "stale" 两种返回，别让 substring 越界把 409 变成 500
            String detail = reason.startsWith("stale:") ? reason.substring(6) : reason;
            throw new com.soartv.common.BizException(com.soartv.common.ErrorCode.CANVAS_VERSION_CONFLICT,
                    "云端已有更新的版本（v" + detail + "），请先载入最新再编辑");
        }
        throw new IllegalStateException("云端快照推送被拒绝：" + reason);
    }

    /**
     * 各节点的内容指纹基线（同步成功后存为下一次的基线）。
     *
     * <p>以前这里存的是 {@code data.updatedAt}（节点内容时间戳），但时间戳有两个硬伤：
     * 跨机器时钟不可比、且前端一旦在无改动的情况下重新打点就会让「谁改过」误判。
     * 现在只存规范化内容指纹（结构 + 内容，剔除过程量与 UI 状态），与版本号、时间戳彻底解耦。
     */
    private String buildSyncBase(long canvasId, String payload) {
        try {
            String body = payload != null ? payload : buildPayload(canvasId);
            java.util.Map<String, String> base = SnapshotFingerprint.nodeBaselineOf(objectMapper, body);
            return base == null ? null : objectMapper.writeValueAsString(base);
        } catch (Exception ex) {
            return null;
        }
    }

    /**
     * 推送成功后回写同步状态。
     *
     * <p>只 update 同步相关列，不用整行 {@code updateById(canvas)}：那个 canvas 对象可能
     * 是几次阻塞 HTTP 之前读出来的，整行写回会把期间并发保存抬高的 version 覆盖回旧值，
     * 导致版本号回退、兜底扫描误判。
     */
    private void markSynced(long canvasId, int cloudVersion, String contentHash, String payload) {
        try {
            // 本地版本重读：canvas 对象是几次阻塞 HTTP 之前读的，期间可能已经被保存抬高
            Integer localVersion = canvasMapper.selectVersion(canvasId);
            canvasMapper.update(null, com.baomidou.mybatisplus.core.toolkit.Wrappers.<Canvas>lambdaUpdate()
                    .eq(Canvas::getId, canvasId)
                    .set(Canvas::getCloudVersion, cloudVersion)
                    .set(Canvas::getCloudPushedVersion, localVersion)
                    .set(Canvas::getContentHash, contentHash)
                    // 基线必须和 content_hash 同源（同一份 payload），否则融合时会误判谁改过
                    .set(Canvas::getSyncBase, buildSyncBase(canvasId, payload)));
        } catch (Exception ex) {
            log.warn("回写同步状态失败 canvas={}: {}", canvasId, ex.getMessage());
        }
    }

    /** 只推进「本地基础版本 + 合并基线」：自动融合没有产生可落库的内容变化时用。 */
    private void markCloudBase(long canvasId, int cloudVersion) {
        try {
            canvasMapper.update(null, com.baomidou.mybatisplus.core.toolkit.Wrappers.<Canvas>lambdaUpdate()
                    .eq(Canvas::getId, canvasId)
                    .set(Canvas::getCloudVersion, cloudVersion)
                    .set(Canvas::getSyncBase, buildSyncBase(canvasId, null)));
        } catch (Exception ex) {
            log.warn("回写云端基线失败 canvas={}: {}", canvasId, ex.getMessage());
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
            // 进入协同时的第一件事是「拉云端」：内容已经一致就只对齐基础版本，
            // 不再整图覆盖本地——否则每次进画布都白写一次库、白抬一次本地版本。
            String cloudFingerprint = SnapshotFingerprint.ofSnapshot(objectMapper, latest);
            String localFingerprint = localContentFingerprint(canvasId);
            if (cloudFingerprint != null && cloudFingerprint.equals(localFingerprint)) {
                markPulled(canvasId, latest.path("version").asInt(0));
                log.debug("云端与本地内容一致，跳过覆盖 canvas={}", canvasId);
                return;
            }
            // 本地还有未推送的改动：整图覆盖会把它删掉（历史事故：新建节点被云端旧图删掉）。
            // 跳过覆盖，交给保存/推送路径先融合再推。
            if (localFingerprint != null && !localFingerprint.equals(canvas.getContentHash())) {
                log.info("本地有未推送改动，跳过整图覆盖 canvas={}", canvasId);
                return;
            }
            java.util.List<ProjectDtos.NodeView> nodes = objectMapper.convertValue(
                    payload.path("nodes"), new com.fasterxml.jackson.core.type.TypeReference<java.util.List<ProjectDtos.NodeView>>() { });
            java.util.List<ProjectDtos.EdgeView> edges = objectMapper.convertValue(
                    payload.path("edges"), new com.fasterxml.jackson.core.type.TypeReference<java.util.List<ProjectDtos.EdgeView>>() { });
            Long owner = ownerId(canvas);
            ProjectDtos.CanvasDetail local = projectService.getCanvas(owner, canvasId);
            // 防误清空/误删除：云端快照为空、或节点比本地还少时，直接整图覆盖会把
            // 本机断线期间新增的节点物理删除并写墓碑（墓碑还会被推回云端抑制恢复）。
            // 这里宁可不收敛，也不能静默删本地内容；下一次保存/手动对齐会继续尝试。
            if (nodes.isEmpty() && !local.nodes().isEmpty()) {
                log.warn("云端快照为空，拒绝用它覆盖本地画布 canvas={}", canvasId);
                return;
            }
            if (nodes.size() < local.nodes().size()) {
                log.warn("云端快照节点数（{}）少于本地（{}），拒绝整图覆盖 canvas={}",
                        nodes.size(), local.nodes().size(), canvasId);
                return;
            }
            String viewport = payload.path("viewport").isMissingNode() || payload.path("viewport").isNull()
                    ? null : (payload.path("viewport").isValueNode() ? payload.path("viewport").asText()
                    : objectMapper.writeValueAsString(payload.path("viewport")));
            projectService.saveGraph(owner, canvasId,
                    new ProjectDtos.SaveGraphRequest(nodes, edges, viewport, null), false);
            mergeCloudTombstones(canvasId, payload);
            markPulled(canvasId, latest.path("version").asInt(0));
            log.info("已拉取云端最新整图 canvas={} nodes={}", canvasId, nodes.size());
        } catch (Exception ex) {
            log.warn("拉取最新整图失败 canvas={}: {}", canvasId, ex.getMessage());
        }
    }

    /**
     * 进入协同（op 在线 / 桥接连上 / 启动恢复）时的固定顺序：**先拉云端，再推本地**。
     *
     * <p>反过来（先推后拉）在无基线、老数据、断线很久的场景会把云端别人的改动整图盖掉。
     * 先把云端内容吸收进本地，再按内容指纹判断要不要推，才符合「云端是真相、本地是副本」。
     */
    public void pullThenPush(long canvasId) {
        pullLatest(canvasId);
        pushIfChanged(canvasId);
    }

    /** 后台执行「先拉后推」，用于启动恢复等不该被网络请求卡住的入口。 */
    public void pullThenPushAsync(long canvasId) {
        executor.execute(() -> pullThenPush(canvasId));
    }

    /**
     * 刚把云端整图覆盖进本地：本地内容此刻就是云端那一份，content_hash 一并写准，
     * 随后 pushIfChanged 才能直接判定「没有本地改动、不必再推」。
     *
     * <p>注意不能拿它替代融合后的基线：融合后的本地内容通常比云端多（保留了本地未推的改动），
     * 那时写 content_hash 会把没推上去的内容误标成「已同步」。
     */
    /**
     * 云端拉取 / 承接项目后对齐基线：此刻本地内容就是云端这一版。
     *
     * <p>不写这一步的后果：承接来的画布 cloudVersion=0、syncBase=null，
     * 新成员第一次保存会触发「无基线融合」（云端优先覆盖本地），且冲突判断把所有云端节点
     * 都当成「被改过」——409 自动合并永远判成交叉，只能弹「画布已被其他成员修改」。
     */
    public void alignAfterPull(long canvasId, int cloudVersion) {
        markPulled(canvasId, cloudVersion);
    }

    private void markPulled(long canvasId, int cloudVersion) {
        try {
            // 指纹与基线用同一份 payload 算，别分开读两次库（中间可能又有并发保存）
            String payload = buildPayload(canvasId);
            canvasMapper.update(null, com.baomidou.mybatisplus.core.toolkit.Wrappers.<Canvas>lambdaUpdate()
                    .eq(Canvas::getId, canvasId)
                    .set(Canvas::getCloudVersion, cloudVersion)
                    .set(Canvas::getContentHash, SnapshotFingerprint.of(objectMapper, payload))
                    .set(Canvas::getSyncBase, buildSyncBase(canvasId, payload)));
        } catch (Exception ex) {
            log.warn("回写拉取基线失败 canvas={}: {}", canvasId, ex.getMessage());
        }
    }

    /** 云端快照的创建时间；解析失败返回 null（此时墓碑一律按「有效」保守处理）。 */
    public java.time.LocalDateTime snapshotTime(JsonNode latest) {
        if (latest == null) {
            return null;
        }
        String text = latest.path("createdAt").asText("");
        if (text.isBlank()) {
            return null;
        }
        try {
            return java.time.LocalDateTime.parse(text.replace(' ', 'T'));
        } catch (Exception ex) {
            return null;
        }
    }

    /**
     * 相对云端这一版仍然有效的墓碑：删除时间不早于快照创建时间。
     *
     * <p>删除发生在快照之前（墓碑更旧）说明这一版里还有该节点 = 删除之后又被恢复/新建，
     * 旧墓碑不能再拿来删云端节点，否则两端会互相覆盖：一端的旧墓碑把另一端新建的节点删掉，
     * 快照版本也会因为墓碑集合不同而来回膨胀。这类过期墓碑顺手清掉。
     */
    public java.util.Set<String> activeTombstones(long canvasId, String kind, java.time.LocalDateTime snapshotAt) {
        java.util.Map<String, java.time.LocalDateTime> rows = tombstoneService.deletedAtKeys(canvasId, kind);
        java.util.Set<String> active = new java.util.HashSet<>();
        java.util.Set<String> expired = new java.util.HashSet<>();
        for (java.util.Map.Entry<String, java.time.LocalDateTime> entry : rows.entrySet()) {
            java.time.LocalDateTime deletedAt = entry.getValue();
            if (snapshotAt != null && deletedAt != null && deletedAt.isBefore(snapshotAt)) {
                expired.add(entry.getKey());
            } else {
                active.add(entry.getKey());
            }
        }
        if (!expired.isEmpty()) {
            tombstoneService.clearDeleted(canvasId, kind, expired);
            log.info("清理过期{}墓碑 canvas={} 数量={}（删除早于云端快照 {}）",
                    "node".equals(kind) ? "节点" : "连线", canvasId, expired.size(), snapshotAt);
        }
        return active;
    }

    /**
     * 把云端快照里的墓碑并进本地：只增不减；本地仍有该节点/连线的 key 反过来清掉墓碑。
     *
     * <p>拉取只搬节点/连线/视口，不搬墓碑，于是两端墓碑集合永远不同——指纹（含墓碑）
     * 不同，就会每几分钟互相推一版。这里把两边的删除集合合成并集，节点存在优先。
     */
    public void mergeCloudTombstones(long canvasId, JsonNode payload) {
        try {
            JsonNode tombstones = payload.path("tombstones");
            if (!tombstones.isObject()) {
                return;
            }
            Canvas canvas = canvasMapper.selectById(canvasId);
            if (canvas == null) {
                return;
            }
            ProjectDtos.CanvasDetail local = projectService.getCanvas(ownerId(canvas), canvasId);
            java.util.Set<String> localNodes = new java.util.HashSet<>();
            for (ProjectDtos.NodeView node : local.nodes()) {
                if (node.key() != null) {
                    localNodes.add(node.key());
                }
            }
            java.util.Set<String> localEdges = new java.util.HashSet<>();
            for (ProjectDtos.EdgeView edge : local.edges()) {
                if (edge.key() != null) {
                    localEdges.add(edge.key());
                }
            }
            java.util.Set<String> nodeDeletes = new java.util.HashSet<>();
            java.util.Set<String> nodeClears = new java.util.HashSet<>();
            for (JsonNode value : tombstones.path("nodes")) {
                String key = value.asText("");
                if (key.isBlank()) {
                    continue;
                }
                (localNodes.contains(key) ? nodeClears : nodeDeletes).add(key);
            }
            java.util.Set<String> edgeDeletes = new java.util.HashSet<>();
            java.util.Set<String> edgeClears = new java.util.HashSet<>();
            for (JsonNode value : tombstones.path("edges")) {
                String key = value.asText("");
                if (key.isBlank()) {
                    continue;
                }
                (localEdges.contains(key) ? edgeClears : edgeDeletes).add(key);
            }
            if (!nodeDeletes.isEmpty()) {
                tombstoneService.recordDeleted(canvasId, CanvasTombstoneService.KIND_NODE, nodeDeletes);
            }
            if (!edgeDeletes.isEmpty()) {
                tombstoneService.recordDeleted(canvasId, CanvasTombstoneService.KIND_EDGE, edgeDeletes);
            }
            if (!nodeClears.isEmpty()) {
                tombstoneService.clearDeleted(canvasId, CanvasTombstoneService.KIND_NODE, nodeClears);
            }
            if (!edgeClears.isEmpty()) {
                tombstoneService.clearDeleted(canvasId, CanvasTombstoneService.KIND_EDGE, edgeClears);
            }
        } catch (Exception ex) {
            log.warn("合并云端墓碑失败 canvas={}: {}", canvasId, ex.getMessage());
        }
    }

    /**
     * 自动融合：云端版本比本地 base 新（说明别人推过内容）时，把本地与云端合并。
     *
     * <p>规则（保守合并，宁多留不误删）：
     * <ul>
     *   <li>两边新增的节点都保留（并集）；</li>
     *   <li>没有同步基线的节点（首次同步 / 老数据）→ <b>云端优先</b>，直接采用云端那一份；</li>
     *   <li>有基线且两边都改过 → 保留本地版为主，云端版作为「（云端版）」副本节点；</li>
     *   <li>删除不参与合并：单边删除的节点会保留（避免两边来回删/复活打架）。</li>
     * </ul>
     */
    private JsonNode mergeWithCloudIfDiverged(long canvasId, Canvas canvas) {
        if (canvas.getCloudCanvasId() == null) {
            return null;
        }
        try {
            JsonNode latest = client.latestSnapshot(canvas.getCloudCanvasId());
            if (latest == null) {
                return null;
            }
            int cloudVersion = latest.path("version").asInt(0);
            int baseVersion = canvas.getCloudVersion() == null ? 0 : canvas.getCloudVersion();
            if (cloudVersion <= baseVersion) {
                return latest;
            }
            JsonNode payloadNode = latest.path("payload");
            JsonNode payload = payloadNode.isTextual() ? objectMapper.readTree(payloadNode.asText()) : payloadNode;
            if (!payload.path("nodes").isArray()) {
                return latest;
            }
            java.util.List<ProjectDtos.NodeView> cloudNodes = objectMapper.convertValue(
                    payload.path("nodes"), new com.fasterxml.jackson.core.type.TypeReference<java.util.List<ProjectDtos.NodeView>>() { });
            java.util.List<ProjectDtos.EdgeView> cloudEdges = objectMapper.convertValue(
                    payload.path("edges"), new com.fasterxml.jackson.core.type.TypeReference<java.util.List<ProjectDtos.EdgeView>>() { });
            Long owner = ownerId(canvas);
            ProjectDtos.CanvasDetail local = projectService.getCanvas(owner, canvasId);
            // 上次同步时各节点的内容指纹基线。旧格式存的是 data.updatedAt 时间戳，
            // 数字值一律忽略（时间戳跨机器不可比，不能当判据）。
            java.util.Map<String, String> nodeBase = readNodeBaseline(canvas.getSyncBase());
            java.util.List<ProjectDtos.NodeView> merged = new java.util.ArrayList<>(local.nodes());
            java.util.Map<String, ProjectDtos.NodeView> localByKey = new java.util.HashMap<>();
            java.util.Set<String> keys = new java.util.HashSet<>();
            for (ProjectDtos.NodeView node : local.nodes()) {
                localByKey.put(node.key(), node);
                keys.add(node.key());
            }
            int conflicts = 0;
            // 本地删过的节点/连线：云端旧版本里可能还留着，合并时绝不能「补回来」，
            // 否则一次普通保存就会把删除重新推回云端，删除永远不收敛。
            java.time.LocalDateTime snapshotAt = snapshotTime(latest);
            java.util.Set<String> deletedNodes =
                    activeTombstones(canvasId, CanvasTombstoneService.KIND_NODE, snapshotAt);
            java.util.Set<String> deletedEdges =
                    activeTombstones(canvasId, CanvasTombstoneService.KIND_EDGE, snapshotAt);
            // 显式标记「这次合并有没有产生要落库的变化」。不能用「合并前后个数」判断：
            // 「只有云端改过 → 用云端覆盖本地」不会改变元素个数，用个数判会误判成没变化，
            // 于是不落库却把 cloudVersion 推进到云端版本 —— 云端那次修改永久丢失。
            boolean changed = false;
            if (!deletedNodes.isEmpty()) {
                int before = merged.size();
                merged.removeIf(node -> node.key() != null && deletedNodes.contains(node.key()));
                if (merged.size() != before) {
                    changed = true;
                }
            }
            for (ProjectDtos.NodeView cloudNode : cloudNodes) {
                if (cloudNode.key() == null) {
                    continue;
                }
                if (deletedNodes.contains(cloudNode.key())) {
                    // 本地删过：云端这份是旧内容，不并进来
                    continue;
                }
                ProjectDtos.NodeView localNode = localByKey.get(cloudNode.key());
                if (localNode == null) {
                    // 云端新增（本地没有）：并集保留
                    merged.add(cloudNode);
                    keys.add(cloudNode.key());
                    changed = true;
                    continue;
                }
                // 内容指纹一致 = 两边其实是同一份内容（字段顺序、时间戳、状态差异都不算改动）
                String localFp = SnapshotFingerprint.ofNode(objectMapper, localNode);
                String cloudFp = SnapshotFingerprint.ofNode(objectMapper, cloudNode);
                if (localFp != null && localFp.equals(cloudFp)) {
                    continue;
                }
                String baseFp = nodeBase.get(localNode.key());
                if (baseFp == null) {
                    // 这个节点没有同步基线（首次同步 / 老数据 / 刚升级）：本地无法证明自己比云端新，
                    // 按「云端优先」采用云端这一份。云端是真相、本地是副本；这里也绝不建副本
                    // （历史上的「（云端版）」副本就是紧咬「两边都改过」误判出来的）。
                    replaceNode(merged, localNode.key(), cloudNode);
                    changed = true;
                    continue;
                }
                boolean localChanged = !baseFp.equals(localFp);
                boolean cloudChanged = !baseFp.equals(cloudFp);
                if (!localChanged) {
                    // 只有云端改过：用云端覆盖本地
                    changed |= replaceNode(merged, localNode.key(), cloudNode);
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
                    changed = true;
                }
            }
            // 边：并集（本地 + 云端）
            java.util.List<ProjectDtos.EdgeView> mergedEdges = new java.util.ArrayList<>(local.edges());
            java.util.Set<String> edgeKeys = new java.util.HashSet<>();
            for (ProjectDtos.EdgeView edge : local.edges()) {
                edgeKeys.add(edge.key());
            }
            for (ProjectDtos.EdgeView edge : cloudEdges) {
                if (edge.key() == null || deletedEdges.contains(edge.key())
                        || deletedNodes.contains(edge.source()) || deletedNodes.contains(edge.target())) {
                    // 连线本身删过，或任一端是被删的节点：不补
                    continue;
                }
                if (!edgeKeys.contains(edge.key())) {
                    mergedEdges.add(edge);
                    edgeKeys.add(edge.key());
                    changed = true;
                }
            }
            if (!changed) {
                // 没有内容需要合并：只把基线推进到云端版本，不落库
                markCloudBase(canvasId, cloudVersion);
                return latest;
            }
            String viewport = local.canvas() == null ? null : local.canvas().viewport();
            projectService.saveGraph(owner, canvasId,
                    new ProjectDtos.SaveGraphRequest(merged, mergedEdges, viewport, null), false);
            markCloudBase(canvasId, cloudVersion);
            log.info("云端分叉已自动融合 canvas={} 本地节点={} 合并后={} 冲突副本={}",
                    canvasId, local.nodes().size(), merged.size(), conflicts);
            return latest;
        } catch (Exception ex) {
            log.warn("自动融合失败 canvas={}: {}", canvasId, ex.getMessage());
            return null;
        }
    }

    /**
     * 本地整图的内容指纹（与推送 payload 同一口径）；算不出返回 {@code null}。
     *
     * <p>同步状态接口用它回答「云端这一版和本地到底是不是同一份内容」，
     * 前端的自动拉取也因此不再依赖版本号大小。
     */
    public String localContentFingerprint(long canvasId) {
        try {
            return SnapshotFingerprint.of(objectMapper, buildPayload(canvasId));
        } catch (Exception ex) {
            return null;
        }
    }

    /**
     * 内容判据认为「一致」时的保守对齐：只记内容基线，<b>不动 cloudVersion</b>。
     *
     * <p>刻意不推进 cloudVersion：一旦推进，下次保存时「云端版本 > 本地基础」不成立，
     * 融合会被跳过；万一这次「一致」是判据误判，就会用本地旧内容直接覆盖云端。
     * 不推进的话最多多跑一次融合判定，代价只是一次云端最新版本读取。
     */
    public void alignContentBaseline(long canvasId) {
        try {
            String payload = buildPayload(canvasId);
            canvasMapper.update(null, com.baomidou.mybatisplus.core.toolkit.Wrappers.<Canvas>lambdaUpdate()
                    .eq(Canvas::getId, canvasId)
                    .set(Canvas::getContentHash, SnapshotFingerprint.of(objectMapper, payload))
                    .set(Canvas::getSyncBase, buildSyncBase(canvasId, payload)));
        } catch (Exception ex) {
            log.warn("对齐内容基线失败 canvas={}: {}", canvasId, ex.getMessage());
        }
    }

    /** 上次同步的节点内容指纹基线；旧格式（数字时间戳）直接忽略，返回空基线。 */
    private java.util.Map<String, String> readNodeBaseline(String syncBase) {
        java.util.Map<String, String> base = new java.util.HashMap<>();
        if (syncBase == null || syncBase.isBlank()) {
            return base;
        }
        try {
            objectMapper.readTree(syncBase).fields().forEachRemaining(entry -> {
                if (entry.getValue().isTextual()) {
                    base.put(entry.getKey(), entry.getValue().asText());
                }
            });
        } catch (Exception ignored) {
            // 基线解析失败：按「没有基线」处理
        }
        return base;
    }

    /** 用云端那份替换合并列表里的本地节点；返回是否真的替换了。 */
    private boolean replaceNode(java.util.List<ProjectDtos.NodeView> merged, String key, ProjectDtos.NodeView replacement) {
        for (int i = 0; i < merged.size(); i++) {
            if (key.equals(merged.get(i).key())) {
                merged.set(i, replacement);
                return true;
            }
        }
        return false;
    }

    /**
     * 连接云端/启动时用：本地内容自上次成功推送后没变过就不推（避免无意义地不断推进云端版本，
     * 抬高协作者保存时的冲突门槛）。真有改动才走一次异步推送。
     *
     * <p>判据是规范化内容指纹（{@code canvas.content_hash} vs 当前整图），不是版本号：
     * 版本号会被对齐、拉取、融合、撤销恢复 bump，内容却可能一字未变。
     */
    public void pushIfChanged(long canvasId) {
        if (!client.configured()) {
            return;
        }
        Canvas canvas = canvasMapper.selectById(canvasId);
        if (canvas == null || canvas.getCloudCanvasId() == null) {
            return;
        }
        if (!hasUnpushedContentChanges(canvas)) {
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
