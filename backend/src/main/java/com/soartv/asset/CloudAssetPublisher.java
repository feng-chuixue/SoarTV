package com.soartv.asset;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.soartv.cloud.client.CloudBridgeService;
import com.soartv.common.BizException;
import com.soartv.common.ErrorCode;
import com.soartv.setting.SettingService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 云素材发布器：读取用户「存储」设置（设置页 scope=storage），把素材上传到七牛云 Kodo，
 * 返回公开访问 URL。画布节点引用这个 URL 后，局域网/跨网协作者都能直接从云存储拉取，
 * 不再依赖素材所在机器。
 *
 * <p>上传协议手工实现（不引 SDK）：构造 PutPolicy → HMAC-SHA1 签名生成上传凭证 →
 * multipart 表单 POST 到区域上传域名。素材双写：本地仍落一份（ffmpeg 提取、换机恢复等
 * 本地功能不受影响），云端 URL 只用于协同可见性。
 *
 * <p><b>上传时机</b>（默认素材只存本地，不因为开了云存储就全量上传）：
 * <ul>
 *   <li>协同桥接在线（本机有画布桥到云端）→ 入库素材自动上云，协作者直接拉七牛；</li>
 *   <li>手动触发（素材接口的「上云」按钮 / 项目素材批量上云）；</li>
 *   <li>模型需要公网 URL 时（参考素材解析器拿不到渠道上传接口，改传七牛）。</li>
 * </ul>
 *
 * <p>失败策略：需要上云的场景上传失败抛业务异常——静默降级会让协作者看到碎图，
 * 不如当场报错提示检查配置。S3 供应商暂未实现，返回 null 走本地。
 */
@Service
public class CloudAssetPublisher {

    private static final Logger log = LoggerFactory.getLogger(CloudAssetPublisher.class);

    /** 超过这个体积不上云（表单上传需要整块读内存，大视频留在本地）。 */
    private static final long MAX_PUBLISH_BYTES = 100L * 1024 * 1024;

    /** 七牛区域 → 上传域名（自动探测失败时的兜底）。 */
    private static final Map<String, String> UPLOAD_HOSTS = Map.of(
            "z0", "https://up-z0.qiniup.com",
            "z1", "https://up-z1.qiniup.com",
            "z2", "https://up-z2.qiniup.com",
            "na0", "https://up-na0.qiniup.com",
            "as0", "https://up-as0.qiniup.com");

    /** 区域探测缓存有效期：七牛空间基本不迁移，10 分钟足够。 */
    private static final long REGION_CACHE_MILLIS = 10 * 60 * 1000L;

    private final SettingService settingService;
    private final ObjectMapper objectMapper;
    /** 桥接服务按 app.cloud-sync.enabled 条件装配，桌面包没开云端时不存在，用 Provider 容忍缺位。 */
    private final ObjectProvider<CloudBridgeService> bridgeProvider;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10)).build();

    /** AK+Bucket → 探测到的上传域名与过期时间。 */
    private final Map<String, CachedHost> regionCache = new java.util.concurrent.ConcurrentHashMap<>();

    private record CachedHost(String host, long expiresAt) {
    }

    public CloudAssetPublisher(SettingService settingService, ObjectMapper objectMapper,
                               ObjectProvider<CloudBridgeService> bridgeProvider) {
        this.settingService = settingService;
        this.objectMapper = objectMapper;
        this.bridgeProvider = bridgeProvider;
    }

    /** 与设置页「存储」表单字段一一对应（scope=storage）。 */
    public record Config(boolean enabled, String provider, String bucket, String accessKey,
                         String secretKey, String region, String endpoint,
                         String publicBaseUrl, String prefix) {
    }

    public Config config(Long userId) {
        Object raw = settingService.read(userId, "storage");
        if (!(raw instanceof Map<?, ?> map)) {
            return new Config(false, "qiniu", "", "", "", "", "", "", "soartv/");
        }
        return new Config(
                truthy(map.get("enabled")),
                text(map.get("provider"), "qiniu"),
                text(map.get("bucket"), ""),
                text(map.get("accessKey"), ""),
                text(map.get("secretKey"), ""),
                text(map.get("region"), "z0"),
                text(map.get("endpoint"), ""),
                text(map.get("publicBaseUrl"), ""),
                text(map.get("prefix"), "soartv/"));
    }

    /**
     * 自动模式：云存储已启用 <b>且本机有画布桥接在线</b> 时才上云（协同方要从七牛拉素材），
     * 否则返回 null 继续用本地 /files URL。配置不完整或上传失败抛业务异常。
     */
    public String publish(Long userId, Path file, String mime, String originalName) {
        return publish(userId, file, mime, originalName, null);
    }

    /** 指定对象前缀上传（资产库用 "library/"，与画布素材彻底分开）。 */
    public String publish(Long userId, Path file, String mime, String originalName, String prefixOverride) {
        Config cfg = config(userId);
        if (!cfg.enabled() || !"qiniu".equals(cfg.provider()) || !collabActive()) {
            return null;
        }
        try {
            return doPublish(cfg, Files.readAllBytes(file), mime, originalName, prefixOverride);
        } catch (IOException e) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, "读取素材文件失败: " + e.getMessage());
        }
    }

    /**
     * 强制上云（手动按钮 / 模型需要公网 URL）：只要云存储配置有效就上传，
     * 与桥接状态无关。返回 null 表示未启用或供应商不支持，调用方走本地。
     */
    public String publishNow(Long userId, Path file, String mime, String originalName) {
        Config cfg = config(userId);
        if (!cfg.enabled() || !"qiniu".equals(cfg.provider())) {
            return null;
        }
        try {
            return doPublish(cfg, Files.readAllBytes(file), mime, originalName);
        } catch (IOException e) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, "读取素材文件失败: " + e.getMessage());
        }
    }

    /** 字节版强制上云（参考素材解析器手里只有 byte[]，没有落盘文件）。 */
    public String publishBytes(Long userId, byte[] data, String mime, String originalName) {
        Config cfg = config(userId);
        if (!cfg.enabled() || !"qiniu".equals(cfg.provider())) {
            return null;
        }
        return doPublish(cfg, data, mime, originalName);
    }

    /** 本机是否有画布桥接在线（桥接服务未装配时视为无协同需求）。 */
    private boolean collabActive() {
        CloudBridgeService bridge = bridgeProvider.getIfAvailable();
        return bridge != null && bridge.isAnyBridging();
    }

    /** 公共上传流程：参数校验 → 限流 → 签名 → 表单上传 → 返回公开 URL。 */
    private String doPublish(Config cfg, byte[] data, String mime, String originalName) {
        return doPublish(cfg, data, mime, originalName, null);
    }

    private String doPublish(Config cfg, byte[] data, String mime, String originalName, String prefixOverride) {
        if (cfg.bucket().isBlank() || cfg.accessKey().isBlank() || cfg.secretKey().isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "云存储配置不完整：请到「设置 → 存储」补齐 Bucket / Access Key / Secret Key");
        }
        if (cfg.publicBaseUrl().isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "云存储已启用但没填「公开访问域名」——七牛空间需要绑定域名，协作者才能通过 URL 读到素材");
        }
        if (data.length > MAX_PUBLISH_BYTES) {
            log.warn("素材 {} 大小 {}MB 超过云上传上限 {}MB，保留在本地", originalName,
                    data.length / 1024 / 1024, MAX_PUBLISH_BYTES / 1024 / 1024);
            return null;
        }
        String ext = extensionOf(originalName, mime);
        String key = objectKey(prefixOverride != null ? prefixOverride : cfg.prefix(), ext);
        String domain = cfg.publicBaseUrl().replaceAll("/+$", "");
        String url = domain + "/" + key;
        try {
            formUpload(cfg, key, mime, data);
        } catch (IOException e) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, "上传到七牛云失败: " + e.getMessage());
        }
        log.info("素材已上云 {} → {}", originalName, url);
        return url;
    }

    /**
     * 解析上传域名：显式 endpoint 优先；否则向七牛 UC 查询接口自动探测空间所在区域
     * （免鉴权，GET /v4/query?ak=&bucket=），拿不到再退回设置里选的区域。
     * 区域探测结果按 AK+Bucket 缓存，避免每次上传都查。
     */
    private String uploadHost(Config cfg) {
        if (!cfg.endpoint().isBlank()) {
            return cfg.endpoint().replaceAll("/+$", "");
        }
        String cacheKey = cfg.accessKey() + ":" + cfg.bucket();
        CachedHost cached = regionCache.get(cacheKey);
        if (cached != null && cached.expiresAt() > System.currentTimeMillis()) {
            return cached.host();
        }
        try {
            HttpRequest query = HttpRequest.newBuilder(URI.create(
                    "https://uc.qiniuapi.com/v4/query?ak=" + java.net.URLEncoder.encode(cfg.accessKey(), StandardCharsets.UTF_8)
                            + "&bucket=" + java.net.URLEncoder.encode(cfg.bucket(), StandardCharsets.UTF_8)))
                    .timeout(Duration.ofSeconds(10))
                    .GET()
                    .build();
            HttpResponse<String> response = http.send(query, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 200) {
                JsonNode regions = objectMapper.readTree(response.body()).path("regions");
                if (regions.isArray() && !regions.isEmpty()) {
                    JsonNode domains = regions.get(0).path("up").path("acc").path("domains");
                    for (JsonNode domain : domains) {
                        String name = domain.asText("");
                        if (name.startsWith("up-") && name.endsWith("qiniup.com")) {
                            String host = "https://" + name;
                            regionCache.put(cacheKey, new CachedHost(host,
                                    System.currentTimeMillis() + REGION_CACHE_MILLIS));
                            log.info("七牛区域自动探测成功 bucket={} → {}", cfg.bucket(), name);
                            return host;
                        }
                    }
                }
            } else {
                log.warn("七牛区域探测失败（HTTP {}）：{}，退回设置里的区域", response.statusCode(),
                        extractQiniuError(response.body()));
            }
        } catch (Exception e) {
            log.warn("七牛区域探测异常：{}，退回设置里的区域", e.getMessage());
        }
        return UPLOAD_HOSTS.getOrDefault(cfg.region(), UPLOAD_HOSTS.get("z0"));
    }

    /** 七牛表单上传：token + key + file 三段 multipart。 */
    private void formUpload(Config cfg, String key, String mime, byte[] data) throws IOException {
        String token = uploadToken(cfg, key);
        String host = uploadHost(cfg);

        String boundary = "soartv" + UUID.randomUUID().toString().replace("-", "");
        var parts = new java.io.ByteArrayOutputStream();
        addFormField(parts, boundary, "token", token);
        addFormField(parts, boundary, "key", key);
        addFormField(parts, boundary, "mimeType", mime);
        String fileName = key.substring(key.lastIndexOf('/') + 1);
        parts.writeBytes(("--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"file\"; filename=\"" + fileName + "\"\r\n"
                + "Content-Type: " + mime + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        parts.writeBytes(data);
        parts.writeBytes(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        byte[] body = parts.toByteArray();

        HttpRequest request = HttpRequest.newBuilder(URI.create(host))
                .timeout(Duration.ofMinutes(10))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArrays(java.util.List.of(body)))
                .build();
        HttpResponse<String> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BizException(ErrorCode.INTERNAL_ERROR, "上传被中断");
        }
        if (response.statusCode() != 200) {
            String detail = extractQiniuError(response.body());
            throw new BizException(ErrorCode.BAD_REQUEST, "上传到七牛云失败（HTTP " + response.statusCode() + "）: " + detail);
        }
    }

    /** PutPolicy → urlsafe base64 → HMAC-SHA1 → AK:sign:policy 形式的上传凭证。 */
    private String uploadToken(Config cfg, String key) {
        try {
            long deadline = Instant.now().getEpochSecond() + 600;
            String policy = objectMapper.writeValueAsString(Map.of(
                    "scope", cfg.bucket() + ":" + key,
                    "deadline", deadline));
            String encodedPolicy = urlsafeBase64(policy.getBytes(StandardCharsets.UTF_8));

            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(cfg.secretKey().getBytes(StandardCharsets.UTF_8), "HmacSHA1"));
            String sign = urlsafeBase64(mac.doFinal(encodedPolicy.getBytes(StandardCharsets.UTF_8)));
            return cfg.accessKey() + ":" + sign + ":" + encodedPolicy;
        } catch (Exception e) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, "生成上传凭证失败: " + e.getMessage());
        }
    }

    private void addFormField(java.io.ByteArrayOutputStream out, String boundary, String name, String value)
            throws IOException {
        out.writeBytes(("--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"" + name + "\"\r\n\r\n"
                + value + "\r\n").getBytes(StandardCharsets.UTF_8));
    }

    private String urlsafeBase64(byte[] data) {
        return Base64.getEncoder().encodeToString(data)
                .replace('+', '-').replace('/', '_');
    }

    /** 七牛错误响应是 JSON（{"error":"..."}）或 HTML，尽量抠出可读部分。 */
    private String extractQiniuError(String body) {
        if (body == null || body.isBlank()) {
            return "无响应体";
        }
        try {
            var node = objectMapper.readTree(body);
            if (node.has("error")) {
                return node.get("error").asText();
            }
        } catch (Exception ignored) {
            // 非 JSON，返回截断原文
        }
        return body.length() > 200 ? body.substring(0, 200) : body;
    }

    // ---------------- 清理：列出与删除云端对象 ----------------

    /** 云端对象：key + 体积（画布存储清理用）。 */
    public record CloudObject(String key, long bytes) {
    }

    /** 云存储是否具备清理能力（启用 + 配置齐全，缺一项就没法签名调管理接口）。 */
    public boolean canManage(Long userId) {
        Config cfg = config(userId);
        return cfg.enabled() && "qiniu".equals(cfg.provider())
                && !cfg.bucket().isBlank() && !cfg.accessKey().isBlank()
                && !cfg.secretKey().isBlank() && !cfg.publicBaseUrl().isBlank();
    }

    /** 公开访问域名（去掉末尾斜杠），云端 URL = domain + "/" + key。 */
    public String publicDomain(Long userId) {
        return config(userId).publicBaseUrl().replaceAll("/+$", "");
    }

    /** 配置里的路径前缀（只在这个前缀下删对象，避免误伤同桶其它应用的数据）。 */
    public String prefix(Long userId) {
        Config cfg = config(userId);
        return cfg.prefix() == null ? "" : cfg.prefix().replaceAll("^/+|/+$", "");
    }

    /**
     * 列出前缀下的云端对象。分页拉取，最多 max 个；配置不可用时返回空列表。
     * 管理接口走七牛 Kodo 的 rsf.qiniuapi.com/list。
     */
    public List<CloudObject> listObjects(Long userId, int max) {
        Config cfg = config(userId);
        if (!canManage(userId)) {
            return List.of();
        }
        List<CloudObject> out = new java.util.ArrayList<>();
        String marker = "";
        while (out.size() < max) {
            String query = "bucket=" + urlEncode(cfg.bucket())
                    + "&prefix=" + urlEncode(prefix(userId))
                    + "&limit=1000"
                    + (marker.isBlank() ? "" : "&marker=" + urlEncode(marker));
            try {
                HttpRequest request = HttpRequest.newBuilder(URI.create("https://rsf.qiniuapi.com/list?" + query))
                        .timeout(Duration.ofSeconds(20))
                        .header("Authorization", qboxToken(cfg, "/list", query, ""))
                        .GET().build();
                HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                JsonNode node = objectMapper.readTree(response.body());
                if (node.has("error")) {
                    log.warn("列出云端素材失败: {}", node.path("error").asText());
                    break;
                }
                int before = out.size();
                for (JsonNode item : node.path("items")) {
                    out.add(new CloudObject(item.path("key").asText(), item.path("fsize").asLong()));
                }
                marker = node.path("marker").asText("");
                if (marker.isBlank() || out.size() == before) {
                    break;
                }
            } catch (Exception e) {
                log.warn("列出云端素材失败: {}", e.getMessage());
                break;
            }
        }
        return out;
    }

    /** 批量删除云端对象，返回成功删除的条数；失败的只记日志，不抛异常。 */
    public int deleteObjects(Long userId, List<String> keys) {
        Config cfg = config(userId);
        if (!canManage(userId) || keys == null || keys.isEmpty()) {
            return 0;
        }
        int deleted = 0;
        for (int from = 0; from < keys.size(); from += 100) {
            List<String> batch = keys.subList(from, Math.min(keys.size(), from + 100));
            StringBuilder body = new StringBuilder();
            for (String key : batch) {
                if (body.length() > 0) {
                    body.append('&');
                }
                body.append("op=").append(java.net.URLEncoder.encode("/delete/" + encodedEntry(cfg.bucket(), key), StandardCharsets.UTF_8));
            }
            try {
                HttpRequest request = HttpRequest.newBuilder(URI.create("https://rs.qiniuapi.com/batch"))
                        .timeout(Duration.ofSeconds(30))
                        .header("Authorization", qboxToken(cfg, "/batch", "", body.toString()))
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                        .build();
                HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                int code = response.statusCode();
                if (code / 100 == 2) {
                    deleted += batch.size();
                } else {
                    log.warn("删除云端素材失败 status={} body={}", code, abbreviate(response.body()));
                }
            } catch (Exception e) {
                log.warn("删除云端素材失败: {}", e.getMessage());
            }
        }
        return deleted;
    }

    /** 七牛管理凭证：QBox AK:urlsafe_b64(hmacsha1(SK, path?query\nbody))。 */
    private String qboxToken(Config cfg, String path, String query, String body) {
        String signing = path + (query == null || query.isEmpty() ? "" : "?" + query) + "\n" + (body == null ? "" : body);
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(cfg.secretKey().getBytes(StandardCharsets.UTF_8), "HmacSHA1"));
            return "QBox " + cfg.accessKey() + ":" + urlsafeBase64(mac.doFinal(signing.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, "云存储签名失败: " + e.getMessage());
        }
    }

    private String encodedEntry(String bucket, String key) {
        return urlsafeBase64((bucket + ":" + key).getBytes(StandardCharsets.UTF_8));
    }

    private String urlEncode(String value) {
        return java.net.URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private String abbreviate(String body) {
        if (body == null) {
            return "";
        }
        return body.length() > 200 ? body.substring(0, 200) : body;
    }

    private String objectKey(String prefix, String ext) {
        String cleanPrefix = prefix == null ? "" : prefix.replaceAll("^/+|/+$", "");
        LocalDate now = LocalDate.now();
        String key = "%d/%02d/%s.%s".formatted(now.getYear(), now.getMonthValue(),
                UUID.randomUUID().toString().replace("-", ""), ext);
        return cleanPrefix.isEmpty() ? key : cleanPrefix + "/" + key;
    }

    private String extensionOf(String filename, String mime) {
        if (filename != null) {
            int dot = filename.lastIndexOf('.');
            if (dot > -1 && dot < filename.length() - 1) {
                String ext = filename.substring(dot + 1).toLowerCase(java.util.Locale.ROOT)
                        .replaceAll("[^a-z0-9]", "");
                if (!ext.isEmpty() && ext.length() <= 6) {
                    return ext;
                }
            }
        }
        return switch (mime == null ? "" : mime) {
            case "image/png" -> "png";
            case "image/jpeg" -> "jpg";
            case "image/webp" -> "webp";
            case "image/gif" -> "gif";
            case "video/mp4" -> "mp4";
            case "video/webm" -> "webm";
            case "video/quicktime" -> "mov";
            case "audio/mpeg" -> "mp3";
            case "audio/wav" -> "wav";
            case "audio/mp4" -> "m4a";
            case "audio/aac" -> "aac";
            default -> "bin";
        };
    }

    private boolean truthy(Object value) {
        return value instanceof Boolean b && b;
    }

    private String text(Object value, String fallback) {
        if (value == null) {
            return fallback;
        }
        String s = String.valueOf(value);
        return s.isBlank() ? fallback : s.trim();
    }
}
