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
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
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

    private final FileStorageService storage;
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
        warmer.execute(() -> {
            try {
                thumbnail(relative, DEFAULT_WIDTH);
            } catch (Exception e) {
                log.debug("预热缩略图失败 {}: {}", relative, e.getMessage());
            }
        });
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
                Thumb created = generate(source, cache, target);
                return created == null ? new Thumb(source, plainType, true) : created;
            } catch (Exception e) {
                log.warn("生成缩略图失败 {}: {}", relative, e.getMessage());
                return new Thumb(source, plainType, true);
            } finally {
                locks.remove(cache.toString(), lock);
            }
        }
    }

    private Thumb generate(Path source, Path cache, int target) throws IOException {
        BufferedImage decoded;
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
                // 只需要 1024：让解码器直接按 1/N 采样读，比全量解 4K 再缩快好几倍
                int sub = Math.max(1, Math.min(4, Math.min(sw, sh) / (target * 2)));
                ImageReadParam param = reader.getDefaultReadParam();
                param.setSourceSubsampling(sub, sub, 0, 0);
                decoded = reader.read(0, param);
            } finally {
                reader.dispose();
            }
        } finally {
            SLOTS.release();
        }
        if (decoded == null) {
            return null;
        }
        int longSide = Math.max(decoded.getWidth(), decoded.getHeight());
        double scale = longSide > 0 ? Math.min(1d, (double) target / longSide) : 1d;
        int tw = Math.max(1, (int) Math.round(decoded.getWidth() * scale));
        int th = Math.max(1, (int) Math.round(decoded.getHeight() * scale));
        boolean alpha = decoded.getColorModel().hasAlpha();
        BufferedImage out = new BufferedImage(tw, th, alpha ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.drawImage(decoded, 0, 0, tw, th, null);
        } finally {
            g.dispose();
        }
        decoded.flush();

        Path file = sibling(cache, alpha ? ".png" : ".jpg");
        Files.createDirectories(file.getParent());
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
        return new Thumb(file, alpha ? "image/png" : "image/jpeg", false);
    }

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
                param.setCompressionQuality(0.84f);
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
