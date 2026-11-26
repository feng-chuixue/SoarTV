package com.soartv.asset.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("asset")
public class Asset {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    private Long projectId;
    private String type;
    private String name;
    private String url;
    private String thumbUrl;
    private String mime;
    private Long sizeBytes;
    private Integer width;
    private Integer height;
    private Integer durationSeconds;
    private String source;
    private String meta;
    @TableLogic
    private Integer deleted;
    private LocalDateTime createdAt;
}
