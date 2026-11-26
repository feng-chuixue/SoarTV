-- 本地为主模式的云端绑定：本地项目/画布与云端副本的 id 映射。
-- 两个字段都为空 = 纯本地项目，不参与云端同步；绑定后由同步器按此对应推送快照。
ALTER TABLE project
    ADD COLUMN cloud_project_id BIGINT NULL COMMENT '云端项目 id（app.cloud-sync 绑定后写入）',
    ADD KEY idx_project_cloud (cloud_project_id);

ALTER TABLE canvas
    ADD COLUMN cloud_canvas_id BIGINT NULL COMMENT '云端画布 id，快照推送到云端时用它寻址',
    ADD KEY idx_canvas_cloud (cloud_canvas_id);
