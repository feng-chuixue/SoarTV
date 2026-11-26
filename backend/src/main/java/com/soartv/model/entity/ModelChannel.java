package com.soartv.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("model_channel")
public class ModelChannel {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    private String name;
    private String protocol;
    private String baseUrl;
    private String apiKeyCipher;
    private Integer enabled;
    private Integer isDefault;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
