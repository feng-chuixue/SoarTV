-- 默认模型网格：按能力（TEXT/IMAGE/VIDEO/AUDIO）指定默认使用的模型
ALTER TABLE model_entry
    ADD COLUMN is_default TINYINT NOT NULL DEFAULT 0 COMMENT '1 该能力的默认模型' AFTER enabled;
