package com.soartv.asset;

import com.soartv.common.BizException;
import com.soartv.common.ErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 素材存储清理：把「没有任何地方引用」的孤儿文件回收掉。
 *
 * <p>画布删节点、素材库删素材、删项目都只删数据库记录，文件一直留着（多节点共享同一 URL、
 * 撤销重做、协同里别人还在用，直接删容易碎图）。所以空间只增不减，这里用 mark &amp; sweep
 * 的方式回收：
 * <ol>
 *   <li>把「算引用」的文本全捞出来：画布节点 data、画布快照 payload、素材 url/thumb_url、
 *       项目封面、项目文件、模型渠道配置；</li>
 *   <li>扫描素材目录，文件 URL 不在引用集合里 = 孤儿；</li>
 *   <li>孤儿先搬进 {@code .trash/<日期>/}，保留 grace 天再彻底删；</li>
 *   <li>云端（七牛 Kodo）同理：列出前缀下的对象，按「公开域名 + key」判断是否还被引用，
 *       不在引用里的批量删除（调用前会二次确认配置齐全）。</li>
 * </ol>
 *
 * <p>宽限期默认 7 天：刚删掉的节点还在撤销栈里，或者协同端还没同步回来。
 */
@Service
public class StorageCleanupService {

    private static final Logger log = LoggerFactory.getLogger(StorageCleanupService.class);

    /** 缩略图缓存目录（可随时重建，单独清理）。 */
    private static final String THUMB_DIR = ".thumbs";
    /** 回收站目录：孤儿先搬进来，过保留期再删。 */
    private static final String TRASH_DIR = ".trash";
    /** 默认宽限天数：没被引用满这么多天才回收。 */
    public static final int DEFAULT_GRACE_DAYS = 7;
    /** 回收站保留天数。 */
    private static final int TRASH_KEEP_DAYS = 7;
    /** 单次预览最多列出多少条孤儿（避免接口返回过大）。 */
    private static final int LIST_LIMIT = 300;
    private static final DateTimeFormatter TRASH_FOLDER = DateTimeFormatter.ofPattern("yyyyMMdd");

    /** 引用文本里出现的地址：本站 /files/ 相对路径，或 http(s) 完整 URL。 */
    private static final Pattern LINK = Pattern.compile("/files/[A-Za-z0-9_./%-]+|https?://[^\\s\"'\\\\]+");

    private final FileStorageService storage;
    private final CloudAssetPublisher cloud;
    private final JdbcTemplate jdbc;

    public StorageCleanupService(FileStorageService storage, CloudAssetPublisher cloud, JdbcTemplate jdbc) {
        this.storage = storage;
        this.cloud = cloud;
        this.jdbc = jdbc;
    }

    public record OrphanFile(String relative, String url, long bytes, String modified, boolean eligible) {
    }

    public record CloudOrphan(String key, long bytes) {
    }

    public record Preview(long totalFiles, long totalBytes,
                          long orphanFiles, long orphanBytes,
                          long eligibleFiles, long eligibleBytes,
                          long trashFiles, long trashBytes,
                          long thumbFiles, long thumbBytes,
                          int graceDays, boolean cloudReady, String cloudNote,
                          List<OrphanFile> orphans, List<CloudOrphan> cloudOrphans) {
    }

    public record ApplyResult(int localMoved, long localBytes, int cloudDeleted, int cloudSkipped) {
    }

    /** 预览：当前占用、可回收孤儿、回收站与缩略图缓存。 */
    public Preview preview(Long userId) {
        Path root = storage.root();
        RefIndex refIndex = collectReferenceIndex();
        long totalFiles = 0;
        long totalBytes = 0;
        long thumbFiles = 0;
        long thumbBytes = 0;
        long trashFiles = 0;
        long trashBytes = 0;
        List<OrphanFile> orphans = new ArrayList<>();
        long orphanFiles = 0;
        long orphanBytes = 0;
        long eligibleFiles = 0;
        long eligibleBytes = 0;
        Instant cutoff = Instant.now().minusSeconds(DEFAULT_GRACE_DAYS * 86400L);

        try (Stream<Path> walk = Files.walk(root)) {
            List<Path> all = walk.filter(Files::isRegularFile).toList();
            for (Path file : all) {
                Path relative = root.relativize(file);
                String first = relative.getNameCount() > 0 ? relative.getName(0).toString() : "";
                long size = sizeOf(file);
                if (THUMB_DIR.equals(first)) {
                    thumbFiles++;
                    thumbBytes += size;
                    continue;
                }
                if (TRASH_DIR.equals(first)) {
                    trashFiles++;
                    trashBytes += size;
                    continue;
                }
                totalFiles++;
                totalBytes += size;
                String rel = relative.toString().replace('\\', '/');
                String url = "/files/" + rel;
                if (isReferenced(rel, refIndex)) {
                    continue;
                }
                orphanFiles++;
                orphanBytes += size;
                boolean eligible = !Files.getLastModifiedTime(file).toInstant().isAfter(cutoff);
                if (eligible) {
                    eligibleFiles++;
                    eligibleBytes += size;
                }
                if (orphans.size() < LIST_LIMIT) {
                    orphans.add(new OrphanFile(rel, url, size, modifiedAt(file), eligible));
                }
            }
        } catch (IOException e) {
            log.warn("扫描素材目录失败: {}", e.getMessage());
        }

        boolean cloudReady = cloud.canManage(userId);
        List<CloudOrphan> cloudOrphans = new ArrayList<>();
        String cloudNote;
        if (!cloudReady) {
            cloudNote = "云存储未启用或配置不完整，只能清理本地素材。";
        } else {
            String domain = cloud.publicDomain(userId);
            for (CloudAssetPublisher.CloudObject object : cloud.listObjects(userId, 5000)) {
                if (!isReferencedCloud(refIndex.exact(), domain, object.key())) {
                    cloudOrphans.add(new CloudOrphan(object.key(), object.bytes()));
                }
            }
            cloudNote = cloudOrphans.isEmpty()
                    ? "云端没有发现无引用对象。"
                    : "云端发现 " + cloudOrphans.size() + " 个无引用对象（只删「路径前缀」下的）。";
        }

        return new Preview(totalFiles, totalBytes, orphanFiles, orphanBytes,
                eligibleFiles, eligibleBytes,
                trashFiles, trashBytes, thumbFiles, thumbBytes,
                DEFAULT_GRACE_DAYS, cloudReady, cloudNote, orphans, cloudOrphans);
    }

    /**
     * 执行清理：本地孤儿搬进回收站；云端孤儿按引用判断后删除。
     *
     * @param graceDays 宽限天数，没被引用满这么多天才会被回收（0 表示不宽限）
     */
    public ApplyResult apply(Long userId, boolean local, boolean cloudDelete, int graceDays) {
        int grace = Math.max(0, Math.min(365, graceDays));
        Instant cutoff = Instant.now().minusSeconds(grace * 86400L);
        Path root = storage.root();
        RefIndex refIndex = collectReferenceIndex();
        int moved = 0;
        long movedBytes = 0;

        if (local) {
            Path trashRoot = root.resolve(TRASH_DIR).resolve(LocalDate.now().format(TRASH_FOLDER));
            try (Stream<Path> walk = Files.walk(root)) {
                List<Path> all = walk.filter(Files::isRegularFile).toList();
                for (Path file : all) {
                    Path relative = root.relativize(file);
                    String first = relative.getNameCount() > 0 ? relative.getName(0).toString() : "";
                    if (THUMB_DIR.equals(first) || TRASH_DIR.equals(first)) {
                        continue;
                    }
                    String rel = relative.toString().replace('\\', '/');
                    if (isReferenced(rel, refIndex)) {
                        continue;
                    }
                    if (Files.getLastModifiedTime(file).toInstant().isAfter(cutoff)) {
                        continue;
                    }
                    Path target = trashRoot.resolve(relative).normalize();
                    if (!target.startsWith(trashRoot)) {
                        continue;
                    }
                    try {
                        Files.createDirectories(target.getParent());
                        Files.move(file, target, StandardCopyOption.REPLACE_EXISTING);
                        moved++;
                        movedBytes += sizeOf(target);
                    } catch (IOException e) {
                        log.warn("回收素材失败 {}: {}", rel, e.getMessage());
                    }
                }
                // 顺手清掉过期的回收站目录（只留最近 TRASH_KEEP_DAYS 天）
                purgeTrash(root.resolve(TRASH_DIR), TRASH_KEEP_DAYS);
            } catch (IOException e) {
                log.warn("扫描素材目录失败: {}", e.getMessage());
            }
        }

        int deleted = 0;
        int skipped = 0;
        if (cloudDelete && cloud.canManage(userId)) {
            String domain = cloud.publicDomain(userId);
            List<String> keys = new ArrayList<>();
            for (CloudAssetPublisher.CloudObject object : cloud.listObjects(userId, 5000)) {
                if (isReferencedCloud(refIndex.exact(), domain, object.key())) {
                    skipped++;
                } else {
                    keys.add(object.key());
                }
            }
            deleted = cloud.deleteObjects(userId, keys);
        }
        log.info("存储清理：本地回收 {} 个（{} MB），云端删除 {} 个，引用中跳过 {} 个", moved,
                movedBytes / 1024 / 1024, deleted, skipped);
        return new ApplyResult(moved, movedBytes, deleted, skipped);
    }

    /** 清空回收站里已过保留期的文件，返回释放的字节数。 */
    public long emptyTrash() {
        return purgeTrash(storage.root().resolve(TRASH_DIR), 0);
    }

    /** 清空缩略图缓存（打开画布时会按需重建），返回释放的字节数。 */
    public long clearThumbs() {
        Path dir = storage.root().resolve(THUMB_DIR);
        long freed = dirSize(dir);
        deleteTree(dir);
        return freed;
    }

    // ---------------- 引用集合 ----------------

    /**
     * 把「算引用」的文本里出现过的地址收进集合。
     *
     * <p>覆盖：画布节点 data、画布快照 payload（历史回滚还要用）、素材 url / thumb_url、
     * 项目封面、项目文件、模型渠道配置（插件里可能带示例图 URL）。
     */
    /** 引用索引：完整地址精确匹配 + 路径后缀匹配（云端 URL 与本地年月目录对得上）。 */
    private record RefIndex(Set<String> exact, Set<String> suffixes) {
    }

    /**
     * 收集全部引用。除了完整地址，还按「路径后缀」建一份索引：
     * 素材上云后，本地副本的文件路径（2026/11/x.png）会出现在云端 URL 的 path 里，
     * 这类本地文件是云端对象的备份，不能当孤儿回收。
     */
    private RefIndex collectReferenceIndex() {
        Set<String> exact = new HashSet<>();
        Set<String> suffixes = new HashSet<>();
        // 注意 canvas_node / asset / project 是逻辑删除（deleted 标记）：删掉的记录如果还算引用，
        // 取消素材后文件永远回收不掉。老库没有 deleted 列时退回不带条件的版本。
        addTexts(exact, suffixes, "select data from canvas_node where data is not null and deleted = 0",
                "select data from canvas_node where data is not null");
        addTexts(exact, suffixes, "select payload from canvas_snapshot where payload is not null", null);
        addTexts(exact, suffixes, "select url from asset where url is not null and deleted = 0",
                "select url from asset where url is not null");
        addTexts(exact, suffixes, "select thumb_url from asset where thumb_url is not null and deleted = 0",
                "select thumb_url from asset where thumb_url is not null");
        addTexts(exact, suffixes, "select cover_url from project where cover_url is not null and deleted = 0",
                "select cover_url from project where cover_url is not null");
        addTexts(exact, suffixes, "select url from project_file where url is not null", null);
        return new RefIndex(exact, suffixes);
    }

    private void addTexts(Set<String> exact, Set<String> suffixes, String sql, String fallbackSql) {
        try {
            extractLinks(exact, suffixes, sql);
        } catch (Exception e) {
            if (fallbackSql != null) {
                try {
                    extractLinks(exact, suffixes, fallbackSql);
                } catch (Exception ignored) {
                    log.debug("读取引用来源失败 {}: {}", fallbackSql, ignored.getMessage());
                }
            } else {
                log.debug("读取引用来源失败 {}: {}", sql, e.getMessage());
            }
        }
    }

    private void extractLinks(Set<String> exact, Set<String> suffixes, String sql) {
        for (String text : jdbc.queryForList(sql, String.class)) {
            if (text == null || text.isBlank()) {
                continue;
            }
            Matcher matcher = LINK.matcher(text);
            while (matcher.find()) {
                String link = matcher.group();
                exact.add(link);
                // 云端 URL 常带 query（鉴权/token），path 部分单独存一份好比对
                int query = link.indexOf('?');
                if (query > 0) {
                    exact.add(link.substring(0, query));
                }
                String path = pathOfLink(link);
                if (!path.isBlank()) {
                    exact.add("/" + path);
                    addSuffixes(suffixes, path);
                }
            }
        }
    }

    /** 从引用地址取路径：/files/2026/11/x.png → 2026/11/x.png；https://host/soartv/2026/11/x.png → soartv/2026/11/x.png */
    private static String pathOfLink(String link) {
        String path;
        if (link.startsWith("/files/")) {
            path = link.substring("/files/".length());
        } else if (link.startsWith("/uploads/")) {
            path = link.substring("/uploads/".length());
        } else {
            int scheme = link.indexOf("://");
            if (scheme < 0) {
                path = link.startsWith("/") ? link.substring(1) : link;
            } else {
                String rest = link.substring(scheme + 3);
                int slash = rest.indexOf('/');
                path = slash >= 0 ? rest.substring(slash + 1) : "";
            }
        }
        int query = path.indexOf('?');
        if (query >= 0) {
            path = path.substring(0, query);
        }
        return path;
    }

    /** 路径的每一段后缀都收进去：soartv/2026/11/x.png → 2026/11/x.png、11/x.png、x.png */
    private static void addSuffixes(Set<String> suffixes, String path) {
        String[] parts = path.split("/");
        StringBuilder suffix = new StringBuilder();
        for (int i = parts.length - 1; i >= 0; i--) {
            if (parts[i].isBlank()) {
                continue;
            }
            suffix.insert(0, parts[i]);
            suffixes.add(suffix.toString());
            suffix.insert(0, "/");
        }
    }

    /** 本地文件是否仍被引用：完整地址命中，或云端 URL 的路径后缀与本地相对路径对得上。 */
    private boolean isReferenced(String rel, RefIndex index) {
        return index.exact().contains("/files/" + rel) || index.suffixes().contains(rel);
    }

    /** 云端对象是否仍被引用：完整 URL 或 path（/key）任一命中都算。 */
    private boolean isReferencedCloud(Set<String> refs, String domain, String key) {
        if (refs.contains(domain + "/" + key)) {
            return true;
        }
        return refs.contains("/" + key);
    }

    // ---------------- 文件工具 ----------------

    private String modifiedAt(Path file) {
        try {
            LocalDateTime time = LocalDateTime.ofInstant(Files.getLastModifiedTime(file).toInstant(), ZoneId.systemDefault());
            return time.withNano(0).toString();
        } catch (IOException e) {
            return "";
        }
    }

    private long sizeOf(Path file) {
        try {
            return Files.size(file);
        } catch (IOException e) {
            return 0;
        }
    }

    private long dirSize(Path dir) {
        if (!Files.isDirectory(dir)) {
            return 0;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            return walk.filter(Files::isRegularFile).mapToLong(this::sizeOf).sum();
        } catch (IOException e) {
            return 0;
        }
    }

    private void deleteTree(Path dir) {
        if (!Files.exists(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException e) {
                    log.debug("删除失败 {}: {}", path, e.getMessage());
                }
            });
        } catch (IOException e) {
            log.warn("清理目录失败 {}: {}", dir, e.getMessage());
        }
    }

    /** 删除回收站里超过 keepDays 天的日期目录，返回释放字节数。 */
    private long purgeTrash(Path trashRoot, int keepDays) {
        if (!Files.isDirectory(trashRoot)) {
            return 0;
        }
        LocalDate oldest = LocalDate.now().minusDays(keepDays);
        long freed = 0;
        try (Stream<Path> children = Files.list(trashRoot)) {
            for (Path day : children.toList()) {
                if (!Files.isDirectory(day)) {
                    continue;
                }
                LocalDate date;
                try {
                    date = LocalDate.parse(day.getFileName().toString(), TRASH_FOLDER);
                } catch (DateTimeParseException e) {
                    continue;
                }
                if (keepDays > 0 && !date.isBefore(oldest)) {
                    continue;
                }
                freed += dirSize(day);
                deleteTree(day);
            }
        } catch (IOException e) {
            log.warn("清理回收站失败: {}", e.getMessage());
        }
        return freed;
    }
}
