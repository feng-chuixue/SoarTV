package com.soartv.job;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

public final class JobDtos {

    private JobDtos() {
    }

    public record CreateJobRequest(
            @NotBlank(message = "不能为空") String capability,
            Long channelId,
            @Size(max = 160, message = "最多 160 个字符") String modelKey,
            @Size(max = 8000, message = "提示词最多 8000 个字符") String prompt,
            Map<String, Object> params,
            Long projectId,
            Long canvasId,
            String nodeKey,
            List<Long> referenceAssetIds,
            Long skillId) {
    }

    public record JobView(Long id, String capability, String status, int progress, String prompt,
                          String modelKey, Long channelId, Long resultAssetId, String resultAssetUrl,
                          String resultText, String errorMessage, String nodeKey,
                          Long projectId, Long canvasId,
                          LocalDateTime createdAt, LocalDateTime finishedAt,
                          /** true = 协作者在对方机器发起，本机只镜像展示（不可取消） */
                          boolean remote,
                          /** true = 保存了上游任务号，任务中断后可以「查询结果」续上 */
                          boolean hasRemoteTaskId,
                          /** 所属项目 / 画布 / 节点标题：任务中心按这个展示来源 */
                          String projectName, String canvasName, String nodeTitle) {
    }
}
