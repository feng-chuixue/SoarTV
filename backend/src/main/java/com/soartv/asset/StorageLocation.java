package com.soartv.asset;

import com.soartv.common.BizException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * 本地素材目录的单一来源。
 *
 * <p>默认取 app.storage.dir（桌面端由 SOARTV_DATA_DIR/uploads 决定）；用户在设置页改过目录后，
 * 绝对路径写进数据目录的 storage-dir.txt，重启时自动沿用。切换时只复制旧素材到新目录，
 * 旧目录保留不删，避免误操作造成不可逆的数据丢失。
 */
@Service
public class StorageLocation {

    private static final Logger log = LoggerFactory.getLogger(StorageLocation.class);
    private static final String CONFIG_FILE = "storage-dir.txt";

    private final Path dataDir;
    private final Path configFile;
    private volatile Path current;
    private final Object lock = new Object();

    public StorageLocation(@Value("${app.storage.dir:./uploads}") String defaultDir) {
        String configured = System.getenv("SOARTV_DATA_DIR");
        if (configured == null || configured.isBlank()) {
            configured = Paths.get(System.getProperty("user.home"), ".soartv").toString();
        }
        this.dataDir = Paths.get(configured).toAbsolutePath().normalize();
        this.configFile = this.dataDir.resolve(CONFIG_FILE);

        Path initial = Paths.get(defaultDir).toAbsolutePath().normalize();
        try {
            if (Files.isRegularFile(configFile)) {
                String saved = Files.readString(configFile, StandardCharsets.UTF_8).trim();
                if (!saved.isEmpty()) {
                    initial = Paths.get(expandHome(saved)).toAbsolutePath().normalize();
                }
            }
        } catch (Exception e) {
            log.warn("读取本地素材目录配置失败，继续使用默认目录 {}: {}", initial, e.getMessage());
        }
        this.current = createDir(initial);
    }

    public Path current() {
        return current;
    }

    public Path configFile() {
        return configFile;
    }

    /**
     * 切换当前素材目录。先复制到新目录，再落盘配置并切换内存指针；旧目录始终保留。
     *
     * @return 实际复制的文件数与字节数
     */
    public StorageDirChange changeTo(String rawPath) {
        if (rawPath == null || rawPath.isBlank()) {
            throw BizException.badRequest("请填写本地目录");
        }
        Path target;
        try {
            target = Paths.get(expandHome(rawPath.trim())).toAbsolutePath().normalize();
        } catch (Exception e) {
            throw BizException.badRequest("目录格式不正确");
        }

        synchronized (lock) {
            Path old = current;
            if (target.equals(old)) {
                return new StorageDirChange(old.toString(), 0, 0);
            }
            validate(target, old);
            Path prepared = createDir(target);

            CopyResult copied;
            try {
                copied = copyTree(old, prepared);
            } catch (IOException e) {
                throw new BizException(com.soartv.common.ErrorCode.INTERNAL_ERROR,
                        "复制已有素材失败：" + e.getMessage());
            }

            try {
                persist(prepared);
            } catch (IOException e) {
                throw new BizException(com.soartv.common.ErrorCode.INTERNAL_ERROR,
                        "保存目录配置失败：" + e.getMessage());
            }
            current = prepared;
            log.info("本地素材目录已切换：{} → {}（复制 {} 个文件）", old, prepared, copied.files());
            return new StorageDirChange(prepared.toString(), copied.files(), copied.bytes());
        }
    }

    private void validate(Path target, Path old) {
        if (target.equals(old) || target.startsWith(old) || old.startsWith(target)) {
            throw BizException.badRequest("新目录不能与当前目录相同或互相包含");
        }
        if (target.equals(dataDir)) {
            throw BizException.badRequest("不要把素材目录设成应用数据根目录");
        }
        Path db = dataDir.resolve("db");
        Path updates = dataDir.resolve("ui-update");
        if (target.startsWith(db) || target.startsWith(updates)) {
            throw BizException.badRequest("数据库和热更新目录不能作为素材目录");
        }
        if (Files.exists(target) && !Files.isDirectory(target)) {
            throw BizException.badRequest("目标路径已存在且不是文件夹");
        }
    }

    private Path createDir(Path dir) {
        try {
            Files.createDirectories(dir);
            Path probe = dir.resolve(".soartv-write-test-" + UUID.randomUUID());
            Files.write(probe, new byte[0]);
            Files.deleteIfExists(probe);
            return dir;
        } catch (IOException e) {
            throw BizException.badRequest("目录不可写：" + dir + "（" + e.getMessage() + "）");
        }
    }

    private void persist(Path dir) throws IOException {
        Files.createDirectories(configFile.getParent());
        Path tmp = configFile.resolveSibling(CONFIG_FILE + ".tmp");
        Files.writeString(tmp, dir.toString(), StandardCharsets.UTF_8);
        try {
            Files.move(tmp, configFile, StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, configFile, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private CopyResult copyTree(Path from, Path to) throws IOException {
        if (!Files.isDirectory(from)) {
            return new CopyResult(0, 0);
        }
        long files = 0;
        long bytes = 0;
        try (Stream<Path> walk = Files.walk(from)) {
            // .thumbs 是按当前目录缓存出来的预览图，换目录后会自动重建，不必跟着搬家
            List<Path> sources = walk
                    .filter(Files::isRegularFile)
                    .filter(path -> !isThumbCache(from, path))
                    .toList();
            for (Path source : sources) {
                Path relative = from.relativize(source);
                Path dest = to.resolve(relative).normalize();
                if (!dest.startsWith(to)) {
                    throw new IOException("非法相对路径：" + relative);
                }
                Files.createDirectories(dest.getParent());
                long size = Files.size(source);
                Files.copy(source, dest, StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.COPY_ATTRIBUTES);
                files++;
                bytes += size;
            }
        }
        return new CopyResult(files, bytes);
    }

    private boolean isThumbCache(Path root, Path file) {
        Path relative = root.relativize(file);
        return relative.getNameCount() > 1 && ".thumbs".equals(relative.getName(0).toString());
    }

    private String expandHome(String path) {
        return path.startsWith("~") ? System.getProperty("user.home") + path.substring(1) : path;
    }

    public record StorageDirChange(String path, long filesCopied, long bytesCopied) {
    }

    private record CopyResult(long files, long bytes) {
    }
}
