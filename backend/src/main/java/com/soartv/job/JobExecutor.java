package com.soartv.job;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.soartv.asset.AssetService;
import com.soartv.asset.FileStorageService;
import com.soartv.asset.entity.Asset;
import com.soartv.common.BizException;
import com.soartv.common.CryptoService;
import com.soartv.common.ErrorCode;
import com.soartv.config.AppProperties;
import com.soartv.job.entity.GenerationJob;
import com.soartv.job.mapper.GenerationJobMapper;
import com.soartv.job.provider.AudioProvider;
import com.soartv.job.provider.JobCanceledException;
import com.soartv.job.provider.MediaResult;
import com.soartv.job.provider.ProviderHttp;
import com.soartv.job.provider.ProviderRequest;
import com.soartv.job.provider.VideoProvider;
import com.soartv.model.entity.ModelChannel;
import com.soartv.model.mapper.ModelChannelMapper;
import com.soartv.plugin.PluginDtos.ProviderDef;
import com.soartv.plugin.PluginProtocolResolver;
import com.soartv.plugin.MediaReferenceResolver;
import com.soartv.plugin.PluginParamGuard;
import com.soartv.plugin.PluginRuntime;
import com.soartv.plugin.PluginService;
import com.soartv.project.NodeStateService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 异步执行生成任务：文本与图片走 OpenAI 兼容协议内联实现，
 * 视频与音频按渠道协议分发给 job.provider 下的具体实现（OpenAI / 火山方舟 / 可灵 / TTS）。
 */
@Component
public class JobExecutor {

    private static final Logger log = LoggerFactory.getLogger(JobExecutor.class);

    private final GenerationJobMapper jobMapper;
    private final ModelChannelMapper channelMapper;
    private final CryptoService cryptoService;
    private final FileStorageService storageService;
    private final AssetService assetService;
    private final NodeStateService nodeStateService;
    private final ProviderHttp providerHttp;
    private final ObjectMapper objectMapper;
    private final AppProperties.Job jobProps;
    private final Map<String, VideoProvider> videoProviders;
    private final Map<String, AudioProvider> audioProviders;
    private final PluginProtocolResolver pluginResolver;
    private final PluginService pluginService;
    private final PluginRuntime pluginRuntime;
    private final MediaReferenceResolver referenceResolver;
    private final PluginParamGuard paramGuard;

    public JobExecutor(GenerationJobMapper jobMapper, ModelChannelMapper channelMapper, CryptoService cryptoService,
                       FileStorageService storageService, AssetService assetService, NodeStateService nodeStateService,
                       ProviderHttp providerHttp, ObjectMapper objectMapper,
                       AppProperties appProperties, List<VideoProvider> videoProviders,
                       List<AudioProvider> audioProviders, PluginProtocolResolver pluginResolver,
                       PluginService pluginService, PluginRuntime pluginRuntime,
                       MediaReferenceResolver referenceResolver, PluginParamGuard paramGuard) {
        this.jobMapper = jobMapper;
        this.channelMapper = channelMapper;
        this.cryptoService = cryptoService;
        this.storageService = storageService;
        this.assetService = assetService;
        this.nodeStateService = nodeStateService;
        this.providerHttp = providerHttp;
        this.objectMapper = objectMapper;
        this.jobProps = appProperties.getJob();
        this.videoProviders = videoProviders.stream()
                .collect(Collectors.toMap(VideoProvider::protocol, Function.identity()));
        this.audioProviders = audioProviders.stream()
                .collect(Collectors.toMap(AudioProvider::protocol, Function.identity()));
        this.pluginResolver = pluginResolver;
        this.pluginService = pluginService;
        this.pluginRuntime = pluginRuntime;
        this.referenceResolver = referenceResolver;
        this.paramGuard = paramGuard;
    }

    @Async("generationExecutor")
    public void runAsync(Long jobId) {
        GenerationJob job = jobMapper.selectById(jobId);
        if (job == null || "CANCELED".equals(job.getStatus())) {
            return;
        }
        job.setStatus("RUNNING");
        job.setProgress(5);
        job.setStartedAt(LocalDateTime.now());
        jobMapper.updateById(job);

        try {
            ModelChannel channel = channelMapper.selectById(job.getChannelId());
            if (channel == null) {
                throw BizException.badRequest("模型渠道不存在");
            }
            String apiKey = cryptoService.decrypt(channel.getApiKeyCipher());
            Map<String, Object> params = readParams(job.getParams());

            // 选了具体接口插件时按清单执行；没选就走原来的内置 Provider，老配置不受影响。
            String pluginProtocol = pluginResolver.resolve(job.getUserId(), channel, job.getModelKey());
            ProviderDef def = null;
            if (pluginProtocol != null) {
                def = pluginService.providerFor(job.getUserId(), pluginProtocol);
                if (def == null) {
                    throw BizException.badRequest("接口类型未安装或已停用：" + pluginProtocol
                            + "，请到插件中心启用对应接口插件");
                }
            }

            // 提交流程第二步：先拿插件清单核对待发字段，再提交模型。
            // 历史节点存过 duration=30、resolution=2k 这类值，直接透传只会换来上游一句 400。
            params = verifiedParams(job, def, channel.getBaseUrl(), params);
            // 云存储取不到参考素材就不许提交：模型只会拿到坏链接/空引用，生成必坏。
            ensureReferencesReachable(params);

            if (def != null) {
                try {
                    runByPlugin(job, channel, apiKey, params, def);
                } catch (BizException e) {
                    // 渠道商明确说「这个模型不走这条接口」时，回退内置 Provider 再试一次。
                    // 典型：BeefTV 的 minimax-h3 要求 POST /v1/videos，而插件走的是别的路径。
                    if (!endpointMismatch(e.getMessage())) {
                        throw e;
                    }
                    log.info("接口插件与渠道不匹配，回退内置 Provider jobId={} err={}", jobId, e.getMessage());
                    runBuiltin(job, channel, apiKey, params);
                }
            } else {
                runBuiltin(job, channel, apiKey, params);
            }

            // 生成跑完但用户中途点了取消：结果直接丢弃，不回写节点也不改状态。
            // 没有这一步的话，取消后正在收尾的任务仍会把产物落回画布，看起来像「取消没生效」。
            if (isCanceled(jobId)) {
                log.info("任务已被取消，丢弃本次生成结果 jobId={}", jobId);
                return;
            }
            job.setStatus("SUCCEEDED");
            job.setProgress(100);
            job.setFinishedAt(LocalDateTime.now());
            jobMapper.updateById(job);
            syncNode(job);
        } catch (JobCanceledException e) {
            log.info("任务已被取消，停止执行 jobId={}", jobId);
        } catch (BizException e) {
            fail(job, e.getMessage());
        } catch (Exception e) {
            log.error("生成任务失败 jobId={}", jobId, e);
            fail(job, "生成失败：" + rootMessage(e));
        }
    }

    /** 按插件清单执行：表达式引擎拼请求 → 同步/轮询 → 结果落盘并回写任务。 */
    private void runByPlugin(GenerationJob job, ModelChannel channel, String apiKey,
                             Map<String, Object> params, ProviderDef def) {
        Map<String, Object> requestParams = new LinkedHashMap<>(params);
        // 画布里的关联资产是本站相对地址，先换成渠道能读的公网 URL（或 data URL）再拼请求体。
        requestParams.put("references", referenceResolver.resolve(
                def, channel.getBaseUrl(), apiKey, requestParams.get("references"), job.getUserId()));
        requestParams.put("pluginConfig", pluginService.configFor(job.getUserId(), def.pluginId()));
        Map<String, Object> request = pluginRuntime.buildRequest(job.getModelKey(), job.getPrompt(),
                job.getCapability(), requestParams, def);
        PluginRuntime.Context context = pluginRuntime.context(def, channel.getBaseUrl(), apiKey, "", request);
        PluginRuntime.Outcome outcome = pluginRuntime.generate(context,
                percent -> updateProgress(job, percent),
                () -> isCanceled(job.getId()),
                jobProps.getVideoTimeoutSeconds(),
                jobProps.getPollIntervalMillis(),
                taskId -> {
                    // 插件任务的异步任务号落库：失败/重启后可以按它重新查询
                    job.setRemoteTaskId(taskId);
                    jobMapper.updateById(job);
                    log.info("已记录插件上游任务号 jobId={} taskId={}", job.getId(), taskId);
                });

        savePluginOutcome(job, outcome);
    }

    /** 插件生成结果落盘并回写任务（文本 / 媒体两种）。 */
    private void savePluginOutcome(GenerationJob job, PluginRuntime.Outcome outcome) {
        if ("TEXT".equals(job.getCapability())) {
            if (outcome.text() == null || outcome.text().isBlank()) {
                throw BizException.badRequest("接口插件没有返回文本内容");
            }
            job.setResultText(outcome.text());
            job.setProgress(90);
            jobMapper.updateById(job);
            return;
        }
        PluginRuntime.Media media = outcome.media().isEmpty() ? null : outcome.media().get(0);
        if (media == null) {
            throw BizException.badRequest("接口插件没有返回可用的生成结果");
        }
        String name = "生成的" + ("IMAGE".equals(job.getCapability()) ? "图片"
                : "AUDIO".equals(job.getCapability()) ? "音频" : "视频") + " #" + job.getId();
        FileStorageService.StoredFile stored;
        if (media.inlineBytes() != null && media.inlineBytes().length > 0) {
            stored = storageService.writeBytes(media.inlineBytes(), media.ext(), media.mime(), name);
        } else if (media.url() != null && !media.url().isBlank()) {
            stored = storageService.download(media.url(), name + "." + media.ext());
        } else {
            throw BizException.badRequest("接口插件没有返回可用的生成结果");
        }
        Asset asset = assetService.createGenerated(job.getUserId(), job.getProjectId(), job.getCapability(),
                name, stored.url(), stored.mime() == null ? media.mime() : stored.mime(), stored.size());
        job.setResultAssetId(asset.getId());
        job.setProgress(95);
        jobMapper.updateById(job);
    }

    private void runText(GenerationJob job, ModelChannel channel, String apiKey, Map<String, Object> params) {
        String system = stringParam(params, "system");
        String prompt = job.getPrompt() == null ? "" : job.getPrompt();
        // 画布上传/关联的参考图要进请求，否则「看图分镜」这类 TEXT 任务拿不到画面信息。
        List<String> images = referenceImageUrls(params);
        JsonNode resp;
        try {
            resp = providerHttp.post(channel, apiKey, "/chat/completions",
                    textBody(job, params, system, prompt, images));
        } catch (BizException e) {
            // 本地图片是 base64 data URL：有的模型/中转不认。改走云存储公网 URL 再试一次，
            // 仍失败就抛第二次错误；403 这类权限错误不重试。
            boolean hasLocalUpload = images.stream().anyMatch(url -> url.startsWith("data:"));
            if (!hasLocalUpload || !imagePayloadRejected(e)) {
                throw e;
            }
            List<String> cloudImages = cloudReferenceImageUrls(job.getUserId(), params);
            log.info("本地图片被上游拒绝，改用云存储 URL 重试 jobId={}：{}", job.getId(), e.getMessage());
            resp = providerHttp.post(channel, apiKey, "/chat/completions",
                    textBody(job, params, system, prompt, cloudImages));
        }
        String content = resp.path("choices").path(0).path("message").path("content").asText(null);
        if (content == null || content.isBlank()) {
            throw BizException.badRequest("模型没有返回文本内容");
        }
        job.setResultText(content);
        job.setProgress(90);
        jobMapper.updateById(job);
    }

    /** 文本任务的请求体：无图时是纯文本 content，有图时是 text + image_url 多模态 parts。 */
    private Map<String, Object> textBody(GenerationJob job, Map<String, Object> params,
                                         String system, String prompt, List<String> images) {
        List<Map<String, Object>> messages = new java.util.ArrayList<>();
        if (system != null && !system.isBlank()) {
            messages.add(Map.of("role", "system", "content", system));
        }
        if (images.isEmpty()) {
            messages.add(Map.of("role", "user", "content", prompt));
        } else {
            List<Map<String, Object>> parts = new java.util.ArrayList<>();
            parts.add(Map.of("type", "text", "text", prompt));
            for (String url : images) {
                parts.add(Map.of("type", "image_url", "image_url", Map.of("url", url)));
            }
            messages.add(Map.of("role", "user", "content", parts));
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", job.getModelKey());
        body.put("messages", messages);
        body.put("temperature", params.getOrDefault("temperature", 0.7));
        if (params.get("maxTokens") instanceof Number n) {
            body.put("max_tokens", n.intValue());
        }
        return body;
    }

    /** 上游明确拒绝图片内容（400/415/422 且错误提到图片/base64/多模态）才值得回退。 */
    private boolean imagePayloadRejected(BizException e) {
        String lower = e.getMessage() == null ? "" : e.getMessage().toLowerCase(Locale.ROOT);
        boolean rejected = lower.contains("(400)") || lower.contains("(415)") || lower.contains("(422)");
        return rejected && (lower.contains("image") || lower.contains("图片") || lower.contains("data:")
                || lower.contains("base64") || lower.contains("content type")
                || lower.contains("multimodal") || lower.contains("vision"));
    }

    /** 回退路径：本地 /files/ 先上云转公网 URL，公网地址原样保留，最多 6 张。 */
    private List<String> cloudReferenceImageUrls(Long userId, Map<String, Object> params) {
        Object raw = params == null ? null : params.get("references");
        if (!(raw instanceof java.util.Collection<?> items) || items.isEmpty()) {
            return List.of();
        }
        List<String> urls = new java.util.ArrayList<>();
        for (Object item : items) {
            if (urls.size() >= 6) {
                break;
            }
            String url = item instanceof Map<?, ?> map
                    ? stringValue(map.get("url"), map.get("value"))
                    : (item == null ? "" : String.valueOf(item));
            if (url == null || url.isBlank()) {
                continue;
            }
            url = url.trim();
            String type = item instanceof Map<?, ?> map ? stringValue(map.get("type")) : "";
            String name = item instanceof Map<?, ?> map ? stringValue(map.get("name"), map.get("title")) : "";
            boolean image = "IMAGE".equalsIgnoreCase(type) || (type.isBlank() && looksLikeImageUrl(url));
            if (!image) {
                continue;
            }
            String label = name.isBlank() ? "参考图片" : "参考图片「" + name + "」";
            if (url.startsWith("/files/") || url.startsWith("/uploads/")) {
                String cloud = assetService.publicUrlForLocal(userId, url);
                if (cloud == null || cloud.isBlank()) {
                    throw BizException.badRequest(label + " 上传云存储失败（" + url
                            + "）：请先确认云存储配置，或换一个支持本地上传的模型");
                }
                urls.add(cloud);
            } else {
                urls.add(resolveReferenceUrl(url, label));
            }
        }
        return urls;
    }

    private void runImage(GenerationJob job, ModelChannel channel, String apiKey, Map<String, Object> params) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", job.getModelKey());
        body.put("prompt", job.getPrompt() == null ? "" : job.getPrompt());
        body.put("n", 1);
        body.put("size", params.getOrDefault("size", "1024x1024"));
        body.put("response_format", "url");

        JsonNode resp = providerHttp.post(channel, apiKey, "/images/generations", body);
        JsonNode first = resp.path("data").path(0);
        String url = first.path("url").asText(null);
        String b64 = first.path("b64_json").asText(null);

        FileStorageService.StoredFile stored;
        if (url != null && !url.isBlank()) {
            stored = storageService.download(url, "generated.png");
        } else if (b64 != null && !b64.isBlank()) {
            stored = storageService.writeBytes(Base64.getDecoder().decode(b64), "png", "image/png", "generated.png");
        } else {
            throw BizException.badRequest("模型没有返回图片结果");
        }

        Asset asset = assetService.createGenerated(job.getUserId(), job.getProjectId(), "IMAGE",
                "生成的图片 #" + job.getId(), stored.url(), stored.mime(), stored.size());
        job.setResultAssetId(asset.getId());
        job.setProgress(90);
        jobMapper.updateById(job);
    }

    private void runVideo(GenerationJob job, ModelChannel channel, String apiKey, Map<String, Object> params) {
        // 内置视频 Provider 之前完全没处理参考素材：画布上的 @ 资产其实没提交。
        // 这里把本地素材转成 data URL 塞进 images，网关认不认字段名另说，至少不再丢资产。
        attachReferenceImages(params);
        VideoProvider provider = resolveVideoProvider(channel.getProtocol());
        ProviderRequest request = buildRequest(job, channel, apiKey, params);
        MediaResult result = provider.generate(request);
        // 硬性契约：提交后轮询的异步视频接口必须上报上游任务号，否则失败/重启后无法「查询结果」。
        if (provider.asyncTask() && (job.getRemoteTaskId() == null || job.getRemoteTaskId().isBlank())) {
            throw BizException.badRequest("接口没有上报上游任务号（接口实现缺少 reportTaskId），"
                    + "已中断：任务号不落库将无法重新查询");
        }
        storeMedia(job, result, "VIDEO", "生成的视频 #" + job.getId(), "video/mp4");
    }

    /**
     * 提交前校验参考素材：**有地址但取不到文件**的引用不允许提交给模型。
     *
     * <p>校验三类：
     * <ul>
     *   <li>空地址：不是素材（云端素材没返回 / 节点产物被清空），直接跳过不提交；
     *       前端生成前也会把这类引用从列表里删掉，这里只是兜底；</li>
     *   <li>本地 /files、/uploads：检查文件在本机是否真的存在（协作者机器常常没有下载下来）；</li>
     *   <li>http(s) 云存储地址：HEAD/GET 2xx 才放行，404/超时/域名失效一律失败。</li>
     * </ul>
     * 有地址却取不到、或协议不可用时抛错，**不提交给模型**——素材保留在列表里，
     * 由用户重新上传/等云端素材补齐后再生成。
     */
    void ensureReferencesReachable(Map<String, Object> params) {
        Object raw = params == null ? null : params.get("references");
        if (!(raw instanceof java.util.Collection<?> items) || items.isEmpty()) {
            return;
        }
        java.nio.file.Path root = storageService.root();
        java.util.LinkedHashSet<String> remoteUrls = new java.util.LinkedHashSet<>();
        java.util.List<String> failed = new java.util.ArrayList<>();
        for (Object item : items) {
            String url = item instanceof Map<?, ?> map
                    ? stringValue(map.get("url"), map.get("value"))
                    : (item == null ? "" : String.valueOf(item));
            String name = item instanceof Map<?, ?> map ? stringValue(map.get("name"), map.get("title")) : "";
            String label = name.isBlank() ? "参考素材" : "参考素材「" + name + "」";
            if (url == null || url.isBlank()) {
                // 没有地址的引用不是素材：删掉它（不提交），不因为它挡住整次生成
                continue;
            }
            url = url.trim();
            if (url.startsWith("data:")) {
                continue;
            }
            if (url.startsWith("/files/") || url.startsWith("/uploads/")) {
                String relative = url.startsWith("/files/")
                        ? url.substring("/files/".length())
                        : url.substring("/uploads/".length());
                java.nio.file.Path file = root.resolve(relative).normalize();
                if (!file.startsWith(root) || !java.nio.file.Files.isRegularFile(file)) {
                    failed.add(label + "（本地素材不存在：" + url + "）");
                }
                continue;
            }
            if (!url.startsWith("http://") && !url.startsWith("https://")) {
                failed.add(label + "（素材地址不可用：" + url + "）");
                continue;
            }
            remoteUrls.add(url);
        }
        if (!remoteUrls.isEmpty()) {
            java.net.http.HttpClient client = java.net.http.HttpClient.newBuilder()
                    .connectTimeout(java.time.Duration.ofSeconds(5))
                    .followRedirects(java.net.http.HttpClient.Redirect.NORMAL)
                    .build();
            for (String url : remoteUrls) {
                try {
                    java.net.http.HttpRequest head = java.net.http.HttpRequest.newBuilder(java.net.URI.create(url))
                            .timeout(java.time.Duration.ofSeconds(8))
                            .method("HEAD", java.net.http.HttpRequest.BodyPublishers.noBody())
                            .build();
                    java.net.http.HttpResponse<Void> resp = client.send(head,
                            java.net.http.HttpResponse.BodyHandlers.discarding());
                    int code = resp.statusCode();
                    if (code < 200 || code >= 400) {
                        // 有的存储不支持 HEAD（405/501）：退回 GET 只读首字节
                        java.net.http.HttpRequest get = java.net.http.HttpRequest.newBuilder(java.net.URI.create(url))
                                .timeout(java.time.Duration.ofSeconds(8))
                                .header("Range", "bytes=0-0")
                                .GET().build();
                        java.net.http.HttpResponse<java.io.InputStream> got = client.send(get,
                                java.net.http.HttpResponse.BodyHandlers.ofInputStream());
                        code = got.statusCode();
                        try (java.io.InputStream in = got.body()) {
                            in.readNBytes(1);
                        }
                    }
                    if (code < 200 || code >= 300) {
                        failed.add(url + "（HTTP " + code + "）");
                    }
                } catch (Exception e) {
                    failed.add(url + "（" + e.getMessage() + "）");
                }
            }
        }
        if (!failed.isEmpty()) {
            String detail = String.join("；", failed.subList(0, Math.min(failed.size(), 5)));
            throw BizException.badRequest("参考素材从云存储获取失败，已阻止提交给模型："
                    + detail + "。请重新上传或更换素材后再生成");
        }
    }

    private String stringValue(Object... values) {
        for (Object value : values) {
            if (value != null && !String.valueOf(value).isBlank()) {
                return String.valueOf(value);
            }
        }
        return "";
    }

    /**
     * 把 params.references 里的素材换成网关能读的图片数组（images）。
     * 本地 /files/ 相对地址读文件转 Base64；公网 http(s) 原样保留。
     *
     * <p>没有地址的引用不是素材，直接跳过；**有地址但取不到文件**（本地缺失 / 读取失败 /
     * 协议不可用）直接抛错，不静默跳过——跳过等于把该素材从参考列表里删掉，
     * 模型会拿到少素材的请求，用户看到的是「明明挂了图却没生成」。
     */
    void attachReferenceImages(Map<String, Object> params) {
        Object raw = params.get("references");
        if (!(raw instanceof java.util.Collection<?> items) || items.isEmpty()) {
            return;
        }
        List<String> images = new java.util.ArrayList<>();
        for (Object item : items) {
            // 用 stringValue 而不是 String.valueOf(map.get("url"))：后者在没有 url 键时
            // 得到字符串 "null"，会走到下面的「地址不可用」分支报一个假错误
            String url = item instanceof Map<?, ?> map
                    ? stringValue(map.get("url"), map.get("value"))
                    : String.valueOf(item);
            String name = item instanceof Map<?, ?> map ? stringValue(map.get("name"), map.get("title")) : "";
            String label = name.isBlank() ? "参考素材" : "参考素材「" + name + "」";
            if (url == null || url.isBlank()) {
                // 没有地址的引用不是素材：跳过不提交
                continue;
            }
            images.add(resolveReferenceUrl(url, label));
        }
        if (!images.isEmpty()) {
            params.put("images", images);
        }
    }

    /**
     * 把单个参考素材地址转成能提交给模型的地址：本地 /files、/uploads 读文件转 data URL，
     * data:/http(s) 原样返回，其余协议直接报错。
     *
     * <p>这里只做「原样透传或本地转 Base64」，**不生成任何派生地址**：参考素材必须用
     * 原始素材地址提交给模型（见 AGENTS.md 第 1 条），缩略图/转码/封面地址不得进入请求。
     */
    private String resolveReferenceUrl(String url, String label) {
        if (url.startsWith("/files/") || url.startsWith("/uploads/")) {
            java.nio.file.Path root = storageService.root();
            String relative = url.startsWith("/files/")
                    ? url.substring("/files/".length())
                    : url.substring("/uploads/".length());
            java.nio.file.Path file = root.resolve(relative).normalize();
            if (!file.startsWith(root) || !java.nio.file.Files.isRegularFile(file)) {
                throw BizException.badRequest(label + "在本机不存在（" + url + "），已阻止提交给模型："
                        + "请重新上传，或等云端素材补下载完成后再生成");
            }
            try {
                byte[] bytes = java.nio.file.Files.readAllBytes(file);
                if (bytes.length > 40L * 1024 * 1024) {
                    throw BizException.badRequest(label + "超过 40 MB，请先压缩后再用");
                }
                String mime = url.toLowerCase(Locale.ROOT).endsWith(".png") ? "image/png" : "image/jpeg";
                return "data:" + mime + ";base64," + java.util.Base64.getEncoder().encodeToString(bytes);
            } catch (BizException e) {
                throw e;
            } catch (Exception e) {
                throw BizException.badRequest(label + "读取失败（" + url + "），已阻止提交给模型：" + e.getMessage());
            }
        }
        if (url.startsWith("data:")) {
            // 已经是 Base64 data URL 的素材原样提交，不能当成「地址不可用」丢掉
            return url;
        }
        if (url.startsWith("http://") || url.startsWith("https://")) {
            return url;
        }
        throw BizException.badRequest(label + "地址不可用（" + url + "），已阻止提交给模型：请重新上传或更换素材");
    }

    /**
     * 从 params.references 里挑出图片素材（type=IMAGE，或 type 缺失但地址像图片），
     * 最多 6 张，转成可直接放进 image_url 的地址。
     *
     * <p>TEXT 任务只提交图片：视频/音频引用在文本对话里没有对应结构，直接忽略。
     * 地址一律用原始素材地址（见 AGENTS.md 第 1 条）。
     */
    private List<String> referenceImageUrls(Map<String, Object> params) {
        Object raw = params == null ? null : params.get("references");
        if (!(raw instanceof java.util.Collection<?> items) || items.isEmpty()) {
            return List.of();
        }
        List<String> urls = new java.util.ArrayList<>();
        for (Object item : items) {
            if (urls.size() >= 6) {
                break;
            }
            String url = item instanceof Map<?, ?> map
                    ? stringValue(map.get("url"), map.get("value"))
                    : (item == null ? "" : String.valueOf(item));
            if (url.isBlank()) {
                continue;
            }
            url = url.trim();
            String type = item instanceof Map<?, ?> map ? stringValue(map.get("type")) : "";
            String name = item instanceof Map<?, ?> map ? stringValue(map.get("name"), map.get("title")) : "";
            boolean image = "IMAGE".equalsIgnoreCase(type) || (type.isBlank() && looksLikeImageUrl(url));
            if (!image) {
                continue;
            }
            urls.add(resolveReferenceUrl(url, name.isBlank() ? "参考图片" : "参考图片「" + name + "」"));
        }
        return urls;
    }

    /** type 缺失时按扩展名猜是不是图片；判断只看扩展名，不改写地址。 */
    private boolean looksLikeImageUrl(String url) {
        String lower = url.toLowerCase(Locale.ROOT);
        if (lower.startsWith("data:image/")) {
            return true;
        }
        String path = lower;
        int query = path.indexOf('?');
        if (query >= 0) {
            path = path.substring(0, query);
        }
        int fragment = path.indexOf('#');
        if (fragment >= 0) {
            path = path.substring(0, fragment);
        }
        return path.endsWith(".png") || path.endsWith(".jpg") || path.endsWith(".jpeg")
                || path.endsWith(".webp") || path.endsWith(".gif") || path.endsWith(".bmp");
    }

    /** 未绑插件时按能力走内置 Provider。 */
    private void runBuiltin(GenerationJob job, ModelChannel channel, String apiKey, Map<String, Object> params) {
        switch (job.getCapability()) {
            case "TEXT" -> runText(job, channel, apiKey, params);
            case "IMAGE" -> runImage(job, channel, apiKey, params);
            case "VIDEO" -> runVideo(job, channel, apiKey, params);
            case "AUDIO" -> runAudio(job, channel, apiKey, params);
            default -> throw new BizException(ErrorCode.BAD_REQUEST,
                    "不支持的生成能力：" + job.getCapability());
        }
    }

    /**
     * 提交流程第二步：字段核对。
     *
     * <p>有插件时按插件清单声明（provider.parameters + 模板里的 request.*）过滤：插件不认识的字段
     * 不发给上游，类型与枚举按清单/模型目录纠正；没插件时按内置规则夹一遍 duration / resolution /
     * aspectRatio。核对结果只写日志，不掩盖问题——上游真拒绝了照样报错。
     */
    private Map<String, Object> verifiedParams(GenerationJob job, ProviderDef def, String channelBaseUrl,
                                               Map<String, Object> params) {
        PluginParamGuard.Report report;
        try {
            report = paramGuard.verify(def, job.getModelKey(), channelBaseUrl, job.getCapability(), params);
        } catch (BizException e) {
            // 字段核对明确判定参数不可用：直接失败并说清原因，不退回原始参数硬发
            throw e;
        } catch (Exception e) {
            log.warn("字段核对异常，按原参数提交 jobId={}: {}", job.getId(), e.getMessage());
            return params;
        }
        log.info("字段核对 jobId={} 插件={} 能力={} 模型={} {}", job.getId(),
                def == null ? "内置" : def.providerId(), job.getCapability(), job.getModelKey(),
                report.summary());
        if (!report.fixed().isEmpty() || !report.dropped().isEmpty()) {
            log.info("字段核对结果 jobId={} 提交字段={}", job.getId(), report.params().keySet());
        }
        return new LinkedHashMap<>(report.params());
    }

    /** 渠道回的错误是否属于「接口路径/协议不对」，可以用来决定回退。 */
    private boolean endpointMismatch(String message) {
        if (message == null || message.isBlank()) {
            return false;
        }
        String text = message.toLowerCase(Locale.ROOT);
        return message.contains("不支持当前接口") || message.contains("请改用")
                || text.contains("unsupported endpoint") || text.contains("not supported")
                || text.contains("use post /v1/");
    }

    private void runAudio(GenerationJob job, ModelChannel channel, String apiKey, Map<String, Object> params) {
        AudioProvider provider = resolveAudioProvider(channel.getProtocol());
        ProviderRequest request = buildRequest(job, channel, apiKey, params);
        MediaResult result = provider.synthesize(request);
        storeMedia(job, result, "AUDIO", "生成的音频 #" + job.getId(), "audio/mpeg");
    }

    private ProviderRequest buildRequest(GenerationJob job, ModelChannel channel, String apiKey,
                                         Map<String, Object> params) {
        return new ProviderRequest(channel, apiKey, job.getModelKey(), job.getPrompt(), params,
                percent -> updateProgress(job, percent),
                () -> isCanceled(job.getId()),
                jobProps.getVideoTimeoutSeconds(),
                jobProps.getPollIntervalMillis(),
                taskId -> {
                    // 上游异步任务号落库：应用重启/失败后可以「重新查询」把结果取回来
                    job.setRemoteTaskId(taskId);
                    jobMapper.updateById(job);
                    log.info("已记录上游任务号 jobId={} taskId={}", job.getId(), taskId);
                });
    }

    /**
     * 重新查询上游任务结果：失败/中断的任务用已保存的上游任务号再查一次，
     * 上游已完成就把产物落盘、回填节点并置为成功；上游还在跑返回 RUNNING。
     */
    public Map<String, Object> requery(long jobId, long userId) {
        GenerationJob job = jobMapper.selectById(jobId);
        if (job == null || !java.util.Objects.equals(job.getUserId(), userId)) {
            throw BizException.notFound("任务");
        }
        // 已完成的任务也允许「查询结果」：把产物重新写回画布节点（节点没加载到产物时的补救）。
        if ("SUCCEEDED".equals(job.getStatus())) {
            if (job.getResultAssetId() == null) {
                throw BizException.badRequest("这条任务没有关联产物，无法回填节点");
            }
            return refillNodeFromJob(job);
        }
        if (!"FAILED".equals(job.getStatus()) && !"RUNNING".equals(job.getStatus())) {
            throw BizException.badRequest("只有失败、中断或已完成的任务可以重新查询");
        }
        String taskId = job.getRemoteTaskId();
        if (taskId == null || taskId.isBlank()) {
            throw BizException.badRequest("这条任务没有保存上游任务号（旧任务或插件任务），请重新生成");
        }
        if (!"VIDEO".equals(job.getCapability())) {
            throw BizException.badRequest("目前只支持视频任务重新查询");
        }
        ModelChannel channel = channelMapper.selectById(job.getChannelId());
        if (channel == null) {
            throw BizException.badRequest("模型渠道不存在");
        }
        String apiKey = cryptoService.decrypt(channel.getApiKeyCipher());
        Map<String, Object> params = readParams(job.getParams());

        // 插件协议任务：跳过 create，直接拿已保存的任务号继续轮询 → 取结果
        String pluginProtocol = pluginResolver.resolve(job.getUserId(), channel, job.getModelKey());
        if (pluginProtocol != null) {
            ProviderDef def = pluginService.providerFor(job.getUserId(), pluginProtocol);
            if (def == null) {
                throw BizException.badRequest("接口类型未安装或已停用：" + pluginProtocol);
            }
            Map<String, Object> requestParams = new LinkedHashMap<>(params);
            requestParams.put("references", referenceResolver.resolve(
                    def, channel.getBaseUrl(), apiKey, requestParams.get("references"), job.getUserId()));
            requestParams.put("pluginConfig", pluginService.configFor(job.getUserId(), def.pluginId()));
            Map<String, Object> request = pluginRuntime.buildRequest(job.getModelKey(), job.getPrompt(),
                    job.getCapability(), requestParams, def);
            PluginRuntime.Context context = pluginRuntime.context(def, channel.getBaseUrl(), apiKey, "", request);
            PluginRuntime.Outcome outcome;
            try {
                outcome = pluginRuntime.resume(context, taskId,
                        percent -> updateProgress(job, percent),
                        () -> false,
                        jobProps.getVideoTimeoutSeconds(),
                        jobProps.getPollIntervalMillis());
            } catch (JobCanceledException e) {
                throw BizException.badRequest("任务已取消，无法重新查询");
            }
            job.setStatus("RUNNING");
            job.setProgress(90);
            jobMapper.updateById(job);
            savePluginOutcome(job, outcome);
            job.setStatus("SUCCEEDED");
            job.setProgress(100);
            job.setFinishedAt(LocalDateTime.now());
            job.setErrorMessage(null);
            jobMapper.updateById(job);
            syncNode(job);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("status", "SUCCEEDED");
            out.put("assetId", job.getResultAssetId());
            return out;
        }

        VideoProvider provider = resolveVideoProvider(channel.getProtocol());
        ProviderRequest request = buildRequest(job, channel, apiKey, params);
        MediaResult result;
        try {
            result = provider.fetchResult(request, taskId);
        } catch (JobCanceledException e) {
            throw BizException.badRequest("任务已取消，无法重新查询");
        }
        if (result == null) {
            return Map.of("status", "RUNNING");
        }
        job.setStatus("RUNNING");
        job.setProgress(90);
        jobMapper.updateById(job);
        storeMedia(job, result, "VIDEO", "生成的视频 #" + job.getId(), "video/mp4");
        job.setStatus("SUCCEEDED");
        job.setProgress(100);
        job.setFinishedAt(LocalDateTime.now());
        job.setErrorMessage(null);
        jobMapper.updateById(job);
        syncNode(job);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "SUCCEEDED");
        out.put("assetId", job.getResultAssetId());
        return out;
    }

    /** 已完成任务：把已落库的产物重新写回节点（url / assetId / jobId），并推云端快照。 */
    private Map<String, Object> refillNodeFromJob(GenerationJob job) {
        var asset = assetService.listByIds(job.getUserId(), List.of(job.getResultAssetId()))
                .stream().findFirst().orElse(null);
        if (asset == null) {
            throw BizException.badRequest("产物资产已不存在，无法回填节点");
        }
        // 归属校验：只有名字带本次任务号的产物才允许覆盖节点。
        // 「查询结果」是用户主动操作，遇到错位关联必须明确报错，不能静默把节点视频换成别的素材。
        if (!JobProductGuard.belongsTo(job.getId(), asset.name())) {
            throw BizException.badRequest("产物归属校验失败：资产「" + asset.name() + "」不属于任务 #" + job.getId()
                    + "，已拒绝覆盖节点（防止错位素材顶掉节点视频）");
        }
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("jobId", job.getId());
        extra.put("error", "");
        extra.put("assetId", asset.id());
        extra.put("url", asset.url());
        nodeStateService.update(job.getCanvasId(), job.getNodeKey(), "DONE", extra, job.getUserId());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "SUCCEEDED");
        out.put("assetId", asset.id());
        out.put("refilled", true);
        return out;
    }

    private VideoProvider resolveVideoProvider(String protocol) {
        VideoProvider provider = videoProviders.get(normalize(protocol));
        if (provider == null) {
            throw new BizException(ErrorCode.BAD_REQUEST,
                    "该渠道协议（" + protocol + "）暂不支持视频生成，可选：" + String.join(" / ", videoProtocols()));
        }
        return provider;
    }

    private AudioProvider resolveAudioProvider(String protocol) {
        AudioProvider provider = audioProviders.get(normalize(protocol));
        if (provider == null) {
            throw new BizException(ErrorCode.BAD_REQUEST,
                    "该渠道协议（" + protocol + "）暂不支持音频生成，可选：" + String.join(" / ", audioProviders.keySet()));
        }
        return provider;
    }

    private Set<String> videoProtocols() {
        return new LinkedHashSet<>(videoProviders.keySet());
    }

    /** CUSTOM 视为 OpenAI 兼容网关，复用同一套路径。 */
    private String normalize(String protocol) {
        return protocol == null || "CUSTOM".equalsIgnoreCase(protocol) ? "OPENAI" : protocol.toUpperCase();
    }

    private void storeMedia(GenerationJob job, MediaResult result, String type, String name, String fallbackMime) {
        FileStorageService.StoredFile stored;
        if (result.hasInlineBytes()) {
            stored = storageService.writeBytes(result.inlineBytes(), result.ext(), result.mime(), name);
        } else if (result.url() != null && !result.url().isBlank()) {
            stored = storageService.download(result.url(), result.headers(), name + "." + result.ext());
        } else {
            throw BizException.badRequest("渠道没有返回可用的生成结果");
        }
        // 先入库、先写 resultAssetId，再传云存储：
        // 文件已经落盘了，先把「这份产物属于这个任务」记下来。万一接下来上传或回写节点时
        // 进程被杀（热更重启、崩溃），启动收尾能凭 resultAssetId 把任务恢复成成功，
        // 而不是判成「重启中断」把已经生成好的视频丢掉。
        Asset asset = assetService.createGenerated(job.getUserId(), job.getProjectId(), type, name,
                stored.url(), stored.mime() == null ? fallbackMime : stored.mime(), stored.size());
        job.setResultAssetId(asset.getId());
        job.setProgress(95);
        jobMapper.updateById(job);

        // 协同画布 + 桥接在线时把产物转传云存储：协作者那边没有本机文件，
        // 节点地址必须是公网可达的，否则他们看到的是碎图。上传期间给节点推「上传中」。
        markUploading(job, true);
        String url = assetService.publishGenerated(job.getUserId(), stored);
        markUploading(job, false);
        if (url != null && !url.equals(stored.url())) {
            assetService.updateAssetUrl(asset.getId(), url);
        }
    }

    /**
     * 生成结果转传云存储的前后标记：节点上打 uploading 标记，
     * 前端遮罩据此显示「上传中」，协作者也能看到这一步还没结束。
     */
    private void markUploading(GenerationJob job, boolean uploading) {
        if (job.getCanvasId() == null || job.getNodeKey() == null) {
            return;
        }
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("uploading", uploading);
        if (uploading) {
            extra.put("progress", 95);
        }
        nodeStateService.update(job.getCanvasId(), job.getNodeKey(), "RUNNING", extra, job.getUserId());
    }

    private void updateProgress(GenerationJob job, int percent) {
        job.setProgress(Math.max(5, Math.min(95, percent)));
        jobMapper.updateById(job);
        // 顺带把进度推给同一张画布的其他人（服务端内部按 2.5s 节流）
        nodeStateService.updateProgress(job.getCanvasId(), job.getNodeKey(), job.getProgress());
    }

    private boolean isCanceled(Long jobId) {
        GenerationJob current = jobMapper.selectById(jobId);
        return current != null && "CANCELED".equals(current.getStatus());
    }

    /** 成功后把结果地址写回画布节点，刷新页面也能看到产物。 */
    private void syncNode(GenerationJob job) {
        if (job.getCanvasId() == null || job.getNodeKey() == null) {
            return;
        }
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("jobId", job.getId());
        // 成功产物写回了，上一次失败的报错必须一并清掉：节点数据里留着旧 error，
        // 前端检查器会把它当成本次结果继续显示，看起来像「成功了却还报错」
        extra.put("error", "");
        if (job.getResultText() != null) {
            extra.put("text", job.getResultText());
        }
        if (job.getResultAssetId() != null) {
            // 只回填「本次任务真正生成的产物」：资产名里带着任务号（如「生成的视频 #34」）。
            // 否则一旦 resultAssetId 被错位关联到别的素材（协同对齐补下载的素材会占 id），
            // 节点的 url 就会被覆盖成那张素材——画布上生成的视频看起来被「别的节点」顶掉。
            // 归属校验统一走 JobProductGuard，启动收尾/查询结果必须用同一套规则。
            extra.put("assetId", job.getResultAssetId());
            assetService.listByIds(job.getUserId(), List.of(job.getResultAssetId()))
                    .stream().findFirst()
                    .filter(a -> JobProductGuard.belongsTo(job.getId(), a.name()))
                    .ifPresent(a -> extra.put("url", a.url()));
        }
        nodeStateService.update(job.getCanvasId(), job.getNodeKey(), "DONE", extra, job.getUserId());
    }

    private void fail(GenerationJob job, String message) {
        GenerationJob current = jobMapper.selectById(job.getId());
        if (current != null && "CANCELED".equals(current.getStatus())) {
            return;
        }
        job.setStatus("FAILED");
        job.setErrorMessage(message == null ? "生成失败" : (message.length() > 900 ? message.substring(0, 900) : message));
        job.setFinishedAt(LocalDateTime.now());
        jobMapper.updateById(job);
        if (job.getCanvasId() != null && job.getNodeKey() != null) {
            Map<String, Object> extra = new LinkedHashMap<>();
            extra.put("error", job.getErrorMessage());
            nodeStateService.update(job.getCanvasId(), job.getNodeKey(), "ERROR", extra, job.getUserId());
        }
    }

    private Map<String, Object> readParams(String json) {
        if (json == null || json.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            return objectMapper.readValue(json, new com.fasterxml.jackson.core.type.TypeReference<>() {
            });
        } catch (Exception e) {
            return new LinkedHashMap<>();
        }
    }

    private String stringParam(Map<String, Object> params, String key) {
        Object value = params.get(key);
        return value == null ? null : String.valueOf(value);
    }

    private String rootMessage(Throwable e) {
        Throwable cursor = e;
        while (cursor.getCause() != null && cursor.getCause() != cursor) {
            cursor = cursor.getCause();
        }
        if (cursor instanceof java.net.ConnectException) {
            return "无法连接模型渠道，请检查 Base URL 是否正确、服务是否已启动";
        }
        if (cursor instanceof java.net.SocketTimeoutException) {
            return "模型渠道响应超时，请稍后重试或更换渠道";
        }
        return cursor.getMessage() == null ? cursor.getClass().getSimpleName() : cursor.getMessage();
    }
}
