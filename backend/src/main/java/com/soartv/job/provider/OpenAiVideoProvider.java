package com.soartv.job.provider;

import com.fasterxml.jackson.databind.JsonNode;
import com.soartv.common.BizException;
import com.soartv.common.ErrorCode;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * OpenAI 视频接口（Sora 及兼容网关）：POST /videos 建任务，GET /videos/{id} 轮询，
 * GET /videos/{id}/content 带鉴权下载成片。
 */
@Component
public class OpenAiVideoProvider implements VideoProvider {

    private final ProviderHttp http;

    public OpenAiVideoProvider(ProviderHttp http) {
        this.http = http;
    }

    @Override
    public boolean asyncTask() {
        return true;
    }

    @Override
    public String protocol() {
        return "OPENAI";
    }

    /** duration 必须落在网关允许的 1~15 内，否则直接 400。 */
    private int clampDuration(String raw) {
        try {
            int value = (int) Math.round(Double.parseDouble(raw));
            return Math.min(15, Math.max(5, value));
        } catch (Exception e) {
            return 5;
        }
    }

    @Override
    public MediaResult generate(ProviderRequest request) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", request.modelKey());
        body.put("prompt", request.prompt() == null ? "" : request.prompt());
        // 按 BeefAPI 文档（POST /v1/videos）提交：
        // duration 整数 1~15（参考模式 1~10）、resolution 是 480p/720p/1080p 枚举、
        // aspect_ratio 是 16:9 这类比例；seconds 只是 duration 的别名，保留做兼容。
        int duration = clampDuration(request.stringParam("duration", "5"));
        body.put("duration", duration);
        body.put("seconds", duration);
        body.put("resolution", request.stringParam("resolution", "720p").toLowerCase());
        String ratio = request.stringParam("aspectRatio", "");
        if (!ratio.isBlank()) {
            body.put("aspect_ratio", ratio);
        }
        body.put("size", request.stringParam("size", "1280x720"));
        // 参考素材：内置视频链路此前完全没传，画布上的 @ 资产等于白选
        Object images = request.params().get("images");
        if (images instanceof java.util.List<?> list && !list.isEmpty()) {
            body.put("images", list);
        }

        JsonNode created = http.post(request.channel(), request.apiKey(), "/videos", body);
        String taskId = created.path("id").asText(null);
        if (taskId == null || taskId.isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "视频渠道没有返回任务 ID");
        }
        request.reportTaskId(taskId);
        request.report(20);

        Polling.await(request, () -> {
            JsonNode status = http.get(request.channel(), request.apiKey(), "/videos/" + taskId);
            String state = status.path("status").asText("");
            request.report(20 + Math.min(60, status.path("progress").asInt(0) * 6 / 10));
            return switch (state) {
                case "completed", "succeeded" -> Polling.Outcome.done();
                case "failed", "cancelled", "canceled" ->
                        Polling.Outcome.failed(status.path("error").path("message").asText("视频生成失败"));
                default -> Polling.Outcome.pending();
            };
        });

        Map<String, String> headers = new LinkedHashMap<>();
        if (request.apiKey() != null && !request.apiKey().isBlank()) {
            headers.put(HttpHeaders.AUTHORIZATION, "Bearer " + request.apiKey());
        }
        return MediaResult.remote(http.url(request.channel(), "/videos/" + taskId + "/content"),
                headers, "video/mp4", "mp4");
    }

    @Override
    public MediaResult fetchResult(ProviderRequest request, String taskId) {
        Polling.await(request, () -> {
            JsonNode status = http.get(request.channel(), request.apiKey(), "/videos/" + taskId);
            String state = status.path("status").asText("");
            request.report(20 + Math.min(60, status.path("progress").asInt(0) * 6 / 10));
            return switch (state) {
                case "completed", "succeeded" -> Polling.Outcome.done();
                case "failed", "cancelled", "canceled" ->
                        Polling.Outcome.failed(status.path("error").path("message").asText("视频生成失败"));
                default -> Polling.Outcome.pending();
            };
        });
        Map<String, String> headers = new LinkedHashMap<>();
        if (request.apiKey() != null && !request.apiKey().isBlank()) {
            headers.put(HttpHeaders.AUTHORIZATION, "Bearer " + request.apiKey());
        }
        return MediaResult.remote(http.url(request.channel(), "/videos/" + taskId + "/content"),
                headers, "video/mp4", "mp4");
    }
}
