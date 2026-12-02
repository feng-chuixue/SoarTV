package com.soartv.project.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("canvas")
public class Canvas {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long projectId;
    /** 云端画布 id：快照推送到云端时用它寻址；null = 未绑定云端。 */
    private Long cloudCanvasId;
    /** 上次成功同步的云端快照版本（底座版本）：推送时作为 baseVersion 做条件校验 */
    private Integer cloudVersion;
    private String name;
    private String viewport;
    private Integer sort;
    /** 乐观锁版本号：每次保存图数据 +1，客户端提交 baseVersion 比对。 */
    private Integer version;
    @TableLogic
    private Integer deleted;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
