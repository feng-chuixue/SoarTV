package com.soartv.project.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("canvas_edge")
public class CanvasEdge {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long canvasId;
    private String edgeKey;
    private String sourceKey;
    private String targetKey;
    private String sourceHandle;
    private String targetHandle;
    private String label;
    private String data;
    @TableLogic
    private Integer deleted;
    private LocalDateTime createdAt;
}
