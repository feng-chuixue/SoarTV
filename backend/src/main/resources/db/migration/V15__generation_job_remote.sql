-- 跨机协同：对方机器发起的任务在本机只做镜像展示，不参与本机执行，也不允许本机取消
ALTER TABLE generation_job
    ADD COLUMN remote TINYINT NOT NULL DEFAULT 0 COMMENT '1=协作者在对方机器发起，仅镜像展示',
    ADD COLUMN remote_url VARCHAR(1024) NULL COMMENT '镜像任务的产物地址（本机没有对应资产行）';
