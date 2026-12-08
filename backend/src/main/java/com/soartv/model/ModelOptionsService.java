package com.soartv.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.soartv.plugin.ChannelUrl;
import com.soartv.plugin.PluginDtos;
import com.soartv.plugin.PluginService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 按模型从服务商官方公开目录返回界面可选项（画幅 / 清晰度 / 时长）。
 * 数据源是聚创引擎公开的 GET /v1/logical-models（无需密钥），其 param_schema 带 enum/options/default。
 * 全量目录做内存缓存，避免每个画布节点每次都打官方接口；拉取失败时返回空选项，由前端回退内置档位。
 */
@Service
public class ModelOptionsService {

    private static final Logger log = LoggerFactory.getLogger(ModelOptionsService.class);
    private static final String GATEWAY = "https://nexhub.token6688.com";
    private static final String CATALOG_PATH = "/v1/logical-models";
    private static final long CACHE_TTL_MS = 30 * 60 * 1000L;

    private final RestClient restClient;
    /** 插件模型（如 IOOAI）的时长档位来自插件模型目录，不经过聚创网关。 */
    private final PluginService pluginService;
    private volatile JsonNode cachedCatalog;
    private volatile long cachedAt;
    /** 目录刷新中标记：刷新放后台，生成请求只读缓存，绝不被网络拖住。 */
    private final AtomicBoolean refreshing = new AtomicBoolean(false);
    /** BeefTV 公开模型目录：video_capabilities 里带真实比例 / 分辨率 / 时长档位。 */
    private static final String BEEFTV_BASE = "https://beeftv.app/v1";
    private static final long BEEFTV_CACHE_TTL_MS = 5 * 60 * 1000L;
    private volatile JsonNode beeftvCatalog;
    private volatile long beeftvCatalogAt;

    public ModelOptionsService(RestClient restClient, PluginService pluginService) {
        this.restClient = restClient;
        this.pluginService = pluginService;
    }

    public ModelDtos.ModelOptions options(String modelKey, String capability) {
        String key = modelKey == null ? "" : modelKey.trim();
        String cap = capability == null ? "" : capability.toUpperCase(Locale.ROOT);
        ModelDtos.ModelOptions empty = new ModelDtos.ModelOptions(
                key, "unavailable", List.of(), List.of(), List.of(), List.of(), null, List.of());
        if (key.isEmpty()) {
            return empty;
        }
        // 插件模型（IOOAI 等）先查插件目录：聚创网关慢/不可达时不能连带把档位拖成空
        ModelDtos.ModelOptions pluginOptions = pluginOptions(key, cap);
        if (pluginOptions != null) {
            return pluginOptions;
        }
        // BeefTV 的模型目录自带 video_capabilities（比例 / 分辨率 / 时长 2—45s），
        // 不回退通用 5—15s，否则 45s 会被前端夹成 15s。
        ModelDtos.ModelOptions beefOptions = beeftvOptions(key, cap);
        if (beefOptions != null) {
            return beefOptions;
        }
        JsonNode catalog = catalog();
        if (catalog == null) {
            return empty;
        }
        JsonNode model = findModel(catalog, key);
        if (model == null || !model.has("param_schema")) {
            // 开头已经查过插件目录，走到这里说明聚创和插件目录都没有这个模型
            return empty;
        }
        JsonNode schema = model.path("param_schema");
        List<ModelDtos.OptionItem> ratios = optionsOf(schema, "aspect_ratio", "size", "resolution");
        // 视频的清晰度看 resolution；图片看 size（如 1792x1024）或 quality。
        List<ModelDtos.OptionItem> qualities = "IMAGE".equals(cap)
                ? optionsOf(schema, "size", "image_size", "quality")
                : optionsOf(schema, "resolution", "quality");
        List<ModelDtos.OptionItem> durations = durationOptions(schema);
        List<ModelDtos.OptionItem> modes = modeOptions(schema);
        JsonNode images = schema.path("images");
        Integer maxImages = images.path("max_items").isNumber() ? images.path("max_items").asInt() : null;
        List<String> capabilities = stringList(model.path("capabilities"));
        return new ModelDtos.ModelOptions(key, "provider", ratios, qualities, durations,
                modes, maxImages, capabilities);
    }

    private ModelDtos.ModelOptions beeftvOptions(String modelKey, String capability) {
        if (!"VIDEO".equals(capability)) {
            return null;
        }
        JsonNode body = beeftvCatalog();
        if (body == null) {
            return null;
        }
        for (JsonNode node : body.path("data")) {
            if (!modelKey.equals(node.path("id").asText())) {
                continue;
            }
            JsonNode video = node.path("video_capabilities");
            if (video.isMissingNode() || video.isNull()) {
                return null;
            }
            List<ModelDtos.OptionItem> ratios = optionsOfArray(video.path("ratios"), false);
            List<ModelDtos.OptionItem> qualities = optionsOfArray(video.path("resolutions"), true);
            List<ModelDtos.OptionItem> durations = durationValues(video.path("duration"));
            if (ratios.isEmpty() && qualities.isEmpty() && durations.isEmpty()) {
                return null;
            }
            return new ModelDtos.ModelOptions(modelKey, "provider", ratios, qualities, durations,
                    List.of(), null, List.of("VIDEO"));
        }
        return null;
    }

    private List<ModelDtos.OptionItem> optionsOfArray(JsonNode array, boolean upper) {
        List<ModelDtos.OptionItem> out = new ArrayList<>();
        if (!array.isArray()) {
            return out;
        }
        for (JsonNode item : array) {
            String value = item.asText("").trim();
            if (value.isEmpty()) {
                continue;
            }
            String text = upper ? value.toUpperCase(Locale.ROOT) : value;
            out.add(new ModelDtos.OptionItem(text, text, false, null));
        }
        return out;
    }

    /** duration 可能是枚举 values（含 -1 的自动档），也可能是 min/max/step 区间。 */
    private List<ModelDtos.OptionItem> durationValues(JsonNode duration) {
        List<ModelDtos.OptionItem> out = new ArrayList<>();
        if (duration.isMissingNode() || duration.isNull()) {
            return out;
        }
        if (duration.path("values").isArray()) {
            for (JsonNode item : duration.path("values")) {
                int value = item.asInt(0);
                if (value > 0) {
                    out.add(new ModelDtos.OptionItem(String.valueOf(value), value + "s", false, null));
                }
            }
            return out;
        }
        int min = duration.path("min").asInt(0);
        int max = duration.path("max").asInt(0);
        int step = Math.max(1, duration.path("step").asInt(1));
        for (int value = min; value > 0 && value <= max; value += step) {
            out.add(new ModelDtos.OptionItem(String.valueOf(value), value + "s", false, null));
        }
        return out;
    }

    private JsonNode beeftvCatalog() {
        long now = System.currentTimeMillis();
        if (beeftvCatalog != null && now - beeftvCatalogAt < BEEFTV_CACHE_TTL_MS) {
            return beeftvCatalog;
        }
        try {
            JsonNode body = restClient.get()
                    .uri(BEEFTV_BASE + "/models")
                    .retrieve()
                    .body(JsonNode.class);
            beeftvCatalog = body;
            beeftvCatalogAt = now;
            return body;
        } catch (Exception e) {
            log.warn("读取 BeefTV 模型目录失败：{}", e.getMessage());
            return beeftvCatalog;
        }
    }

    /**
     * 插件模型目录里声明的档位（比例 / 分辨率 / 时长）。找不到就返回 null，让前端回退通用档位。
     *
     * <p>必须按模型给档位：例如「特价X-Sd-2.5 480p」只支持 480p，回退到通用档位就会带着 720p
     * 提交，上游直接 400「supports 480p」。
     */
    private ModelDtos.ModelOptions pluginOptions(String modelKey, String capability) {
        try {
            List<PluginDtos.PluginModelItem> found = pluginService.findModelCatalogItem(modelKey);
            if (found.isEmpty()) {
                return null;
            }
            PluginDtos.PluginModelItem model = found.get(0);
            List<ModelDtos.OptionItem> ratios = new ArrayList<>();
            for (String value : model.ratios()) {
                ratios.add(new ModelDtos.OptionItem(value, value, false, null));
            }
            List<ModelDtos.OptionItem> qualities = new ArrayList<>();
            for (String value : model.resolutions()) {
                String upper = value.toUpperCase(Locale.ROOT);
                qualities.add(new ModelDtos.OptionItem(upper, upper, false, null));
            }
            List<ModelDtos.OptionItem> durations = new ArrayList<>();
            for (String value : model.durations()) {
                durations.add(new ModelDtos.OptionItem(value, value + "s", false, null));
            }
            if (ratios.isEmpty() && qualities.isEmpty() && durations.isEmpty()) {
                return null;
            }
            return new ModelDtos.ModelOptions(modelKey, "provider", ratios, qualities, durations,
                    List.of(), null, List.of(capability));
        } catch (Exception ex) {
            log.info("读取插件模型档位失败 model={} err={}", modelKey, ex.getMessage());
            return null;
        }
    }

    /**
     * 单个模型的参数 schema（参数名 → 类型 / 可选值 / 默认值）。
     * 插件执行时用它决定请求体里该放哪些字段、用哪种写法，避免把像素尺寸塞给 enum 字段。
     */
    public Map<String, Object> paramSchema(String modelKey) {
        String key = modelKey == null ? "" : modelKey.trim();
        if (key.isEmpty()) {
            return Map.of();
        }
        JsonNode catalog = catalog();
        JsonNode model = catalog == null ? null : findModel(catalog, key);
        JsonNode schema = model == null ? null : model.path("param_schema");
        if (schema == null || !schema.isObject()) {
            return Map.of();
        }
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        schema.fields().forEachRemaining(entry -> {
            JsonNode param = entry.getValue();
            Map<String, Object> spec = new java.util.LinkedHashMap<>();
            spec.put("type", param.path("type").asText(""));
            List<String> enums = new ArrayList<>();
            JsonNode values = param.path("enum");
            if (values.isArray()) {
                values.forEach(item -> {
                    String text = item.asText("");
                    if (!text.isEmpty()) {
                        enums.add(text);
                    }
                });
            }
            spec.put("enum", enums);
            JsonNode def = param.path("default");
            spec.put("default", def.isMissingNode() || def.isNull() ? null : def.asText(""));
            out.put(entry.getKey(), spec);
        });
        return out;
    }

    /** 生成模式选项：目录里 mode 的 enum/options，label 缺省时按语义翻中文。 */
    private List<ModelDtos.OptionItem> modeOptions(JsonNode schema) {
        List<ModelDtos.OptionItem> raw = optionsOf(schema, "mode", "generation_mode", "task_type");
        List<ModelDtos.OptionItem> out = new ArrayList<>(raw.size());
        for (ModelDtos.OptionItem item : raw) {
            String label = item.label();
            if (label == null || label.isBlank() || label.equalsIgnoreCase(item.value())) {
                label = modeLabel(item.value());
            }
            out.add(new ModelDtos.OptionItem(item.value(), label, item.isDefault(), item.description()));
        }
        return out;
    }

    private String modeLabel(String value) {
        String key = value == null ? "" : value.trim().toLowerCase(Locale.ROOT).replace("_", "-");
        return switch (key) {
            case "text-to-video" -> "文生视频";
            case "first-frame" -> "首帧";
            case "first-last" -> "首尾帧";
            case "reference" -> "全能参考";
            case "subject" -> "主体参考";
            case "text-to-image" -> "文生图";
            case "image-edit" -> "图生编辑";
            case "multi-reference" -> "多图参考";
            default -> value;
        };
    }

    private List<String> stringList(JsonNode node) {
        if (node == null || !node.isArray()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (JsonNode item : node) {
            String text = item.asText("");
            if (!text.isBlank()) {
                out.add(text);
            }
        }
        return out;
    }

    /**
     * 视频时长档位。
     *
     * <p>目录里 duration 的 enum 常给到 30（"部分线路支持到 30 秒"），但多数线路只到 15。
     * 参数描述里写了主区间（如「4~15 秒任意整数，部分线路支持到 30 秒」）时，按主区间裁剪，
     * 免得界面把 30 当成默认能力，用户选了上游直接报错。
     */
    private List<ModelDtos.OptionItem> durationOptions(JsonNode schema) {
        List<ModelDtos.OptionItem> all = optionsOf(schema, "duration");
        if (all.isEmpty()) {
            return all;
        }
        JsonNode param = schema.path("duration");
        String description = param.path("description").asText("");
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("(\\d+)\\s*[~～-]\\s*(\\d+)\\s*秒")
                .matcher(description);
        if (!matcher.find()) {
            return all;
        }
        int min = Integer.parseInt(matcher.group(1));
        int max = Integer.parseInt(matcher.group(2));
        if (max <= min) {
            return all;
        }
        List<ModelDtos.OptionItem> clipped = new ArrayList<>();
        for (ModelDtos.OptionItem item : all) {
            try {
                int value = Integer.parseInt(item.value().trim());
                if (value >= min && value <= max) {
                    clipped.add(item);
                }
            } catch (NumberFormatException e) {
                clipped.add(item);
            }
        }
        return clipped.isEmpty() ? all : clipped;
    }

    /** 按优先级取第一个存在的参数选项；label 用中文，缺省用 value 本身。 */
    private List<ModelDtos.OptionItem> optionsOf(JsonNode schema, String... names) {
        for (String name : names) {
            JsonNode param = schema.path(name);
            if (param.isMissingNode() || param.isNull()) {
                continue;
            }
            String fallbackDefault = param.path("default").asText("");
            List<ModelDtos.OptionItem> out = new ArrayList<>();
            JsonNode options = param.path("options");
            if (options.isArray()) {
                for (JsonNode opt : options) {
                    String value = opt.path("value").asText("");
                    if (value.isEmpty()) {
                        continue;
                    }
                    String label = firstText(opt.path("label"), opt.path("label_zh"), opt.path("label_en"));
                    if (label.isEmpty()) {
                        label = value;
                    }
                    boolean isDefault = opt.path("is_default").asBoolean(false)
                            || (!fallbackDefault.isEmpty() && fallbackDefault.equals(value));
                    out.add(new ModelDtos.OptionItem(value, label, isDefault,
                            firstText(opt.path("description"), opt.path("description_zh"))));
                }
            }
            if (out.isEmpty()) {
                JsonNode enums = param.path("enum");
                if (enums.isArray()) {
                    for (JsonNode e : enums) {
                        String value = e.asText("");
                        if (!value.isEmpty()) {
                            out.add(new ModelDtos.OptionItem(value, value, value.equals(fallbackDefault), ""));
                        }
                    }
                }
            }
            if (!out.isEmpty()) {
                return out;
            }
        }
        return List.of();
    }

    private String firstText(JsonNode... nodes) {
        for (JsonNode n : nodes) {
            if (n == null || n.isMissingNode() || n.isNull()) {
                continue;
            }
            if (n.isTextual()) {
                return n.asText();
            }
            if (n.isObject()) {
                for (String k : new String[]{"zh", "zh-CN", "en", "value"}) {
                    JsonNode v = n.path(k);
                    if (v.isTextual() && !v.asText().isEmpty()) {
                        return v.asText();
                    }
                }
            }
        }
        return "";
    }

    private JsonNode findModel(JsonNode catalog, String key) {
        JsonNode models = catalog.path("models");
        if (!models.isArray()) {
            return null;
        }
        for (JsonNode model : models) {
            if (key.equalsIgnoreCase(model.path("id").asText(""))) {
                return model;
            }
        }
        return null;
    }

    /**
     * 全量模型目录（约 700KB，来自服务商公开接口）。
     *
     * <p>缓存过期时只触发后台刷新、立刻返回旧缓存：这个目录原本在创建任务的同步路径上
     * （字段核对要读 param_schema），一旦上游慢或不可达，创建接口会被网络请求阻塞，
     * 前端 60 秒超时、任务根本没提交上去。改成后台拉取后，生成路径不再等网络。
     */
    private JsonNode catalog() {
        long now = System.currentTimeMillis();
        JsonNode hit = cachedCatalog;
        if (hit != null && now - cachedAt < CACHE_TTL_MS) {
            return hit;
        }
        if (refreshing.compareAndSet(false, true)) {
            CompletableFuture.runAsync(this::refreshCatalog);
        }
        return hit;
    }

    private void refreshCatalog() {
        try {
            JsonNode fresh = restClient.get()
                    .uri(ChannelUrl.join(GATEWAY, CATALOG_PATH))
                    .retrieve()
                    .body(JsonNode.class);
            if (fresh != null && fresh.path("models").isArray()) {
                cachedCatalog = fresh;
                cachedAt = System.currentTimeMillis();
            }
        } catch (Exception e) {
            log.warn("拉取官方模型目录失败，界面可选项暂不可用 err={}", e.getMessage());
        } finally {
            refreshing.set(false);
        }
    }

}
