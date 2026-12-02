package com.soartv.job.provider;

public interface VideoProvider {

    /** 渠道协议标识，与 model_channel.protocol 对应。 */
    String protocol();

    MediaResult generate(ProviderRequest request);

    /**
     * 是否「提交后轮询」的异步接口。异步接口必须在提交后调用 {@code request.reportTaskId(taskId)}，
     * 否则 JobExecutor 会在任务结束时直接判失败——上游任务号不落库，失败后无法重新查询。
     */
    default boolean asyncTask() {
        return false;
    }

    /**
     * 按已提交的上游任务 id 查询结果（任务失败/应用重启后「重新查询」用）。
     *
     * <p>默认不支持：插件协议任务的 task id 在插件运行时内部，不在此列。
     * 返回 null 表示上游仍在生成，调用方可以稍后再查。
     */
    default MediaResult fetchResult(ProviderRequest request, String taskId) {
        throw new com.soartv.common.BizException(com.soartv.common.ErrorCode.BAD_REQUEST,
                "该渠道协议不支持重新查询上游结果，请重新生成");
    }
}
