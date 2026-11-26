package com.soartv.cloud.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 一张画布某一版本的整体快照。
 *
 * <p>云端不维护 op 历史，也不承认自己是内容权威——这里存的是客户端上传的整图，
 * 用于换设备恢复、误删找回、以及「服务器整台重装」后的重建。
 */
@Data
@TableName("canvas_snapshot")
public class CanvasSnapshot {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long canvasId;
    /** 对应 canvas.version；同一版本只保留一份。 */
    private Integer version;
    /** 整图 JSON：{nodes,edges,viewport}，与 /api/projects/canvas/{id}/graph 的入参同构。 */
    private String payload;
    private Integer nodeCount;
    private Integer byteSize;
    private Long uploadedBy;
    private LocalDateTime createdAt;
}
