-- 节点与连线的稳定 id 由前端生成，格式为 <类型>-<时间戳36进制>-<随机串>，
-- 40 位在「连线 id 拼接两端节点 id」时会被截断，导致整张画布保存失败。
ALTER TABLE canvas_node
    MODIFY node_key VARCHAR(80) NOT NULL COMMENT '前端稳定 id';

ALTER TABLE canvas_edge
    MODIFY edge_key VARCHAR(120) NOT NULL,
    MODIFY source_key VARCHAR(80) NOT NULL,
    MODIFY target_key VARCHAR(80) NOT NULL;
