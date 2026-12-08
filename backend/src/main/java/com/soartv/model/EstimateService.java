package com.soartv.model;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.soartv.common.CryptoService;
import com.soartv.plugin.ChannelUrl;
import com.soartv.plugin.PluginDtos;
import com.soartv.plugin.PluginService;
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
    /** IOOAI 这类插件模型：价格直接读插件模型目录（实时源站），不再用本地粗估。 */
    private final PluginService pluginService;
    /** BeefTV 模型目录带 video_pricing（元/秒，按分辨率档）；缓存 5 分钟，避免每次估价都拉一次。 */
    private final java.util.concurrent.ConcurrentHashMap<String, BeeTvCatalogCache> beeTvCatalogCache =
            new java.util.concurrent.ConcurrentHashMap<>();

    private record BeeTvCatalogCache(JsonNode body, long at) {}

    public EstimateService(ModelEntryMapper entryMapper, ModelChannelMapper channelMapper,
                           CryptoService cryptoService, RestClient restClient, PluginService pluginService) {
        this.entryMapper = entryMapper;
        this.channelMapper = channelMapper;
        this.cryptoService = cryptoService;
        this.restClient = restClient;
        this.pluginService = pluginService;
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
        // BeefTV 的模型目录自带 video_pricing（元/秒，按 480p/720p/1080p 分档）：
        // 新上架的视频模型不用再往本地表里硬编码价格，按目录实时价估。
        if ("VIDEO".equals(capability) && channel != null && isBeeftv(channel.getBaseUrl())) {
            String resolution = firstText(params, "resolution", "quality", "size");
            Double rate = beeTvCatalogVideoRate(channel, key, resolution);
            if (rate != null) {
                double seconds = Math.max(1, doubleOf(params.get("duration"), 5));
                int count = Math.max(1, intOf(params.get("count"), 1));
                return new ModelDtos.EstimateResult(round(seconds * count * rate), "BeefTV 目录价", "provider",
                        "按 BeefTV 模型目录的每秒价 × " + seconds + "s × " + count);
            }
        }
        // 插件模型（IOOAI 等）：价格按插件模型目录的按次/按秒报价算，避免本地粗估把
        // 6.5 元/次算成 1.2 元/秒 × 30s = 36 元。
        ModelDtos.EstimateResult pluginEstimate = pluginCatalogEstimate(key, params);
        if (pluginEstimate != null) {
            return pluginEstimate;
        }
        return local(capability, key, params, channel == null ? "未找到模型所属渠道，按配置估算" : "该渠道不提供实时估价，按配置估算");
    }

    /** 插件模型目录报价：per_call = 单价 × 数量；per_second = 单价 × 秒数 × 数量。 */
    private ModelDtos.EstimateResult pluginCatalogEstimate(String modelKey, Map<String, Object> params) {
        try {
            List<PluginDtos.PluginModelItem> found = pluginService.findModelCatalogItem(modelKey);
            if (found.isEmpty()) {
                return null;
            }
            PluginDtos.PluginModelItem item = found.get(0);
            double price = doubleOf(item.price(), 0);
            if (price <= 0) {
                return null;
            }
            int count = Math.max(1, intOf(params.get("count"), 1));
            boolean perSecond = "per_second".equalsIgnoreCase(item.billing());
            double amount = perSecond
                    ? price * Math.max(1, doubleOf(params.get("duration"), 5)) * count
                    : price * count;
            return new ModelDtos.EstimateResult(round(amount), "插件模型价格", "plugin",
                    "按插件模型目录报价（" + (perSecond ? "按秒" : "按次") + "）");
        } catch (Exception ex) {
            log.info("插件模型估价失败 model={} err={}", modelKey, ex.getMessage());
            return null;
        }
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

    private boolean isBeeftv(String baseUrl) {
        return baseUrl != null && baseUrl.contains("beeftv");
    }

    /** BeefTV 目录价：/models 的 video_pricing.rates[tier].output，元/秒。 */
    private Double beeTvCatalogVideoRate(ModelChannel channel, String modelKey, String rawResolution) {
        JsonNode body = beeTvCatalog(channel);
        if (body == null) {
            return null;
        }
        String resolution = rawResolution == null ? "" : rawResolution.toLowerCase(Locale.ROOT);
        String tier = resolution.contains("480") ? "480p"
                : resolution.contains("720") ? "720p" : "1080p";
        for (JsonNode node : body.path("data")) {
            if (!modelKey.equals(node.path("id").asText())) {
                continue;
            }
            JsonNode rate = node.path("video_pricing").path("rates").path(tier);
            if (rate.isMissingNode()) {
                return null;
            }
            for (String field : new String[]{"output", "reference_video"}) {
                JsonNode price = rate.path(field);
                if (price.isNumber()) {
                    return price.asDouble();
                }
            }
            return null;
        }
        return null;
    }

    private JsonNode beeTvCatalog(ModelChannel channel) {
        String base = channel.getBaseUrl();
        long now = System.currentTimeMillis();
        BeeTvCatalogCache cached = beeTvCatalogCache.get(base);
        if (cached != null && now - cached.at() < 5 * 60 * 1000) {
            return cached.body();
        }
        try {
            JsonNode body = restClient.get()
                    .uri(ChannelUrl.join(base, "/models"))
                    .retrieve()
                    .body(JsonNode.class);
            beeTvCatalogCache.put(base, new BeeTvCatalogCache(body, now));
            return body;
        } catch (Exception e) {
            log.warn("读取 BeefTV 模型目录失败 base={} err={}", base, e.getMessage());
            return cached == null ? null : cached.body();
        }
    }

    /** BeefTV 价格页（beeftv.cn/console/pricing）的视频单价：元/秒，按分辨率取档。 */
    private Double beeTvVideoRate(String model, String rawResolution) {
        String resolution = rawResolution == null ? "" : rawResolution.toLowerCase(Locale.ROOT);
        boolean r480 = resolution.contains("480");
        boolean r720 = resolution.contains("720") && !resolution.contains("768");
        boolean r768 = resolution.contains("768");
        boolean r1080 = resolution.contains("1080");
        boolean r2k = resolution.contains("2k");
        boolean r4k = resolution.contains("4k");
        if (model.contains("seedance-2.0-fast")) {
            return r480 ? 0.11 : r720 ? 0.24 : null;
        }
        if (model.contains("seedance-2.0-mini")) {
            return r480 ? 0.07 : r720 ? 0.15 : null;
        }
        if (model.contains("seedance-2.0")) {
            return r480 ? 0.46 : r720 ? 0.99 : r1080 ? 2.48 : r4k ? 5.05 : null;
        }
        if (model.contains("seedance-2.5")) {
            return r480 ? 0.70 : r720 ? 1.51 : r1080 ? 3.74 : null;
        }
        if (model.contains("minimax-h3-beeftv")) {
            return r480 ? 0.05 : r768 ? 0.08 : null;
        }
        if (model.contains("minimax-h3")) {
            return r480 ? 0.51 : r768 ? 0.61 : r2k ? 1.32 : r4k ? 1.63 : null;
        }
        if (model.contains("kling-video-v3")) {
            return r720 ? 0.90 : null;
        }
        if (model.contains("wan3.0")) {
            return r480 ? 0.41 : r720 ? 0.81 : r1080 ? 1.62 : null;
        }
        return null;
    }

    /** BeefTV 价格页的图像单价：元/张，按分辨率取档。 */
    private Double beeTvImagePrice(String model, String rawResolution) {
        String resolution = rawResolution == null ? "" : rawResolution.toLowerCase(Locale.ROOT);
        boolean r2k = resolution.contains("2k");
        boolean r4k = resolution.contains("4k");
        if (model.contains("gpt-image")) {
            return r4k ? 0.45 : r2k ? 0.35 : 0.15;
        }
        if (model.contains("dola-seedream-5-0-flash")) {
            return 0.01;
        }
        if (model.contains("seedream-5-0-260128")) {
            return 0.02;
        }
        if (model.contains("dola-seedream-5-5")) {
            return r2k ? 0.02 : 0.01;
        }
        if (model.contains("dola-seedream-5-0-pro")) {
            return r2k ? 0.06 : 0.03;
        }
        if (model.contains("midjourney")) {
            return r2k ? 2.05 : 1.62;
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
                Double table = beeTvVideoRate(modelKey, resolution);
                if (table != null) {
                    amount = seconds * count * table;
                } else {
                    double rate = 1.2;
                    if (modelKey.contains("seedance")) rate = 1.5;
                    else if (modelKey.contains("minimax") || modelKey.contains("h3")) rate = 1.3;
                    else if (modelKey.contains("muse")) rate = 1.0;
                    else if (modelKey.contains("kling")) rate = 0.9;
                    double scale = resolution.contains("4k") ? 2.5 : resolution.contains("1080") ? 1.6
                            : resolution.contains("720") ? 1.0 : 0.8;
                    amount = seconds * count * rate * scale;
                }
            }
            case "IMAGE" -> {
                Double table = beeTvImagePrice(modelKey, resolution);
                double per = table != null ? table
                        : resolution.contains("4k") ? 4 : resolution.contains("2k") ? 2 : 1;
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
