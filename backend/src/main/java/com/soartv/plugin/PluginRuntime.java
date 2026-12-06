package com.soartv.plugin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.soartv.common.BizException;
import com.soartv.job.provider.JobCanceledException;
import com.soartv.plugin.PluginDtos.ProviderDef;
import com.soartv.plugin.PluginDtos.TryRequest;
import com.soartv.plugin.PluginDtos.TryResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 声明式协议执行器：把 manifest 的 create / poll / result 与 response 表达式
 * 变成真实 HTTP 请求，并把上游状态归一成 QUEUED / SUCCEEDED / FAILED。
 * 文本任务只按选定的接口格式发一次请求，认不出的接口不会回退到别的格式重试。
 */
@Service
public class PluginRuntime {

    private static final Logger log = LoggerFactory.getLogger(PluginRuntime.class);
    private static final Pattern TOKEN = Pattern.compile("\\{\\{([^{}]+)\\}\\}");
    /** 参考素材没有 mime 时按扩展名判断类型。 */
    private static final List<String> VIDEO_SUFFIXES = List.of(
            ".mp4", ".m4v", ".mov", ".webm", ".mkv", ".avi", ".flv", ".ts");
    private static final List<String> AUDIO_SUFFIXES = List.of(
            ".mp3", ".wav", ".m4a", ".aac", ".flac", ".ogg", ".opus", ".amr", ".wma");

    public record Spec(String method, String url, String contentType, Map<String, String> headers,
                       Object body, List<String> notes) {
    }

    public record Media(String url, String dataUrl, byte[] inlineBytes, String mime, String ext) {
    }

    public record Outcome(String text, List<Media> media, String status, List<String> notes) {
    }

    public record Context(ProviderDef def, String baseUrl, String apiKey, String secretKey,
                          Map<String, Object> env, List<String> notes) {
    }

    private record Parsed(String status, String taskId, String text, List<Media> media, String message) {
    }

    private final PluginExpression expr;
    private final ObjectMapper json;
    private final com.soartv.model.ModelOptionsService modelOptions;
    private final HttpClient client;

    public PluginRuntime(PluginExpression expr, ObjectMapper json,
                         com.soartv.model.ModelOptionsService modelOptions) {
        this.expr = expr;
        this.json = json;
        this.modelOptions = modelOptions;
        this.client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    /** 构造一次生成请求的标准上下文，字段命名对齐 BeefTV 的 request.* 命名空间。 */
    public Map<String, Object> buildRequest(String model, String prompt, String capability,
                                            Map<String, Object> params, ProviderDef def) {
        Map<String, Object> paramsMap = params == null ? Map.of() : params;
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("model", model);
        request.put("prompt", prompt == null ? "" : prompt);
        request.put("capability", capability == null ? "" : capability.toLowerCase(Locale.ROOT));
        List<Map<String, Object>> messages = new ArrayList<>();
        Object system = paramsMap.get("system");
        if (system != null && !String.valueOf(system).isBlank()) {
            messages.add(Map.of("role", "system", "content", String.valueOf(system)));
        }
        messages.add(Map.of("role", "user", "content", prompt == null ? "" : prompt));
        request.put("messages", messages);

        // 参考素材按类型分开：插件清单把 images 映射到 content[type=image_url]、
        // videos 映射到 video_url、audios 映射到 audio_url。视频/音频混进 images，
        // 上游会当成「第 N 张参考图」并报格式不受支持——之前 mp4 就是这样被拒的。
        List<Map<String, Object>> images = new ArrayList<>();
        List<Map<String, Object>> videos = new ArrayList<>();
        List<Map<String, Object>> audios = new ArrayList<>();
        Object rawReferences = paramsMap.get("references");
        if (rawReferences instanceof Collection<?> items) {
            int order = 0;
            for (Object item : items) {
                String url = item instanceof Map<?, ?> map ? text(map.get("url")) : text(item);
                if (url.isBlank()) {
                    // 没有地址的引用不是素材：跳过不提交（有地址但取不到文件的由 JobExecutor 拦截）
                    continue;
                }
                String dataUrl = item instanceof Map<?, ?> map
                        ? text(map.get("dataUrl")) : (url.startsWith("data:") ? url : "");
                String role = item instanceof Map<?, ?> map ? text(map.get("role")) : "";
                String mime = item instanceof Map<?, ?> map
                        ? firstNonBlank(text(map.get("mimeType")), text(map.get("mime"))) : "";
                String name = item instanceof Map<?, ?> map ? text(map.get("name")) : "";
                String declaredType = item instanceof Map<?, ?> map ? text(map.get("type")) : "";
                Map<String, Object> media = new LinkedHashMap<>();
                // value 是所有插件默认取用的地址；本地文件已在执行前换成公网地址或 data URL。
                media.put("value", dataUrl.isBlank() ? url : dataUrl);
                media.put("url", url);
                media.put("dataUrl", dataUrl);
                media.put("mimeType", mime);
                media.put("name", name);
                if (!declaredType.isBlank()) {
                    media.put("type", declaredType.toLowerCase(Locale.ROOT));
                }
                media.put("order", order++);
                String kind = mediaKind(media);
                // 显式 role（first_frame/last_frame 等）原样保留，没给就按类型补默认值，
                // 免得插件把空 role 当成未知值、或者把图片写成「reference」不被上游识别。
                String defaultRole = "video".equals(kind) ? "reference_video"
                        : "audio".equals(kind) ? "reference_audio" : "reference_image";
                media.put("role", role.isBlank() ? defaultRole : role);
                if ("video".equals(kind)) {
                    videos.add(media);
                } else if ("audio".equals(kind)) {
                    audios.add(media);
                } else {
                    images.add(media);
                }
            }
        }

        Map<String, Object> schema = modelOptions.paramSchema(model);
        String pixelSize = resolvePixelSize(paramsMap, capability);
        String ratio = resolveRatio(paramsMap, pixelSize, schema);
        String resolution = resolveResolution(paramsMap, schema);
        String quality = firstText(paramsMap, "quality");
        String qualityLevel = resolveQualityLevel(quality, schema);
        String mode = resolveMode(paramsMap, capability, images.size(), schema);

        request.put("images", images);
        request.put("videos", videos);
        request.put("audios", audios);
        // aspectRatio 统一成比例（16:9），像素尺寸单独放 pixelSize；插件按文档各取所需。
        request.put("aspectRatio", ratio);
        request.put("ratio", ratio);
        request.put("pixelSize", pixelSize);
        request.put("size", pixelSize);
        request.put("sizeAsterisk", pixelSize.replace('x', '*'));
        request.put("resolution", resolution);
        request.put("duration", firstText(paramsMap, "duration"));
        request.put("quality", quality);
        request.put("qualityLevel", qualityLevel);
        request.put("mode", mode);
        request.put("imageCount", intValue(paramsMap.get("count"), 1));
        request.put("voice", firstText(paramsMap, "voice"));
        request.put("format", firstText(paramsMap, "format"));
        request.put("negativePrompt", firstText(paramsMap, "negativePrompt"));
        Map<String, Object> fields = new LinkedHashMap<>();
        schema.keySet().forEach(name -> fields.put(name, true));
        request.put("fields", fields);
        request.put("modelParams", buildModelParams(schema, images, ratio, pixelSize,
                resolution, qualityLevel, mode, paramsMap));
        request.put("output", new LinkedHashMap<>(paramsMap));

        Map<String, Object> options = new LinkedHashMap<>();
        Object extraOptions = paramsMap.get("providerOptions");
        if (extraOptions instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                options.put(String.valueOf(entry.getKey()), entry.getValue());
            }
        }
        // 一个协议一个命名空间，插件配置字段也放进来，清单里可读 providerOptions.<协议ID>.*
        Map<String, Object> namespace = new LinkedHashMap<>(options);
        Object pluginConfig = paramsMap.get("pluginConfig");
        if (pluginConfig instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                namespace.put(String.valueOf(entry.getKey()), entry.getValue());
            }
        }
        Map<String, Object> providerOptions = new LinkedHashMap<>();
        providerOptions.put(def.providerId(), namespace);
        for (String alias : strings(def.provider().path("legacyAliases"))) {
            providerOptions.put(alias, namespace);
        }
        request.put("providerOptions", providerOptions);
        request.put("extra", new LinkedHashMap<>(paramsMap));
        return request;
    }

    /** 求值 variables、workflow 默认值与 validations，得到后续所有表达式共享的 env。 */
    public Context context(ProviderDef def, String baseUrl, String apiKey, String secretKey,
                           Map<String, Object> request) {
        Map<String, Object> env = new LinkedHashMap<>();
        env.put("request", request);
        env.put("taskId", "");
        Map<String, Object> vars = new LinkedHashMap<>();
        env.put("vars", vars);
        List<String> notes = new ArrayList<>();

        JsonNode variables = def.manifest().path("variables");
        if (!variables.isArray()) {
            variables = def.provider().path("variables");
        }
        if (variables.isArray()) {
            for (JsonNode variable : variables) {
                String name = variable.path("name").asText("");
                if (!name.isBlank()) {
                    vars.put(name, expr.eval(variable.path("value"), env));
                }
            }
        }
        JsonNode workflows = def.manifest().path("contributes").path("workflows");
        if (workflows.isArray() && !workflows.isEmpty()) {
            Map<String, Object> workflow = new LinkedHashMap<>();
            workflow.put("id", workflows.get(0).path("id").asText(""));
            workflow.put("defaults", expr.toJavaObject(workflows.get(0).path("defaults")));
            workflow.put("values", new LinkedHashMap<>());
            env.put("workflow", workflow);
        }
        JsonNode validations = def.manifest().path("validations");
        if (!validations.isArray()) {
            validations = def.provider().path("validations");
        }
        if (validations.isArray()) {
            for (JsonNode validation : validations) {
                if (!expr.truthy(expr.eval(validation.path("assert"), env))) {
                    throw BizException.badRequest(validation.path("message").asText("当前请求不满足接口插件的约束"));
                }
            }
        }
        return new Context(def, baseUrl, apiKey, secretKey, env, notes);
    }

    /** 拼装一个 operation：路径、内容类型、请求头、query、请求体与鉴权。 */
    public Spec buildOperation(Context ctx, JsonNode operation, String taskId) {
        Map<String, Object> env = new LinkedHashMap<>(ctx.env());
        env.put("taskId", taskId == null ? "" : taskId);
        String method = operation.path("method").asText("POST").toUpperCase(Locale.ROOT);
        Object pathValue = operation.has("pathTemplate")
                ? operation.path("pathTemplate") : operation.path("path").asText("");
        String path = interpolate(expr.text(expr.eval(pathValue, env)), env);
        path = path.replace("{{taskId}}", encode(String.valueOf(env.get("taskId"))));
        path = path.replace("{{model}}", encode(text(field(env.get("request"), "model"))));
        Object contentTypeValue = operation.has("contentTypeTemplate")
                ? operation.path("contentTypeTemplate") : operation.path("contentType").asText("application/json");
        String contentType = expr.text(expr.eval(contentTypeValue, env));
        if (contentType.isBlank()) {
            contentType = "application/json";
        }

        Map<String, String> headers = new LinkedHashMap<>();
        Object evaluatedHeaders = expr.eval(operation.path("headers"), env);
        if (evaluatedHeaders instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getValue() != null) {
                    headers.put(String.valueOf(entry.getKey()), expr.text(entry.getValue()));
                }
            }
        }
        Map<String, String> query = new LinkedHashMap<>();
        Object evaluatedQuery = expr.eval(operation.path("query"), env);
        if (evaluatedQuery instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getValue() != null) {
                    query.put(String.valueOf(entry.getKey()), expr.text(entry.getValue()));
                }
            }
        }

        Object body = null;
        if (operation.has("body")) {
            body = expr.eval(operation.path("body"), env);
        } else if (operation.has("fields")) {
            body = expr.eval(operation.path("fields"), env);
        }
        body = expr.clean(body);

        List<String> notes = new ArrayList<>(ctx.notes());
        if (contentType.toLowerCase(Locale.ROOT).contains("multipart")) {
            // 没有参考素材文件时，正文全是标量字段，按 JSON 发送更通用；有文件时由上游协议另行处理。
            notes.add("协议声明 multipart/form-data；当前请求没有本地素材文件，按 JSON 发送等价字段。");
            contentType = "application/json";
        }
        applyAuth(ctx, headers, query, notes);
        String url = ChannelUrl.join(ctx.baseUrl(), path, operation.path("defaultPathPrefix").asText("/v1"));
        url = appendQuery(url, query);
        return new Spec(method, url, contentType, headers, body, notes);
    }

    /** 离线试跑：只拼出将要发出的请求，不调用服务商。 */
    public TryResult preview(ProviderDef def, TryRequest request) {
        Map<String, Object> params = new LinkedHashMap<>();
        if (request.options() != null) {
            params.putAll(request.options());
        }
        Map<String, Object> payload = buildRequest(request.model(), request.prompt(),
                request.capability(), params, def);
        Context ctx = context(def, request.baseUrl(), request.apiKey(), "", payload);
        Spec spec = buildOperation(ctx, def.provider().path("create"), "");
        List<String> notes = new ArrayList<>(spec.notes());
        notes.add("请求体由插件清单的 create.body 表达式求值生成，$omitEmpty 的字段已移除。");
        notes.add("试跑只拼请求体：/files 等本地素材地址会在真正执行时换成渠道公网 URL 或 data URL。");
        return new TryResult(spec.method(), spec.url(), spec.contentType(), spec.headers(), spec.body(),
                def.providerId(), def.pluginId(), notes);
    }

    /** 执行生成：同步一次完成，或 create → poll → result 的异步生命周期。 */
    public Outcome generate(Context ctx, IntConsumer progress, BooleanSupplier aborted,
                            long timeoutSeconds, long pollIntervalMillis) {
        return generate(ctx, progress, aborted, timeoutSeconds, pollIntervalMillis, null);
    }

    /** 同 {@link #generate(Context, IntConsumer, BooleanSupplier, long, long)}，并回调上游任务号（供失败后重新查询）。 */
    public Outcome generate(Context ctx, IntConsumer progress, BooleanSupplier aborted,
                            long timeoutSeconds, long pollIntervalMillis,
                            java.util.function.Consumer<String> onTaskId) {
        JsonNode provider = ctx.def().provider();
        JsonNode response = provider.path("response");
        JsonNode create = provider.path("create");
        if (!create.isObject() || create.isEmpty()) {
            throw BizException.badRequest("接口插件 " + ctx.def().providerId() + " 没有声明 create 请求");
        }
        Spec spec = buildOperation(ctx, create, "");
        byte[] raw = send(spec);
        Parsed parsed = parse(ctx, response, raw, "");
        String taskId = parsed.taskId();
        notifyTaskId(onTaskId, taskId);
        return pollToDone(ctx, taskId, parsed, progress, aborted, timeoutSeconds, pollIntervalMillis, onTaskId);
    }

    /**
     * 按已保存的上游任务号继续轮询（应用重启/失败后「重新查询」用）：
     * 跳过 create，直接 poll → 成功取 result；超时抛「生成任务超时」。
     */
    public Outcome resume(Context ctx, String taskId, IntConsumer progress, BooleanSupplier aborted,
                          long timeoutSeconds, long pollIntervalMillis) {
        if (taskId == null || taskId.isBlank()) {
            throw BizException.badRequest("这条任务没有保存上游任务号，无法重新查询");
        }
        Parsed start = new Parsed("PENDING", taskId, null, List.of(), null);
        return pollToDone(ctx, taskId, start, progress, aborted, timeoutSeconds, pollIntervalMillis, null);
    }

    private void notifyTaskId(java.util.function.Consumer<String> onTaskId, String taskId) {
        if (onTaskId != null && taskId != null && !taskId.isBlank()) {
            onTaskId.accept(taskId);
        }
    }

    /** create 之后的轮询 + 取结果流程，generate 与 resume 共用。 */
    private Outcome pollToDone(Context ctx, String taskId, Parsed parsed, IntConsumer progress,
                               BooleanSupplier aborted, long timeoutSeconds, long pollIntervalMillis,
                               java.util.function.Consumer<String> onTaskId) {
        JsonNode provider = ctx.def().provider();
        JsonNode response = provider.path("response");
        JsonNode poll = provider.path("poll");
        if (poll.isObject() && !poll.isEmpty()) {
            if (taskId == null || taskId.isBlank()) {
                // 硬性要求：异步接口必须能解析出上游任务号并落库，否则失败后无法「查询结果」。
                throw BizException.badRequest("接口没有解析出上游任务号（taskId），已中断：请在插件 response.taskId 里声明任务号字段");
            }
            long deadline = System.currentTimeMillis() + Math.max(30, timeoutSeconds) * 1000L;
            int attempt = 0;
            while ("PENDING".equals(parsed.status()) && System.currentTimeMillis() < deadline) {
                if (aborted != null && aborted.getAsBoolean()) {
                    throw new JobCanceledException();
                }
                sleep(Math.max(500L, pollIntervalMillis), aborted);
                attempt++;
                if (progress != null) {
                    progress.accept(Math.min(85, 20 + attempt * 5));
                }
                Spec pollSpec = buildOperation(ctx, poll, taskId);
                Parsed step = parse(ctx, response, send(pollSpec), taskId);
                if (!step.taskId().isBlank()) {
                    taskId = step.taskId();
                    notifyTaskId(onTaskId, taskId);
                }
                List<Media> media = step.media().isEmpty() ? parsed.media() : step.media();
                String text = step.text() == null || step.text().isBlank() ? parsed.text() : step.text();
                parsed = new Parsed(step.status(), taskId, text, media, step.message());
            }
            if ("PENDING".equals(parsed.status())) {
                throw BizException.badRequest("生成任务超时，服务商一直没有返回完成状态");
            }
        }
        if ("FAILED".equals(parsed.status())) {
            throw BizException.badRequest("接口插件返回失败：" + friendlyUpstreamError(
                    parsed.message() == null || parsed.message().isBlank() ? "上游未说明原因" : parsed.message()));
        }
        if ("CANCELED".equals(parsed.status())) {
            throw new JobCanceledException();
        }

        List<Media> media = parsed.media();
        JsonNode result = provider.path("result");
        if ("SUCCEEDED".equals(parsed.status()) && media.isEmpty()
                && result.isObject() && !result.isEmpty() && !taskId.isBlank()) {
            byte[] resultBytes = send(buildOperation(ctx, result, taskId));
            Parsed fetched = parse(ctx, response, resultBytes, taskId);
            media = fetched.media().isEmpty()
                    ? List.of(inlineMedia(resultBytes, response.path("resultKind").asText("video")))
                    : fetched.media();
        }
        return new Outcome(parsed.text(), media, parsed.status(), ctx.notes());
    }

    /* ---------------- HTTP 与解析 ---------------- */

    private byte[] send(Spec spec) {
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(spec.url()))
                    .timeout(Duration.ofMinutes(5));
            spec.headers().forEach((key, value) -> {
                if (value != null && !key.isBlank()) {
                    builder.header(key, value);
                }
            });
            HttpRequest.BodyPublisher publisher = HttpRequest.BodyPublishers.noBody();
            String method = spec.method();
            if (spec.body() != null && !"GET".equals(method) && !"HEAD".equals(method)) {
                String bodyText;
                if (spec.contentType().contains("x-www-form-urlencoded")) {
                    bodyText = formEncode(spec.body());
                } else {
                    bodyText = json.writeValueAsString(spec.body());
                }
                builder.setHeader("Content-Type", spec.contentType());
                publisher = HttpRequest.BodyPublishers.ofString(bodyText, StandardCharsets.UTF_8);
            }
            builder.method(method, publisher);
            HttpResponse<byte[]> response = client.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() >= 400) {
                String detail = extractError(response.body());
                throw BizException.badRequest("模型渠道返回错误(" + response.statusCode() + ")：" + detail);
            }
            return response.body() == null ? new byte[0] : response.body();
        } catch (BizException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new JobCanceledException();
        } catch (Exception e) {
            log.warn("插件协议请求失败 url={} err={}", spec.url(), e.getMessage());
            throw BizException.badRequest("无法连接模型渠道：" + rootMessage(e));
        }
    }

    private Parsed parse(Context ctx, JsonNode responseSpec, byte[] raw, String taskId) {
        JsonNode body = null;
        boolean isJson = false;
        if (raw != null && raw.length > 0) {
            try {
                body = json.readTree(raw);
                isJson = body != null && (body.isObject() || body.isArray());
            } catch (Exception ignored) {
                // 语音 / 视频接口直接返回二进制，按内联结果处理。
            }
        }
        String kind = responseSpec.path("resultKind").asText("");
        if (!isJson) {
            return raw == null || raw.length == 0
                    ? new Parsed("PENDING", taskId, null, List.of(), null)
                    : new Parsed("SUCCEEDED", taskId, null,
                    List.of(inlineMedia(raw, kind)), null);
        }
        Map<String, Object> env = new LinkedHashMap<>(ctx.env());
        env.put("response", expr.toJavaObject(body));
        env.put("taskId", taskId == null ? "" : taskId);

        // 先归一出状态，再判断错误字段：异步协议（视频 / 图片）在「回执保存中 / 转存中」时
        // 仍会带 error 对象（例如 BeefTV 的 media_receipt_pending / media_delivery_pending），
        // 但任务状态明确是 in_progress——这种不能当失败，要继续轮询同一个 taskId。
        String rawStatus = "";
        if (responseSpec.has("status")) {
            rawStatus = expr.text(expr.eval(responseSpec.path("status"), env));
        }
        if (rawStatus == null || rawStatus.isBlank()) {
            rawStatus = firstFromPaths(env, strings(responseSpec.path("statusPaths")));
        }
        String status = normalizeStatus(rawStatus, env);
        boolean statusKnown = rawStatus != null && !rawStatus.isBlank();

        for (String path : strings(responseSpec.path("errorPaths"))) {
            Object value = expr.lookup(prefixResponse(path), env);
            if (value != null && !value.toString().isBlank()
                    && !"0".equals(value.toString()) && !"null".equals(value.toString())) {
                if (statusKnown && "PENDING".equals(status)) {
                    // 上游明确还在进行中：继续轮询，不中断（错误说明会在最终 failed 时再报）
                    continue;
                }
                String message = firstFromPaths(env, strings(responseSpec.path("messagePaths")));
                String detail = friendlyUpstreamError(message.isBlank() ? String.valueOf(value) : message);
                throw BizException.badRequest("接口插件返回错误：" + detail);
            }
        }
        String text = responseSpec.has("text")
                ? expr.text(expr.eval(responseSpec.path("text"), env))
                : firstFromPaths(env, strings(responseSpec.path("textPaths")));
        String message = responseSpec.has("message")
                ? expr.text(expr.eval(responseSpec.path("message"), env))
                : firstFromPaths(env, strings(responseSpec.path("messagePaths")));
        String nextTaskId = responseSpec.has("taskId")
                ? expr.text(expr.eval(responseSpec.path("taskId"), env))
                : firstFromPaths(env, strings(responseSpec.path("taskIdPaths")));
        if (nextTaskId.isBlank()) {
            nextTaskId = taskId == null ? "" : taskId;
        }
        List<Media> media = new ArrayList<>();
        for (String key : new String[]{"images", "videos", "audios", "resultPaths", "resultUrlPaths"}) {
            JsonNode node = responseSpec.path(key);
            if (node.isMissingNode() || node.isNull()) {
                continue;
            }
            if (key.endsWith("Paths")) {
                media.addAll(toMedia(firstFromPaths(env, strings(node)), mediaKind(key)));
            } else if (node.isArray() || node.isObject()) {
                media.addAll(toMedia(expr.eval(node, env), mediaKind(key)));
            } else if (node.isTextual()) {
                media.addAll(toMedia(expr.lookup(prefixResponse(node.asText("")), env), mediaKind(key)));
            }
        }
        // 上游可能返回相对路径（如 /hd/tasks/xxx/result）：按渠道 Base URL 补成绝对地址，
        // 否则结果下载时 URI 没有 scheme，任务会失败「URI with undefined scheme」。
        media.replaceAll(item -> new Media(absolutize(item.url(), ctx.baseUrl()),
                item.dataUrl(), item.inlineBytes(), item.mime(), item.ext()));
        if ("PENDING".equals(status) && (!media.isEmpty() || !text.isBlank())) {
            status = "SUCCEEDED";
        }
        return new Parsed(status, nextTaskId, text, media, message);
    }

    /** 把上游返回的相对结果地址补成绝对地址（渠道 Base URL 的 scheme + host）。 */
    static String absolutize(String url, String baseUrl) {
        if (url == null || url.isBlank()) {
            return url;
        }
        String value = url.trim();
        String lower = value.toLowerCase(Locale.ROOT);
        if (lower.startsWith("http://") || lower.startsWith("https://")
                || lower.startsWith("data:") || lower.startsWith("asset:")) {
            return value;
        }
        if (baseUrl == null || baseUrl.isBlank()) {
            return value;
        }
        try {
            URI base = URI.create(baseUrl.trim());
            if (base.getScheme() == null || base.getHost() == null) {
                return value;
            }
            if (value.startsWith("//")) {
                return base.getScheme() + ":" + value;
            }
            if (value.startsWith("/")) {
                return base.getScheme() + "://" + base.getRawAuthority() + value;
            }
        } catch (Exception ignored) {
            // 解析不了就保持原样
        }
        return value;
    }

    /**
     * 上游错误补一句可操作的中文提示。
     *
     * 只做"翻译"，不改判定：原文照旧保留，方便对照服务商文档排查。
     */
    private String friendlyUpstreamError(String message) {
        String lower = message == null ? "" : message.toLowerCase(Locale.ROOT);
        if (lower.contains("being saved") || lower.contains("same task reference")) {
            return message + "（上游提示同一任务的结果仍在保存，等片刻后重新生成即可，不必重复点）";
        }
        if (lower.contains("rate limit") || lower.contains("too many requests")) {
            return message + "（请求过于频繁，稍后再试）";
        }
        if (lower.contains("insufficient") || lower.contains("quota") || lower.contains("balance")) {
            return message + "（上游余额或额度不足）";
        }
        return message;
    }

    private String normalizeStatus(Object raw, Map<String, Object> env) {
        String value = raw == null ? "" : String.valueOf(raw).trim().toLowerCase(Locale.ROOT);
        if (value.isBlank()) {
            return "PENDING";
        }
        if (List.of("succeeded", "success", "completed", "complete", "done", "finish", "finished", "succeed")
                .contains(value)) {
            return "SUCCEEDED";
        }
        if (List.of("failed", "fail", "failure", "error", "expired").contains(value)) {
            return "FAILED";
        }
        if (List.of("cancelled", "canceled", "aborted").contains(value)) {
            return "CANCELED";
        }
        return "PENDING";
    }

    private List<Media> toMedia(Object value, String kind) {
        List<Media> out = new ArrayList<>();
        if (value == null || value == PluginExpression.OMIT) {
            return out;
        }
        if (value instanceof Collection<?> items) {
            for (Object item : items) {
                out.addAll(toMedia(item, kind));
            }
            return out;
        }
        if (value instanceof Map<?, ?> map) {
            Object url = map.containsKey("url") ? map.get("url") : map.get("value");
            Object dataUrl = map.get("dataUrl");
            Object b64 = map.get("b64_json");
            if (url != null && !String.valueOf(url).isBlank()) {
                out.add(remoteMedia(String.valueOf(url), kind));
            } else if (dataUrl != null && !String.valueOf(dataUrl).isBlank()) {
                out.add(dataUrlMedia(String.valueOf(dataUrl), kind));
            } else if (b64 != null && !String.valueOf(b64).isBlank()) {
                out.add(dataUrlMedia("data:" + defaultMime(kind) + ";base64," + b64, kind));
            }
            return out;
        }
        String text = String.valueOf(value).trim();
        if (text.startsWith("data:")) {
            out.add(dataUrlMedia(text, kind));
        } else if (text.startsWith("http://") || text.startsWith("https://") || text.startsWith("/")) {
            out.add(remoteMedia(text, kind));
        } else if (text.length() > 128 && text.matches("[A-Za-z0-9+/=\\r\\n]+")) {
            out.add(dataUrlMedia("data:" + defaultMime(kind) + ";base64," + text, kind));
        }
        return out;
    }

    private Media remoteMedia(String url, String kind) {
        return new Media(url, null, null, defaultMime(kind), defaultExt(kind));
    }

    private Media dataUrlMedia(String dataUrl, String kind) {
        int comma = dataUrl.indexOf(',');
        String payload = comma >= 0 ? dataUrl.substring(comma + 1) : "";
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(payload.replaceAll("\\s", ""));
        } catch (Exception e) {
            bytes = new byte[0];
        }
        String mime = dataUrl.startsWith("data:") && dataUrl.indexOf(';') > 5
                ? dataUrl.substring(5, dataUrl.indexOf(';')) : defaultMime(kind);
        return new Media(null, dataUrl, bytes, mime, extFromMime(mime, kind));
    }

    private Media inlineMedia(byte[] bytes, String kind) {
        String normalized = kind == null || kind.isBlank() ? "video" : kind.toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "audio" -> new Media(null, null, bytes, "audio/mpeg", "mp3");
            case "image" -> new Media(null, null, bytes, "image/png", "png");
            default -> new Media(null, null, bytes, "video/mp4", "mp4");
        };
    }

    private String mediaKind(String key) {
        if (key.startsWith("image")) {
            return "image";
        }
        if (key.startsWith("audio")) {
            return "audio";
        }
        if (key.startsWith("video")) {
            return "video";
        }
        return "video";
    }

    private String defaultMime(String kind) {
        return switch (kind) {
            case "image" -> "image/png";
            case "audio" -> "audio/mpeg";
            default -> "video/mp4";
        };
    }

    private String defaultExt(String kind) {
        return switch (kind) {
            case "image" -> "png";
            case "audio" -> "mp3";
            default -> "mp4";
        };
    }

    private String extFromMime(String mime, String kind) {
        if (mime.contains("png")) return "png";
        if (mime.contains("jpeg") || mime.contains("jpg")) return "jpg";
        if (mime.contains("webp")) return "webp";
        if (mime.contains("wav")) return "wav";
        if (mime.contains("mpeg") || mime.contains("mp3")) return "mp3";
        if (mime.contains("webm")) return "webm";
        return defaultExt(kind);
    }

    /* ---------------- 参数归一（按模型目录的 param_schema） ---------------- */

    private static final Pattern PIXEL_SIZE = Pattern.compile("^(\\d{2,5})\\s*[x*×]\\s*(\\d{2,5})$");
    private static final Pattern RATIO_SIZE = Pattern.compile("^\\d+(?:\\.\\d+)?\\s*:\\s*\\d+(?:\\.\\d+)?$");
    private static final Pattern RESOLUTION_TOKEN = Pattern.compile("^\\d+\\s*[kKpP]$");

    private String firstNonBlank(String first, String second) {
        return first != null && !first.isBlank() ? first : (second == null ? "" : second);
    }

    private boolean looksLikePixels(String value) {
        return value != null && PIXEL_SIZE.matcher(value.trim()).matches();
    }

    private boolean looksLikeRatio(String value) {
        String text = value == null ? "" : value.trim();
        return RATIO_SIZE.matcher(text).matches()
                || "auto".equalsIgnoreCase(text) || "adaptive".equalsIgnoreCase(text);
    }

    private boolean looksLikeResolution(String value) {
        String text = value == null ? "" : value.trim();
        return RESOLUTION_TOKEN.matcher(text).matches()
                || "4k".equalsIgnoreCase(text) || "2k".equalsIgnoreCase(text)
                || "768p".equalsIgnoreCase(text) || "标准".equals(text) || "高清".equals(text);
    }

    private String normalizeRatio(String raw) {
        String text = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        String[] parts = text.split(":");
        if (parts.length != 2) {
            return text;
        }
        try {
            double w = Double.parseDouble(parts[0].trim());
            double h = Double.parseDouble(parts[1].trim());
            if (w <= 0 || h <= 0) {
                return text;
            }
            return trimNumber(w) + ":" + trimNumber(h);
        } catch (NumberFormatException e) {
            return text;
        }
    }

    private String trimNumber(double value) {
        return value == Math.rint(value) ? String.valueOf((long) value) : String.valueOf(value);
    }

    /** 前端把画幅选项存成像素档位，这里换回比例；换成别的比例时按长宽比就近取常用值。 */
    private String ratioFromPixels(String pixelSize) {
        if (!looksLikePixels(pixelSize)) {
            return "";
        }
        String[] parts = pixelSize.trim().toLowerCase(Locale.ROOT).split("[x*×]");
        double width = Double.parseDouble(parts[0].trim());
        double height = Double.parseDouble(parts[1].trim());
        if (width <= 0 || height <= 0) {
            return "";
        }
        double target = width / height;
        String[] candidates = {"1:1", "2:3", "3:2", "3:4", "4:3", "4:5", "5:4", "9:16", "16:9", "21:9", "1:4", "4:1", "8:1"};
        String best = "";
        double bestDelta = Double.MAX_VALUE;
        for (String candidate : candidates) {
            String[] pair = candidate.split(":");
            double value = Double.parseDouble(pair[0]) / Double.parseDouble(pair[1]);
            double delta = Math.abs(Math.log(target / value));
            if (delta < bestDelta) {
                bestDelta = delta;
                best = candidate;
            }
        }
        return best;
    }

    private String pixelsForRatio(String ratio, String capability) {
        if (!looksLikeRatio(ratio) || !ratio.contains(":")) {
            return "";
        }
        boolean video = "VIDEO".equalsIgnoreCase(capability);
        return switch (ratio.trim()) {
            case "1:1" -> video ? "1024x1024" : "1024x1024";
            case "16:9" -> video ? "1280x720" : "1792x1024";
            case "9:16" -> video ? "720x1280" : "1024x1792";
            case "4:3" -> video ? "1280x960" : "1024x768";
            case "3:4" -> video ? "960x1280" : "768x1024";
            case "3:2" -> video ? "1280x854" : "1536x1024";
            case "2:3" -> video ? "854x1280" : "1024x1536";
            case "21:9" -> video ? "1680x720" : "1792x768";
            case "4:5" -> "1024x1280";
            case "5:4" -> "1280x1024";
            default -> "";
        };
    }

    private String resolvePixelSize(Map<String, Object> params, String capability) {
        String raw = firstText(params, "size", "pixelSize");
        if (looksLikePixels(raw)) {
            return raw.trim().toLowerCase(Locale.ROOT)
                    .replace('*', 'x').replace('×', 'x').replaceAll("\\s", "");
        }
        String ratio = looksLikeRatio(raw) ? raw : firstText(params, "ratio", "aspectRatio");
        return pixelsForRatio(ratio, capability);
    }

    private String resolveRatio(Map<String, Object> params, String pixelSize, Map<String, Object> schema) {
        String raw = firstText(params, "ratio", "aspectRatio");
        String ratio = looksLikeRatio(raw) && raw.contains(":") ? normalizeRatio(raw) : "";
        if (ratio.isBlank()) {
            ratio = ratioFromPixels(pixelSize);
        }
        List<String> enums = enumOf(schema, ratioParamName(schema));
        if (!enums.isEmpty() && !ratio.isBlank()) {
            String hit = matchEnum(ratio, enums);
            if (!hit.isBlank()) {
                return hit;
            }
            String snapped = nearestRatio(ratio, enums);
            if (!snapped.isBlank()) {
                return snapped;
            }
        }
        if (ratio.isBlank()) {
            return defaultOf(schema, ratioParamName(schema));
        }
        return ratio;
    }

    private String nearestRatio(String ratio, List<String> options) {
        if (!ratio.contains(":")) {
            return "";
        }
        String[] parts = ratio.split(":");
        double target;
        try {
            target = Double.parseDouble(parts[0]) / Double.parseDouble(parts[1]);
        } catch (Exception e) {
            return "";
        }
        String best = "";
        double bestDelta = Double.MAX_VALUE;
        for (String option : options) {
            if (!option.contains(":")) {
                continue;
            }
            String[] pair = option.split(":");
            try {
                double value = Double.parseDouble(pair[0]) / Double.parseDouble(pair[1]);
                double delta = Math.abs(Math.log(target / value));
                if (delta < bestDelta) {
                    bestDelta = delta;
                    best = option;
                }
            } catch (Exception ignored) {
                // 非比例枚举直接跳过
            }
        }
        return best;
    }

    private String resolveResolution(Map<String, Object> params, Map<String, Object> schema) {
        String name = resolutionParamName(schema);
        String raw = firstText(params, "resolution");
        if (raw.isBlank()) {
            String quality = firstText(params, "quality");
            if (looksLikeResolution(quality)) {
                raw = quality;
            }
        }
        if (raw.isBlank()) {
            raw = defaultOf(schema, name);
        }
        List<String> enums = enumOf(schema, name);
        if (!enums.isEmpty() && !raw.isBlank()) {
            String hit = matchEnum(raw, enums);
            if (!hit.isBlank()) {
                return hit;
            }
            // 枚举对不上就别把非法值发给上游：退回模型默认档位。
            return defaultOf(schema, name);
        }
        return raw;
    }

    private String resolveQualityLevel(String raw, Map<String, Object> schema) {
        List<String> enums = enumOf(schema, "quality");
        if (enums.isEmpty() || isResolutionEnum(enums) || raw == null || raw.isBlank()) {
            return "";
        }
        String hit = matchEnum(raw, enums);
        if (!hit.isBlank()) {
            return hit;
        }
        // 界面上的 1K/2K/4K 是清晰度档位，OpenAI 系 quality 用 low/medium/high 表达
        if (looksLikeResolution(raw)) {
            String key = raw.trim().toLowerCase(Locale.ROOT);
            String mapped = switch (key) {
                case "1k" -> "low";
                case "2k" -> "medium";
                case "4k" -> "high";
                default -> "";
            };
            if (!mapped.isBlank()) {
                String mappedHit = matchEnum(mapped, enums);
                if (!mappedHit.isBlank()) {
                    return mappedHit;
                }
            }
        }
        return "";
    }

    /**
     * 生成模式只由画布面板的「参考模式」决定，不看参考图数量：
     * 数量不够或超限是素材与模式的匹配问题，交给模型/上游校验，不能在这里偷偷改模式。
     */
    private String modeForReferenceMode(String referenceMode, int referenceCount) {
        // 没有参考素材时参考模式没有对象，一律文生；
        // 有素材则按面板选择（选项来自该模型自己的 mode 枚举）提交。
        if (referenceCount <= 0) {
            return "text-to-video";
        }
        String key = referenceMode == null ? "" : referenceMode.trim();
        return switch (key) {
            case "first", "first-frame" -> "first-frame";
            case "firstLast", "first-last" -> "first-last";
            case "subject", "all", "reference" -> "reference";
            case "text-to-video" -> "text-to-video";
            default -> "reference";
        };
    }

    private String resolveMode(Map<String, Object> params, String capability, int referenceCount,
                               Map<String, Object> schema) {
        List<String> enums = enumOf(schema, "mode");
        boolean video = "VIDEO".equalsIgnoreCase(capability);
        String referenceMode = firstText(params, "referenceMode");
        String candidate = firstText(params, "mode");
        if (candidate.isBlank() && video) {
            candidate = modeForReferenceMode(referenceMode, referenceCount);
        }
        // 老数据没有参考模式：只在这种情况下按素材数量兜底
        if (candidate.isBlank()) {
            if (video) {
                candidate = referenceCount == 0 ? "text-to-video"
                        : referenceCount == 1 ? "first-frame"
                        : referenceCount == 2 ? "first-last" : "reference";
            } else if ("IMAGE".equalsIgnoreCase(capability)) {
                candidate = referenceCount == 0 ? "text-to-image"
                        : referenceCount == 1 ? "image-edit" : "multi-reference";
            }
        }
        if (enums.isEmpty() || candidate.isBlank()) {
            return candidate;
        }
        String hit = matchEnum(candidate, enums);
        if (!hit.isBlank()) {
            return hit;
        }
        // 模型没有所选模式时按语义就近回退；仍然不看参考图数量。
        String[] fallbacks;
        if (video) {
            if ("first".equals(referenceMode)) {
                fallbacks = new String[]{"first-frame", "image-to-video", "reference", "first-last", "text-to-video"};
            } else if ("firstLast".equals(referenceMode)) {
                fallbacks = new String[]{"first-last", "reference", "first-frame", "text-to-video"};
            } else if ("all".equals(referenceMode) || "subject".equals(referenceMode)) {
                fallbacks = new String[]{"reference", "first-last", "first-frame", "text-to-video"};
            } else if (referenceCount == 1) {
                fallbacks = new String[]{"first-frame", "image-to-video", "reference", "first-last", "text-to-video"};
            } else if (referenceCount <= 0) {
                fallbacks = new String[]{"text-to-video", "reference", "first-frame", "first-last"};
            } else {
                fallbacks = new String[]{"reference", "first-last", "first-frame", "text-to-video"};
            }
        } else if (referenceCount <= 0) {
            fallbacks = new String[]{"text-to-image", "image-edit", "multi-reference"};
        } else if (referenceCount == 1) {
            fallbacks = new String[]{"image-edit", "text-to-image", "multi-reference"};
        } else {
            fallbacks = new String[]{"multi-reference", "image-edit", "text-to-image"};
        }
        for (String fallback : fallbacks) {
            String matched = matchEnum(fallback, enums);
            if (!matched.isBlank()) {
                return matched;
            }
        }
        return "";
    }

    private Map<String, Object> buildModelParams(Map<String, Object> schema,
                                                 List<Map<String, Object>> references,
                                                 String ratio, String pixelSize, String resolution,
                                                 String qualityLevel, String mode,
                                                 Map<String, Object> params) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (schema.isEmpty()) {
            // 没有目录信息时退回通用写法：比例 / 分辨率 / 数量 / 参考图 URL
            if (!ratio.isBlank()) {
                out.put("aspect_ratio", ratio);
            }
            if (!resolution.isBlank()) {
                out.put("resolution", resolution);
            }
            out.put("count", intValue(params.get("count"), 1));
            if (!references.isEmpty()) {
                out.put("images", imageValues(references));
            }
            return out;
        }
        String ratioParam = ratioParamName(schema);
        String resolutionParam = resolutionParamName(schema);
        if (ratioParam != null && !ratio.isBlank()) {
            out.put(ratioParam, ratio);
        }
        if (resolutionParam != null && !resolutionParam.equals(ratioParam) && !resolution.isBlank()) {
            out.put(resolutionParam, resolution);
        }
        if (schema.containsKey("quality") && !qualityLevel.isBlank()) {
            out.put("quality", qualityLevel);
        }
        if (schema.containsKey("count")) {
            out.put("count", intValue(params.get("count"), 1));
        }
        String duration = firstText(params, "duration");
        if (schema.containsKey("duration") && !duration.isBlank()) {
            out.put("duration", normalizeEnumValue(duration, enumOf(schema, "duration")));
        }
        if (schema.containsKey("mode") && !mode.isBlank()) {
            out.put("mode", mode);
        }
        if (schema.containsKey("images") && !references.isEmpty()) {
            out.put("images", imageValues(references));
        }
        String negative = firstText(params, "negativePrompt");
        if (!negative.isBlank()) {
            if (schema.containsKey("negative_prompt")) {
                out.put("negative_prompt", negative);
            } else if (schema.containsKey("negativePrompt")) {
                out.put("negativePrompt", negative);
            }
        }
        return out;
    }

    /**
     * 参考素材属于图片、视频还是音频。
     * 优先看 mime（本地素材由 MediaReferenceResolver 补齐），其次按地址扩展名兜底，
     * 两个都没有按图片处理——历史数据里的参考都是图片。
     */
    private String mediaKind(Map<String, Object> media) {
        // 前端给的节点类型最准（IMAGE/VIDEO/AUDIO），其次才是 mime 与扩展名。
        String declared = text(media.get("type")).toLowerCase(Locale.ROOT);
        if ("video".equals(declared) || "audio".equals(declared) || "image".equals(declared)) {
            return declared;
        }
        String mime = text(media.get("mimeType")).toLowerCase(Locale.ROOT);
        if (mime.startsWith("video/")) {
            return "video";
        }
        if (mime.startsWith("audio/")) {
            return "audio";
        }
        String raw = firstNonBlank(text(media.get("url")), text(media.get("value")));
        String lower = raw.toLowerCase(Locale.ROOT);
        int cut = lower.length();
        int query = lower.indexOf('?');
        if (query >= 0) {
            cut = Math.min(cut, query);
        }
        int hash = lower.indexOf('#');
        if (hash >= 0) {
            cut = Math.min(cut, hash);
        }
        String path = lower.substring(0, cut);
        for (String ext : VIDEO_SUFFIXES) {
            if (path.endsWith(ext)) {
                return "video";
            }
        }
        for (String ext : AUDIO_SUFFIXES) {
            if (path.endsWith(ext)) {
                return "audio";
            }
        }
        return "image";
    }

    private List<String> imageValues(List<Map<String, Object>> references) {
        List<String> out = new ArrayList<>();
        for (Map<String, Object> media : references) {
            // 本地文件已在执行前换成公网 URL 或 data URL，这里只取能直接给上游的字符串。
            String value = firstNonBlank(text(media.get("url")), text(media.get("dataUrl")));
            if (value.isBlank()) {
                value = text(media.get("value"));
            }
            if (!value.isBlank()) {
                out.add(value);
            }
        }
        return out;
    }

    private Object normalizeEnumValue(String raw, List<String> enums) {
        String hit = matchEnum(raw, enums);
        String value = hit.isBlank() ? raw : hit;
        if (!enums.isEmpty() && enums.stream().allMatch(item -> item.matches("-?\\d+"))) {
            try {
                return Integer.parseInt(value.trim());
            } catch (NumberFormatException ignored) {
                return value;
            }
        }
        return value;
    }

    private String ratioParamName(Map<String, Object> schema) {
        if (schema.containsKey("aspect_ratio")) {
            return "aspect_ratio";
        }
        for (String name : new String[]{"size", "image_size", "aspect"}) {
            if (isRatioEnum(enumOf(schema, name))) {
                return name;
            }
        }
        return null;
    }

    private String resolutionParamName(Map<String, Object> schema) {
        if (schema.containsKey("resolution") && !isRatioEnum(enumOf(schema, "resolution"))) {
            return "resolution";
        }
        if (schema.containsKey("size") && isResolutionEnum(enumOf(schema, "size"))) {
            return "size";
        }
        return schema.containsKey("resolution") ? "resolution" : null;
    }

    private boolean isRatioEnum(List<String> enums) {
        return enums.stream().anyMatch(item -> item.contains(":"));
    }

    private boolean isResolutionEnum(List<String> enums) {
        return enums.stream().anyMatch(item -> RESOLUTION_TOKEN.matcher(item.trim()).matches()
                || "4k".equalsIgnoreCase(item.trim()));
    }

    @SuppressWarnings("unchecked")
    private List<String> enumOf(Map<String, Object> schema, String name) {
        if (name == null || schema == null) {
            return List.of();
        }
        Object spec = schema.get(name);
        if (!(spec instanceof Map<?, ?> map)) {
            return List.of();
        }
        Object enums = map.get("enum");
        if (enums instanceof Collection<?> items) {
            List<String> out = new ArrayList<>();
            for (Object item : items) {
                if (item != null && !String.valueOf(item).isBlank()) {
                    out.add(String.valueOf(item));
                }
            }
            return out;
        }
        return List.of();
    }

    private String defaultOf(Map<String, Object> schema, String name) {
        if (name == null || schema == null) {
            return "";
        }
        Object spec = schema.get(name);
        if (!(spec instanceof Map<?, ?> map)) {
            return "";
        }
        Object value = map.get("default");
        return value == null ? "" : String.valueOf(value);
    }

    private String matchEnum(String raw, List<String> enums) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String target = raw.trim();
        for (String option : enums) {
            if (option.equalsIgnoreCase(target)) {
                return option;
            }
        }
        return "";
    }

    /* ---------------- 小工具 ---------------- */

    private void applyAuth(Context ctx, Map<String, String> headers, Map<String, String> query,
                           List<String> notes) {
        JsonNode auth = ctx.def().provider().path("auth");
        String type = auth.path("type").asText("bearer").toLowerCase(Locale.ROOT);
        String key = "secretKey".equals(auth.path("field").asText("apiKey")) ? ctx.secretKey() : ctx.apiKey();
        String prefix = auth.path("prefix").asText("");
        if ("none".equals(type)) {
            return;
        }
        if (key == null || key.isBlank()) {
            return;
        }
        switch (type) {
            case "bearer" -> headers.put(auth.path("header").asText("Authorization"),
                    (prefix.isBlank() ? "Bearer " : prefix + " ") + key);
            case "header", "api-key" -> headers.put(auth.path("header").asText("X-Api-Key"), prefix + key);
            case "query" -> query.put(auth.path("query").asText("key"), key);
            case "basic" -> headers.put("Authorization", "Basic " + Base64.getEncoder().encodeToString(
                    (auth.path("username").asText("") + ":" + key).getBytes(StandardCharsets.UTF_8)));
            case "anthropic" -> {
                headers.put("x-api-key", key);
                headers.put("anthropic-version", "2023-06-01");
            }
            case "google-api-key" -> headers.put("x-goog-api-key", key);
            case "aws-sigv4", "tc3", "volcengine-v4", "jwt-hs256" -> {
                headers.put("Authorization", "Bearer " + key);
                notes.add("该接口声明 " + type + " 签名鉴权，当前版本以 Bearer 发送；需要完整签名请配置网关。");
            }
            default -> headers.put("Authorization", "Bearer " + key);
        }
    }

    private String interpolate(String path, Map<String, Object> env) {
        Matcher matcher = TOKEN.matcher(path);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            String token = matcher.group(1).trim();
            Object value = expr.lookup(token, env);
            matcher.appendReplacement(out, Matcher.quoteReplacement(value == null ? "" : expr.text(value)));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    private String appendQuery(String url, Map<String, String> query) {
        if (query.isEmpty()) {
            return url;
        }
        StringBuilder builder = new StringBuilder(url);
        for (Map.Entry<String, String> entry : query.entrySet()) {
            builder.append(url.contains("?") ? '&' : '?')
                    .append(encode(entry.getKey())).append('=').append(encode(entry.getValue()));
        }
        return builder.toString();
    }

    private String formEncode(Object body) {
        if (!(body instanceof Map<?, ?> map)) {
            return "";
        }
        StringBuilder builder = new StringBuilder();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (!builder.isEmpty()) {
                builder.append('&');
            }
            builder.append(encode(String.valueOf(entry.getKey()))).append('=')
                    .append(encode(expr.text(entry.getValue())));
        }
        return builder.toString();
    }

    private String encode(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private String prefixResponse(String path) {
        if (path == null || path.isBlank()) {
            return "";
        }
        return path.startsWith("response.") || path.startsWith("request.") || path.startsWith("vars.")
                || path.equals("taskId") ? path : "response." + path;
    }

    private String firstFromPaths(Map<String, Object> env, List<String> paths) {
        for (String path : paths) {
            Object value = expr.lookup(prefixResponse(path), env);
            if (value != null && !String.valueOf(value).isBlank()) {
                return String.valueOf(value);
            }
        }
        return "";
    }

    private List<String> strings(JsonNode node) {
        List<String> out = new ArrayList<>();
        if (node != null && node.isArray()) {
            for (JsonNode child : node) {
                out.add(child.asText(""));
            }
        }
        return out;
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

    private int intValue(Object value, int fallback) {
        if (value instanceof Number n) {
            return n.intValue();
        }
        try {
            return value == null ? fallback : Integer.parseInt(String.valueOf(value).trim());
        } catch (Exception e) {
            return fallback;
        }
    }

    private String text(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private Object field(Object map, String key) {
        return map instanceof Map<?, ?> m ? m.get(key) : null;
    }

    private String extractError(byte[] raw) {
        if (raw == null || raw.length == 0) {
            return "无错误详情";
        }
        String body = new String(raw, StandardCharsets.UTF_8);
        try {
            JsonNode node = json.readTree(body);
            for (String path : new String[]{"/error/message", "/message", "/error", "/msg", "/error_message"}) {
                JsonNode value = node.at(path);
                if (value.isTextual() && !value.asText().isBlank()) {
                    return value.asText();
                }
            }
        } catch (Exception ignored) {
            // 非 JSON 错误体直接用原文
        }
        return body.length() > 300 ? body.substring(0, 300) : body;
    }

    private String rootMessage(Throwable e) {
        Throwable current = e;
        while (current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        return current.getMessage() == null ? e.toString() : current.getMessage();
    }

    /**
     * 可中断的等待：把整段轮询间隔切成 250ms 小片，每片先看一次取消标记。
     * 否则用户点取消要等完整个 poll 间隔（常见 5–10 秒）才停，看起来像「取消失败」。
     */
    private void sleep(long millis, BooleanSupplier aborted) {
        long end = System.currentTimeMillis() + Math.max(200L, millis);
        long remaining = end - System.currentTimeMillis();
        while (remaining > 0) {
            if (aborted != null && aborted.getAsBoolean()) {
                throw new JobCanceledException();
            }
            try {
                Thread.sleep(Math.min(250L, remaining));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new JobCanceledException();
            }
            remaining = end - System.currentTimeMillis();
        }
        if (aborted != null && aborted.getAsBoolean()) {
            throw new JobCanceledException();
        }
    }
}
