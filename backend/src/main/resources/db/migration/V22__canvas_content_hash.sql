-- 快照内容指纹：判断「这次保存到底改没改画布」。
-- 版本号会被云端对齐/拉取/融合 bump，不能作为「有改动才推」的判据；
-- 推送端用 content_hash 与云端最新一版比较，相同则跳过、不再产生内容相同的相邻版本。
ALTER TABLE canvas
    ADD COLUMN content_hash VARCHAR(64) DEFAULT NULL COMMENT '最近一次成功推送的内容指纹（规范化 SHA-256 前16位）' AFTER sync_base;
