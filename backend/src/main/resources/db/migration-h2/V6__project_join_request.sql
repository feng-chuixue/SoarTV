-- 邀请码加入申请（与 db/migration/V13__project_join_request.sql 等价）。
-- 云端用它做「凭码申请、所有者批准」；本地模式不装配，建出来只为 schema 对齐。
CREATE TABLE project_join_request (
    id         BIGINT      NOT NULL AUTO_INCREMENT,
    project_id BIGINT      NOT NULL,
    user_id    BIGINT      NOT NULL,
    role       VARCHAR(16) NOT NULL DEFAULT 'EDITOR',
    status     VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    created_at TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    decided_at TIMESTAMP   NULL,
    decided_by BIGINT      NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_join_project_user UNIQUE (project_id, user_id)
);
CREATE INDEX idx_join_project_status ON project_join_request (project_id, status);
