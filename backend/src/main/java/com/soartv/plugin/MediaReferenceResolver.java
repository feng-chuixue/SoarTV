package com.soartv.plugin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.soartv.asset.CloudAssetPublisher;
import com.soartv.asset.FileStorageService;
import com.soartv.common.BizException;
import com.soartv.plugin.PluginDtos.ProviderDef;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 把画布里的「关联资产」换成模型真正能读的地址。
 *
 * <p>画布节点存的是本站相对地址（/files/2026/11/xxx.png），直接塞进请求体，
 * 上游会判定「不是公网 http(s) URL」。这里按插件能力处理：
 * <ul>
 *   <li>插件声明了 {@code mediaUpload}（如聚创引擎的 POST /v1/files）：先上传，拿公网 URL；</li>
 *   <li>没有上传接口（或上传失败）：若配置了云存储（七牛），转传七牛拿公开 URL；</li>
 *   <li>还不行：转成 data URL（多数服务商的图片参考字段接受 Base64）；</li>
 *   <li>已经是 http(s) 公网地址 / data URL：原样使用。</li>
 * </ul>
 * 同一张图在一条请求里只上传一次。
 */
@Service
public class MediaReferenceResolver {

    private static final Logger log = LoggerFactory.getLogger(MediaReferenceResolver.class);
    /** 单张参考素材上限，避免 base64 请求体过大把上游打挂。 */
    private static final long MAX_LOCAL_BYTES = 40L * 1024 * 1024;

    private final FileStorageService storage;
    private final ObjectMapper json;
    /** 七牛发布器：模型需要公网 URL 而渠道又没提供上传接口时，把本地素材转传七牛。 */
    private final CloudAssetPublisher cloudPublisher;
    /** 后端有公网域名时，本地素材直接用绝对地址，免去上传或 Base64。 */
    private final String publicBaseUrl;
    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    public MediaReferenceResolver(FileStorageService storage, ObjectMapper json,
                                  CloudAssetPublisher cloudPublisher,
                                  @org.springframework.beans.factory.annotation.Value("${app.public-base-url:}")
                                  String publicBaseUrl) {
        this.storage = storage;
        this.json = json;
        this.cloudPublisher = cloudPublisher;
        this.publicBaseUrl = publicBaseUrl == null ? "" : publicBaseUrl.trim().replaceAll("/+$", "");
    }

    /**
     * @param userId 任务发起人（七牛配置按用户隔离；未知传 0）
     * @return 归一后的参考素材：{@code url} 一定是上游可读的地址（公网 http(s) 或 data URL），
     *         {@code dataUrl} 仅在本地文件转 Base64 时存在。
     */
    public List<Map<String, Object>> resolve(ProviderDef def, String baseUrl, String apiKey,
                                             Object rawReferences, long userId) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (!(rawReferences instanceof Collection<?> items) || items.isEmpty()) {
            return out;
        }
        JsonNode upload = def.provider().path("mediaUpload");
        Map<String, String> uploaded = new LinkedHashMap<>();
        int order = 0;
        for (Object item : items) {
            String raw = item instanceof Map<?, ?> map
                    ? text(map.get("url"), map.get("value"))
                    : (item == null ? "" : String.valueOf(item));
            String name = item instanceof Map<?, ?> map ? text(map.get("name")) : "";
            if (raw.isBlank()) {
                // 没有地址的引用不是素材（前端生成前会删掉，这里兜底）：跳过不提交；
                // 有地址但取不到文件的由 JobExecutor 提交前校验并阻断，列表保持原样。
                continue;
            }
            String role = item instanceof Map<?, ?> map ? text(map.get("role")) : "";
            // 前端提交的素材类型（IMAGE/VIDEO/AUDIO）：后面按它分 images/videos/audios，
            // 不能只靠扩展名判断（云端地址可能带 query 或没有后缀）。
            String type = item instanceof Map<?, ?> map ? text(map.get("type")) : "";
            Map<String, Object> media = new LinkedHashMap<>();
            String url = raw.trim();
            String dataUrl = "";
            String mime = item instanceof Map<?, ?> map
                    ? text(map.get("mimeType"), map.get("mime")) : "";

            if (url.startsWith("data:")) {
                dataUrl = url;
                mime = dataUrlMime(url, mime);
            } else if (isLocal(url) && !publicBaseUrl.isBlank()) {
                url = publicBaseUrl + "/files/" + localPath(url);
            } else if (isLocal(url)) {
                String path = localPath(url);
                try {
                    String cached = uploaded.get(path);
                    if (cached == null) {
                        byte[] bytes = readLocal(path);
                        if (mime.isBlank()) {
                            mime = mimeOf(path);
                        }
                        if (mime.isBlank()) {
                            mime = "image/png";
                        }
                        String remote = "";
                        if (upload.isObject() && !upload.isEmpty()) {
                            try {
                                remote = upload(upload, baseUrl, apiKey, bytes, fileName(path, mime), mime);
                            } catch (Exception e) {
                                // 渠道没开上传权限（如 403 insufficient_permissions）时继续走后面的兜底，
                                // 官方文档里图片/视频参考字段同样接受 Base64。
                                log.info("渠道素材上传不可用，尝试其他公网化方式 path={} err={}", path, e.getMessage());
                            }
                        }
                        if (remote.isBlank()) {
                            // 渠道收不了文件时退而求其次：转传七牛拿公开 URL（模型能直接读公网地址）
                            try {
                                String qiniu = cloudPublisher.publishBytes(userId, bytes,
                                        mime.isBlank() ? "application/octet-stream" : mime, fileName(path, mime));
                                if (qiniu != null && !qiniu.isBlank()) {
                                    remote = qiniu;
                                }
                            } catch (Exception e) {
                                log.info("转传云存储失败，改用 data URL path={} err={}", path, e.getMessage());
                            }
                        }
                        cached = remote.isBlank() ? toDataUrl(bytes, mime) : remote;
                        uploaded.put(path, cached);
                        if (remote.isBlank()) {
                            dataUrl = cached;
                        }
                    }
                    url = cached;
                    if (url.startsWith("data:")) {
                        dataUrl = url;
                    }
                    if (mime.isBlank()) {
                        mime = mimeOf(path);
                    }
                } catch (BizException e) {
                    throw e;
                } catch (Exception e) {
                    log.warn("参考素材处理失败 path={} err={}", path, e.getMessage());
                    throw BizException.badRequest("参考素材无法上传到模型渠道：" + e.getMessage());
                }
            }

            media.put("url", url);
            media.put("dataUrl", dataUrl);
            media.put("mimeType", mime);
            media.put("name", name.isBlank() ? fileName(url, mime) : name);
            if (!type.isBlank()) {
                media.put("type", type.toLowerCase(Locale.ROOT));
            }
            // role 留空时由 PluginRuntime 按素材类型补 reference_image / reference_video / reference_audio，
            // 这里不要先写成 "reference"，否则上游不认识这个角色。
            if (!role.isBlank()) {
                media.put("role", role);
            }
            media.put("order", order++);
            out.add(media);
        }
        return out;
    }

    /* ---------------- 本地文件 ---------------- */

    private boolean isLocal(String url) {
        if (url.startsWith("/files/") || url.startsWith("/uploads/")) {
            return true;
        }
        // 有些老数据把本机服务地址整串存了下来，同样按本地文件处理。
        try {
            URI uri = URI.create(url);
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
            boolean localHost = host.equals("localhost") || host.equals("127.0.0.1") || host.equals("0.0.0.0");
            String path = uri.getPath() == null ? "" : uri.getPath();
            return ("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                    && localHost && (path.startsWith("/files/") || path.startsWith("/uploads/"));
        } catch (Exception e) {
            return false;
        }
    }

    private String localPath(String url) {
        String path = url;
        try {
            URI uri = URI.create(url);
            if (uri.getScheme() != null) {
                path = uri.getPath() == null ? "" : uri.getPath();
            }
        } catch (Exception ignored) {
            // 相对地址按原样处理
        }
        String prefix = path.startsWith("/files/") ? "/files/" : "/uploads/";
        return path.substring(prefix.length());
    }

    private byte[] readLocal(String relative) {
        Path root = storage.root();
        Path target = root.resolve(relative).normalize();
        if (!target.startsWith(root)) {
            throw BizException.badRequest("非法的参考素材路径");
        }
        try {
            long size = Files.size(target);
            if (size > MAX_LOCAL_BYTES) {
                throw BizException.badRequest("参考素材超过 " + (MAX_LOCAL_BYTES / 1024 / 1024) + " MB，请先压缩后再用");
            }
            return Files.readAllBytes(target);
        } catch (java.io.IOException e) {
            throw BizException.badRequest("参考素材文件不存在或无法读取");
        }
    }

    private String fileName(String path, String mime) {
        String name = path;
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        if (name.isBlank() || name.startsWith("data:")) {
            String ext = switch (mime == null ? "" : mime.toLowerCase(Locale.ROOT)) {
                case "image/jpeg" -> "jpg";
                case "image/webp" -> "webp";
                case "video/mp4" -> "mp4";
                case "audio/mpeg" -> "mp3";
                default -> "png";
            };
            name = "reference." + ext;
        }
        return name;
    }

    private String mimeOf(String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        if (lower.endsWith(".webp")) return "image/webp";
        if (lower.endsWith(".gif")) return "image/gif";
        if (lower.endsWith(".mp4")) return "video/mp4";
        if (lower.endsWith(".webm")) return "video/webm";
        if (lower.endsWith(".mov")) return "video/quicktime";
        if (lower.endsWith(".mp3")) return "audio/mpeg";
        if (lower.endsWith(".wav")) return "audio/wav";
        return "";
    }

    private String dataUrlMime(String dataUrl, String fallback) {
        int colon = dataUrl.indexOf(':');
        int semi = dataUrl.indexOf(';');
        if (colon >= 0 && semi > colon) {
            return dataUrl.substring(colon + 1, semi);
        }
        return fallback;
    }

    private String toDataUrl(byte[] bytes, String mime) {
        String mimeType = mime == null || mime.isBlank() ? "image/png" : mime;
        return "data:" + mimeType + ";base64," + Base64.getEncoder().encodeToString(bytes);
    }

    /* ---------------- 上传到渠道 ---------------- */

    /**
     * 按插件声明的 mediaUpload 上传本地文件。声明示例：
     * <pre>
     * "mediaUpload": {"method": "POST", "path": "/v1/files", "fileField": "file", "urlPath": "url"}
     * </pre>
     */
    private String upload(JsonNode spec, String baseUrl, String apiKey, byte[] bytes,
                          String filename, String mime) throws Exception {
        String path = spec.path("path").asText("/v1/files");
        String url = ChannelUrl.join(baseUrl, path, spec.path("defaultPathPrefix").asText("/v1"));
        String field = spec.path("fileField").asText("file");
        String boundary = "----SoarTV" + UUID.randomUUID().toString().replace("-", "");
        byte[] body = multipart(boundary, field, filename, mime, bytes);

        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofMinutes(2))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary);
        applyAuth(spec, apiKey, builder);
        HttpResponse<byte[]> response = client.send(builder.method(
                spec.path("method").asText("POST").toUpperCase(Locale.ROOT),
                HttpRequest.BodyPublishers.ofByteArray(body)).build(),
                HttpResponse.BodyHandlers.ofByteArray());
        String responseText = new String(response.body() == null ? new byte[0] : response.body(),
                StandardCharsets.UTF_8);
        if (response.statusCode() >= 400) {
            throw BizException.badRequest("渠道素材上传失败(" + response.statusCode() + ")：" + shortText(responseText));
        }
        JsonNode node;
        try {
            node = json.readTree(responseText);
        } catch (Exception e) {
            throw BizException.badRequest("渠道素材上传返回无法解析：" + shortText(responseText));
        }
        for (String pointer : new String[]{spec.path("urlPath").asText("url"), "/data/url", "/file/url",
                "/files/0/url", "/result/url"}) {
            JsonNode value = node.at(pointer);
            if (value.isTextual() && !value.asText().isBlank()) {
                return value.asText();
            }
        }
        throw BizException.badRequest("渠道素材上传没有返回公网地址：" + shortText(responseText));
    }

    private void applyAuth(JsonNode upload, String apiKey, HttpRequest.Builder builder) {
        if (apiKey == null || apiKey.isBlank()) {
            return;
        }
        builder.header("Authorization", "Bearer " + apiKey);
    }

    private byte[] multipart(String boundary, String field, String filename, String mime, byte[] bytes)
            throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream(bytes.length + 512);
        String head = "--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"" + field + "\"; filename=\"" + filename + "\"\r\n"
                + "Content-Type: " + (mime == null || mime.isBlank() ? "application/octet-stream" : mime) + "\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.UTF_8));
        out.write(bytes);
        out.write("\r\n".getBytes(StandardCharsets.UTF_8));
        out.write(("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        return out.toByteArray();
    }

    private String shortText(String text) {
        if (text == null) {
            return "";
        }
        return text.length() > 300 ? text.substring(0, 300) : text;
    }

    private String text(Object... values) {
        for (Object value : values) {
            if (value != null && !String.valueOf(value).isBlank()) {
                return String.valueOf(value);
            }
        }
        return "";
    }
}
