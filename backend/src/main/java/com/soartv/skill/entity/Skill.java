package com.soartv.skill.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("skill")
public class Skill {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String slug;
    private String name;
    private String summary;
    private String category;
    private String author;
    private Integer official;
    private Integer visibility;
    private String latestVersion;
    private String requiredCapabilities;
    private Integer enabled;
    private Long ownerId;
    private Integer installCount;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
