-- 本地项目/画布与云端副本的 id 映射（与 db/migration/V11__cloud_binding.sql 等价）。
ALTER TABLE project ADD COLUMN cloud_project_id BIGINT NULL;
CREATE INDEX idx_project_cloud ON project (cloud_project_id);

ALTER TABLE canvas ADD COLUMN cloud_canvas_id BIGINT NULL;
CREATE INDEX idx_canvas_cloud ON canvas (cloud_canvas_id);
