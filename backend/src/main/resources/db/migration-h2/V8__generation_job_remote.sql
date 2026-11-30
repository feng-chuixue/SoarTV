-- 跨机协同：对方机器发起的任务在本机只做镜像展示，不参与本机执行，也不允许本机取消
ALTER TABLE generation_job
    ADD COLUMN remote INTEGER NOT NULL DEFAULT 0;
ALTER TABLE generation_job
    ADD COLUMN remote_url VARCHAR(1024) NULL;
