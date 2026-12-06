package com.soartv.project;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.soartv.project.entity.CanvasTombstone;
import com.soartv.project.mapper.CanvasTombstoneMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 画布删除墓碑的读写。
 *
 * <p>保存画布时把「这次被移除的节点/连线 key」记下来，节点重新出现时清掉；
 * 云端对齐补缺失节点时按这张表跳过——否则用户删掉的节点会被云端旧快照一次次补回来。
 *
 * <p>墓碑保留 {@link #RETENTION_DAYS} 天：删除是用户意图，但不该永久封死恢复路径，
 * 超期之后再对齐仍能把云端节点补回来。
 */
@Service
public class CanvasTombstoneService {

    private static final Logger log = LoggerFactory.getLogger(CanvasTombstoneService.class);

    public static final String KIND_NODE = "node";
    public static final String KIND_EDGE = "edge";

    private static final int RETENTION_DAYS = 30;
    private static final int CLEAR_BATCH = 500;

    private final CanvasTombstoneMapper mapper;

    public CanvasTombstoneService(CanvasTombstoneMapper mapper) {
        this.mapper = mapper;
    }

    /** 记录这次保存里被删掉的 key（已存在的不重复插）。 */
    public void recordDeleted(long canvasId, String kind, Collection<String> keys) {
        if (keys == null || keys.isEmpty()) {
            return;
        }
        Set<String> existing = new HashSet<>();
        List<CanvasTombstone> rows = mapper.selectList(new LambdaQueryWrapper<CanvasTombstone>()
                .eq(CanvasTombstone::getCanvasId, canvasId)
                .eq(CanvasTombstone::getKind, kind)
                .in(CanvasTombstone::getItemKey, keys));
        for (CanvasTombstone row : rows) {
            existing.add(row.getItemKey());
        }
        LocalDateTime now = LocalDateTime.now();
        for (String key : keys) {
            if (key == null || key.isBlank() || existing.contains(key)) {
                continue;
            }
            CanvasTombstone row = new CanvasTombstone();
            row.setCanvasId(canvasId);
            row.setKind(kind);
            row.setItemKey(key);
            row.setDeletedAt(now);
            try {
                mapper.insert(row);
            } catch (Exception ex) {
                // 并发保存撞唯一键时忽略：墓碑本来就在，不影响结果
                log.debug("记录删除墓碑失败 canvas={} kind={} key={}: {}", canvasId, kind, key, ex.getMessage());
            }
        }
    }

    /** 节点/连线重新出现（撤销删除、重新粘贴）：清掉墓碑，后续对齐可以正常补。 */
    public void clearDeleted(long canvasId, String kind, Collection<String> keys) {
        if (keys == null || keys.isEmpty()) {
            return;
        }
        List<String> all = keys.stream().filter(k -> k != null && !k.isBlank()).toList();
        for (int from = 0; from < all.size(); from += CLEAR_BATCH) {
            List<String> batch = all.subList(from, Math.min(all.size(), from + CLEAR_BATCH));
            mapper.delete(new LambdaQueryWrapper<CanvasTombstone>()
                    .eq(CanvasTombstone::getCanvasId, canvasId)
                    .eq(CanvasTombstone::getKind, kind)
                    .in(CanvasTombstone::getItemKey, batch));
        }
    }

    /**
     * key → 删除时间。与云端快照的创建时间比较，判断一条墓碑是否「比云端这一版更旧」：
     * 更旧的墓碑不应再阻止云端节点（说明删除之后又有人把节点恢复了），
     * 否则两端会互相覆盖：一端旧墓碑把另一端新建的节点删掉，版本也会来回膨胀。
     */
    public java.util.Map<String, LocalDateTime> deletedAtKeys(long canvasId, String kind) {
        java.util.Map<String, LocalDateTime> out = new java.util.HashMap<>();
        List<CanvasTombstone> rows = mapper.selectList(new LambdaQueryWrapper<CanvasTombstone>()
                .eq(CanvasTombstone::getCanvasId, canvasId)
                .eq(CanvasTombstone::getKind, kind));
        for (CanvasTombstone row : rows) {
            if (row.getItemKey() != null) {
                out.put(row.getItemKey(), row.getDeletedAt());
            }
        }
        return out;
    }

    /** 保留期内的删除 key：云端对齐补节点/连线时跳过它们。 */
    public Set<String> deletedKeys(long canvasId, String kind) {
        LocalDateTime cutoff = LocalDateTime.now().minusDays(RETENTION_DAYS);
        List<CanvasTombstone> rows = mapper.selectList(new LambdaQueryWrapper<CanvasTombstone>()
                .eq(CanvasTombstone::getCanvasId, canvasId)
                .eq(CanvasTombstone::getKind, kind)
                .ge(CanvasTombstone::getDeletedAt, cutoff));
        Set<String> keys = new HashSet<>(rows.size());
        for (CanvasTombstone row : rows) {
            keys.add(row.getItemKey());
        }
        return keys;
    }
}
