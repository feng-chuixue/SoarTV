package com.soartv.plugin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.soartv.common.BizException;
import com.soartv.model.ModelOptionsService;
import com.soartv.plugin.PluginDtos.ProviderDef;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 提交前的字段核对：拿插件清单自己声明的参数表（provider.parameters + 模板里出现的 request.*）
 * 与画布提交上来的参数比一遍，插件不认识的字段不发给上游，类型与枚举按清单/模型目录纠正。
 *
 * <p>存在的理由：画布节点会存历史参数（duration=30、resolution=2k、画幅像素档位），
 * 直接透传给网关就是一句「duration is outside the model's configured range」，
 * 用户完全看不出是哪一步错了。核对放在提交与执行之间，错误在本地就被收口。
 */
@Component
public class PluginParamGuard {

    private static final Logger log = LoggerFactory.getLogger(PluginParamGuard.class);

    /** 画布内部字段：插件清单不一定声明，但装配请求时要用，不参与「未知字段」判定。 */
    private static final Set<String> PIPELINE_FIELDS = Set.of(
            "model", "prompt", "system", "messages", "n", "temperature", "maxTokens",
            "references", "referenceAssetIds", "skillId", "referenceMode",
            "size", "pixelSize", "ratio", "aspectRatio", "resolution", "quality", "qualityLevel",
            "duration", "count", "imageCount", "voice", "format", "negativePrompt", "mode",
            "providerOptions", "pluginConfig", "generateAudio", "watermark", "promptEnhance");

    /**
     * 首帧/首尾帧模式网关实测只允许 10 秒内；其他模型不设统一上限——
     * IOOAI 这类模型支持 4~30 秒，统一夹 15 会把「选 30 秒」悄悄改成 15 秒。
     */
    private static final int FIRST_FRAME_DURATION_MAX = 10;
    private static final List<String> VIDEO_RESOLUTIONS = List.of("480p", "720p", "1080p");
    private static final List<String> COMMON_RATIOS = List.of(
            "1:1", "2:3", "3:2", "3:4", "4:3", "4:5", "5:4", "9:16", "16:9", "21:9");

    private static final Pattern REQUEST_REF = Pattern.compile("\"request\\.([A-Za-z0-9_]+)(?:\\.([A-Za-z0-9_]+))?");
    private static final Pattern PIXEL_SIZE = Pattern.compile("^(\\d{2,5})\\s*[x*×]\\s*(\\d{2,5})$");
    private static final Pattern RESOLUTION_TOKEN = Pattern.compile(
            "\\b(480p|540p|720p|1080p|1440p|2160p|2k|4k|8k)\\b", Pattern.CASE_INSENSITIVE);

    private final ModelOptionsService modelOptionsService;
    private final ObjectMapper objectMapper;

    public PluginParamGuard(ModelOptionsService modelOptionsService, ObjectMapper objectMapper) {
        this.modelOptionsService = modelOptionsService;
        this.objectMapper = objectMapper;
    }

    /** 核对结果：归一后的参数 + 被丢弃/被纠正的字段 + 给日志和试跑界面的人话说明。 */
    public record Report(Map<String, Object> params, List<String> dropped, List<String> fixed,
                         List<String> notes, boolean byPlugin, String providerId) {

        public boolean changed() {
            return !dropped.isEmpty() || !fixed.isEmpty();
        }

        public String summary() {
            StringBuilder sb = new StringBuilder();
            sb.append(byPlugin ? "插件核对" : "内置核对");
            if (dropped.isEmpty() && fixed.isEmpty()) {
                sb.append("：字段全部合规");
            } else {
                if (!dropped.isEmpty()) {
                    sb.append("；丢弃 ").append(dropped.size()).append(" 个插件未声明字段 ")
                            .append(String.join(",", dropped));
                }
                if (!fixed.isEmpty()) {
                    sb.append("；纠正 ").append(String.join("，", fixed));
                }
            }
            return sb.toString();
        }
    }

    /** 没有选中接口插件时也要核对：duration / resolution / aspectRatio 三条内置规则。 */
    public Report verify(String modelKey, String baseUrl, String capability, Map<String, Object> params) {
        return verify(null, modelKey, baseUrl, capability, params);
    }

    /**
     * 按插件清单核对。def 为 null 表示没绑插件，只跑内置规则（不丢弃任何字段）。
     */
    public Report verify(ProviderDef def, String modelKey, String baseUrl, String capability,
                         Map<String, Object> params) {
        Map<String, Object> source = params == null ? Map.of() : params;
        Set<String> declared = declaredFields(def);
        // 模型目录（param_schema）只对聚创线路有效：把它的枚举套到别家渠道会放行上游并不支持的档位
        Map<String, Object> schema = isCatalogChannel(baseUrl) ? schemaOf(modelKey) : Map.of();
        boolean video = "VIDEO".equalsIgnoreCase(String.valueOf(capability));

        Map<String, Object> out = new LinkedHashMap<>();
        List<String> dropped = new ArrayList<>();
        List<String> fixed = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        // 参考模式（首帧/首尾帧）网关只允许 10 秒内，提交前就压住，别等上游报错
        String referenceMode = String.valueOf(source.get("referenceMode"));
        int durationCap = "first".equals(referenceMode) || "firstLast".equals(referenceMode)
                ? FIRST_FRAME_DURATION_MAX : 0;
        List<String> resolutions = video
                ? videoResolutions(def, schema) : List.of();

        for (Map.Entry<String, Object> entry : source.entrySet()) {
            String key = entry.getKey();
            if (key == null || key.isBlank()) {
                continue;
            }
            if (declared != null && !declared.contains(key) && !PIPELINE_FIELDS.contains(key)) {
                // 插件不认识、装配时也用不到：留在参数里只会被 extra 透传给上游
                dropped.add(key);
                continue;
            }
            if (video && "resolution".equalsIgnoreCase(key) && !resolutions.isEmpty()) {
                out.put(key, strictResolution(entry.getValue(), resolutions, fixed));
                continue;
            }
            out.put(key, normalizeValue(key, entry.getValue(), video, durationCap, schema, fixed));
        }

        if (declared != null) {
            notes.add("插件 " + def.providerId() + " 声明字段 " + declared.size() + " 个："
                    + String.join(",", declared));
        }
        if (!schema.isEmpty()) {
            notes.add("模型目录参数表 " + schema.size() + " 项：" + String.join(",", schema.keySet()));
        }
        Report report = new Report(out, dropped, fixed, notes,
                def != null, def == null ? "" : def.providerId());
        if (report.changed()) {
            log.info("字段核对：{}", report.summary());
        }
        return report;
    }

    /* ---------------- 字段声明 ---------------- */

    /**
     * 插件认识的字段名。来源有两处：provider.parameters 的参数表，
     * 以及请求/响应模板里出现的 request.xxx（含 request.extra.foo 这种自定义透传）。
     * def 为 null 时返回 null，表示「不做未知字段过滤」。
     */
    private Set<String> declaredFields(ProviderDef def) {
        if (def == null) {
            return null;
        }
        Set<String> names = new LinkedHashSet<>();
        JsonNode parameters = def.provider().path("parameters");
        if (!parameters.isArray()) {
            parameters = def.manifest().path("parameters");
        }
        if (parameters.isArray()) {
            for (JsonNode item : parameters) {
                String name = item.path("name").asText("");
                if (!name.isBlank()) {
                    names.add(name);
                }
            }
        }
        try {
            String text = objectMapper.writeValueAsString(new Object[]{
                    def.provider(), def.manifest().path("variables"), def.manifest().path("validations")});
            Matcher matcher = REQUEST_REF.matcher(text);
            while (matcher.find()) {
                String head = matcher.group(1);
                if (head.isBlank()) {
                    continue;
                }
                names.add(head);
                String tail = matcher.group(2);
                if (tail != null && !tail.isBlank()
                        && Set.of("extra", "output", "modelParams", "fields").contains(head)) {
                    names.add(tail);
                }
            }
        } catch (Exception e) {
            log.warn("插件字段扫描失败 provider={}: {}", def.providerId(), e.getMessage());
        }
        return names;
    }

    /** 参数目录来自聚创引擎，只有走它家网关的渠道才能拿它的 enum 当准绳。 */
    private boolean isCatalogChannel(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            return false;
        }
        String text = baseUrl.toLowerCase(Locale.ROOT);
        return text.contains("token6688.com") || text.contains("nexhub") || text.contains("聚创");
    }

    private Map<String, Object> schemaOf(String modelKey) {
        try {
            Map<String, Object> schema = modelOptionsService.paramSchema(modelKey);
            return schema == null ? Map.of() : schema;
        } catch (Exception e) {
            log.warn("模型参数表读取失败 model={}: {}", modelKey, e.getMessage());
            return Map.of();
        }
    }

    /* ---------------- 取值归一 ---------------- */

    /**
     * 视频分辨率白名单，按可信度取第一个有内容的来源：
     * 1) 插件清单 validations 里的 $in 约束（插件自己写的允许档位，最准）；
     * 2) 模型目录的 resolution enum（只对聚创线路有效）；
     * 3) 没绑插件时按内置 480p/720p/1080p；
     * 4) 绑了插件但清单没声明档位：返回空，不做严格校验，避免误伤支持 4K 的渠道。
     */
    private List<String> videoResolutions(ProviderDef def, Map<String, Object> schema) {
        List<String> fromValidations = def == null ? List.of() : validatedEnums(def).get("resolution");
        if (fromValidations != null && !fromValidations.isEmpty()) {
            return normalizeList(fromValidations);
        }
        List<String> fromSchema = enumOf(schema, "resolution");
        if (!fromSchema.isEmpty()) {
            return normalizeList(fromSchema);
        }
        if (def != null) {
            return List.of();
        }
        return new ArrayList<>(VIDEO_RESOLUTIONS);
    }

    private List<String> normalizeList(List<String> values) {
        Set<String> out = new LinkedHashSet<>();
        for (String value : values) {
            String text = value == null ? "" : value.trim();
            if (!text.isEmpty()) {
                out.add(text);
            }
        }
        return new ArrayList<>(out);
    }

    /**
     * 从插件 validations 里提取「某字段必须是枚举之一」的约束。
     * 形如 {"$in": [{"$upper": {"$ref": "request.resolution"}}, ["720P","960P","2K"]]}。
     */
    private Map<String, List<String>> validatedEnums(ProviderDef def) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        JsonNode validations = def.manifest().path("validations");
        if (!validations.isArray()) {
            validations = def.provider().path("validations");
        }
        collectEnums(validations, out);
        return out;
    }

    private void collectEnums(JsonNode node, Map<String, List<String>> out) {
        if (node == null) {
            return;
        }
        if (node.isArray()) {
            for (JsonNode child : node) {
                collectEnums(child, out);
            }
            return;
        }
        if (!node.isObject()) {
            return;
        }
        JsonNode in = node.path("$in");
        if (in.isArray() && in.size() == 2 && in.get(1).isArray()) {
            String field = requestFieldOf(in.get(0));
            List<String> values = new ArrayList<>();
            for (JsonNode item : in.get(1)) {
                if (item.isTextual() && !item.asText().isBlank()) {
                    values.add(item.asText());
                }
            }
            if (field != null && !values.isEmpty()) {
                out.put(field.toLowerCase(Locale.ROOT), values);
            }
        }
        node.fields().forEachRemaining(entry -> collectEnums(entry.getValue(), out));
    }

    /** 表达式里无论套了多少层 $upper/$coalesce，只要引用了 request.X 就认这个字段。 */
    private String requestFieldOf(JsonNode node) {
        if (node == null) {
            return null;
        }
        if (node.isTextual()) {
            String text = node.asText();
            if (text.startsWith("request.") && text.length() > 8) {
                return text.substring(8).split("\\.")[0];
            }
            return null;
        }
        if (node.isArray()) {
            for (JsonNode child : node) {
                String found = requestFieldOf(child);
                if (found != null) {
                    return found;
                }
            }
            return null;
        }
        if (node.isObject()) {
            if (node.has("$ref")) {
                String found = requestFieldOf(node.get("$ref"));
                if (found != null) {
                    return found;
                }
            }
            for (java.util.Iterator<JsonNode> it = node.elements(); it.hasNext(); ) {
                String found = requestFieldOf(it.next());
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /** 视频分辨率不合档位就直接拦住：静默降档会改掉用户选的效果，发上去又只会换来上游 400。 */
    private Object strictResolution(Object raw, List<String> allowed, List<String> fixed) {
        String text = String.valueOf(raw).trim();
        if (text.isEmpty()) {
            return raw;
        }
        for (String candidate : allowed) {
            if (candidate.equalsIgnoreCase(text)) {
                return candidate;
            }
        }
        String fuzzy = fuzzyMatch(allowed, text);
        if (fuzzy != null) {
            fixed.add("resolution " + text + "→" + fuzzy);
            return fuzzy;
        }
        throw BizException.badRequest("分辨率 " + text + " 不在该接口支持的档位内，可选："
                + String.join(" / ", allowed) + "，请在参数面板重新选择");
    }

    private Object normalizeValue(String key, Object raw, boolean video, int durationCap,
                                  Map<String, Object> schema, List<String> fixed) {
        if (raw == null) {
            return null;
        }
        String lower = key.toLowerCase(Locale.ROOT);
        return switch (lower) {
            case "duration" -> normalizeDuration(raw, video, durationCap, schema, fixed);
            case "resolution" -> normalizeEnum(key, raw, schema, enumOf(schema, "resolution"), fixed);
            case "quality", "qualitylevel" -> normalizeEnum(key, raw, schema, enumOf(schema, "quality"), fixed);
            case "aspectratio", "ratio" -> normalizeRatioValue(key, raw, fixed);
            case "count", "imagecount" -> normalizeCount(key, raw, schema, fixed);
            case "generateaudio", "watermark" -> normalizeBoolean(key, raw, fixed);
            default -> raw;
        };
    }

    private Object normalizeDuration(Object raw, boolean video, int durationCap,
                                     Map<String, Object> schema, List<String> fixed) {
        Integer value = asInt(raw);
        if (value == null) {
            return raw;
        }
        int before = value;
        // 时长范围以模型为准：只有首帧/首尾帧才有 10 秒上限，其他模型交给
        // 插件清单/模型目录与上游校验，不再统一夹 15（否则 IOOAI 的 30 秒模型永远只有 15 秒）。
        if (video) {
            value = durationCap > 0 ? Math.min(durationCap, Math.max(1, value)) : Math.max(1, value);
        }
        List<Integer> allowed = enumOf(schema, "duration").stream()
                .map(this::asInt).filter(java.util.Objects::nonNull).distinct().toList();
        if (!allowed.isEmpty()) {
            List<Integer> usable = video
                    ? allowed.stream().filter(v -> v >= 1 && (durationCap <= 0 || v <= durationCap)).toList()
                    : allowed;
            value = nearest(usable.isEmpty() ? allowed : usable, value);
        } else if (!video) {
            value = Math.max(1, value);
        }
        if (before != value) {
            fixed.add("duration " + before + "→" + value);
        }
        // 时长字段在上游基本都是整数：统一按整数提交，避免 "5.0" 被拒
        return value;
    }

    private Object normalizeEnum(String key, Object raw, Map<String, Object> schema,
                                 List<String> allowed, List<String> fixed) {
        String text = String.valueOf(raw).trim();
        if (text.isEmpty()) {
            return raw;
        }
        List<String> values = allowed.isEmpty()
                ? ("resolution".equalsIgnoreCase(key) ? VIDEO_RESOLUTIONS : List.of())
                : allowed;
        if (values.isEmpty()) {
            return text;
        }
        for (String candidate : values) {
            if (candidate.equalsIgnoreCase(text)) {
                return candidate;
            }
        }
        // 只有插件/模型目录明确给了枚举才跨档纠正；目录里查不到时只认写法差异，
        // 绝不把 4K 这种上游可能真支持的档位降下来。
        if (allowed.isEmpty()) {
            return text;
        }
        String fuzzy = fuzzyMatch(values, text);
        if (fuzzy != null) {
            fixed.add(key + " " + text + "→" + fuzzy);
            return fuzzy;
        }
        // 认不出来就交回原值，由插件清单的 $omitEmpty 或上游决定，不在这里塞默认值
        return text;
    }

    private Object normalizeRatioValue(String key, Object raw, List<String> fixed) {
        String text = String.valueOf(raw).trim();
        if (text.isEmpty()) {
            return raw;
        }
        String normalized = ratioOf(text);
        if (normalized.isBlank()) {
            return text;
        }
        if (!normalized.equals(text)) {
            fixed.add(key + " " + text + "→" + normalized);
        }
        return normalized;
    }

    private Object normalizeCount(String key, Object raw, Map<String, Object> schema, List<String> fixed) {
        Integer value = asInt(raw);
        if (value == null) {
            return raw;
        }
        List<Integer> allowed = enumOf(schema, "count").stream()
                .map(this::asInt).filter(java.util.Objects::nonNull).distinct().toList();
        int before = value;
        if (!allowed.isEmpty()) {
            value = nearest(allowed, value);
        } else {
            value = Math.min(4, Math.max(1, value));
        }
        if (before != value) {
            fixed.add(key + " " + before + "→" + value);
        }
        return value;
    }

    private Object normalizeBoolean(String key, Object raw, List<String> fixed) {
        if (raw instanceof Boolean b) {
            return b;
        }
        String text = String.valueOf(raw).trim().toLowerCase(Locale.ROOT);
        if (Set.of("true", "1", "yes", "on").contains(text)) {
            if (!"true".equals(text)) {
                fixed.add(key + " " + raw + "→true");
            }
            return true;
        }
        if (Set.of("false", "0", "no", "off").contains(text)) {
            if (!"false".equals(text)) {
                fixed.add(key + " " + raw + "→false");
            }
            return false;
        }
        return raw;
    }

    /* ---------------- 小工具 ---------------- */

    private Integer asInt(Object raw) {
        if (raw instanceof Number n) {
            return (int) Math.round(n.doubleValue());
        }
        try {
            return (int) Math.round(Double.parseDouble(String.valueOf(raw).trim()));
        } catch (Exception e) {
            return null;
        }
    }

    private int nearest(List<Integer> allowed, int value) {
        int best = allowed.get(0);
        for (int candidate : allowed) {
            if (Math.abs(candidate - value) < Math.abs(best - value)
                    || (Math.abs(candidate - value) == Math.abs(best - value) && candidate > best)) {
                best = candidate;
            }
        }
        return best;
    }

    /** 480P → 480p、高清 → 1080p 这类写法差异按包含关系兜一下。 */
    private String fuzzyMatch(List<String> allowed, String raw) {
        String text = raw.toLowerCase(Locale.ROOT)
                .replace("p", "").replace("k", "").replace("标清", "480")
                .replace("高清", "1080").replace("超清", "1080").replace("蓝光", "1080")
                .replaceAll("[^0-9]", "");
        if (text.isEmpty()) {
            return null;
        }
        for (String candidate : allowed) {
            String digits = candidate.toLowerCase(Locale.ROOT).replaceAll("[^0-9]", "");
            if (!digits.isEmpty() && digits.equals(text)) {
                return candidate;
            }
        }
        return null;
    }

    private List<String> enumOf(Map<String, Object> schema, String name) {
        Object spec = schema.get(name);
        if (spec instanceof Map<?, ?> map) {
            Object values = map.get("enum");
            if (values instanceof Collection<?> items) {
                List<String> out = new ArrayList<>();
                for (Object item : items) {
                    if (item != null) {
                        out.add(String.valueOf(item));
                    }
                }
                return out;
            }
        }
        return List.of();
    }

    /** 像素档位 / 小数比例统一成 w:h；认不出来返回空串。 */
    private String ratioOf(String raw) {
        String text = raw.trim().toLowerCase(Locale.ROOT).replace('×', 'x').replace('*', 'x');
        Matcher pixels = PIXEL_SIZE.matcher(text.replaceAll("\\s", ""));
        if (pixels.matches()) {
            double width = Double.parseDouble(pixels.group(1));
            double height = Double.parseDouble(pixels.group(2));
            if (width <= 0 || height <= 0) {
                return "";
            }
            double target = width / height;
            String best = "";
            double bestDelta = Double.MAX_VALUE;
            for (String candidate : COMMON_RATIOS) {
                String[] pair = candidate.split(":");
                double delta = Math.abs(Math.log(target / (Double.parseDouble(pair[0]) / Double.parseDouble(pair[1]))));
                if (delta < bestDelta) {
                    bestDelta = delta;
                    best = candidate;
                }
            }
            // 比例差超过 8% 就不要硬套，原样交给插件
            return bestDelta > 0.08 ? "" : best;
        }
        String[] parts = text.split(":");
        if (parts.length != 2) {
            return "";
        }
        try {
            double width = Double.parseDouble(parts[0].trim());
            double height = Double.parseDouble(parts[1].trim());
            if (width <= 0 || height <= 0) {
                return "";
            }
            return trim(width) + ":" + trim(height);
        } catch (NumberFormatException e) {
            return "";
        }
    }

    private String trim(double value) {
        return value == Math.rint(value) ? String.valueOf((long) value) : String.valueOf(value);
    }
}
