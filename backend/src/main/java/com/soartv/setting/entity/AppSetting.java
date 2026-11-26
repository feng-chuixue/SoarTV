package com.soartv.setting.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("app_setting")
public class AppSetting {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    private String scope;
    private String payload;
    private LocalDateTime updatedAt;
}
