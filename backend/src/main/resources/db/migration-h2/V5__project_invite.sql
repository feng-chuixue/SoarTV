-- 项目邀请码（与 db/migration/V12__project_invite.sql 等价）。
-- 本地模式不装配邀请码服务；建出来只为保持两种 profile 的 schema 一致，也方便本地联调云端协同。
CREATE TABLE project_invite (
    id         BIGINT      NOT NULL AUTO_INCREMENT,
    project_id BIGINT      NOT NULL,
    code       VARCHAR(32) NOT NULL,
    role       VARCHAR(16) NOT NULL DEFAULT 'EDITOR',
    created_by BIGINT      NOT NULL,
    active     TINYINT     NOT NULL DEFAULT 1,
    created_at TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    CONSTRAINT uk_invite_project UNIQUE (project_id),
    CONSTRAINT uk_invite_code UNIQUE (code)
);
CREATE INDEX idx_invite_code ON project_invite (code);
