-- 画布删除墓碑：云端对齐只补「本地从未有过」的节点，用户删掉的不能因为云端旧快照又回来
CREATE TABLE IF NOT EXISTS canvas_tombstone (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    canvas_id  BIGINT       NOT NULL,
    kind       VARCHAR(8)   NOT NULL,
    item_key   VARCHAR(128) NOT NULL,
    deleted_at TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (canvas_id, kind, item_key)
);
