package com.soartv.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("model_entry")
public class ModelEntry {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long channelId;
    private String modelKey;
    private String displayName;
    private String capability;
    private Integer enabled;
    private Integer isDefault;
    private String meta;
    private LocalDateTime createdAt;
}
