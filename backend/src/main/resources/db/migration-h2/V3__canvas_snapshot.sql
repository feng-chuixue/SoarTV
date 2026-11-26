-- 云端模式的画布快照（与 db/migration/V10__canvas_snapshot.sql 等价）。
-- 本地模式不会写入这张表；建出来只是让同一个 jar 在两种 profile 下都能启动。
CREATE TABLE canvas_snapshot (
    id          BIGINT    NOT NULL AUTO_INCREMENT,
    canvas_id   BIGINT    NOT NULL,
    version     INT       NOT NULL,
    payload     CLOB      NOT NULL,
    node_count  INT       NOT NULL DEFAULT 0,
    byte_size   INT       NOT NULL DEFAULT 0,
    uploaded_by BIGINT    NULL,
    created_at  TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    CONSTRAINT uk_snapshot_canvas_version UNIQUE (canvas_id, version)
);
CREATE INDEX idx_snapshot_canvas ON canvas_snapshot (canvas_id, id);
