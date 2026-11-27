package com.soartv.asset;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.ImageOutputStream;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Iterator;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * 画布预览用的缩略图。
 *
 * <p>生成 / 导入的图为 3840×2160、4~6MB，单张解码就要 200~500ms（实测 Chrome 上
 * 6.3MB PNG 首次解码 205ms、并发时 578ms）。画布上几十张一起铺，浏览器要把十几秒
 * 花在解码上，滚动和缩放必然一卡一卡。节点卡片只有 352px 宽，根本不需要 4K 位图，
 * 所以这里按需把原图缩到 1024 宽并落盘缓存，浏览器只下载 ~100KB 的小图。
 *
 * <p>缓存目录是素材根下的 {@code .thumbs/<宽度>/<原相对路径>}，第一次请求时生成，
 * 之后直接命中文件；原图本身很小（≤400KB）或本来就不宽于目标宽度时直接返回原文件，
 * 不为小图制造额外副本。
 */
@Service
public class ThumbnailService {

    private static final Logger log = LoggerFactory.getLogger(ThumbnailService.class);

    /** 允许的最大宽度，防止拿参数让人生成超大图。 */
    public static final int MAX_WIDTH = 1600;
    /** 默认宽度：1024 覆盖画布 2.6× 最大缩放下的 352px 卡片，仍有余量。 */
    public static final int DEFAULT_WIDTH = 1024;
    /** 原图小于这个体积就没有缩略的必要。 */
    private static final long SMALL_BYTES = 400L * 1024L;
    /** 同时只解两张 4K 图：解一张峰值 33MB 堆，多开会把服务端自己拖垮。 */
    private static final Semaphore SLOTS = new Semaphore(4);
    /** 外链图同时只下 4 个：一个画布几十张外链图同时开下会把带宽打满。 */
    private static final Semaphore REMOTE_SLOTS = new Semaphore(4);

    /** 外链图下载上限：4K PNG 约 5~10MB，留足余量但挡住超大文件。 */
    private static final long REMOTE_MAX_BYTES = 40L * 1024 * 1024;
    /** 远端图一次下载后顺手生成的档位，避免缩放时反复拉原图。 */
    private static final int[] REMOTE_STEPS = {128, 512, DEFAULT_WIDTH};

    private final FileStorageService storage;
    /** 外链图片代理下载（浏览器直接跨域拉 4.5MB 原图既慢又可能被防盗链挡）。 */
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();
    /** 同一个文件被多端同时请求时只生成一次。 */
    private final ConcurrentHashMap<String, Object> locks = new ConcurrentHashMap<>();

    /**
     * 预热队列：单线程慢慢跑，别和用户请求抢 4K 解码；队列满就丢，
     * 宁可回到「第一次访问时懒生成」，也不要把上传高峰堆成内存队列。
     */
    private final ThreadPoolExecutor warmer = new ThreadPoolExecutor(
            1, 1, 0L, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(200),
            runnable -> {
                Thread thread = new Thread(runnable, "thumb-warmer");
                thread.setDaemon(true);
                return thread;
            },
            new ThreadPoolExecutor.DiscardPolicy());

    public ThumbnailService(FileStorageService storage) {
        this.storage = storage;
    }

    /**
     * 图片一落盘（上传 / 生成结果下载 / 截帧写入）就在后台预热缩略图，
     * 用户在画布上第一次看到它时已经是现成的小图，不用再等 4K 解码。
     */
    @EventListener
    public void onMediaStored(MediaStoredEvent event) {
        String url = event.url();
        if (url == null || !url.startsWith("/files/")) {
            return;
        }
        String relative = url.substring("/files/".length());
        warmer.execute(() -> warm(relative));
    }

    /** 缩略图结果：文件、Content-Type、是否就是原图。 */
    public record Thumb(Path file, String contentType, boolean original) {
    }

    /**
     * 取（必要时生成）指定素材的缩略图。
     *
     * @param relative 相对素材根目录的路径，例如 {@code 2026/11/abc.png}
     * @return null 表示文件不存在或越界，调用方回 404
     */
    public Thumb thumbnail(String relative, int width) {
        int target = Math.max(64, Math.min(MAX_WIDTH, width <= 0 ? DEFAULT_WIDTH : width));
        Path root = storage.root();
        Path source;
        try {
            source = root.resolve(relative == null ? "" : relative).normalize();
        } catch (Exception e) {
            return null;
        }
        // 防路径穿越：解析结果必须仍留在素材目录内
        if (!source.startsWith(root) || !Files.isRegularFile(source) || !Files.isReadable(source)) {
            return null;
        }
        String name = source.getFileName().toString().toLowerCase(Locale.ROOT);
        String plainType = contentTypeOf(name);
        if (plainType == null) {
            // 视频 / 音频 / 其它：没有缩略图概念，交给静态资源处理
            return null;
        }
        try {
            if (Files.size(source) <= SMALL_BYTES) {
                return new Thumb(source, plainType, true);
            }
        } catch (IOException ignored) {
            return new Thumb(source, plainType, true);
        }
        int[] sourceSize = readSize(source);
        if (sourceSize == null || Math.max(sourceSize[0], sourceSize[1]) <= target) {
            return new Thumb(source, plainType, true);
        }
        Path cache = root.resolve(".thumbs").resolve(String.valueOf(target)).resolve(relative).normalize();
        Object lock = locks.computeIfAbsent(cache.toString(), key -> new Object());
        synchronized (lock) {
            Path jpg = sibling(cache, ".jpg");
            Path png = sibling(cache, ".png");
            try {
                if (Files.isRegularFile(jpg)) {
                    return new Thumb(jpg, "image/jpeg", false);
                }
                if (Files.isRegularFile(png)) {
                    return new Thumb(png, "image/png", false);
                }
                generateMany(source, relative, new int[]{target});
                Path file = Files.isRegularFile(sibling(cache, ".png")) ? sibling(cache, ".png") : sibling(cache, ".jpg");
                return Files.isRegularFile(file)
                        ? new Thumb(file, file.getFileName().toString().endsWith(".png") ? "image/png" : "image/jpeg", false)
                        : new Thumb(source, plainType, true);
            } catch (Exception e) {
                log.warn("生成缩略图失败 {}: {}", relative, e.getMessage());
                return new Thumb(source, plainType, true);
            } finally {
                locks.remove(cache.toString(), lock);
            }
        }
    }

    /** 画布实际会用到的档位：全览 ~128、单看节点 ~512、放大细看 ~1024。 */
    private static final int[] WARM_STEPS = {128, 256, 512, DEFAULT_WIDTH};

    /**
     * 预热：一次解码把画布常用档位都写出来。
     *
     * <p>只预热 1024 的话，用户在 16% 全览时画布要 128 档，后端还得现场再解一遍 4K 原图，
     * 几十张就是几十次白卡。多档一起生成只多几次缩放编码，成本几乎不变。
     */
    public void warm(String relative) {
        Path root = storage.root();
        Path source;
        try {
            source = root.resolve(relative == null ? "" : relative).normalize();
        } catch (Exception e) {
            return;
        }
        if (!source.startsWith(root) || !Files.isRegularFile(source) || !Files.isReadable(source)) {
            return;
        }
        String name = source.getFileName().toString().toLowerCase(Locale.ROOT);
        if (contentTypeOf(name) == null) {
            return;
        }
        try {
            if (Files.size(source) <= SMALL_BYTES) {
                return;
            }
        } catch (IOException e) {
            return;
        }
        int[] size = readSize(source);
        if (size == null) {
            return;
        }
        int longSide = Math.max(size[0], size[1]);
        java.util.List<Integer> steps = new java.util.ArrayList<>();
        for (int step : WARM_STEPS) {
            if (longSide <= step) {
                continue;
            }
            Path cache = root.resolve(".thumbs").resolve(String.valueOf(step)).resolve(relative).normalize();
            if (Files.isRegularFile(sibling(cache, ".jpg")) || Files.isRegularFile(sibling(cache, ".png"))) {
                continue;
            }
            steps.add(step);
        }
        if (steps.isEmpty()) {
            return;
        }
        try {
            generateMany(source, relative, steps.stream().mapToInt(Integer::intValue).toArray());
            log.debug("已预热缩略图 {} 档位={}", relative, steps);
        } catch (Exception e) {
            log.debug("预热缩略图失败 {}: {}", relative, e.getMessage());
        }
    }

    /** 解码一次，写出多个宽度档位。 */
    private void generateMany(Path source, String relative, int[] steps) throws IOException {
        int maxStep = 0;
        for (int step : steps) {
            maxStep = Math.max(maxStep, step);
        }
        BufferedImage decoded = decode(source, maxStep);
        if (decoded == null) {
            return;
        }
        try {
            boolean alpha = decoded.getColorModel().hasAlpha();
            Path root = storage.root();
            for (int step : steps) {
                Path cache = root.resolve(".thumbs").resolve(String.valueOf(step)).resolve(relative).normalize();
                Files.createDirectories(cache.getParent());
                Path file = sibling(cache, alpha ? ".png" : ".jpg");
                if (Files.isRegularFile(file)) {
                    continue;
                }
                writeScaled(decoded, file, step, !alpha);
            }
        } finally {
            decoded.flush();
        }
    }

    /** 读原图（按目标宽度做像素抽样，避免为了小图解整张 4K）。 */
    private BufferedImage decode(Path source, int maxWidth) throws IOException {
        SLOTS.acquireUninterruptibly();
        try (ImageInputStream in = ImageIO.createImageInputStream(source.toFile())) {
            if (in == null) {
                return null;
            }
            Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) {
                return null;
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(in, true, true);
                int sw = reader.getWidth(0);
                int sh = reader.getHeight(0);
                int sub = Math.max(1, Math.min(4, Math.min(sw, sh) / (Math.max(1, maxWidth) * 2)));
                ImageReadParam param = reader.getDefaultReadParam();
                param.setSourceSubsampling(sub, sub, 0, 0);
                return reader.read(0, param);
            } finally {
                reader.dispose();
            }
        } finally {
            SLOTS.release();
        }
    }

    /**
     * 外链图片的缩略图（画布里 52 张 imgai 之类的外链图）。
     *
     * <p>浏览器直接拉外链原图有两层代价：4~5MB 的下载与解码，还会被防盗链挡成碎图。
     * 这里由后端代下并缓存到 {@code .thumbs/remote/<URL 哈希>_<宽度>.jpg}，
     * 一次下载顺手生成 128 / 512 / 1024 三档，画布只取当前缩放对应的那一档。
     *
     * @return null 表示不是可代理的地址、下载失败或不是图片，调用方回 404（前端回退原图）
     */
    public Thumb remote(String rawUrl, int width) {
        int target = clampWidth(width);
        String url = rawUrl == null ? "" : rawUrl.trim();
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            return null;
        }
        URI uri;
        try {
            uri = URI.create(url);
        } catch (Exception e) {
            return null;
        }
        String host = uri.getHost();
        if (host == null || host.isBlank() || isPrivateHost(host)) {
            // 内网/回环地址不代下，避免被当成探测内网的跳板
            return null;
        }
        String name = sha1(url);
        Path dir = storage.root().resolve(".thumbs").resolve("remote");
        Path cached = dir.resolve(name + "_" + target + ".jpg");
        if (Files.isRegularFile(cached)) {
            return new Thumb(cached, "image/jpeg", false);
        }
        Object lock = locks.computeIfAbsent(cached.toString(), key -> new Object());
        synchronized (lock) {
            if (Files.isRegularFile(cached)) {
                return new Thumb(cached, "image/jpeg", false);
            }
            byte[] bytes;
            boolean acquired = false;
            try {
                acquired = REMOTE_SLOTS.tryAcquire(30, TimeUnit.SECONDS);
                if (!acquired) {
                    return null;
                }
                bytes = downloadRemote(url);
            } catch (Exception e) {
                log.info("外链图下载失败 {}: {}", url, e.getMessage());
                return null;
            } finally {
                if (acquired) {
                    REMOTE_SLOTS.release();
                }
            }
            if (bytes == null || bytes.length == 0) {
                return null;
            }
            BufferedImage decoded;
            try {
                decoded = ImageIO.read(new ByteArrayInputStream(bytes));
            } catch (IOException e) {
                return null;
            }
            if (decoded == null) {
                return null;
            }
            try {
                Files.createDirectories(dir);
                java.util.LinkedHashSet<Integer> steps = new java.util.LinkedHashSet<>();
                steps.add(target);
                for (int step : REMOTE_STEPS) {
                    steps.add(step);
                }
                for (int step : steps) {
                    Path file = dir.resolve(name + "_" + step + ".jpg");
                    if (!Files.isRegularFile(file)) {
                        writeScaled(decoded, file, step, true);
                    }
                }
                decoded.flush();
                return new Thumb(cached, "image/jpeg", false);
            } catch (IOException e) {
                log.warn("生成外链缩略图失败 {}: {}", url, e.getMessage());
                return null;
            } finally {
                locks.remove(cached.toString(), lock);
            }
        }
    }

    private byte[] downloadRemote(String url) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(20))
                .header("User-Agent", "SoarTV/1.0 (+canvas thumbnail)")
                .GET().build();
        HttpResponse<byte[]> response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() / 100 != 2) {
            throw new IOException("HTTP " + response.statusCode());
        }
        byte[] body = response.body();
        if (body != null && body.length > REMOTE_MAX_BYTES) {
            throw new IOException("图片超过 " + (REMOTE_MAX_BYTES / 1024 / 1024) + "MB");
        }
        return body;
    }

    /** 把已解码的图缩到目标宽度内并写盘；forceJpeg 时丢掉透明通道。 */
    private void writeScaled(BufferedImage source, Path file, int maxWidth, boolean forceJpeg) throws IOException {
        int longSide = Math.max(source.getWidth(), source.getHeight());
        double scale = longSide > 0 ? Math.min(1d, (double) maxWidth / longSide) : 1d;
        int tw = Math.max(1, (int) Math.round(source.getWidth() * scale));
        int th = Math.max(1, (int) Math.round(source.getHeight() * scale));
        boolean alpha = !forceJpeg && source.getColorModel().hasAlpha();
        BufferedImage out = new BufferedImage(tw, th, alpha ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        try {
            if (!alpha) {
                // 透明 PNG 转 JPEG 时垫底色，避免透明区域变纯黑
                g.setColor(new Color(18, 19, 23));
                g.fillRect(0, 0, tw, th);
            }
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.drawImage(source, 0, 0, tw, th, null);
        } finally {
            g.dispose();
        }
        Path tmp = Files.createTempFile(file.getParent(), "thumb", ".tmp");
        try {
            if (alpha) {
                ImageIO.write(out, "png", tmp.toFile());
            } else {
                writeJpeg(out, tmp);
            }
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    /** 限制请求宽度在 64~MAX_WIDTH。 */
    private int clampWidth(int width) {
        return Math.max(64, Math.min(MAX_WIDTH, width <= 0 ? DEFAULT_WIDTH : width));
    }

    /** 回环/内网地址不代理下载。 */
    private boolean isPrivateHost(String host) {
        String h = host.toLowerCase(Locale.ROOT);
        if (h.equals("localhost") || h.equals("::1") || h.endsWith(".local")) {
            return true;
        }
        return h.matches("^(127|10)\\.\\d+\\.\\d+\\.\\d+$")
                || h.matches("^192\\.168\\.\\d+\\.\\d+$")
                || h.matches("^172\\.(1[6-9]|2\\d|3[01])\\.\\d+\\.\\d+$")
                || h.matches("^169\\.254\\.\\d+\\.\\d+$");
    }

    private String sha1(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            byte[] hash = digest.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(text.hashCode());
        }
    }

    /** 写 JPEG（预览用，0.78 质量足够，体积比 0.84 再小两成）。 */
    private void writeJpeg(BufferedImage image, Path target) throws IOException {
        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpeg");
        if (!writers.hasNext()) {
            ImageIO.write(image, "jpg", target.toFile());
            return;
        }
        ImageWriter writer = writers.next();
        try (ImageOutputStream out = ImageIO.createImageOutputStream(target.toFile())) {
            writer.setOutput(out);
            ImageWriteParam param = writer.getDefaultWriteParam();
            if (param.canWriteCompressed()) {
                param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                param.setCompressionQuality(0.78f);
            }
            writer.write(null, new IIOImage(image, null, null), param);
        } finally {
            writer.dispose();
        }
    }

    /** 缓存路径去掉原扩展名再拼目标扩展名：{@code a/b/xxx.png} → {@code a/b/xxx.jpg}。 */
    private Path sibling(Path cache, String ext) {
        String name = cache.getFileName().toString();
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        return cache.resolveSibling(base + ext);
    }

    /** 只读文件头拿宽高，不解码整张图。 */
    private int[] readSize(Path source) {
        try (ImageInputStream in = ImageIO.createImageInputStream(source.toFile())) {
            if (in == null) {
                return null;
            }
            Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) {
                return null;
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(in, true, true);
                return new int[]{reader.getWidth(0), reader.getHeight(0)};
            } finally {
                reader.dispose();
            }
        } catch (IOException e) {
            return null;
        }
    }

    private String contentTypeOf(String name) {
        if (name.endsWith(".png")) {
            return "image/png";
        }
        if (name.endsWith(".jpg") || name.endsWith(".jpeg")) {
            return "image/jpeg";
        }
        if (name.endsWith(".webp")) {
            return "image/webp";
        }
        if (name.endsWith(".gif")) {
            return "image/gif";
        }
        return null;
    }
}
