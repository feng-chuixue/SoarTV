package com.soartv.cloud;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.soartv.cloud.entity.CanvasSnapshot;
import com.soartv.cloud.mapper.CanvasSnapshotMapper;
import com.soartv.common.BizException;
import com.soartv.common.ErrorCode;
import com.soartv.config.AppProperties;
import com.soartv.project.ProjectService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 云端画布快照：收客户端推上来的整图，保留最近若干版。
 *
 * <p>这里刻意不做「反向合并」——线上内容以桌面端本地库为准，云端只是备份与换机恢复的来源。
 * 因此推送晚到的旧版本（version 比最新的还小）也会收下，但不会覆盖任何东西：
 * 每版独立一行，恢复时由用户挑版本。
 */
@Service
@ConditionalOnProperty(name = "app.cloud.enabled", havingValue = "true")
public class CanvasSnapshotService {

    private static final Logger log = LoggerFactory.getLogger(CanvasSnapshotService.class);

    private final CanvasSnapshotMapper snapshotMapper;
    private final ProjectService projectService;
    private final ObjectMapper objectMapper;
    private final AppProperties properties;

    public CanvasSnapshotService(CanvasSnapshotMapper snapshotMapper, ProjectService projectService,
                                 ObjectMapper objectMapper, AppProperties properties) {
        this.snapshotMapper = snapshotMapper;
        this.projectService = projectService;
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    public CloudDtos.SnapshotPushResult push(Long userId, Long canvasId, CloudDtos.SnapshotPush req) {
        projectService.requireCanvas(userId, canvasId, ProjectService.ROLE_EDITOR);
        if (req == null || req.version() == null || req.version() < 1) {
            throw new BizException(ErrorCode.BAD_REQUEST, "version 必填且需大于 0");
        }
        String payload = req.payload();
        if (payload == null || payload.isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "快照内容为空");
        }
        int size = payload.getBytes(StandardCharsets.UTF_8).length;
        long max = properties.getCloud().getSnapshotMaxBytes();
        if (size > max) {
            throw new BizException(ErrorCode.BAD_REQUEST, "快照超过上限（" + (max / 1024 / 1024) + "MB）");
        }

        // 条件推送：带 baseVersion 时，云端最新版本必须与它一致才接受。
        // 别人推过新版本（最新 != base）就拒绝，客户端弹「载入最新 / 覆盖推送」，
        // 从根上杜绝「谁后保存谁静默覆盖」。
        if (req.baseVersion() != null) {
            CanvasSnapshot latest = snapshotMapper.selectOne(new LambdaQueryWrapper<CanvasSnapshot>()
                    .eq(CanvasSnapshot::getCanvasId, canvasId)
                    .orderByDesc(CanvasSnapshot::getId)
                    .last("limit 1"));
            int currentLatest = latest == null ? 0 : latest.getVersion();
            if (req.baseVersion() != currentLatest) {
                log.info("拒绝过期推送 canvas={} base={} latest={}", canvasId, req.baseVersion(), currentLatest);
                return new CloudDtos.SnapshotPushResult(req.version(), false,
                        "stale:" + currentLatest);
            }
        }

        // 同版本重复推送直接跳过：桌面端去抖失败重试时会撞上，不是错误
        Long exists = snapshotMapper.selectCount(new LambdaQueryWrapper<CanvasSnapshot>()
                .eq(CanvasSnapshot::getCanvasId, canvasId)
                .eq(CanvasSnapshot::getVersion, req.version()));
        if (exists != null && exists > 0) {
            return new CloudDtos.SnapshotPushResult(req.version(), false, "duplicate");
        }

        CanvasSnapshot entity = new CanvasSnapshot();
        entity.setCanvasId(canvasId);
        entity.setVersion(req.version());
        entity.setPayload(payload);
        entity.setNodeCount(req.nodeCount() != null ? req.nodeCount() : countNodes(payload));
        entity.setByteSize(size);
        entity.setUploadedBy(userId);
        snapshotMapper.insert(entity);
        trim(canvasId);
        log.debug("快照写入 canvas={} version={} bytes={}", canvasId, req.version(), size);
        return new CloudDtos.SnapshotPushResult(req.version(), true, null);
    }

    public CloudDtos.SnapshotView latest(Long userId, Long canvasId) {
        projectService.requireCanvas(userId, canvasId, ProjectService.ROLE_VIEWER);
        CanvasSnapshot snapshot = snapshotMapper.selectOne(new LambdaQueryWrapper<CanvasSnapshot>()
                .eq(CanvasSnapshot::getCanvasId, canvasId)
                .orderByDesc(CanvasSnapshot::getId)
                .last("limit 1"));
        return snapshot == null ? null : new CloudDtos.SnapshotView(snapshot.getVersion(), snapshot.getPayload(),
                snapshot.getNodeCount(), snapshot.getByteSize(), snapshot.getUploadedBy(), snapshot.getCreatedAt());
    }

    public CloudDtos.SnapshotView byVersion(Long userId, Long canvasId, int version) {
        projectService.requireCanvas(userId, canvasId, ProjectService.ROLE_VIEWER);
        CanvasSnapshot snapshot = snapshotMapper.selectOne(new LambdaQueryWrapper<CanvasSnapshot>()
                .eq(CanvasSnapshot::getCanvasId, canvasId)
                .eq(CanvasSnapshot::getVersion, version)
                .last("limit 1"));
        if (snapshot == null) {
            throw BizException.notFound("快照");
        }
        return new CloudDtos.SnapshotView(snapshot.getVersion(), snapshot.getPayload(), snapshot.getNodeCount(),
                snapshot.getByteSize(), snapshot.getUploadedBy(), snapshot.getCreatedAt());
    }

    /** 版本列表，故意不查 payload 列——一版动辄几 MB，列表页不需要。 */
    public List<CloudDtos.SnapshotBrief> list(Long userId, Long canvasId, int limit) {
        projectService.requireCanvas(userId, canvasId, ProjectService.ROLE_VIEWER);
        int capped = Math.max(1, Math.min(limit, properties.getCloud().getSnapshotKeep()));
        List<CanvasSnapshot> rows = snapshotMapper.selectList(new LambdaQueryWrapper<CanvasSnapshot>()
                .select(CanvasSnapshot::getId, CanvasSnapshot::getVersion, CanvasSnapshot::getNodeCount,
                        CanvasSnapshot::getByteSize, CanvasSnapshot::getUploadedBy, CanvasSnapshot::getCreatedAt)
                .eq(CanvasSnapshot::getCanvasId, canvasId)
                .orderByDesc(CanvasSnapshot::getId)
                .last("limit " + capped));
        List<CloudDtos.SnapshotBrief> views = new ArrayList<>(rows.size());
        for (CanvasSnapshot row : rows) {
            views.add(new CloudDtos.SnapshotBrief(row.getVersion(), row.getNodeCount(), row.getByteSize(),
                    row.getUploadedBy(), row.getCreatedAt()));
        }
        return views;
    }

    /** 只保留最近 N 版：按 id 降序取第 N 条的 id 当界线，跨 MySQL/H2 都能跑。 */
    private void trim(Long canvasId) {
        int keep = Math.max(1, properties.getCloud().getSnapshotKeep());
        List<CanvasSnapshot> recent = snapshotMapper.selectList(new LambdaQueryWrapper<CanvasSnapshot>()
                .select(CanvasSnapshot::getId)
                .eq(CanvasSnapshot::getCanvasId, canvasId)
                .orderByDesc(CanvasSnapshot::getId)
                .last("limit " + keep));
        if (recent.size() < keep) {
            return;
        }
        long cutoff = recent.get(recent.size() - 1).getId();
        snapshotMapper.delete(new LambdaQueryWrapper<CanvasSnapshot>()
                .eq(CanvasSnapshot::getCanvasId, canvasId)
                .lt(CanvasSnapshot::getId, cutoff));
    }

    private int countNodes(String payload) {
        try {
            JsonNode root = objectMapper.readTree(payload);
            JsonNode nodes = root.path("nodes");
            return nodes.isArray() ? nodes.size() : 0;
        } catch (Exception ex) {
            throw new BizException(ErrorCode.BAD_REQUEST, "快照不是合法 JSON");
        }
    }
}
