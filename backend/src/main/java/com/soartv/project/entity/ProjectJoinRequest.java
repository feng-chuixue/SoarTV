package com.soartv.project.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 邀请码加入申请：凭码只产生一条待审记录，所有者批准后才真正写入 project_member。仅云端装配。 */
@Data
@TableName("project_join_request")
public class ProjectJoinRequest {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long projectId;
    private Long userId;
    private String role;
    private String status;
    private LocalDateTime createdAt;
    private LocalDateTime decidedAt;
    private Long decidedBy;
}
