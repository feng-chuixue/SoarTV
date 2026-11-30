-- 画布删除墓碑：云端对齐只补「本地从未有过」的节点，用户删掉的不能因为云端旧快照又回来
CREATE TABLE IF NOT EXISTS canvas_tombstone (
    id         BIGINT       NOT NULL AUTO_INCREMENT,
    canvas_id  BIGINT       NOT NULL,
    kind       VARCHAR(8)   NOT NULL COMMENT 'node / edge',
    item_key   VARCHAR(128) NOT NULL,
    deleted_at DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_canvas_tombstone (canvas_id, kind, item_key),
    KEY idx_tombstone_time (canvas_id, deleted_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci COMMENT '画布删除墓碑：云端对齐时不再把用户删掉的节点/连线补回来';
