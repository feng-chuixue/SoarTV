-- 任务胶囊的「清除」只是从画布任务列表里隐藏，任务中心仍然要能查到
ALTER TABLE generation_job ADD COLUMN cleared INTEGER NOT NULL DEFAULT 0;
