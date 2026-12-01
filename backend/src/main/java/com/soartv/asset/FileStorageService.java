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

    /**
     * 允许上传的 MIME。音频一定要带上各系统/浏览器的“别名”：
     * macOS 与 Chrome 给 .wav 的是 audio/x-wav，Safari 常见 audio/wave，
     * m4a 常见 audio/x-m4a，漏一个用户就会看到「不支持的文件类型」。
     */
    private static final Set<String> ALLOWED = Set.of(
            "image/png", "image/jpeg", "image/jpg", "image/webp", "image/gif",
            "video/mp4", "video/webm", "video/quicktime", "video/x-m4v",
            "audio/mpeg", "audio/mp3", "audio/mpeg3", "audio/x-mp3",
            "audio/wav", "audio/x-wav", "audio/wave", "audio/vnd.wave", "audio/x-pn-wav",
            "audio/mp4", "audio/x-m4a", "audio/m4a", "audio/aac", "audio/x-aac",
            "audio/ogg", "audio/opus", "audio/webm", "audio/flac", "audio/x-flac",
            "audio/aiff", "audio/x-aiff");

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
        return storeInternal(file, "");
    }

    /** 资产库专用：文件单独存 library/ 子目录，与画布素材目录物理隔离。 */
    public StoredFile storeLibrary(MultipartFile file) {
        return storeInternal(file, "library/");
    }

    /** 把已有本地文件复制进资产库目录（与画布素材物理隔离，用于「存素材」）。 */
    public StoredFile copyToLibrary(Path source, String nameHint) {
        String mime = normalizeMime(null, nameHint);
        String ext = extensionOf(nameHint, mime);
        String relative = "library/" + relativePath(ext);
        Path root = root();
        Path target = root.resolve(relative).normalize();
        if (!target.startsWith(root)) {
            throw BizException.badRequest("非法文件路径");
        }
        try {
            Files.createDirectories(target.getParent());
            Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
            long size = Files.size(target);
            return announce(new StoredFile("/files/" + relative, target, size, mime,
                    nameHint == null || nameHint.isBlank() ? target.getFileName().toString() : nameHint));
        } catch (IOException e) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, "复制文件到资产库失败");
        }
    }

    private StoredFile storeInternal(MultipartFile file, String prefix) {
        if (file == null || file.isEmpty()) {
            throw BizException.badRequest("请选择要上传的文件");
        }
        if (file.getSize() > maxBytes) {
            throw new BizException(ErrorCode.PAYLOAD_TOO_LARGE, "文件超过上限 " + (maxBytes / 1024 / 1024) + " MB");
        }
        String mime = normalizeMime(file.getContentType(), file.getOriginalFilename());
        if (!ALLOWED.contains(mime)) {
            String raw = file.getContentType() == null ? "未知" : file.getContentType();
            throw BizException.badRequest("不支持的文件类型: " + raw);
        }
        String ext = extensionOf(file.getOriginalFilename(), mime);
        String relative = prefix + relativePath(ext);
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

    /**
     * 把外部地址下载到系统临时文件（不进入素材库）。
     * 云端视频做音视频处理时用：处理完由调用方删除，避免在素材目录里堆副本。
     */
    public Path downloadToTemp(String url) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofMinutes(10)).GET().build();
            HttpResponse<InputStream> response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
            if (response.statusCode() / 100 != 2) {
                throw new BizException(ErrorCode.BAD_REQUEST, "下载视频失败，状态码 " + response.statusCode());
            }
            Path tmp = Files.createTempFile("soartv-source-", ".bin");
            long size;
            try (InputStream in = response.body()) {
                size = Files.copy(in, tmp, StandardCopyOption.REPLACE_EXISTING);
            }
            if (size > maxBytes) {
                Files.deleteIfExists(tmp);
                throw new BizException(ErrorCode.PAYLOAD_TOO_LARGE, "视频超过存储上限");
            }
            return tmp;
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new BizException(ErrorCode.BAD_REQUEST, "下载视频失败: " + e.getMessage());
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

    /**
     * 统一上传 MIME。
     *
     * <p>优先认白名单里的原始值（去掉 `; charset=` 之类的参数）；认不出再按扩展名兜底——
     * 浏览器给 .wav 的可能是 audio/x-wav / audio/wave，也可能直接给
     * application/octet-stream，只按 Content-Type 判断就会误拒。
     */
    private String normalizeMime(String rawMime, String filename) {
        String mime = rawMime == null ? "" : rawMime.toLowerCase(Locale.ROOT).trim();
        int semicolon = mime.indexOf(';');
        if (semicolon > 0) {
            mime = mime.substring(0, semicolon).trim();
        }
        if (ALLOWED.contains(mime)) {
            return mime;
        }
        return switch (extensionName(filename)) {
            case "png" -> "image/png";
            case "jpg", "jpeg" -> "image/jpeg";
            case "webp" -> "image/webp";
            case "gif" -> "image/gif";
            case "mp4" -> "video/mp4";
            case "webm" -> "video/webm";
            case "mov" -> "video/quicktime";
            case "mp3" -> "audio/mpeg";
            case "wav" -> "audio/wav";
            case "m4a" -> "audio/mp4";
            case "aac" -> "audio/aac";
            case "ogg", "opus" -> "audio/ogg";
            case "flac" -> "audio/flac";
            case "aiff", "aif" -> "audio/aiff";
            default -> "";
        };
    }

    /** 从文件名取扩展名（小写、只留字母数字），取不到返回空串。 */
    private String extensionName(String filename) {
        if (filename == null) {
            return "";
        }
        int dot = filename.lastIndexOf('.');
        if (dot < 0 || dot >= filename.length() - 1) {
            return "";
        }
        String ext = filename.substring(dot + 1).toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
        return ext.length() <= 6 ? ext : "";
    }

    private String extensionOf(String filename, String mime) {
        String named = extensionName(filename);
        if (!named.isEmpty()) {
            return named;
        }
        return switch (mime) {
            case "image/png" -> "png";
            case "image/jpeg", "image/jpg" -> "jpg";
            case "image/webp" -> "webp";
            case "image/gif" -> "gif";
            case "video/mp4" -> "mp4";
            case "video/webm" -> "webm";
            case "video/quicktime" -> "mov";
            case "audio/mpeg", "audio/mp3", "audio/mpeg3", "audio/x-mp3" -> "mp3";
            case "audio/wav", "audio/x-wav", "audio/wave", "audio/vnd.wave", "audio/x-pn-wav" -> "wav";
            case "audio/mp4", "audio/x-m4a", "audio/m4a" -> "m4a";
            case "audio/aac", "audio/x-aac" -> "aac";
            case "audio/ogg", "audio/opus" -> "ogg";
            case "audio/flac", "audio/x-flac" -> "flac";
            case "audio/aiff", "audio/x-aiff" -> "aiff";
            default -> "bin";
        };
    }

    public record StoredFile(String url, Path path, long size, String mime, String originalName) {
    }
}
