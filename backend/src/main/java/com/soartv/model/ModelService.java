package com.soartv.model;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.soartv.common.BizException;
import com.soartv.common.CryptoService;
import com.soartv.common.ErrorCode;
import com.soartv.plugin.ChannelUrl;
import com.soartv.model.entity.ModelChannel;
import com.soartv.model.entity.ModelEntry;
import com.soartv.model.mapper.ModelChannelMapper;
import com.soartv.model.mapper.ModelEntryMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@Service
public class ModelService {

    private static final Logger log = LoggerFactory.getLogger(ModelService.class);
    private static final Set<String> CAPABILITIES = Set.of("TEXT", "IMAGE", "VIDEO", "AUDIO");
    private static final Set<String> PROTOCOLS = Set.of("OPENAI", "ANTHROPIC", "GEMINI", "CUSTOM", "VOLC", "KLING");

    private final ModelChannelMapper channelMapper;
    private final ModelEntryMapper entryMapper;
    private final CryptoService cryptoService;
    private final RestClient restClient;

    public ModelService(ModelChannelMapper channelMapper, ModelEntryMapper entryMapper,
                        CryptoService cryptoService, RestClient restClient) {
        this.channelMapper = channelMapper;
        this.entryMapper = entryMapper;
        this.cryptoService = cryptoService;
        this.restClient = restClient;
    }

    public List<ModelDtos.ChannelView> list(Long userId) {
        List<ModelChannel> channels = channelMapper.selectList(new LambdaQueryWrapper<ModelChannel>()
                .eq(ModelChannel::getUserId, userId).orderByAsc(ModelChannel::getId));
        if (channels.isEmpty()) {
            return List.of();
        }
        List<Long> ids = channels.stream().map(ModelChannel::getId).toList();
        Map<Long, List<ModelEntry>> grouped = entryMapper.selectList(new LambdaQueryWrapper<ModelEntry>()
                        .in(ModelEntry::getChannelId, ids))
                .stream().collect(java.util.stream.Collectors.groupingBy(ModelEntry::getChannelId));
        return channels.stream().map(c -> toView(c, grouped.getOrDefault(c.getId(), List.of()))).toList();
    }

    @Transactional
    public ModelDtos.ChannelView create(Long userId, ModelDtos.ChannelRequest req) {
        validateProtocol(req.protocol());
        ModelChannel channel = new ModelChannel();
        channel.setUserId(userId);
        channel.setName(req.name().trim());
        channel.setProtocol(req.protocol());
        channel.setBaseUrl(normalizeBaseUrl(req.baseUrl()));
        channel.setApiKeyCipher(cryptoService.encrypt(trimToNull(req.apiKey())));
        channel.setEnabled(Boolean.FALSE.equals(req.enabled()) ? 0 : 1);
        channel.setIsDefault(Boolean.TRUE.equals(req.isDefault()) ? 1 : 0);
        channelMapper.insert(channel);
        if (channel.getIsDefault() == 1) {
            clearOtherDefaults(userId, channel.getId());
        }
        return toView(channel, List.of());
    }

    @Transactional
    public ModelDtos.ChannelView update(Long userId, Long id, ModelDtos.ChannelRequest req) {
        ModelChannel channel = requireChannel(userId, id);
        validateProtocol(req.protocol());
        channel.setName(req.name().trim());
        channel.setProtocol(req.protocol());
        channel.setBaseUrl(normalizeBaseUrl(req.baseUrl()));
        if (req.apiKey() != null && !req.apiKey().isBlank()) {
            channel.setApiKeyCipher(cryptoService.encrypt(req.apiKey().trim()));
        }
        if (req.enabled() != null) {
            channel.setEnabled(req.enabled() ? 1 : 0);
        }
        if (req.isDefault() != null) {
            channel.setIsDefault(req.isDefault() ? 1 : 0);
        }
        channelMapper.updateById(channel);
        if (channel.getIsDefault() == 1) {
            clearOtherDefaults(userId, channel.getId());
        }
        List<ModelEntry> entries = entryMapper.selectList(new LambdaQueryWrapper<ModelEntry>()
                .eq(ModelEntry::getChannelId, id));
        return toView(channel, entries);
    }

    @Transactional
    public void delete(Long userId, Long id) {
        requireChannel(userId, id);
        entryMapper.delete(new LambdaQueryWrapper<ModelEntry>().eq(ModelEntry::getChannelId, id));
        channelMapper.deleteById(id);
    }

    public List<ModelDtos.ModelView> listModels(Long userId, String capability) {
        List<ModelChannel> channels = channelMapper.selectList(new LambdaQueryWrapper<ModelChannel>()
                .eq(ModelChannel::getUserId, userId).eq(ModelChannel::getEnabled, 1));
        if (channels.isEmpty()) {
            return List.of();
        }
        // 渠道名一并带回，前端模型下拉要按「渠道 · 模型」展示，避免同名模型分不清来源。
        java.util.Map<Long, String> channelNames = channels.stream()
                .collect(java.util.stream.Collectors.toMap(ModelChannel::getId, ModelChannel::getName,
                        (a, b) -> a));
        LambdaQueryWrapper<ModelEntry> query = new LambdaQueryWrapper<ModelEntry>()
                .in(ModelEntry::getChannelId, channels.stream().map(ModelChannel::getId).toList())
                .eq(ModelEntry::getEnabled, 1);
        if (capability != null && !capability.isBlank()) {
            query.eq(ModelEntry::getCapability, capability.toUpperCase());
        }
        return entryMapper.selectList(query).stream()
                .map(entry -> toModelView(entry, channelNames.get(entry.getChannelId())))
                .toList();
    }

    @Transactional
    public ModelDtos.ModelView addModel(Long userId, ModelDtos.ModelRequest req) {
        requireChannel(userId, req.channelId());
        String capability = req.capability().toUpperCase();
        if (!CAPABILITIES.contains(capability)) {
            throw BizException.badRequest("不支持的能力类型: " + req.capability());
        }
        ModelEntry exists = entryMapper.selectOne(new LambdaQueryWrapper<ModelEntry>()
                .eq(ModelEntry::getChannelId, req.channelId())
                .eq(ModelEntry::getModelKey, req.modelKey())
                .eq(ModelEntry::getCapability, capability));
        if (exists != null) {
            return toModelView(exists);
        }
        ModelEntry entry = new ModelEntry();
        entry.setChannelId(req.channelId());
        entry.setModelKey(req.modelKey().trim());
        entry.setDisplayName(req.displayName() == null || req.displayName().isBlank()
                ? req.modelKey().trim() : req.displayName().trim());
        entry.setCapability(capability);
        entry.setEnabled(1);
        entryMapper.insert(entry);
        return toModelView(entry);
    }

    /** 编辑已挂模型：改展示名称 / 能力，模型标识保持原文（上游请求用的就是它）。 */
    @Transactional
    public ModelDtos.ModelView updateModel(Long userId, Long modelId, ModelDtos.ModelUpdateRequest req) {
        ModelEntry entry = entryMapper.selectById(modelId);
        if (entry == null) {
            throw BizException.notFound("模型");
        }
        requireChannel(userId, entry.getChannelId());
        if (req.displayName() != null) {
            String name = req.displayName().trim();
            entry.setDisplayName(name.isEmpty() ? entry.getModelKey() : name);
        }
        if (req.capability() != null && !req.capability().isBlank()) {
            String capability = req.capability().toUpperCase();
            if (!CAPABILITIES.contains(capability)) {
                throw BizException.badRequest("不支持的能力类型: " + req.capability());
            }
            entry.setCapability(capability);
        }
        entryMapper.updateById(entry);
        return toModelView(entry);
    }

    public void deleteModel(Long userId, Long modelId) {
        ModelEntry entry = entryMapper.selectById(modelId);
        if (entry == null) {
            throw BizException.notFound("模型");
        }
        requireChannel(userId, entry.getChannelId());
        entryMapper.deleteById(modelId);
    }

    /** 拉取可用模型并登记；能力优先用服务商目录给出的分类。 */
    public ModelDtos.SyncResult syncModels(Long userId, Long channelId) {
        ModelChannel channel = requireChannel(userId, channelId);
        List<ModelDtos.CatalogItem> remote = fetchRemoteCatalog(channel);
        int added = 0;
        for (ModelDtos.CatalogItem item : remote) {
            boolean present = entryMapper.selectCount(new LambdaQueryWrapper<ModelEntry>()
                    .eq(ModelEntry::getChannelId, channelId).eq(ModelEntry::getModelKey, item.id())) > 0;
            if (present) {
                continue;
            }
            ModelEntry entry = new ModelEntry();
            entry.setChannelId(channelId);
            entry.setModelKey(item.id());
            entry.setDisplayName(item.id());
            entry.setCapability(item.capability());
            entry.setEnabled(1);
            entryMapper.insert(entry);
            added++;
        }
        return new ModelDtos.SyncResult(added, remote.size());
    }

    /**
     * 向导第二步用：读一次模型目录，不创建渠道也不写模型表。
     *
     * <p>编辑已有渠道时前端拿不到明文密钥（接口只回掩码），apiKey 一定是空的，
     * 这时按 channelId 借库里那把，否则读取模型必然 401。
     */
    public ModelDtos.CatalogResult previewCatalog(Long userId, ModelDtos.CatalogRequest req) {
        ModelChannel channel = new ModelChannel();
        String baseUrl = req.baseUrl() == null ? "" : req.baseUrl().trim();
        String apiKey = trimToNull(req.apiKey());
        if (apiKey == null && req.channelId() != null) {
            ModelChannel owned = channelMapper.selectById(req.channelId());
            if (owned != null && userId != null && userId.equals(owned.getUserId())) {
                channel.setApiKeyCipher(owned.getApiKeyCipher());
                if (baseUrl.isBlank() && owned.getBaseUrl() != null) {
                    baseUrl = owned.getBaseUrl();
                }
            }
        } else if (apiKey != null) {
            channel.setApiKeyCipher(cryptoService.encrypt(apiKey));
        }
        if (baseUrl.isBlank()) {
            throw BizException.badRequest("先填服务地址，再读取模型目录");
        }
        channel.setBaseUrl(normalizeBaseUrl(baseUrl));
        // 「目录接口格式」决定读目录走哪套协议：OpenAI 兼容的 /models，还是 Gemini 原生的 /v1beta/models。
        channel.setProtocol(normalizeCatalogProtocol(req.protocol()));
        return new ModelDtos.CatalogResult(fetchRemoteCatalog(channel));
    }

    @Transactional
    public ModelDtos.ModelView setModelDefault(Long userId, Long modelId, Boolean isDefault) {
        ModelEntry entry = entryMapper.selectById(modelId);
        if (entry == null) {
            throw BizException.notFound("模型");
        }
        ModelChannel channel = requireChannel(userId, entry.getChannelId());
        boolean target = isDefault == null || isDefault;
        if (!target) {
            entry.setIsDefault(0);
            entryMapper.updateById(entry);
            return toModelView(entry);
        }
        // 同一能力只保留一个默认模型，且默认模型的渠道必须是启用状态
        List<Long> ownedChannels = channelMapper.selectList(new LambdaQueryWrapper<ModelChannel>()
                        .eq(ModelChannel::getUserId, userId)).stream().map(ModelChannel::getId).toList();
        entryMapper.selectList(new LambdaQueryWrapper<ModelEntry>()
                        .eq(ModelEntry::getCapability, entry.getCapability())
                        .eq(ModelEntry::getIsDefault, 1)
                        .in(ModelEntry::getChannelId, ownedChannels))
                .forEach(other -> {
                    other.setIsDefault(0);
                    entryMapper.updateById(other);
                });
        entry.setIsDefault(1);
        entryMapper.updateById(entry);
        if (channel.getEnabled() == null || channel.getEnabled() != 1) {
            log.warn("默认模型所属渠道未启用 channelId={}", channel.getId());
        }
        return toModelView(entry);
    }

    /** 探测渠道连通性：拉一次 /models 并计时，失败也返回结构化结果便于前端展示。 */
    public ModelDtos.ChannelTestResult testChannel(Long userId, Long channelId) {
        ModelChannel channel = requireChannel(userId, channelId);
        long started = System.currentTimeMillis();
        try {
            List<ModelDtos.CatalogItem> remote = fetchRemoteCatalog(channel);
            long cost = System.currentTimeMillis() - started;
            return new ModelDtos.ChannelTestResult(true, 200, cost,
                    remote.isEmpty() ? "连接成功，但该渠道没有返回模型列表" : "连接成功", remote.size());
        } catch (BizException e) {
            long cost = System.currentTimeMillis() - started;
            return new ModelDtos.ChannelTestResult(false, 0, cost, e.getMessage(), 0);
        } catch (Exception e) {
            long cost = System.currentTimeMillis() - started;
            return new ModelDtos.ChannelTestResult(false, 0, cost, "请求失败：" + e.getMessage(), 0);
        }
    }

    /**
     * 读取服务商模型目录：
     * - GEMINI 协议走 Gemini 原生目录 /v1beta/models，鉴权用 x-goog-api-key，见 {@link #fetchGeminiCatalog}；
     * - 聚创引擎（api.tokengo.love）的 /v1/models 需要密钥，官方另有公开只读 /v1/logical-models，
     *   返回里带 category，能力不用靠模型名猜；
     * - 其它 OpenAI 兼容渠道走 /models。两种情况的版本前缀都交给 ChannelUrl 统一处理：
     *   地址里已写 /v1 就沿用，没写就自动补 /v1，末尾加 # 表示按原样使用。
     */
    private List<ModelDtos.CatalogItem> fetchRemoteCatalog(ModelChannel channel) {
        String base = channel.getBaseUrl() == null ? "" : normalizeBaseUrl(channel.getBaseUrl());
        String apiKey = cryptoService.decrypt(channel.getApiKeyCipher());
        if (isGeminiProtocol(channel.getProtocol())) {
            return fetchGeminiCatalog(base, apiKey);
        }
        boolean tokengo = isTokengoGateway(base);
        String url = ChannelUrl.join(base, tokengo ? "/v1/logical-models" : "/models");
        try {
            JsonNode body = restClient.get()
                    .uri(url)
                    .headers(h -> {
                        if (apiKey != null && !apiKey.isBlank()) {
                            h.set(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey);
                        }
                    })
                    .retrieve()
                    .body(JsonNode.class);
            List<ModelDtos.CatalogItem> items = new ArrayList<>();
            if (body == null) {
                return items;
            }
            if (tokengo) {
                for (JsonNode node : body.path("models")) {
                    String id = node.path("id").asText("");
                    if (!id.isBlank()) {
                        items.add(new ModelDtos.CatalogItem(id,
                                capabilityOfCategory(node.path("category").asText("chat"))));
                    }
                }
            } else if (body.path("data").isArray()) {
                body.path("data").forEach(node -> {
                    String id = node.path("id").asText(null);
                    if (id != null && !id.isBlank()) {
                        items.add(new ModelDtos.CatalogItem(id, capabilityOfCatalogNode(node, id)));
                    }
                });
            }
            return items;
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            log.warn("拉取模型列表失败 url={} status={}", url, status);
            String hint = switch (status) {
                case 401, 403 -> "鉴权失败（" + status + "），请检查 API Key";
                case 404 -> "该地址没有模型目录接口（404），请检查 Base URL 是否需要带 /v1";
                default -> "渠道返回 HTTP " + status;
            };
            throw new BizException(ErrorCode.BAD_REQUEST, hint);
        } catch (RestClientException e) {
            String reason = rootMessage(e);
            log.warn("拉取模型列表失败 url={} err={}", url, reason);
            if (reason.contains("no suitable HttpMessageConverter") || reason.contains("text/html")) {
                throw new BizException(ErrorCode.BAD_REQUEST,
                        "该地址返回的不是 JSON（多半是网页或错误页）：请给 Base URL 带上 /v1，或确认服务商提供模型目录接口");
            }
            throw new BizException(ErrorCode.BAD_REQUEST,
                    "无法连接该渠道，请检查 Base URL 与网络" + (reason.isBlank() ? "" : "：" + reason));
        }
    }

    /**
     * Gemini 原生模型目录：GET {base}/v1beta/models，鉴权用 x-goog-api-key（而不是 Bearer）。
     *
     * <p>返回体是 {@code models[]}，每项 {@code name} 形如 {@code models/gemini-2.5-flash}，
     * 入库前要剥掉 {@code models/} 前缀；能力按 {@code supportedGenerationMethods} 推断，
     * 只有嵌入类模型（embedContent）不进可选列表。
     */
    private List<ModelDtos.CatalogItem> fetchGeminiCatalog(String base, String apiKey) {
        String url = ChannelUrl.join(base, "/models", "/v1beta") + "?pageSize=1000";
        try {
            JsonNode body = restClient.get()
                    .uri(url)
                    .headers(h -> {
                        if (apiKey != null && !apiKey.isBlank()) {
                            h.set("x-goog-api-key", apiKey);
                        }
                    })
                    .retrieve()
                    .body(JsonNode.class);
            List<ModelDtos.CatalogItem> items = new ArrayList<>();
            if (body == null) {
                return items;
            }
            for (JsonNode node : body.path("models")) {
                String name = node.path("name").asText("");
                if (name.isBlank()) {
                    continue;
                }
                String id = name.startsWith("models/") ? name.substring("models/".length()) : name;
                String capability = capabilityOfGemini(node);
                if (capability != null) {
                    items.add(new ModelDtos.CatalogItem(id, capability));
                }
            }
            return items;
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            log.warn("拉取 Gemini 模型目录失败 url={} status={}", url, status);
            String hint = switch (status) {
                case 400, 401, 403 -> "Gemini 拒绝了请求（" + status + "），请检查 API Key 是否有效";
                case 404 -> "该地址没有 Gemini 模型目录（404），服务地址填 https://generativelanguage.googleapis.com 即可";
                default -> "Gemini 返回 HTTP " + status;
            };
            throw new BizException(ErrorCode.BAD_REQUEST, hint);
        } catch (RestClientException e) {
            String reason = rootMessage(e);
            log.warn("拉取 Gemini 模型目录失败 url={} err={}", url, reason);
            throw new BizException(ErrorCode.BAD_REQUEST,
                    "无法连接 Gemini，请检查服务地址与网络" + (reason.isBlank() ? "" : "：" + reason));
        }
    }

    /** Gemini 目录只给 supportedGenerationMethods，按生成方法还原能力，忽略纯嵌入模型。 */
    private String capabilityOfGemini(JsonNode node) {
        boolean text = false;
        boolean image = false;
        boolean video = false;
        for (JsonNode method : node.path("supportedGenerationMethods")) {
            switch (method.asText("")) {
                case "generateContent", "streamGenerateContent" -> text = true;
                case "predictLongRunning" -> video = true;
                case "predict" -> image = true;
                default -> {
                    // embedContent / countTokens 等不进可选模型列表
                }
            }
        }
        if (video) {
            return "VIDEO";
        }
        if (image) {
            return "IMAGE";
        }
        return text ? "TEXT" : null;
    }

    private boolean isGeminiProtocol(String protocol) {
        return protocol != null && "GEMINI".equalsIgnoreCase(protocol.trim());
    }

    /** 只认「OpenAI 兼容 / Gemini 原生」两种目录格式，其它值（含空）一律按 OpenAI 兼容处理。 */
    private String normalizeCatalogProtocol(String protocol) {
        return isGeminiProtocol(protocol) ? "GEMINI" : "OPENAI";
    }

    /** 聚创引擎网关：文档站 token6688.com，API 网关 tokengo.love。 */
    private boolean isTokengoGateway(String baseUrl) {
        try {
            String host = URI.create(baseUrl).getHost();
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

    private String capabilityOfCategory(String category) {
        return switch (category.toLowerCase(Locale.ROOT)) {
            case "image" -> "IMAGE";
            case "video" -> "VIDEO";
            case "audio" -> "AUDIO";
            default -> "TEXT";
        };
    }

    /** 取最底层异常信息，别把「响应不是 JSON」误报成网络不通。 */
    private String rootMessage(Throwable error) {
        Throwable current = error;
        String message = error.getMessage() == null ? "" : error.getMessage();
        while (current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
            if (current.getMessage() != null && !current.getMessage().isBlank()) {
                message = current.getMessage();
            }
        }
        return message.length() > 220 ? message.substring(0, 220) : message;
    }

    /**
     * 目录条目自带的媒体能力优先：BeefTV 的 /models 会给视频模型带 video_capabilities、
     * 图片模型带 image_capabilities、音频带 audio_capabilities，比按模型名猜准得多。
     */
    private String capabilityOfCatalogNode(JsonNode node, String id) {
        if (node.hasNonNull("video_capabilities")) {
            return "VIDEO";
        }
        if (node.hasNonNull("image_capabilities")) {
            return "IMAGE";
        }
        if (node.hasNonNull("audio_capabilities")) {
            return "AUDIO";
        }
        return inferCapability(id);
    }

    private String inferCapability(String modelKey) {
        String key = modelKey.toLowerCase(Locale.ROOT);
        // 图像优先：像 vega-image-* 这种名字里带 vega 的模型仍是图片模型。
        if (key.contains("image") || key.startsWith("img") || key.contains("dall") || key.contains("flux")
                || key.contains("seedream") || key.contains("banana") || key.contains("sd")) {
            return "IMAGE";
        }
        // 视频：除了通用的 video/veo/kling/sora，还要认出 DMC 等网关里不带 video 字样的型号。
        // seedance=豆包视频，MiniMax-H3=海螺视频，vidu*=生数视频，super vega=腾讯 WAND 视频，
        // auto-hd=视频超分路由，hailuo/happyhorse/ltx/pixverse 也是常见视频型号前缀。
        if (key.contains("video") || key.contains("veo") || key.contains("kling") || key.contains("sora")
                || key.contains("seedance") || key.contains("minimax-h3") || key.contains("vidu")
                || key.contains("vega") || key.contains("auto-hd") || key.contains("hailuo")
                || key.contains("happyhorse") || key.contains("pixverse") || key.startsWith("ltx")) {
            return "VIDEO";
        }
        if (key.contains("tts") || key.contains("audio") || key.contains("whisper") || key.contains("speech")
                || key.contains("asr")) {
            return "AUDIO";
        }
        return "TEXT";
    }

    private void clearOtherDefaults(Long userId, Long keepId) {
        List<ModelChannel> channels = channelMapper.selectList(new LambdaQueryWrapper<ModelChannel>()
                .eq(ModelChannel::getUserId, userId).eq(ModelChannel::getIsDefault, 1)
                .ne(ModelChannel::getId, keepId));
        for (ModelChannel other : channels) {
            other.setIsDefault(0);
            channelMapper.updateById(other);
        }
    }

    private ModelChannel requireChannel(Long userId, Long id) {
        ModelChannel channel = channelMapper.selectById(id);
        if (channel == null) {
            throw BizException.notFound("模型渠道");
        }
        if (!channel.getUserId().equals(userId)) {
            throw new BizException(ErrorCode.FORBIDDEN, "无权访问该模型渠道");
        }
        return channel;
    }

    private ModelDtos.ChannelView toView(ModelChannel channel, List<ModelEntry> entries) {
        String key = null;
        try {
            key = cryptoService.decrypt(channel.getApiKeyCipher());
        } catch (RuntimeException ignored) {
            // 密钥损坏时只按未配置处理
        }
        String preview = key == null ? null
                : (key.length() <= 8 ? "已配置" : key.substring(0, 4) + "..." + key.substring(key.length() - 4));
        return new ModelDtos.ChannelView(channel.getId(), channel.getName(), channel.getProtocol(),
                channel.getBaseUrl(), channel.getEnabled() == 1, channel.getIsDefault() == 1,
                key != null && !key.isBlank(), preview,
                entries.stream().map(entry -> toModelView(entry, channel.getName())).toList());
    }

    private ModelDtos.ModelView toModelView(ModelEntry entry) {
        String channelName = null;
        if (entry.getChannelId() != null) {
            ModelChannel channel = channelMapper.selectById(entry.getChannelId());
            channelName = channel == null ? null : channel.getName();
        }
        return toModelView(entry, channelName);
    }

    private ModelDtos.ModelView toModelView(ModelEntry entry, String channelName) {
        return new ModelDtos.ModelView(entry.getId(), entry.getChannelId(), channelName, entry.getModelKey(),
                entry.getDisplayName(), entry.getCapability(), entry.getEnabled() == 1,
                entry.getIsDefault() != null && entry.getIsDefault() == 1);
    }

    private void validateProtocol(String protocol) {
        if (!PROTOCOLS.contains(protocol)) {
            throw BizException.badRequest("不支持的渠道协议: " + protocol);
        }
    }

    private String normalizeBaseUrl(String baseUrl) {
        String url = baseUrl.trim();
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        return url;
    }

    private String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
