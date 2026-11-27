-- 项目邀请码：按项目生成，一个项目一个码；不同云端账号凭码加入同一项目成为成员。
-- 邀请码只是「锁定项目」的凭证，不含密码；加入者用自己的云端账号登录后兑换。
CREATE TABLE project_invite (
    id         BIGINT      NOT NULL AUTO_INCREMENT,
    project_id BIGINT      NOT NULL COMMENT '邀请码锁定的项目 id',
    code       VARCHAR(32) NOT NULL COMMENT '邀请码（明文展示给加入者）',
    role       VARCHAR(16) NOT NULL DEFAULT 'EDITOR' COMMENT '加入者获得的角色：EDITOR/VIEWER',
    created_by BIGINT      NOT NULL COMMENT '生成邀请码的用户 id（项目所有者）',
    active     TINYINT     NOT NULL DEFAULT 1 COMMENT '1 有效，0 已重置',
    created_at DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_invite_project (project_id),
    UNIQUE KEY uk_invite_code (code),
    KEY idx_invite_code (code)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci COMMENT '项目邀请码';
