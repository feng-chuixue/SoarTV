package com.soartv.job.provider;

import com.fasterxml.jackson.databind.JsonNode;
import com.soartv.common.BizException;
import com.soartv.common.ErrorCode;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 可灵（Kling）文生视频接口。Base URL 形如 https://api-beijing.klingai.com/v1
 * 渠道密钥填 API Key（若自建网关要求 JWT，直接把签好的 token 填进来即可）。
 */
@Component
public class KlingVideoProvider implements VideoProvider {

    private final ProviderHttp http;

    public KlingVideoProvider(ProviderHttp http) {
        this.http = http;
    }

    @Override
    public boolean asyncTask() {
        return true;
    }

    @Override
    public String protocol() {
        return "KLING";
    }

    @Override
    public MediaResult generate(ProviderRequest request) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model_name", request.modelKey());
        body.put("prompt", request.prompt() == null ? "" : request.prompt());
        body.put("negative_prompt", request.stringParam("negativePrompt", "模糊, 变形, 低质量"));
        body.put("duration", request.stringParam("duration", "5"));
        body.put("aspect_ratio", request.stringParam("ratio", "16:9"));
        body.put("mode", request.stringParam("mode", "std"));

        JsonNode created = http.post(request.channel(), request.apiKey(), "/videos/text2video", body);
        checkCode(created, "创建视频任务");
        String taskId = created.path("data").path("task_id").asText(null);
        if (taskId == null || taskId.isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "可灵没有返回任务 ID");
        }
        request.reportTaskId(taskId);
        request.report(20);

        JsonNode[] holder = new JsonNode[1];
        Polling.await(request, () -> {
            JsonNode status = http.get(request.channel(), request.apiKey(), "/videos/text2video/" + taskId);
            holder[0] = status;
            String state = status.path("data").path("task_status").asText("");
            return switch (state) {
                case "succeed" -> Polling.Outcome.done();
                case "failed" -> Polling.Outcome.failed(status.path("data").path("task_status_msg").asText("视频生成失败"));
                default -> Polling.Outcome.pending();
            };
        });

        String videoUrl = holder[0] == null ? null
                : holder[0].path("data").path("task_result").path("videos").path(0).path("url").asText(null);
        if (videoUrl == null || videoUrl.isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "可灵没有返回视频地址");
        }
        return MediaResult.remote(videoUrl, Map.of(), "video/mp4", "mp4");
    }

    private void checkCode(JsonNode node, String action) {
        int code = node.path("code").asInt(0);
        if (code != 0) {
            String message = node.path("message").asText("未知错误");
            throw new BizException(ErrorCode.BAD_REQUEST, action + "失败：" + message + "（code=" + code + "）");
        }
    }

    @Override
    public MediaResult fetchResult(ProviderRequest request, String taskId) {
        JsonNode[] holder = new JsonNode[1];
        Polling.await(request, () -> {
            JsonNode status = http.get(request.channel(), request.apiKey(), "/videos/text2video/" + taskId);
            holder[0] = status;
            String state = status.path("data").path("task_status").asText("");
            return switch (state) {
                case "succeed" -> Polling.Outcome.done();
                case "failed" -> Polling.Outcome.failed(status.path("data").path("task_status_msg").asText("视频生成失败"));
                default -> Polling.Outcome.pending();
            };
        });
        String videoUrl = holder[0] == null ? null
                : holder[0].path("data").path("task_result").path("videos").path(0).path("url").asText(null);
        if (videoUrl == null || videoUrl.isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "可灵没有返回视频地址");
        }
        return MediaResult.remote(videoUrl, Map.of(), "video/mp4", "mp4");
    }
}
