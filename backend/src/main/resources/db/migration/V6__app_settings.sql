-- 通用设置项：按用户 + 作用域存一段 JSON（参考素材传输、云存储、接口插件都在这里）
CREATE TABLE IF NOT EXISTS app_setting
(
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id    BIGINT      NOT NULL,
    scope      VARCHAR(64) NOT NULL COMMENT '作用域，如 storage / reference-transport / channel-plugins',
    payload    JSON        NULL,
    updated_at DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_user_scope (user_id, scope)
) COMMENT '用户级设置';
