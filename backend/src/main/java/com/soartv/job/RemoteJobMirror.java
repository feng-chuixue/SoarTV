package com.soartv.job;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.soartv.job.entity.GenerationJob;
import com.soartv.job.mapper.GenerationJobMapper;
import com.soartv.project.entity.Canvas;
import com.soartv.project.entity.CanvasNode;
import com.soartv.project.entity.Project;
import com.soartv.project.mapper.CanvasMapper;
import com.soartv.project.mapper.CanvasNodeMapper;
import com.soartv.project.mapper.ProjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 跨机协同的「任务镜像」：把对方机器上发起的生成任务在本机落一条只读记录。
 *
 * <p>生成任务跑在发起端的本地后端（任务表、资产、执行器都在那台机器），协作者本机
 * 只有画布节点。不镜像的话，协作者任务胶囊/任务中心里永远看不到对方在生成什么，
 * 只能盯着节点上的转圈。
 *
 * <p>镜像的边界：
 * <ul>
 *   <li>只由云桥接收到的 {@code t=node} 驱动，写库失败只记日志，不影响实时显示；</li>
 *   <li>{@code remote=1}：不参与本机执行，也不能在本机取消（{@link JobService#cancel} 会拒）；</li>
 *   <li>产物地址存在 {@code remote_url}：本机没有对应的资产行，不能按 assetId 去查；</li>
 *   <li>同一画布同一节点只保留一条「未结束」的镜像；再次生成会新开一条，和本机任务语义一致。</li>
 * </ul>
 */
@Service
public class RemoteJobMirror {

    private static final Logger log = LoggerFactory.getLogger(RemoteJobMirror.class);

    /** 终态：到了就不再是「进行中的镜像」，下次同一节点生成会新开一条。 */
    private static final List<String> TERMINAL = List.of("SUCCEEDED", "FAILED", "CANCELED");

    private final GenerationJobMapper jobMapper;
    private final CanvasNodeMapper nodeMapper;
    private final CanvasMapper canvasMapper;
    private final ProjectMapper projectMapper;
    private final ObjectMapper objectMapper;

    public RemoteJobMirror(GenerationJobMapper jobMapper, CanvasNodeMapper nodeMapper,
                           CanvasMapper canvasMapper, ProjectMapper projectMapper, ObjectMapper objectMapper) {
        this.jobMapper = jobMapper;
        this.nodeMapper = nodeMapper;
        this.canvasMapper = canvasMapper;
        this.projectMapper = projectMapper;
        this.objectMapper = objectMapper;
    }

    /**
     * 收到对方机器的节点状态：有进行中的镜像就更新，没有就插一条。
     *
     * @param data node 事件里的 data（含 url / assetId / error / text 等），可为空
     */
    public void mirror(Long canvasId, String nodeKey, String status, Integer progress, JsonNode data) {
        if (canvasId == null || nodeKey == null || nodeKey.isBlank() || status == null || status.isBlank()) {
            return;
        }
        // node 通道送的是节点状态（RUNNING/DONE/ERROR/IDLE），任务表要的是任务状态
        // （RUNNING/SUCCEEDED/FAILED/CANCELED）。不转换的话镜像行永远不进入终态：
        // findOpen 每次都复用旧行、finishedAt 不写、任务中心显示英文 DONE/ERROR 且无法清除。
        String taskStatus = taskStatusOf(status);
        try {
            GenerationJob job = findOpen(canvasId, nodeKey);
            boolean inserted = false;
            if (job == null) {
                Long owner = ownerId(canvasId);
                if (owner == null) {
                    // 画布/项目已不在本地（解绑、删除）：没有可以挂靠的用户，不建镜像
                    return;
                }
                job = new GenerationJob();
                job.setUserId(owner);
                job.setProjectId(projectIdOf(canvasId));
                job.setCanvasId(canvasId);
                job.setNodeKey(nodeKey);
                job.setCapability(capabilityOf(canvasId, nodeKey));
                job.setChannelId(0L);
                job.setModelKey("协同任务");
                job.setPrompt(promptOf(canvasId, nodeKey));
                job.setRemote(1);
                job.setCleared(0);
                job.setRetryCount(0);
                job.setProgress(0);
                job.setStartedAt(LocalDateTime.now());
                inserted = true;
            }
            job.setStatus(taskStatus);
            if (progress != null) {
                job.setProgress(Math.max(0, Math.min(100, progress)));
            }
            if (data != null && data.isObject()) {
                String url = data.path("url").asText("");
                if (!url.isBlank()) {
                    job.setRemoteUrl(url);
                }
                String error = data.path("error").asText("");
                if (!error.isBlank()) {
                    job.setErrorMessage(error.length() > 900 ? error.substring(0, 900) : error);
                }
                String text = data.path("text").asText("");
                if (!text.isBlank()) {
                    job.setResultText(text);
                }
            }
            if (TERMINAL.contains(taskStatus)) {
                job.setFinishedAt(LocalDateTime.now());
                if (job.getProgress() == null || job.getProgress() < 100) {
                    job.setProgress("SUCCEEDED".equals(taskStatus) ? 100 : job.getProgress());
                }
            }
            if (inserted) {
                jobMapper.insert(job);
            } else {
                jobMapper.updateById(job);
            }
        } catch (Exception ex) {
            log.warn("镜像协作任务失败 canvas={} node={}: {}", canvasId, nodeKey, ex.getMessage());
        }
    }

    /** 节点状态 → 任务状态。未知值原样保留，至少不丢事件。 */
    private static String taskStatusOf(String nodeStatus) {
        return switch (nodeStatus) {
            case "DONE" -> "SUCCEEDED";
            case "ERROR" -> "FAILED";
            case "IDLE" -> "CANCELED";
            default -> nodeStatus;
        };
    }

    /** 同一画布同一节点上还没结束的镜像（终态之后再来事件就当新任务）。 */
    private GenerationJob findOpen(Long canvasId, String nodeKey) {
        return jobMapper.selectOne(new LambdaQueryWrapper<GenerationJob>()
                .eq(GenerationJob::getCanvasId, canvasId)
                .eq(GenerationJob::getNodeKey, nodeKey)
                .eq(GenerationJob::getRemote, 1)
                .ne(GenerationJob::getStatus, "SUCCEEDED")
                .ne(GenerationJob::getStatus, "FAILED")
                .ne(GenerationJob::getStatus, "CANCELED")
                .orderByDesc(GenerationJob::getId)
                .last("limit 1"));
    }

    private Long ownerId(Long canvasId) {
        Canvas canvas = canvasMapper.selectById(canvasId);
        if (canvas == null || canvas.getProjectId() == null) {
            return null;
        }
        Project project = projectMapper.selectById(canvas.getProjectId());
        return project == null ? null : project.getUserId();
    }

    private Long projectIdOf(Long canvasId) {
        Canvas canvas = canvasMapper.selectById(canvasId);
        return canvas == null ? null : canvas.getProjectId();
    }

    /** 从节点数据的 type 推断能力，只影响任务中心里的类型标签。 */
    private String capabilityOf(Long canvasId, String nodeKey) {
        JsonNode data = nodeData(canvasId, nodeKey);
        String type = data == null ? "" : data.path("type").asText("").toUpperCase();
        if (type.contains("VIDEO")) {
            return "VIDEO";
        }
        if (type.contains("IMAGE")) {
            return "IMAGE";
        }
        if (type.contains("AUDIO")) {
            return "AUDIO";
        }
        return "TEXT";
    }

    private String promptOf(Long canvasId, String nodeKey) {
        JsonNode data = nodeData(canvasId, nodeKey);
        String prompt = data == null ? "" : data.path("prompt").asText("");
        return prompt.isBlank() ? null : (prompt.length() > 8000 ? prompt.substring(0, 8000) : prompt);
    }

    private JsonNode nodeData(Long canvasId, String nodeKey) {
        try {
            CanvasNode node = nodeMapper.selectOne(new LambdaQueryWrapper<CanvasNode>()
                    .eq(CanvasNode::getCanvasId, canvasId)
                    .eq(CanvasNode::getNodeKey, nodeKey)
                    .last("limit 1"));
            if (node == null || node.getData() == null || node.getData().isBlank()) {
                return null;
            }
            return objectMapper.readTree(node.getData());
        } catch (Exception ex) {
            return null;
        }
    }
}
