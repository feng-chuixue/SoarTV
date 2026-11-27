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
    public String protocol() {
        return "OPENAI";
    }

    @Override
    public MediaResult generate(ProviderRequest request) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", request.modelKey());
        body.put("prompt", request.prompt() == null ? "" : request.prompt());
        body.put("size", request.stringParam("size", "1280x720"));
        body.put("seconds", request.stringParam("duration", "8"));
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
}
