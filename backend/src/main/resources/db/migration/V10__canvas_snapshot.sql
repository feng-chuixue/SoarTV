-- 云端模式的画布快照：本地是真相，这里只是「换机恢复 + 备份」。
--
-- 写入时机由桌面端决定（去抖 8s / 成员全部离开 / 关闭项目前），不是每次编辑都写。
-- 一张画布只保留最近若干版（app.cloud.snapshot-keep），旧的在写入时裁掉。
CREATE TABLE canvas_snapshot (
    id          BIGINT    NOT NULL AUTO_INCREMENT,
    canvas_id   BIGINT    NOT NULL,
    version     INT       NOT NULL COMMENT '对应 canvas.version，同一版本只存一份',
    payload     LONGTEXT  NOT NULL COMMENT '整图 JSON：{nodes,edges,viewport}',
    node_count  INT       NOT NULL DEFAULT 0,
    byte_size   INT       NOT NULL DEFAULT 0,
    uploaded_by BIGINT    NULL COMMENT '上传者 user_id，用于区分谁的最后一次改动',
    created_at  DATETIME  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_snapshot_canvas_version (canvas_id, version),
    KEY idx_snapshot_canvas (canvas_id, id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci COMMENT '画布快照';
