-- 邀请码加入申请：凭码不再直接成为成员，先落一条待审申请，项目所有者批准后才写 project_member。
-- 一个用户对一个项目最多一条申请；被拒后重新申请会把状态重置回 PENDING。
CREATE TABLE project_join_request (
    id         BIGINT      NOT NULL AUTO_INCREMENT,
    project_id BIGINT      NOT NULL COMMENT '申请加入的项目 id（云端项目）',
    user_id    BIGINT      NOT NULL COMMENT '申请人的云端账号 id',
    role       VARCHAR(16) NOT NULL DEFAULT 'EDITOR' COMMENT '审批通过后获得的角色（继承邀请码）',
    status     VARCHAR(16) NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/APPROVED/REJECTED',
    created_at DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '本次申请时间（重新申请会刷新）',
    decided_at DATETIME    NULL COMMENT '处理时间',
    decided_by BIGINT      NULL COMMENT '处理人（项目所有者）',
    PRIMARY KEY (id),
    UNIQUE KEY uk_join_project_user (project_id, user_id),
    KEY idx_join_project_status (project_id, status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci COMMENT '邀请码加入申请（待审批）';
