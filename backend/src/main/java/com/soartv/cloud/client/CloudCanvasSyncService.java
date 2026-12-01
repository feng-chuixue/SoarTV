package com.soartv.cloud.client;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.JsonNode;
import com.soartv.project.entity.Canvas;
import com.soartv.project.entity.Project;
import com.soartv.project.mapper.CanvasMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Conditional;
import org.springframework.stereotype.Service;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * 协同项目的「画布列表」同步。
 *
 * <p>绑定时只把当时存在的画布各建一张云端画布。绑定之后新建的画布没人管：
 * 云端没有它、也没有桥接，协作者那边就一直看不到。这里补两件事：
 * <ul>
 *   <li>邀请方新建画布 → 立刻在云端建同名画布、回写 cloudCanvasId、拉起桥接；</li>
 *   <li>打开项目拉画布列表 → 按云端列表补建本地缺的画布（加入方拿到别人新建的）。</li>
 * </ul>
 */
@Service
@Conditional(CloudSyncAvailable.class)
public class CloudCanvasSyncService {

    private static final Logger log = LoggerFactory.getLogger(CloudCanvasSyncService.class);

    /**
     * 同一个项目的列表同步节流：切画布会频繁拉项目画布列表，
     * 没必要每次都打云端。云端不可达时也能靠这个避免每次都卡超时。
     */
    private static final long SYNC_THROTTLE_MILLIS = 15_000L;

    private final CloudSyncClient client;
    private final CloudBridgeService bridgeService;
    private final CanvasMapper canvasMapper;
    private final Map<Long, Long> lastSyncAt = new ConcurrentHashMap<>();

    public CloudCanvasSyncService(CloudSyncClient client, CloudBridgeService bridgeService,
                                  CanvasMapper canvasMapper) {
        this.client = client;
        this.bridgeService = bridgeService;
        this.canvasMapper = canvasMapper;
    }

    /**
     * 新建画布后：在云端建同名画布、回写 cloudCanvasId、拉起桥接。
     *
     * <p>放异步跑：云端慢或不可达时不能让「新建画布」这个动作跟着卡住（客户端超时是秒级的）。
     * 失败只记日志，下次打开项目 syncFromCloud 还会补。
     */
    public void publishNewCanvas(Project project, long canvasId) {
        Long cloudProjectId = project.getCloudProjectId();
        if (cloudProjectId == null) {
            return;
        }
        long projectId = project.getId();
        CompletableFuture.runAsync(() -> doPublish(projectId, cloudProjectId, canvasId));
    }

    private void doPublish(long projectId, long cloudProjectId, long canvasId) {
        Canvas canvas = canvasMapper.selectById(canvasId);
        if (canvas == null || canvas.getCloudCanvasId() != null) {
            return;
        }
        try {
            long cloudCanvasId = client.createCanvas(cloudProjectId, canvas.getName());
            canvasMapper.update(null, Wrappers.<Canvas>lambdaUpdate()
                    .eq(Canvas::getId, canvasId)
                    .set(Canvas::getCloudCanvasId, cloudCanvasId));
            bridgeService.startBridge(canvasId, cloudCanvasId);
            log.info("协同项目新建画布已上云 projectId={} canvasId={} cloudCanvasId={}",
                    projectId, canvasId, cloudCanvasId);
        } catch (Exception ex) {
            log.warn("协同项目新建画布上云失败 canvasId={}：{}（重新打开项目会自动补）",
                    canvasId, ex.getMessage());
        }
    }

    /**
     * 按云端画布列表补齐本地：加入方拿到邀请方新建的画布，邀请方也拿到加入方新建的。
     * 先按 cloudCanvasId 匹配，再按同名匹配，避免同一张画布重复建。
     *
     * @return 新建的本地画布数
     */
    public int syncFromCloud(Project project) {
        Long cloudProjectId = project.getCloudProjectId();
        if (cloudProjectId == null) {
            return 0;
        }
        long now = System.currentTimeMillis();
        Long last = lastSyncAt.get(project.getId());
        if (last != null && now - last < SYNC_THROTTLE_MILLIS) {
            return 0;
        }
        lastSyncAt.put(project.getId(), now);
        JsonNode cloudCanvases = listCloudCanvases(cloudProjectId);
        if (cloudCanvases == null || !cloudCanvases.isArray()) {
            return 0;
        }
        List<Canvas> locals = canvasMapper.selectList(new LambdaQueryWrapper<Canvas>()
                .eq(Canvas::getProjectId, project.getId())
                .orderByAsc(Canvas::getSort));
        Set<Long> boundCloudIds = new HashSet<>();
        for (Canvas canvas : locals) {
            if (canvas.getCloudCanvasId() != null) {
                boundCloudIds.add(canvas.getCloudCanvasId());
            }
        }
        int added = 0;
        int sort = locals.size();
        for (JsonNode item : cloudCanvases) {
            long cloudCanvasId = item.path("id").asLong();
            if (cloudCanvasId <= 0 || boundCloudIds.contains(cloudCanvasId)) {
                continue;
            }
            String name = item.path("name").asText("画布 " + (sort + 1));
            Canvas local = findUnboundByName(locals, name);
            if (local != null) {
                // 本地有同名画布但还没绑定（比如绑定之前就建好了）
                canvasMapper.update(null, Wrappers.<Canvas>lambdaUpdate()
                        .eq(Canvas::getId, local.getId())
                        .set(Canvas::getCloudCanvasId, cloudCanvasId));
                local.setCloudCanvasId(cloudCanvasId);
            } else {
                local = new Canvas();
                local.setProjectId(project.getId());
                local.setName(name);
                local.setSort(sort++);
                local.setViewport("{\"x\":0,\"y\":0,\"zoom\":1}");
                local.setVersion(1);
                local.setCloudCanvasId(cloudCanvasId);
                canvasMapper.insert(local);
                locals.add(local);
                added++;
            }
            boundCloudIds.add(cloudCanvasId);
            bridgeService.startBridge(local.getId(), cloudCanvasId);
        }
        // 本地有、云端还没有的画布（绑定前就建好的那张）：云端补建并绑定，
        // 否则它永远不上云，协作者也永远看不到。
        int pushed = 0;
        for (Canvas canvas : locals) {
            if (canvas.getCloudCanvasId() != null) {
                continue;
            }
            try {
                long cloudCanvasId = client.createCanvas(cloudProjectId, canvas.getName());
                canvasMapper.update(null, Wrappers.<Canvas>lambdaUpdate()
                        .eq(Canvas::getId, canvas.getId())
                        .set(Canvas::getCloudCanvasId, cloudCanvasId));
                canvas.setCloudCanvasId(cloudCanvasId);
                bridgeService.startBridge(canvas.getId(), cloudCanvasId);
                pushed++;
            } catch (Exception ex) {
                log.warn("本地画布上云失败 canvasId={}：{}", canvas.getId(), ex.getMessage());
            }
        }

        // 已绑定画布：本地改名后把新名字同步到云端（云端不支持改名时忽略）
        for (Canvas canvas : locals) {
            if (canvas.getCloudCanvasId() == null) {
                continue;
            }
            String cloudName = cloudNameOf(cloudCanvases, canvas.getCloudCanvasId());
            if (cloudName != null && !cloudName.equals(canvas.getName())) {
                try {
                    client.renameCanvas(canvas.getCloudCanvasId(), canvas.getName());
                } catch (Exception ex) {
                    log.debug("云端画布改名失败 canvasId={}：{}", canvas.getId(), ex.getMessage());
                }
            }
        }

        if (added > 0 || pushed > 0) {
            log.info("协同项目画布列表同步 projectId={} 从云端补 {} 张、本地补上云 {} 张",
                    project.getId(), added, pushed);
        }
        return added;
    }

    private String cloudNameOf(JsonNode cloudCanvases, long cloudCanvasId) {
        for (JsonNode item : cloudCanvases) {
            if (item.path("id").asLong() == cloudCanvasId) {
                return item.path("name").asText("");
            }
        }
        return null;
    }

    private Canvas findUnboundByName(List<Canvas> locals, String name) {
        for (Canvas canvas : locals) {
            if (canvas.getCloudCanvasId() == null && name.equals(canvas.getName())) {
                return canvas;
            }
        }
        return null;
    }

    /** 拉云端画布列表：给个短超时，画布列表接口不能被云端拖住。 */
    private JsonNode listCloudCanvases(long cloudProjectId) {
        try {
            return CompletableFuture
                    .supplyAsync(() -> {
                        try {
                            return client.listCanvases(cloudProjectId);
                        } catch (Exception ex) {
                            throw new java.util.concurrent.CompletionException(ex);
                        }
                    })
                    .get(8, TimeUnit.SECONDS);
        } catch (Exception ex) {
            log.warn("读取云端画布列表失败 cloudProjectId={}：{}", cloudProjectId, ex.getMessage());
            return null;
        }
    }

    /**
     * 本地删画布时把云端那张也删掉。
     * 不然下次 syncFromCloud 看到云端还有，又会在本地补建回来（删了又冒出来）。
     * 云端失败只记日志：本地已经删了，不该因为网络问题退回删除操作。
     */
    public void deleteCloudCanvas(long cloudCanvasId) {
        try {
            CompletableFuture
                    .runAsync(() -> {
                        try {
                            client.deleteCanvas(cloudCanvasId);
                        } catch (Exception ex) {
                            throw new java.util.concurrent.CompletionException(ex);
                        }
                    })
                    .get(8, TimeUnit.SECONDS);
            log.info("云端画布已删除 cloudCanvasId={}", cloudCanvasId);
        } catch (Exception ex) {
            log.warn("云端删除画布失败 cloudCanvasId={}：{}（重新打开项目可能被补回）",
                    cloudCanvasId, ex.getMessage());
        }
    }
}
