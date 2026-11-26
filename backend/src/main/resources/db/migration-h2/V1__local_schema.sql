-- 桌面端（嵌入式 H2）用的建表脚本：与 db/migration 的 MySQL 迁移等价，合成一份。
--
-- 为什么单独一份：MySQL 迁移里全是 ENGINE / CHARSET / COMMENT / MODIFY 这些方言，
-- H2 的 MySQL 模式只能吃下大半。桌面端是「一次性建库」，不需要迁移历史，
-- 所以这里给的是「V1..V9 合并后的最终结构」。以后 MySQL 侧加表加列，记得同步这里。
--
-- 约定：JSON 列统一用 CLOB —— H2 的 JSON 类型要求参数带 FORMAT JSON，
-- 而 MyBatis 直接塞字符串，用 CLOB 最省事，读写行为与 MySQL JSON 对业务等价。

CREATE TABLE sys_user (
    id            BIGINT       NOT NULL AUTO_INCREMENT,
    username      VARCHAR(64)  NOT NULL,
    password_hash VARCHAR(100) NOT NULL,
    nickname      VARCHAR(64)  NULL,
    avatar_url    VARCHAR(512) NULL,
    email         VARCHAR(128) NULL,
    status        TINYINT      NOT NULL DEFAULT 1,
    deleted       TINYINT      NOT NULL DEFAULT 0,
    created_at    TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at    TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    CONSTRAINT uk_user_username UNIQUE (username)
);

CREATE TABLE sys_role (
    id          BIGINT      NOT NULL AUTO_INCREMENT,
    code        VARCHAR(32) NOT NULL,
    name        VARCHAR(64) NOT NULL,
    description VARCHAR(255) NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_role_code UNIQUE (code)
);

CREATE TABLE sys_user_role (
    user_id BIGINT NOT NULL,
    role_id BIGINT NOT NULL,
    PRIMARY KEY (user_id, role_id)
);

CREATE TABLE refresh_token (
    id         BIGINT       NOT NULL AUTO_INCREMENT,
    user_id    BIGINT       NOT NULL,
    token_hash CHAR(64)     NOT NULL,
    expires_at TIMESTAMP    NOT NULL,
    revoked    TINYINT      NOT NULL DEFAULT 0,
    user_agent VARCHAR(255) NULL,
    ip         VARCHAR(64)  NULL,
    created_at TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    CONSTRAINT uk_rt_hash UNIQUE (token_hash)
);
CREATE INDEX idx_rt_user ON refresh_token (user_id);

CREATE TABLE project (
    id          BIGINT       NOT NULL AUTO_INCREMENT,
    user_id     BIGINT       NOT NULL,
    name        VARCHAR(200) NOT NULL,
    description VARCHAR(1000) NULL,
    cover_url   VARCHAR(512) NULL,
    folder      VARCHAR(128) NOT NULL DEFAULT '默认',
    status      VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE',
    deleted     TINYINT      NOT NULL DEFAULT 0,
    created_at  TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at  TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id)
);
CREATE INDEX idx_project_user ON project (user_id, updated_at);

CREATE TABLE canvas (
    id         BIGINT       NOT NULL AUTO_INCREMENT,
    project_id BIGINT       NOT NULL,
    name       VARCHAR(200) NOT NULL DEFAULT '画布 1',
    viewport   CLOB         NULL,
    sort       INT          NOT NULL DEFAULT 0,
    deleted    TINYINT      NOT NULL DEFAULT 0,
    created_at TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    version    INT          NOT NULL DEFAULT 1,
    PRIMARY KEY (id)
);
CREATE INDEX idx_canvas_project ON canvas (project_id);

CREATE TABLE canvas_node (
    id         BIGINT      NOT NULL AUTO_INCREMENT,
    canvas_id  BIGINT      NOT NULL,
    node_key   VARCHAR(80) NOT NULL,
    type       VARCHAR(24) NOT NULL,
    title      VARCHAR(200) NULL,
    x          DOUBLE      NOT NULL DEFAULT 0,
    y          DOUBLE      NOT NULL DEFAULT 0,
    width      DOUBLE      NULL,
    height     DOUBLE      NULL,
    z_index    INT         NOT NULL DEFAULT 0,
    status     VARCHAR(16) NOT NULL DEFAULT 'IDLE',
    data       CLOB        NULL,
    deleted    TINYINT     NOT NULL DEFAULT 0,
    created_at TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    CONSTRAINT uk_node_key UNIQUE (canvas_id, node_key)
);
CREATE INDEX idx_node_canvas ON canvas_node (canvas_id);

CREATE TABLE canvas_edge (
    id            BIGINT       NOT NULL AUTO_INCREMENT,
    canvas_id     BIGINT       NOT NULL,
    edge_key      VARCHAR(120) NOT NULL,
    source_key    VARCHAR(80)  NOT NULL,
    target_key    VARCHAR(80)  NOT NULL,
    source_handle VARCHAR(64)  NULL,
    target_handle VARCHAR(64)  NULL,
    label         VARCHAR(128) NULL,
    data          CLOB         NULL,
    deleted       TINYINT      NOT NULL DEFAULT 0,
    created_at    TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    CONSTRAINT uk_edge_key UNIQUE (canvas_id, edge_key)
);
CREATE INDEX idx_edge_canvas ON canvas_edge (canvas_id);

CREATE TABLE asset (
    id               BIGINT        NOT NULL AUTO_INCREMENT,
    user_id          BIGINT        NOT NULL,
    project_id       BIGINT        NULL,
    type             VARCHAR(16)   NOT NULL,
    name             VARCHAR(255)  NOT NULL,
    url              VARCHAR(1024) NOT NULL,
    thumb_url        VARCHAR(1024) NULL,
    mime             VARCHAR(128)  NULL,
    size_bytes       BIGINT        NOT NULL DEFAULT 0,
    width            INT           NULL,
    height           INT           NULL,
    duration_seconds INT           NULL,
    source           VARCHAR(16)   NOT NULL DEFAULT 'UPLOAD',
    meta             CLOB          NULL,
    deleted          TINYINT       NOT NULL DEFAULT 0,
    created_at       TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id)
);
CREATE INDEX idx_asset_user ON asset (user_id, created_at);
CREATE INDEX idx_asset_project ON asset (project_id);

CREATE TABLE model_channel (
    id             BIGINT        NOT NULL AUTO_INCREMENT,
    user_id        BIGINT        NOT NULL,
    name           VARCHAR(128)  NOT NULL,
    protocol       VARCHAR(32)   NOT NULL DEFAULT 'OPENAI',
    base_url       VARCHAR(512)  NOT NULL,
    api_key_cipher VARCHAR(1024) NULL,
    enabled        TINYINT       NOT NULL DEFAULT 1,
    is_default     TINYINT       NOT NULL DEFAULT 0,
    created_at     TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at     TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id)
);
CREATE INDEX idx_channel_user ON model_channel (user_id);

CREATE TABLE model_entry (
    id           BIGINT       NOT NULL AUTO_INCREMENT,
    channel_id   BIGINT       NOT NULL,
    model_key    VARCHAR(160) NOT NULL,
    display_name VARCHAR(160) NOT NULL,
    capability   VARCHAR(16)  NOT NULL,
    enabled      TINYINT      NOT NULL DEFAULT 1,
    is_default   TINYINT      NOT NULL DEFAULT 0,
    meta         CLOB         NULL,
    created_at   TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    CONSTRAINT uk_model UNIQUE (channel_id, model_key, capability)
);
CREATE INDEX idx_model_cap ON model_entry (capability);

CREATE TABLE generation_job (
    id              BIGINT        NOT NULL AUTO_INCREMENT,
    user_id         BIGINT        NOT NULL,
    project_id      BIGINT        NULL,
    canvas_id       BIGINT        NULL,
    node_key        VARCHAR(80)   NULL,
    capability      VARCHAR(16)   NOT NULL,
    channel_id      BIGINT        NOT NULL,
    model_key       VARCHAR(160)  NOT NULL,
    prompt          CLOB          NULL,
    params          CLOB          NULL,
    status          VARCHAR(16)   NOT NULL DEFAULT 'QUEUED',
    progress        INT           NOT NULL DEFAULT 0,
    result_text     CLOB          NULL,
    result_asset_id BIGINT        NULL,
    error_message   VARCHAR(1000) NULL,
    retry_count     INT           NOT NULL DEFAULT 0,
    started_at      TIMESTAMP     NULL,
    finished_at     TIMESTAMP     NULL,
    created_at      TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id)
);
CREATE INDEX idx_job_user ON generation_job (user_id, created_at);
CREATE INDEX idx_job_status ON generation_job (status, created_at);

CREATE TABLE project_file (
    id         BIGINT        NOT NULL AUTO_INCREMENT,
    project_id BIGINT        NOT NULL,
    name       VARCHAR(255)  NOT NULL,
    url        VARCHAR(1024) NOT NULL,
    mime       VARCHAR(128)  NULL,
    size_bytes BIGINT        NOT NULL DEFAULT 0,
    created_at TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id)
);
CREATE INDEX idx_pf_project ON project_file (project_id);

CREATE TABLE skill (
    id                    BIGINT       NOT NULL AUTO_INCREMENT,
    slug                  VARCHAR(64)  NOT NULL,
    name                  VARCHAR(128) NOT NULL,
    summary               VARCHAR(512) NULL,
    category              VARCHAR(32)  NOT NULL DEFAULT 'GENERAL',
    author                VARCHAR(64)  NOT NULL DEFAULT 'SoarTV',
    official              TINYINT      NOT NULL DEFAULT 1,
    visibility            TINYINT      NOT NULL DEFAULT 1,
    latest_version        VARCHAR(32)  NOT NULL,
    required_capabilities VARCHAR(128) NULL,
    enabled               TINYINT      NOT NULL DEFAULT 1,
    owner_id              BIGINT       NULL,
    install_count         INT          NOT NULL DEFAULT 0,
    created_at            TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at            TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    CONSTRAINT uk_skill_slug UNIQUE (slug)
);
CREATE INDEX idx_skill_owner ON skill (owner_id);

CREATE TABLE skill_version (
    id         BIGINT      NOT NULL AUTO_INCREMENT,
    skill_id   BIGINT      NOT NULL,
    version    VARCHAR(32) NOT NULL,
    changelog  VARCHAR(512) NULL,
    content_md CLOB        NOT NULL,
    created_at TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    CONSTRAINT uk_skill_version UNIQUE (skill_id, version)
);
CREATE INDEX idx_version_skill ON skill_version (skill_id);

CREATE TABLE user_skill (
    id              BIGINT      NOT NULL AUTO_INCREMENT,
    user_id         BIGINT      NOT NULL,
    skill_id        BIGINT      NOT NULL,
    version         VARCHAR(32) NOT NULL,
    status          TINYINT     NOT NULL DEFAULT 1,
    source_skill_id BIGINT      NULL,
    created_at      TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at      TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    CONSTRAINT uk_user_skill UNIQUE (user_id, skill_id)
);
CREATE INDEX idx_user_skill_user ON user_skill (user_id);

CREATE TABLE app_setting (
    id         BIGINT      NOT NULL AUTO_INCREMENT,
    user_id    BIGINT      NOT NULL,
    scope      VARCHAR(64) NOT NULL,
    payload    CLOB        NULL,
    updated_at TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    CONSTRAINT uk_user_scope UNIQUE (user_id, scope)
);

CREATE TABLE plugin_registry (
    id           BIGINT       NOT NULL AUTO_INCREMENT,
    user_id      BIGINT       NOT NULL,
    plugin_id    VARCHAR(120) NOT NULL,
    source       VARCHAR(24)  NOT NULL DEFAULT 'builtin',
    origin       VARCHAR(24)  NOT NULL DEFAULT 'official',
    name         VARCHAR(160) NOT NULL,
    version      VARCHAR(32)  NOT NULL DEFAULT '1.0.0',
    author       VARCHAR(160) NULL,
    description  CLOB         NULL,
    manifest     CLOB         NULL,
    config       CLOB         NULL,
    enabled      TINYINT      NOT NULL DEFAULT 1,
    load_error   CLOB         NULL,
    installed_at TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at   TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    CONSTRAINT uk_user_plugin UNIQUE (user_id, plugin_id)
);

CREATE TABLE project_member (
    id         BIGINT      NOT NULL AUTO_INCREMENT,
    project_id BIGINT      NOT NULL,
    user_id    BIGINT      NOT NULL,
    role       VARCHAR(16) NOT NULL DEFAULT 'VIEWER',
    created_at TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    CONSTRAINT uk_member_project_user UNIQUE (project_id, user_id)
);
CREATE INDEX idx_member_user ON project_member (user_id);
CREATE INDEX idx_member_project ON project_member (project_id);
