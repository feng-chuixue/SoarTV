package com.soartv.job.provider;

import com.fasterxml.jackson.databind.JsonNode;
import com.soartv.common.BizException;
import com.soartv.common.ErrorCode;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 火山方舟（豆包 Seedance / 即梦）内容生成任务接口。
 * Base URL 形如 https://ark.cn-beijing.volces.com/api/v3
 */
@Component
public class VolcArkVideoProvider implements VideoProvider {

    private final ProviderHttp http;

    public VolcArkVideoProvider(ProviderHttp http) {
        this.http = http;
    }

    @Override
    public boolean asyncTask() {
        return true;
    }

    @Override
    public String protocol() {
        return "VOLC";
    }

    @Override
    public MediaResult generate(ProviderRequest request) {
        String text = request.prompt() == null ? "" : request.prompt();
        String ratio = request.stringParam("ratio", null);
        String duration = request.stringParam("duration", null);
        if (ratio != null && !text.contains("--ratio")) {
            text = text + " --ratio " + ratio;
        }
        if (duration != null && !text.contains("--duration")) {
            text = text + " --duration " + duration;
        }

        List<Map<String, Object>> content = new ArrayList<>();
        content.add(Map.of("type", "text", "text", text));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", request.modelKey());
        body.put("content", content);

        JsonNode created = http.post(request.channel(), request.apiKey(), "/contents/generations/tasks", body);
        String taskId = created.path("id").asText(null);
        if (taskId == null || taskId.isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "火山方舟没有返回任务 ID");
        }
        request.reportTaskId(taskId);
        request.report(20);

        JsonNode[] holder = new JsonNode[1];
        Polling.await(request, () -> {
            JsonNode status = http.get(request.channel(), request.apiKey(),
                    "/contents/generations/tasks/" + taskId);
            holder[0] = status;
            return switch (status.path("status").asText("")) {
                case "succeeded" -> Polling.Outcome.done();
                case "failed", "canceled", "cancelled" ->
                        Polling.Outcome.failed(status.path("error").path("message").asText("视频生成失败"));
                default -> Polling.Outcome.pending();
            };
        });

        String videoUrl = holder[0] == null ? null : holder[0].path("content").path("video_url").asText(null);
        if (videoUrl == null || videoUrl.isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "火山方舟没有返回视频地址");
        }
        return MediaResult.remote(videoUrl, Map.of(), "video/mp4", "mp4");
    }

    @Override
    public MediaResult fetchResult(ProviderRequest request, String taskId) {
        JsonNode[] holder = new JsonNode[1];
        Polling.await(request, () -> {
            JsonNode status = http.get(request.channel(), request.apiKey(),
                    "/contents/generations/tasks/" + taskId);
            holder[0] = status;
            return switch (status.path("status").asText("")) {
                case "succeeded" -> Polling.Outcome.done();
                case "failed", "canceled", "cancelled" ->
                        Polling.Outcome.failed(status.path("error").path("message").asText("视频生成失败"));
                default -> Polling.Outcome.pending();
            };
        });
        String videoUrl = holder[0] == null ? null : holder[0].path("content").path("video_url").asText(null);
        if (videoUrl == null || videoUrl.isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "火山方舟没有返回视频地址");
        }
        return MediaResult.remote(videoUrl, Map.of(), "video/mp4", "mp4");
    }
}
