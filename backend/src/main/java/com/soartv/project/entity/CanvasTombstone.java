package com.soartv.project.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 画布删除墓碑：记录用户在画布上删掉的节点/连线 key。
 *
 * <p>画布的删除是整图替换里的物理删除，库里没有痕迹。云端对齐按 key 补缺失节点时，
 * 分不清「本机从没见过的节点」和「本机刚删掉的节点」，于是删掉的会从云端旧快照里被补回来。
 * 这张表就是给删除留痕，对齐时跳过。
 */
@Data
@TableName("canvas_tombstone")
public class CanvasTombstone {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long canvasId;
    /** node / edge */
    private String kind;
    /** 节点或连线的 key（canvas_node.node_key / canvas_edge.edge_key） */
    private String itemKey;
    private LocalDateTime deletedAt;
}
