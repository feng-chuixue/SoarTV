package com.soartv.project;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.soartv.asset.FileStorageService;
import com.soartv.project.entity.Canvas;
import com.soartv.project.entity.Project;
import com.soartv.asset.CloudAssetPublisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 画布导出：把一张画布的图数据和它引用到的所有素材一起打成 zip。
 *
 * <p>包结构：
 * <pre>
 * canvas.json           # format=soartv-canvas，节点里的素材地址已改写为 assets/xxx
 * assets/001-a.png      # 画布用到的图片 / 视频 / 音频
 * </pre>
 * 导入端（前端）按 canvas.json 里的 assets 清单把文件重新上传，再把 assets/xxx 换回新地址。
 */
@Service
public class CanvasExportService {

    private static final Logger log = LoggerFactory.getLogger(CanvasExportService.class);

    /** 只有这些字段才当成素材地址，提示词正文里的 URL 不会被下载。 */
    private static final Set<String> MEDIA_KEYS = Set.of(
            "url", "poster", "thumbnail", "thumb", "cover", "src", "preview", "previewUrl");
    private static final Set<String> LOCAL_PREFIXES = Set.of("/files/", "/uploads/");
    /** 单个外部素材的下载上限，防止把整个画布卡死。 */
    private static final long MAX_REMOTE_BYTES = 512L * 1024 * 1024;

    private final ProjectService projectService;
    private final FileStorageService storageService;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    /** 云存储发布器：只用来把「云端 URL」反查成本机同路径的文件，没配置时为空。 */
    private final ObjectProvider<CloudAssetPublisher> cloudPublisherProvider;

    public CanvasExportService(ProjectService projectService, FileStorageService storageService,
                              ObjectMapper objectMapper, ObjectProvider<CloudAssetPublisher> cloudPublisherProvider) {
        this.projectService = projectService;
        this.storageService = storageService;
        this.objectMapper = objectMapper;
        this.cloudPublisherProvider = cloudPublisherProvider;
    }

    /** 导出进度回调：阶段名 + 已完成 / 总数。 */
    public interface Progress {
        void update(String phase, int done, int total);
    }

    /** 按类型导出时的分类（空集合 = 全部素材）。 */
    public static final Set<String> ALL_TYPES = Set.of("image", "video", "audio");

    /** 供控制器拼下载文件名用。 */
    public String fileName(String canvasName) {
        String base = canvasName == null || canvasName.isBlank() ? "画布" : canvasName.trim();
        base = base.replaceAll("[\\\\/:*?\"<>|\\s]+", "_");
        if (base.length() > 60) {
            base = base.substring(0, 60);
        }
        // 文件名就是画布（节点）名，不拼时间戳：用户按名字找包更直观
        return base + ".soartv.zip";
    }

    /**
     * 生成压缩包并直接写进响应流。素材先写、canvas.json 最后写，
     * 这样清单里能记录每个素材的真实结果（是否下载成功、大小、mime）。
     */
    public void writeZip(Long userId, Long canvasId, OutputStream out) throws IOException {
        writeZip(userId, canvasId, out, ALL_TYPES, null);
    }

    /**
     * 生成压缩包。
     *
     * @param types  只要这些类别（image / video / audio）；空集合或全选＝全部素材。
     *               不在范围内的素材不改写地址，canvas.json 里保留原始 URL。
     * @param progress 进度回调，可为 null
     */
    public void writeZip(Long userId, Long canvasId, OutputStream out, Set<String> types, Progress progress)
            throws IOException {
        Canvas canvas = projectService.requireCanvas(userId, canvasId);
        ProjectDtos.CanvasDetail detail = projectService.getCanvas(userId, canvasId);
        Set<String> wanted = types == null || types.isEmpty() ? ALL_TYPES : types;

        Map<String, AssetRef> refs = new LinkedHashMap<>();
        // 素材文件名用节点名，重名时加 -2/-3；这张表记录每个名字用过几次
        Map<String, Integer> usedNames = new LinkedHashMap<>();
        List<Map<String, Object>> nodes = new ArrayList<>();
        for (ProjectDtos.NodeView node : detail.nodes()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("key", node.key());
            item.put("type", node.type());
            item.put("title", node.title());
            item.put("x", node.x());
            item.put("y", node.y());
            item.put("width", node.width());
            item.put("height", node.height());
            item.put("zIndex", node.zIndex());
            item.put("status", node.status());
            item.put("data", rewrite(node.data(), refs, wanted, nodeNamed(node)));
            nodes.add(item);
        }
        List<Map<String, Object>> edges = new ArrayList<>();
        for (ProjectDtos.EdgeView edge : detail.edges()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("key", edge.key());
            item.put("source", edge.source());
            item.put("target", edge.target());
            item.put("sourceHandle", edge.sourceHandle());
            item.put("targetHandle", edge.targetHandle());
            item.put("label", edge.label());
            item.put("data", edge.data());
            edges.add(item);
        }

        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.setLevel(Deflater.DEFAULT_COMPRESSION);

            int index = 0;
            int total = refs.size();
            if (progress != null) {
                progress.update("打包素材", 0, total);
            }
            for (AssetRef ref : refs.values()) {
                ref.ok = writeAsset(zip, ref, userId);
                index++;
                if (progress != null) {
                    progress.update("打包素材", index, total);
                }
            }

            Map<String, Object> manifest = new LinkedHashMap<>();
            manifest.put("format", "soartv-canvas");
            manifest.put("version", 2);
            manifest.put("projectName", projectName(userId, canvas));
            manifest.put("canvasName", canvas.getName());
            manifest.put("exportedAt", Instant.now().toString());
            manifest.put("viewport", detail.canvas().viewport());
            manifest.put("assets", refs.values().stream().map(AssetRef::toJson).toList());
            manifest.put("nodes", nodes);
            manifest.put("edges", edges);

            zip.putNextEntry(new ZipEntry("canvas.json"));
            zip.write(objectMapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(manifest));
            zip.closeEntry();
        }
        log.info("画布导出完成 canvasId={} assets={} ok={}", canvasId, refs.size(),
                refs.values().stream().filter(r -> r.ok).count());
    }

    /** 节点的展示名：标题优先，没标题用类型名。 */
    private String nodeNamed(ProjectDtos.NodeView node) {
        String title = node.title();
        if (title != null && !title.isBlank()) {
            return title.trim();
        }
        return node.type() == null ? "素材" : node.type();
    }

    private String projectName(Long userId, Canvas canvas) {
        try {
            Project project = projectService.requireProject(userId, canvas.getProjectId());
            return project.getName() == null || project.getName().isBlank() ? "导入的项目" : project.getName();
        } catch (RuntimeException e) {
            return "导入的项目";
        }
    }

    // ---------- 节点数据里的素材地址改写 ----------

    private Object rewrite(Object value, Map<String, AssetRef> refs, Set<String> wanted, String ownerName) {
        if (value instanceof Map<?, ?> raw) {
            @SuppressWarnings("unchecked")
            Map<String, Object> map = (Map<String, Object>) raw;
            for (Map.Entry<String, Object> entry : map.entrySet()) {
                Object child = entry.getValue();
                if (child instanceof String text && MEDIA_KEYS.contains(entry.getKey())) {
                    AssetRef ref = register(text, refs, wanted, ownerName);
                    if (ref != null) {
                        entry.setValue(ref.path);
                        continue;
                    }
                }
                entry.setValue(rewrite(child, refs, wanted, ownerName));
            }
            return map;
        }
        if (value instanceof List<?> list) {
            List<Object> out = new ArrayList<>(list.size());
            for (Object item : list) {
                out.add(rewrite(item, refs, wanted, ownerName));
            }
            return out;
        }
        return value;
    }

    /** 同一个地址只打包一次（多个节点/版本常复用同一张图）。 */
    private AssetRef register(String raw, Map<String, AssetRef> refs, Set<String> wanted, String ownerName) {
        String url = raw.trim();
        if (url.isEmpty() || url.startsWith("assets/") || url.startsWith("data:")) {
            return null;
        }
        boolean local = LOCAL_PREFIXES.stream().anyMatch(url::startsWith);
        boolean remote = url.startsWith("http://") || url.startsWith("https://");
        if (!local && !remote) {
            return null;
        }
        AssetRef cached = refs.get(url);
        if (cached != null) {
            return cached;
        }
        AssetRef ref = AssetRef.of(url, ownerName, refs);
        // 不在导出范围内的素材：不改写地址、不进包（canvas.json 保留原 URL）
        if (!wanted.contains(ref.kind())) {
            return null;
        }
        refs.put(url, ref);
        return ref;
    }

    // ---------- 素材写入 ----------

    /**
     * 写入一个素材。**单个素材失败绝不能把整个导出带崩**：
     * 素材可能是网络抖动、文件被删、磁盘满——一个失败就抛异常的话，
     * ZipOutputStream 会停在半个条目上，后面所有素材连带失败，
     * 用户看到的就是「进度快满时突然报错」。
     */
    private boolean writeAsset(ZipOutputStream zip, AssetRef ref, Long userId) {
        boolean entryOpened = false;
        try {
            // 顺序：本地 /files 相对路径 → 云端 URL 反查本机同路径文件 → 真下载。
            // 云端地址先查本地是因为素材生成/上传后本机通常还留着原件，
            // 直接复制比重新下载快得多，也不受网络和存储限流影响。
            Path local = localPath(ref.url);
            if (local == null) {
                local = localByCloudUrl(ref.url, userId);
            }
            if (local != null) {
                try {
                    zip.putNextEntry(new ZipEntry(ref.path));
                    entryOpened = true;
                    Files.copy(local, zip);
                    zip.closeEntry();
                    entryOpened = false;
                    ref.size = Files.size(local);
                    return true;
                } catch (Exception localError) {
                    // 本地文件在打包瞬间被删/被占用：条目已经开了就先关掉，
                    // 然后往下面走「远程下载」这条路，别因为本地副本坏了就丢素材
                    log.warn("本地素材复制失败，回退下载 url={} err={}", ref.url, localError.getMessage());
                    if (entryOpened) {
                        try {
                            zip.closeEntry();
                        } catch (Exception ignored) {
                            // 流已坏，交给外层
                        }
                        entryOpened = false;
                    }
                    if (!ref.url.startsWith("http")) {
                        return false;
                    }
                }
            }
            if (!ref.url.startsWith("http")) {
                log.warn("跳过无法定位的素材 url={}", ref.url);
                return false;
            }
            Path downloaded = download(ref);
            if (downloaded == null) {
                return false;
            }
            try {
                zip.putNextEntry(new ZipEntry(ref.path));
                entryOpened = true;
                Files.copy(downloaded, zip);
                zip.closeEntry();
                entryOpened = false;
                ref.size = Files.size(downloaded);
                return true;
            } finally {
                try {
                    Files.deleteIfExists(downloaded);
                } catch (IOException ignored) {
                    // 临时文件删不掉不影响导出结果
                }
            }
        } catch (Exception e) {
            log.warn("素材打包失败 url={} err={}", ref.url, e.getMessage());
            if (entryOpened) {
                // 条目已经开了就必须关掉，否则 zip 一直处在「半个条目」状态，
                // 后面的 putNextEntry 全部失败
                try {
                    zip.closeEntry();
                } catch (Exception ignored) {
                    // 关不上说明流已经坏了，交给外层收尾
                }
            }
            return false;
        }
    }

    /**
     * 云端 URL 反查本机文件：云端 key = 前缀 + 相对路径，本机就是 root/相对路径。
     * 例如 https://cdn/soartv/2026/12/a.png + prefix=soartv → root/2026/12/a.png。
     */
    private Path localByCloudUrl(String url, Long userId) {
        if (!url.startsWith("http")) {
            return null;
        }
        CloudAssetPublisher publisher = cloudPublisherProvider.getIfAvailable();
        if (publisher == null) {
            return null;
        }
        String domain;
        String prefix;
        try {
            domain = publisher.publicDomain(userId);
            prefix = publisher.prefix(userId);
        } catch (RuntimeException e) {
            return null;
        }
        if (domain == null || domain.isBlank() || !url.startsWith(domain)) {
            return null;
        }
        String key = url.substring(domain.length());
        int cut = key.indexOf('?');
        if (cut >= 0) {
            key = key.substring(0, cut);
        }
        key = key.replaceAll("^/+", "");
        if (!prefix.isBlank()) {
            if (!key.startsWith(prefix + "/")) {
                return null;
            }
            key = key.substring(prefix.length() + 1);
        }
        if (key.isBlank()) {
            return null;
        }
        Path root = storageService.root();
        Path path = root.resolve(key).normalize();
        if (!path.startsWith(root) || !Files.isRegularFile(path)) {
            return null;
        }
        return path;
    }

    private Path localPath(String url) {
        for (String prefix : LOCAL_PREFIXES) {
            if (!url.startsWith(prefix)) {
                continue;
            }
            Path root = storageService.root();
            Path path = root.resolve(url.substring(prefix.length())).normalize();
            if (!path.startsWith(root)) {
                return null;
            }
            return Files.isRegularFile(path) ? path : null;
        }
        return null;
    }

    /** 先落到临时文件再入包：下载失败时不会留下半截 zip 条目。 */
    private Path download(AssetRef ref) {
        Path tmp = null;
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(ref.url))
                    .timeout(Duration.ofMinutes(5))
                    .GET()
                    .build();
            HttpResponse<InputStream> response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
            if (response.statusCode() / 100 != 2) {
                try (InputStream ignored = response.body()) {
                    log.warn("素材下载失败 status={} url={}", response.statusCode(), ref.url);
                }
                return null;
            }
            String mime = response.headers().firstValue("Content-Type").orElse("");
            int semi = mime.indexOf(';');
            if (semi > 0) {
                mime = mime.substring(0, semi);
            }
            if (mime.startsWith("image/") || mime.startsWith("video/") || mime.startsWith("audio/")) {
                ref.mime = mime.trim().toLowerCase(Locale.ROOT);
            }
            long declared = response.headers().firstValueAsLong("Content-Length").orElse(-1L);
            if (declared > MAX_REMOTE_BYTES) {
                try (InputStream ignored = response.body()) {
                    log.warn("素材超过导出上限 {} bytes url={}", declared, ref.url);
                }
                return null;
            }
            tmp = Files.createTempFile("soartv-export-", ".bin");
            long total = 0;
            try (InputStream in = response.body(); OutputStream fileOut = Files.newOutputStream(tmp)) {
                byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = in.read(buffer)) > 0) {
                    total += read;
                    if (total > MAX_REMOTE_BYTES) {
                        throw new IOException("素材超过导出上限");
                    }
                    fileOut.write(buffer, 0, read);
                }
            }
            return tmp;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            deleteQuietly(tmp);
            return null;
        } catch (IOException | RuntimeException e) {
            log.warn("素材下载失败 url={} err={}", ref.url, e.getMessage());
            deleteQuietly(tmp);
            return null;
        }
    }

    private void deleteQuietly(Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // ignore
        }
    }

    /** 一个待打包素材：包内路径、原始地址、猜测的 mime，以及最终是否成功。 */
    private static final class AssetRef {
        final String path;
        final String url;
        String mime;
        long size = -1;
        boolean ok;

        private AssetRef(String path, String url, String mime) {
            this.path = path;
            this.url = url;
            this.mime = mime;
        }

        /** image / video / audio，用于按类型导出筛选。 */
        String kind() {
            if (mime == null) {
                return "image";
            }
            if (mime.startsWith("video/")) {
                return "video";
            }
            if (mime.startsWith("audio/")) {
                return "audio";
            }
            return "image";
        }

        static AssetRef of(String url, String ownerName, Map<String, AssetRef> refs) {
            String clean = url;
            int cut = clean.indexOf('?');
            if (cut >= 0) {
                clean = clean.substring(0, cut);
            }
            cut = clean.indexOf('#');
            if (cut >= 0) {
                clean = clean.substring(0, cut);
            }
            String file = clean.substring(clean.lastIndexOf('/') + 1);
            int dot = file.lastIndexOf('.');
            String ext = dot > 0 && dot < file.length() - 1
                    ? file.substring(dot + 1).toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "")
                    : "";
            if (ext.length() > 6) {
                ext = "";
            }
            if (ext.isEmpty()) {
                ext = "bin";
            }
            // 包内文件名优先用节点名（用户按节点找素材），拿不到才退回 URL 里的文件名。
            // 只用文件名的 ASCII 部分会把中文名清空，所以这里保留中文，只替换文件系统非法字符。
            String base = sanitizeName(ownerName);
            if (base.isEmpty()) {
                base = (dot > 0 ? file.substring(0, dot) : file).replaceAll("[^A-Za-z0-9_-]", "");
            }
            if (base.isEmpty()) {
                base = "asset";
            }
            if (base.length() > 60) {
                base = base.substring(0, 60);
            }
            String mime = mimeOf(ext);
            String dir = mime.startsWith("video/") ? "videos" : mime.startsWith("audio/") ? "audios" : "images";
            // 同名节点/同一节点多个素材：加序号区分，避免 zip 里出现重复条目
            String path = "assets/%s/%s.%s".formatted(dir, base, ext);
            int n = 1;
            while (pathTaken(refs, path)) {
                n++;
                path = "assets/%s/%s-%d.%s".formatted(dir, base, n, ext);
            }
            return new AssetRef(path, url, mime);
        }

        /** 包内路径是否已被占用（素材量是几十到几百，线性查足够）。 */
        private static boolean pathTaken(Map<String, AssetRef> refs, String path) {
            for (AssetRef ref : refs.values()) {
                if (ref.path.equals(path)) {
                    return true;
                }
            }
            return false;
        }

        /** 节点名转成安全的文件名：去掉路径分隔符和 Windows 非法字符，保留中文。 */
        private static String sanitizeName(String name) {
            if (name == null) {
                return "";
            }
            return name.trim()
                    .replaceAll("[\\\\/:*?\"<>|\\r\\n\\t]", "_")
                    .replaceAll("^\\.+", "")
                    .replaceAll("\\s+", " ")
                    .trim();
        }

        static String mimeOf(String ext) {
            return switch (ext.toLowerCase(Locale.ROOT)) {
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
                default -> "application/octet-stream";
            };
        }

        Map<String, Object> toJson() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("path", path);
            map.put("url", url);
            map.put("mime", mime);
            map.put("size", size);
            map.put("ok", ok);
            return map;
        }
    }
}
