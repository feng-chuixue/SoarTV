-- 插件注册表：随应用发布的内置接口与用户安装的接口插件，按用户隔离启停与配置。
CREATE TABLE IF NOT EXISTS plugin_registry (
    id           BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id      BIGINT       NOT NULL,
    plugin_id    VARCHAR(120) NOT NULL COMMENT '插件 ID',
    source       VARCHAR(24)  NOT NULL DEFAULT 'builtin' COMMENT 'builtin / package / manual',
    origin       VARCHAR(24)  NOT NULL DEFAULT 'official' COMMENT 'official / custom / thirdParty',
    name         VARCHAR(160) NOT NULL,
    version      VARCHAR(32)  NOT NULL DEFAULT '1.0.0',
    author       VARCHAR(160) NULL,
    description  TEXT         NULL,
    manifest     JSON         NULL COMMENT '用户安装插件的完整清单；内置接口从资源加载',
    config       JSON         NULL COMMENT 'configuration.fields 的填写值',
    enabled      TINYINT      NOT NULL DEFAULT 1,
    load_error   TEXT         NULL,
    installed_at DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_user_plugin (user_id, plugin_id)
) COMMENT '插件注册表';
