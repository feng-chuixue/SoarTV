-- SoarTV（BeefTV 复刻）初始表结构：AI 视频创作工作台
SET NAMES utf8mb4;

CREATE TABLE sys_user (
    id            BIGINT       NOT NULL AUTO_INCREMENT,
    username      VARCHAR(64)  NOT NULL,
    password_hash VARCHAR(100) NOT NULL,
    nickname      VARCHAR(64)  NULL,
    avatar_url    VARCHAR(512) NULL,
    email         VARCHAR(128) NULL,
    status        TINYINT      NOT NULL DEFAULT 1 COMMENT '1 正常 0 禁用',
    deleted       TINYINT      NOT NULL DEFAULT 0,
    created_at    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_user_username (username)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci COMMENT '用户';

CREATE TABLE sys_role (
    id          BIGINT      NOT NULL AUTO_INCREMENT,
    code        VARCHAR(32) NOT NULL,
    name        VARCHAR(64) NOT NULL,
    description VARCHAR(255) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_role_code (code)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci COMMENT '角色';

CREATE TABLE sys_user_role (
    user_id BIGINT NOT NULL,
    role_id BIGINT NOT NULL,
    PRIMARY KEY (user_id, role_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci COMMENT '用户角色';

CREATE TABLE refresh_token (
    id         BIGINT       NOT NULL AUTO_INCREMENT,
    user_id    BIGINT       NOT NULL,
    token_hash CHAR(64)     NOT NULL,
    expires_at DATETIME     NOT NULL,
    revoked    TINYINT      NOT NULL DEFAULT 0,
    user_agent VARCHAR(255) NULL,
    ip         VARCHAR(64)  NULL,
    created_at DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_rt_hash (token_hash),
    KEY idx_rt_user (user_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci COMMENT '刷新令牌';

CREATE TABLE project (
    id          BIGINT       NOT NULL AUTO_INCREMENT,
    user_id     BIGINT       NOT NULL,
    name        VARCHAR(200) NOT NULL,
    description VARCHAR(1000) NULL,
    cover_url   VARCHAR(512) NULL,
    folder      VARCHAR(128) NOT NULL DEFAULT '默认',
    status      VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE/ARCHIVED',
    deleted     TINYINT      NOT NULL DEFAULT 0,
    created_at  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_project_user (user_id, updated_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci COMMENT '项目';

CREATE TABLE canvas (
    id         BIGINT       NOT NULL AUTO_INCREMENT,
    project_id BIGINT       NOT NULL,
    name       VARCHAR(200) NOT NULL DEFAULT '画布 1',
    viewport   JSON         NULL COMMENT '{x,y,zoom}',
    sort       INT          NOT NULL DEFAULT 0,
    deleted    TINYINT      NOT NULL DEFAULT 0,
    created_at DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_canvas_project (project_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci COMMENT '画板';

CREATE TABLE canvas_node (
    id         BIGINT       NOT NULL AUTO_INCREMENT,
    canvas_id  BIGINT       NOT NULL,
    node_key   VARCHAR(40)  NOT NULL COMMENT '前端稳定 id',
    type       VARCHAR(24)  NOT NULL COMMENT 'TEXT/IMAGE/VIDEO/AUDIO/STORYBOARD',
    title      VARCHAR(200) NULL,
    x          DOUBLE       NOT NULL DEFAULT 0,
    y          DOUBLE       NOT NULL DEFAULT 0,
    width      DOUBLE       NULL,
    height     DOUBLE       NULL,
    z_index    INT          NOT NULL DEFAULT 0,
    status     VARCHAR(16)  NOT NULL DEFAULT 'IDLE' COMMENT 'IDLE/RUNNING/DONE/ERROR',
    data       JSON         NULL,
    deleted    TINYINT      NOT NULL DEFAULT 0,
    created_at DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_node_key (canvas_id, node_key),
    KEY idx_node_canvas (canvas_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci COMMENT '画布节点';

CREATE TABLE canvas_edge (
    id            BIGINT      NOT NULL AUTO_INCREMENT,
    canvas_id     BIGINT      NOT NULL,
    edge_key      VARCHAR(40) NOT NULL,
    source_key    VARCHAR(40) NOT NULL,
    target_key    VARCHAR(40) NOT NULL,
    source_handle VARCHAR(64) NULL,
    target_handle VARCHAR(64) NULL,
    label         VARCHAR(128) NULL,
    data          JSON        NULL,
    deleted       TINYINT     NOT NULL DEFAULT 0,
    created_at    DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_edge_key (canvas_id, edge_key),
    KEY idx_edge_canvas (canvas_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci COMMENT '画布连线';

CREATE TABLE asset (
    id               BIGINT       NOT NULL AUTO_INCREMENT,
    user_id          BIGINT       NOT NULL,
    project_id       BIGINT       NULL,
    type             VARCHAR(16)  NOT NULL COMMENT 'IMAGE/VIDEO/AUDIO/TEXT',
    name             VARCHAR(255) NOT NULL,
    url              VARCHAR(1024) NOT NULL,
    thumb_url        VARCHAR(1024) NULL,
    mime             VARCHAR(128) NULL,
    size_bytes       BIGINT       NOT NULL DEFAULT 0,
    width            INT          NULL,
    height           INT          NULL,
    duration_seconds INT          NULL,
    source           VARCHAR(16)  NOT NULL DEFAULT 'UPLOAD' COMMENT 'UPLOAD/GENERATED',
    meta             JSON         NULL,
    deleted          TINYINT      NOT NULL DEFAULT 0,
    created_at       DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_asset_user (user_id, created_at),
    KEY idx_asset_project (project_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci COMMENT '素材资产';

CREATE TABLE model_channel (
    id             BIGINT       NOT NULL AUTO_INCREMENT,
    user_id        BIGINT       NOT NULL,
    name           VARCHAR(128) NOT NULL,
    protocol       VARCHAR(32)  NOT NULL DEFAULT 'OPENAI' COMMENT 'OPENAI/ANTHROPIC/GEMINI/CUSTOM',
    base_url       VARCHAR(512) NOT NULL,
    api_key_cipher VARCHAR(1024) NULL COMMENT 'AES-GCM 密文',
    enabled        TINYINT      NOT NULL DEFAULT 1,
    is_default     TINYINT      NOT NULL DEFAULT 0,
    created_at     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_channel_user (user_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci COMMENT '模型渠道';

CREATE TABLE model_entry (
    id          BIGINT       NOT NULL AUTO_INCREMENT,
    channel_id  BIGINT       NOT NULL,
    model_key   VARCHAR(160) NOT NULL,
    display_name VARCHAR(160) NOT NULL,
    capability  VARCHAR(16)  NOT NULL COMMENT 'TEXT/IMAGE/VIDEO/AUDIO',
    enabled     TINYINT      NOT NULL DEFAULT 1,
    meta        JSON         NULL,
    created_at  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_model (channel_id, model_key, capability),
    KEY idx_model_cap (capability)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci COMMENT '渠道下的模型';

CREATE TABLE generation_job (
    id              BIGINT       NOT NULL AUTO_INCREMENT,
    user_id         BIGINT       NOT NULL,
    project_id      BIGINT       NULL,
    canvas_id       BIGINT       NULL,
    node_key        VARCHAR(40)  NULL,
    capability      VARCHAR(16)  NOT NULL COMMENT 'TEXT/IMAGE/VIDEO/AUDIO',
    channel_id      BIGINT       NOT NULL,
    model_key       VARCHAR(160) NOT NULL,
    prompt          TEXT         NULL,
    params          JSON         NULL,
    status          VARCHAR(16)  NOT NULL DEFAULT 'QUEUED' COMMENT 'QUEUED/RUNNING/SUCCEEDED/FAILED/CANCELED',
    progress        INT          NOT NULL DEFAULT 0,
    result_text     MEDIUMTEXT   NULL,
    result_asset_id BIGINT       NULL,
    error_message   VARCHAR(1000) NULL,
    retry_count     INT          NOT NULL DEFAULT 0,
    started_at      DATETIME     NULL,
    finished_at     DATETIME     NULL,
    created_at      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_job_user (user_id, created_at),
    KEY idx_job_status (status, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci COMMENT '生成任务';

CREATE TABLE project_file (
    id         BIGINT       NOT NULL AUTO_INCREMENT,
    project_id BIGINT       NOT NULL,
    name       VARCHAR(255) NOT NULL,
    url        VARCHAR(1024) NOT NULL,
    mime       VARCHAR(128) NULL,
    size_bytes BIGINT       NOT NULL DEFAULT 0,
    created_at DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_pf_project (project_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci COMMENT '项目导入导出文件';
