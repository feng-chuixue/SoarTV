-- 项目成员与画布乐观锁：多用户协同的第一层（权限 + 版本冲突）
CREATE TABLE project_member (
    id         BIGINT      NOT NULL AUTO_INCREMENT,
    project_id BIGINT      NOT NULL,
    user_id    BIGINT      NOT NULL,
    role       VARCHAR(16) NOT NULL DEFAULT 'VIEWER' COMMENT 'OWNER/EDITOR/VIEWER',
    created_at DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_member_project_user (project_id, user_id),
    KEY idx_member_user (user_id),
    KEY idx_member_project (project_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci COMMENT '项目成员';

-- 存量项目的创建者全部补成 OWNER，否则升级后所有人都会看到「无权访问」
INSERT INTO project_member (project_id, user_id, role)
SELECT p.id, p.user_id, 'OWNER'
FROM project p;

ALTER TABLE canvas
    ADD COLUMN version INT NOT NULL DEFAULT 1 COMMENT '乐观锁版本号，每次保存 +1';
