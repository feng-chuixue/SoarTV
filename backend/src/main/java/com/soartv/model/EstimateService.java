package com.soartv.model;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.soartv.common.CryptoService;
import com.soartv.plugin.ChannelUrl;
import com.soartv.model.entity.ModelChannel;
import com.soartv.model.entity.ModelEntry;
import com.soartv.model.mapper.ModelChannelMapper;
import com.soartv.model.mapper.ModelEntryMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.net.URI;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 生成前的价格预估：能用服务商官方估价接口就用实时价，否则按模型与配置本地估算。
 * 金额单位统一为 ⚡（1 ⚡ = ¥1），只回传金额与来源，不暴露渠道密钥。
 */
@Service
public class EstimateService {

    private static final Logger log = LoggerFactory.getLogger(EstimateService.class);

    private final ModelEntryMapper entryMapper;
    private final ModelChannelMapper channelMapper;
    private final CryptoService cryptoService;
    private final RestClient restClient;

    public EstimateService(ModelEntryMapper entryMapper, ModelChannelMapper channelMapper,
                           CryptoService cryptoService, RestClient restClient) {
        this.entryMapper = entryMapper;
        this.channelMapper = channelMapper;
        this.cryptoService = cryptoService;
        this.restClient = restClient;
    }

    public ModelDtos.EstimateResult estimate(Long userId, ModelDtos.EstimateRequest req) {
        String key = (req.modelKey() == null ? "" : req.modelKey()).trim();
        String capability = req.capability() == null ? "TEXT" : req.capability().toUpperCase(Locale.ROOT);
        Map<String, Object> params = req.params() == null ? Map.of() : req.params();
        if (key.isEmpty()) {
            return local(capability, "", params, "未选模型，按能力估算");
        }

        ModelEntry entry = locate(userId, key, req.channelId());
        ModelChannel channel = entry == null ? null : channelMapper.selectById(entry.getChannelId());
        if (channel != null && isTokengo(channel.getBaseUrl())) {
            String apiKey = cryptoService.decrypt(channel.getApiKeyCipher());
            if (apiKey != null && !apiKey.isBlank()) {
                try {
                    JsonNode body = restClient.post()
                            .uri(ChannelUrl.join(channel.getBaseUrl(), "/v1/pricing-estimate"))
                            .headers(h -> h.set(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey))
                            .contentType(MediaType.APPLICATION_JSON)
                            .body(requestBody(key, capability, params))
                            .retrieve()
                            .body(JsonNode.class);
                    Double amount = amountOf(body);
                    if (amount != null && amount >= 0) {
                        return new ModelDtos.EstimateResult(round(amount), "服务商实时估价", "provider",
                                "按 " + channel.getName() + " 当前渠道价与本次配置计算");
                    }
                } catch (RestClientResponseException e) {
                    log.warn("服务商估价失败 model={} status={}", key, e.getStatusCode().value());
                    // 不支持当前档位（如 1080P）时用服务商默认档位再估一次，比本地粗估更接近实扣。
                    if (e.getStatusCode().value() == 422) {
                        ModelDtos.EstimateResult fallback = estimateWithDefaults(channel, apiKey, key, capability, params);
                        if (fallback != null) {
                            return fallback;
                        }
                    }
                } catch (Exception e) {
                    log.warn("服务商估价失败 model={} err={}", key, e.getMessage());
                }
            }
        }
        return local(capability, key, params, channel == null ? "未找到模型所属渠道，按配置估算" : "该渠道不提供实时估价，按配置估算");
    }

    /** 服务商要求的形状：参数放顶层，同时带一份 params 信封，网关会按端点需要取用。 */
    private Map<String, Object> requestBody(String model, String capability, Map<String, Object> params) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("prompt", "price estimate");
        body.put("mode", switch (capability) {
            case "VIDEO" -> "text-to-video";
            case "IMAGE" -> "text-to-image";
            case "AUDIO" -> "text-to-speech";
            default -> "chat";
        });
        String ratio = firstText(params, "ratio", "aspectRatio");
        String size = firstText(params, "size");
        if (!ratio.isEmpty()) {
            body.put("aspect_ratio", ratio);
        } else if (!size.isEmpty()) {
            body.put("size", size);
        }
        putIfPresent(body, params, "resolution");
        putIfPresent(body, params, "quality");
        putIfPresent(body, params, "duration");
        putIfPresent(body, params, "voice");
        putIfPresent(body, params, "format");
        body.put("count", intOf(params.get("count"), 1));
        Object references = params.get("references");
        if (references instanceof Collection<?> items && !items.isEmpty()) {
            body.put("images", items);
            body.put("video_total_duration_sec", 0);
        }
        Map<String, Object> envelope = new LinkedHashMap<>(params);
        envelope.remove("references");
        body.put("params", envelope);
        return body;
    }

    /** 官方估价接口：effective_total_rmb 是这条渠道的实付价，1 ⚡ = ¥1。 */
    private Double amountOf(JsonNode body) {
        if (body == null || body.isMissingNode()) {
            return null;
        }
        for (String path : new String[]{"effective_total_rmb", "total_rmb", "total", "credits_total"}) {
            JsonNode node = body.path(path);
            if (node.isNumber()) {
                return node.asDouble();
            }
            if (node.isTextual()) {
                try {
                    String value = node.asText().replace(",", "").replace("¥", "").replace("⚡", "").trim();
                    return Double.parseDouble(value);
                } catch (NumberFormatException ignored) {
                    // 换个字段再试
                }
            }
        }
        return null;
    }

    private ModelDtos.EstimateResult local(String capability, String model, Map<String, Object> params, String detail) {
        int count = Math.max(1, intOf(params.get("count"), 1));
        String modelKey = model.toLowerCase(Locale.ROOT);
        String resolution = firstText(params, "resolution", "quality", "size");
        double amount;
        switch (capability) {
            case "VIDEO" -> {
                double seconds = Math.max(1, doubleOf(params.get("duration"), 5));
                double rate = 1.2;
                if (modelKey.contains("seedance")) rate = 1.5;
                else if (modelKey.contains("minimax") || modelKey.contains("h3")) rate = 1.3;
                else if (modelKey.contains("muse")) rate = 1.0;
                else if (modelKey.contains("kling")) rate = 0.9;
                double scale = resolution.contains("4k") ? 2.5 : resolution.contains("1080") ? 1.6
                        : resolution.contains("720") ? 1.0 : 0.8;
                amount = seconds * count * rate * scale;
            }
            case "IMAGE" -> {
                double per = resolution.contains("4k") ? 4 : resolution.contains("2k") ? 2 : 1;
                amount = per * count;
            }
            case "AUDIO" -> amount = 0.5 * count;
            default -> amount = 0.01 * count;
        }
        return new ModelDtos.EstimateResult(round(amount), "本地估算", "local", detail);
    }

    /** 服务商不支持当前档位时，去掉档位字段按默认档重估。 */
    private ModelDtos.EstimateResult estimateWithDefaults(ModelChannel channel, String apiKey, String model,
                                                           String capability, Map<String, Object> params) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("prompt", "price estimate");
        body.put("mode", switch (capability) {
            case "VIDEO" -> "text-to-video";
            case "IMAGE" -> "text-to-image";
            case "AUDIO" -> "text-to-speech";
            default -> "chat";
        });
        String ratio = firstText(params, "ratio", "aspectRatio");
        if (!ratio.isEmpty()) {
            body.put("aspect_ratio", ratio);
        }
        putIfPresent(body, params, "duration");
        body.put("count", intOf(params.get("count"), 1));
        try {
            JsonNode response = restClient.post()
                    .uri(ChannelUrl.join(channel.getBaseUrl(), "/v1/pricing-estimate"))
                    .headers(h -> h.set(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(JsonNode.class);
            Double amount = amountOf(response);
            if (amount != null && amount >= 0) {
                return new ModelDtos.EstimateResult(round(amount), "服务商默认档估价", "provider",
                        "当前档位服务商不支持，按默认档位与本次时长/数量计算");
            }
        } catch (Exception retryError) {
            log.warn("默认档估价也失败 model={} err={}", model, retryError.getMessage());
        }
        return null;
    }

    private ModelEntry locate(Long userId, String modelKey, Long channelId) {
        List<ModelEntry> entries = entryMapper.selectList(new LambdaQueryWrapper<ModelEntry>()
                .eq(ModelEntry::getModelKey, modelKey));
        if (entries.isEmpty()) {
            return null;
        }
        Set<Long> owned = channelMapper.selectList(new LambdaQueryWrapper<ModelChannel>()
                .eq(ModelChannel::getUserId, userId)).stream()
                .map(ModelChannel::getId).collect(Collectors.toSet());
        List<ModelEntry> mine = entries.stream().filter(e -> owned.contains(e.getChannelId())).toList();
        if (mine.isEmpty()) {
            return null;
        }
        if (channelId != null) {
            ModelEntry hit = mine.stream().filter(e -> channelId.equals(e.getChannelId())).findFirst().orElse(null);
            if (hit != null) {
                return hit;
            }
        }
        ModelEntry def = mine.stream().filter(e -> Integer.valueOf(1).equals(e.getIsDefault())).findFirst().orElse(null);
        return def != null ? def : mine.get(0);
    }

    private boolean isTokengo(String baseUrl) {
        try {
            String host = URI.create(baseUrl == null ? "" : baseUrl).getHost();
            if (host == null) {
                return false;
            }
            String lower = host.toLowerCase(Locale.ROOT);
            return lower.equals("api.tokengo.love") || lower.equals("token6688.com")
                    || lower.endsWith(".token6688.com");
        } catch (Exception e) {
            return false;
        }
    }

    private void putIfPresent(Map<String, Object> body, Map<String, Object> params, String key) {
        Object value = params.get(key);
        if (value != null && !String.valueOf(value).isBlank()) {
            body.put(key, value);
        }
    }

    private String firstText(Map<String, Object> params, String... keys) {
        for (String key : keys) {
            Object value = params.get(key);
            if (value != null && !String.valueOf(value).isBlank()) {
                return String.valueOf(value);
            }
        }
        return "";
    }

    private int intOf(Object value, int fallback) {
        try {
            return value == null ? fallback : (int) Double.parseDouble(String.valueOf(value));
        } catch (Exception e) {
            return fallback;
        }
    }

    private double doubleOf(Object value, double fallback) {
        try {
            return value == null ? fallback : Double.parseDouble(String.valueOf(value));
        } catch (Exception e) {
            return fallback;
        }
    }

    private double round(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}
