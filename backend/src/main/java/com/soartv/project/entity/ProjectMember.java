package com.soartv.project.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 项目成员。OWNER 由 project.user_id 保证，同时也在表里落一行，方便统一查询。
 */
@Data
@TableName("project_member")
public class ProjectMember {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long projectId;
    private Long userId;
    /** OWNER / EDITOR / VIEWER */
    private String role;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
