package com.soartv.job.provider;

/** 任务在执行过程中被用户取消，用于跳出轮询而不是记为失败。 */
public class JobCanceledException extends RuntimeException {

    public JobCanceledException() {
        super("任务已取消");
    }
}
