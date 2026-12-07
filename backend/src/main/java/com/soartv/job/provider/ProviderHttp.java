package com.soartv.job.provider;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.soartv.common.BizException;
import com.soartv.common.ErrorCode;
import com.soartv.plugin.ChannelUrl;
import com.soartv.model.entity.ModelChannel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.net.SocketTimeoutException;
import java.util.Map;

/**
 * 对第三方模型接口的薄封装：拼 URL、带鉴权、把各家错误体统一成本项目的中文错误。
 */
@Component
public class ProviderHttp {

    private static final Logger log = LoggerFactory.getLogger(ProviderHttp.class);

    private final RestClient restClient;
    private final ObjectMapper objectMapper;

    public ProviderHttp(RestClient restClient, ObjectMapper objectMapper) {
        this.restClient = restClient;
        this.objectMapper = objectMapper;
    }

    public JsonNode post(ModelChannel channel, String apiKey, String path, Map<String, Object> body) {
        try {
            return restClient.post()
                    .uri(url(channel, path))
                    .headers(h -> auth(h, apiKey))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(JsonNode.class);
        } catch (RestClientResponseException e) {
            throw providerError(e, channel);
        } catch (ResourceAccessException e) {
            throw networkError(e);
        }
    }

    public JsonNode get(ModelChannel channel, String apiKey, String path) {
        try {
            return restClient.get()
                    .uri(url(channel, path))
                    .headers(h -> auth(h, apiKey))
                    .retrieve()
                    .body(JsonNode.class);
        } catch (RestClientResponseException e) {
            throw providerError(e, channel);
        } catch (ResourceAccessException e) {
            throw networkError(e);
        }
    }

    public byte[] postForBytes(ModelChannel channel, String apiKey, String path, Map<String, Object> body) {
        try {
            return restClient.post()
                    .uri(url(channel, path))
                    .headers(h -> auth(h, apiKey))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(byte[].class);
        } catch (RestClientResponseException e) {
            throw providerError(e, channel);
        } catch (ResourceAccessException e) {
            throw networkError(e);
        }
    }

    /**
     * 与插件协议执行器保持同一套拼接规则：地址里已带 /v1 就沿用，没带就自动补 /v1，
     * 末尾 # 表示按原样使用。避免合作伙伴预设的不带版本前缀地址打到网关根路径。
     */
    public String url(ModelChannel channel, String path) {
        return ChannelUrl.join(channel.getBaseUrl(), path);
    }

    private void auth(HttpHeaders headers, String apiKey) {
        if (apiKey != null && !apiKey.isBlank()) {
            headers.set(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey);
        }
    }

    private BizException providerError(RestClientResponseException e, ModelChannel channel) {
        String detail = extractError(e.getResponseBodyAsString());
        String channelName = channel == null || channel.getName() == null || channel.getName().isBlank()
                ? "未知渠道" : channel.getName();
        log.warn("provider error channel={} status={} detail={}", channelName, e.getStatusCode().value(), detail);
        return new BizException(ErrorCode.BAD_REQUEST,
                "模型渠道「" + channelName + "」返回错误(" + e.getStatusCode().value() + ")：" + detail);
    }

    private BizException networkError(ResourceAccessException e) {
        Throwable cause = e.getCause();
        if (cause instanceof SocketTimeoutException) {
            return BizException.badRequest("模型渠道响应超时，请稍后重试或更换渠道");
        }
        return BizException.badRequest("无法连接模型渠道，请检查 Base URL 是否正确、服务是否已启动");
    }

    private String extractError(String body) {
        if (body == null || body.isBlank()) {
            return "无错误详情";
        }
        try {
            JsonNode node = objectMapper.readTree(body);
            for (String path : new String[]{"error.message", "message", "error", "msg"}) {
                JsonNode value = node.at("/" + path.replace('.', '/'));
                if (value.isTextual() && !value.asText().isBlank()) {
                    return truncate(value.asText());
                }
            }
        } catch (Exception ignored) {
            // 非 JSON 错误体，走原文兜底
        }
        return truncate(body);
    }

    private String truncate(String text) {
        return text.length() > 300 ? text.substring(0, 300) : text;
    }
}
