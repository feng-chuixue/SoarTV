package com.soartv.asset;

import com.soartv.common.BizException;
import com.soartv.common.ErrorCode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

@Service
public class FileStorageService {

    private static final Set<String> ALLOWED = Set.of(
            "image/png", "image/jpeg", "image/webp", "image/gif",
            "video/mp4", "video/webm", "video/quicktime",
            "audio/mpeg", "audio/wav", "audio/mp4", "audio/aac");

    private final StorageLocation location;
    private final long maxBytes;
    /** 图片落盘后广播，让缩略图在后台预热；字段注入避免与 ThumbnailService 形成构造环。 */
    private final ApplicationEventPublisher events;
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NORMAL).build();

    public FileStorageService(StorageLocation location,
                              @Value("${app.storage.max-bytes:209715200}") long maxBytes,
                              ApplicationEventPublisher events) {
        this.location = location;
        this.maxBytes = maxBytes;
        this.events = events;
    }

    /**
     * 图片写完后广播一次 {@link MediaStoredEvent}，让缩略图在后台线程生成。
     * 事件是同步派发给监听器的，但监听器只做 submit，所以不会拖慢上传 / 生成响应。
     */
    private StoredFile announce(StoredFile stored) {
        if (stored.mime() != null && stored.mime().toLowerCase(Locale.ROOT).startsWith("image/")) {
            events.publishEvent(new MediaStoredEvent(stored.url(), stored.mime()));
        }
        return stored;
    }

    /** 始终返回当前生效目录；设置页切换后无需重启，上传与静态读取都走这里。 */
    public Path root() {
        return location.current();
    }

    public StoredFile store(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw BizException.badRequest("请选择要上传的文件");
        }
        if (file.getSize() > maxBytes) {
            throw new BizException(ErrorCode.PAYLOAD_TOO_LARGE, "文件超过上限 " + (maxBytes / 1024 / 1024) + " MB");
        }
        String mime = file.getContentType() == null ? "" : file.getContentType().toLowerCase(Locale.ROOT);
        if (!ALLOWED.contains(mime)) {
            throw BizException.badRequest("不支持的文件类型: " + mime);
        }
        String ext = extensionOf(file.getOriginalFilename(), mime);
        String relative = relativePath(ext);
        Path root = root();
        Path target = root.resolve(relative).normalize();
        if (!target.startsWith(root)) {
            throw BizException.badRequest("非法文件路径");
        }
        try {
            Files.createDirectories(target.getParent());
            try (InputStream in = file.getInputStream()) {
                Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, "保存文件失败");
        }
        return announce(new StoredFile("/files/" + relative, target, file.getSize(), mime,
                file.getOriginalFilename() == null ? "未命名" : file.getOriginalFilename()));
    }

    /** 下载生成结果到本地，避免第三方临时链接过期。 */
    public StoredFile download(String url, String fallbackName) {
        return download(url, java.util.Map.of(), fallbackName);
    }

    /** 部分渠道的下载地址需要鉴权头（例如 OpenAI 视频内容接口）。 */
    public StoredFile download(String url, java.util.Map<String, String> headers, String fallbackName) {
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofMinutes(10)).GET();
            if (headers != null) {
                headers.forEach(builder::header);
            }
            HttpRequest request = builder.build();
            HttpResponse<InputStream> response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
            if (response.statusCode() / 100 != 2) {
                throw new BizException(ErrorCode.BAD_REQUEST, "下载生成结果失败，状态码 " + response.statusCode());
            }
            String mime = response.headers().firstValue("Content-Type").orElse("application/octet-stream");
            String ext = extensionOf(fallbackName, mime);
            String relative = relativePath(ext);
            Path root = root();
            Path target = root.resolve(relative).normalize();
            if (!target.startsWith(root)) {
                throw BizException.badRequest("非法文件路径");
            }
            Files.createDirectories(target.getParent());
            long size;
            try (InputStream in = response.body()) {
                size = Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
            }
            if (size > maxBytes) {
                Files.deleteIfExists(target);
                throw new BizException(ErrorCode.PAYLOAD_TOO_LARGE, "生成结果超过存储上限");
            }
            return announce(new StoredFile("/files/" + relative, target, size, mime, fallbackName));
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new BizException(ErrorCode.BAD_REQUEST, "下载生成结果失败: " + e.getMessage());
        }
    }

    public StoredFile writeBytes(byte[] data, String ext, String mime, String name) {
        if (data == null || data.length == 0) {
            throw BizException.badRequest("生成结果为空");
        }
        if (data.length > maxBytes) {
            throw new BizException(ErrorCode.PAYLOAD_TOO_LARGE, "生成结果超过存储上限");
        }
        String relative = relativePath(ext);
        Path root = root();
        Path target = root.resolve(relative).normalize();
        if (!target.startsWith(root)) {
            throw BizException.badRequest("非法文件路径");
        }
        try {
            Files.createDirectories(target.getParent());
            Files.write(target, data);
        } catch (IOException e) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, "写入生成结果失败");
        }
        return announce(new StoredFile("/files/" + relative, target, data.length, mime, name));
    }

    private String relativePath(String ext) {        LocalDate now = LocalDate.now();
        return "%d/%02d/%s.%s".formatted(now.getYear(), now.getMonthValue(),
                UUID.randomUUID().toString().replace("-", ""), ext);
    }

    private String extensionOf(String filename, String mime) {
        if (filename != null) {
            int dot = filename.lastIndexOf('.');
            if (dot > -1 && dot < filename.length() - 1) {
                String ext = filename.substring(dot + 1).toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
                if (!ext.isEmpty() && ext.length() <= 6) {
                    return ext;
                }
            }
        }
        return switch (mime) {
            case "image/png" -> "png";
            case "image/jpeg" -> "jpg";
            case "image/webp" -> "webp";
            case "video/mp4" -> "mp4";
            case "video/webm" -> "webm";
            case "audio/mpeg" -> "mp3";
            case "audio/wav" -> "wav";
            default -> "bin";
        };
    }

    public record StoredFile(String url, Path path, long size, String mime, String originalName) {
    }
}
