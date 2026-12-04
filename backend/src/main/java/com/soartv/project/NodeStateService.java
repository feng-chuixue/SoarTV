package com.soartv.project;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.soartv.cloud.client.CloudSyncService;
import com.soartv.collab.CanvasCollabHub;
import com.soartv.project.entity.CanvasNode;
import com.soartv.project.mapper.CanvasNodeMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 画布节点状态维护，供任务创建与任务执行两侧复用，避免服务之间互相依赖。
 *
 * <p>状态落库之后顺手广播给同一张画布上的其他人：生成是「一个人点、所有人看」的动作，
 * 否则协作者的节点会一直停在转圈上（status / progress / jobId 不进 op 流）。
 */
@Service
public class NodeStateService {

    private static final Logger log = LoggerFactory.getLogger(NodeStateService.class);

    /** 进度广播的最小间隔：太密没意义，还会把弱网下的连接挤爆。 */
    private static final long PROGRESS_INTERVAL_MILLIS = 2500L;

    /** 上一次广播的进度：值没变就别再发一遍，很多渠道的进度是台阶式跳的。 */
    private record ProgressMark(long at, int value) {
    }

    private final CanvasNodeMapper nodeMapper;
    private final ObjectMapper objectMapper;
    private final CanvasCollabHub collabHub;
    /** 云端快照同步器：桌面端没开云端时不存在，用 Provider 容忍缺位。 */
    private final ObjectProvider<CloudSyncService> cloudSyncProvider;
    /** canvasId:nodeKey → 上次广播进度的时刻与数值，只为节流用，不落库。 */
    private final Map<String, ProgressMark> progressMarks = new ConcurrentHashMap<>();

    public NodeStateService(CanvasNodeMapper nodeMapper, ObjectMapper objectMapper, CanvasCollabHub collabHub,
                            ObjectProvider<CloudSyncService> cloudSyncProvider) {
        this.nodeMapper = nodeMapper;
        this.objectMapper = objectMapper;
        this.collabHub = collabHub;
        this.cloudSyncProvider = cloudSyncProvider;
    }

    public void update(Long canvasId, String nodeKey, String status, Map<String, Object> extra) {
        update(canvasId, nodeKey, status, extra, null);
    }

    /**
     * @param actorUserId 触发这次状态变化的人（发起生成 / 取消的人），仅随广播带给前端做展示
     */
    public void update(Long canvasId, String nodeKey, String status, Map<String, Object> extra, Long actorUserId) {
        if (canvasId == null || nodeKey == null) {
            return;
        }
        CanvasNode node = nodeMapper.selectOne(new LambdaQueryWrapper<CanvasNode>()
                .eq(CanvasNode::getCanvasId, canvasId).eq(CanvasNode::getNodeKey, nodeKey));
        if (node == null) {
            return;
        }
        // 只写 status / data 两列：整行 updateById 会把并发保存刚写进去的标题、坐标、产物覆盖回旧值，
        // 也是「任务状态更新和保存撞锁」的常见来源。
        var update = com.baomidou.mybatisplus.core.toolkit.Wrappers.<CanvasNode>lambdaUpdate()
                .eq(CanvasNode::getId, node.getId())
                .set(CanvasNode::getStatus, status);
        if (extra != null && !extra.isEmpty()) {
            update.set(CanvasNode::getData, merge(node.getData(), extra));
        }
        nodeMapper.update(null, update);
        progressMarks.remove(canvasId + ":" + nodeKey);
        collabHub.publishNodeState(canvasId, nodeKey, status, null, extra, actorUserId);
        // 终态顺手把整图推到云端：跨机协作者重进画布时靠快照也能看到产物，
        // 不依赖实时事件是否送达（桥接断线期间完成的任务尤其需要这一手兜底）。
        if (status != null && !"RUNNING".equals(status)) {
            CloudSyncService sync = cloudSyncProvider.getIfAvailable();
            if (sync != null) {
                sync.pushImmediately(canvasId);
            }
        }
    }

    /**
     * 只广播进度，不写库：进度是过程量，刷新后由任务对账兜底，没必要为每一帧去改一次节点行。
     */
    public void updateProgress(Long canvasId, String nodeKey, Integer progress) {
        if (canvasId == null || nodeKey == null || progress == null) {
            return;
        }
        String key = canvasId + ":" + nodeKey;
        long now = System.currentTimeMillis();
        ProgressMark last = progressMarks.get(key);
        if (last != null && (last.value() == progress || now - last.at() < PROGRESS_INTERVAL_MILLIS)) {
            return;
        }
        if (progressMarks.size() > 512) {
            progressMarks.clear();
        }
        progressMarks.put(key, new ProgressMark(now, progress));
        collabHub.publishNodeState(canvasId, nodeKey, "RUNNING", progress, null, null);
    }

    private String merge(String existing, Map<String, Object> extra) {
        try {
            Map<String, Object> base = existing == null || existing.isBlank()
                    ? new LinkedHashMap<>()
                    : objectMapper.readValue(existing, new TypeReference<Map<String, Object>>() {
                    });
            base.putAll(extra);
            return objectMapper.writeValueAsString(base);
        } catch (Exception e) {
            log.warn("合并节点数据失败: {}", e.getMessage());
            return existing;
        }
    }
}
