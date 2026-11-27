package com.soartv.project.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 项目邀请码：一个项目一个码，锁定项目；不同云端账号凭码加入成为成员。仅云端装配。 */
@Data
@TableName("project_invite")
public class ProjectInvite {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long projectId;
    private String code;
    private String role;
    private Long createdBy;
    private Integer active;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
