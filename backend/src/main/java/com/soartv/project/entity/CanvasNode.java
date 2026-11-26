package com.soartv.project.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("canvas_node")
public class CanvasNode {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long canvasId;
    private String nodeKey;
    private String type;
    private String title;
    private Double x;
    private Double y;
    private Double width;
    private Double height;
    private Integer zIndex;
    private String status;
    private String data;
    @TableLogic
    private Integer deleted;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
