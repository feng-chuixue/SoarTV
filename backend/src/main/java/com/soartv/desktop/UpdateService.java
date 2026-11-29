package com.soartv.desktop;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.soartv.config.UiAssetLocator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 桌面端热更新：更新前端构建产物（webui）；更新包带 soartv-backend.jar 时一并暂存，
 * 由桌面外壳在下次启动时替换安装目录里的后端 jar（重启更新后生效）。
 *
 * <p>原理：后端本来就托管前端静态资源（UiAssetLocator），热更新把新产物 zip
 * 下载解压到数据目录 ui-update/<版本>/，再把「当前生效目录」切过去——
 * 下一个请求就返回新资源，前端 location.reload() 即完成更新，全程无需重启。
 *
 * <p>更新源是一个 manifest JSON：{@code {"version":"1.0.1","notes":"...","url":"https://.../webui.zip"}}。
 * 默认指向 Gitee 仓库的 raw 地址，可用 app.update.manifest-url 覆盖。
 */
@Service
@ConditionalOnProperty(prefix = "app.desktop", name = "enabled", havingValue = "true")
public class UpdateService {

    private static final Logger log = LoggerFactory.getLogger(UpdateService.class);

    /** 默认更新源：Gitee 仓库内 deploy/update/manifest.json（发版即 git push）。 */
    public static final String DEFAULT_MANIFEST_URL =
            "https://gitee.com/mrbo_luoli/soar-tv/raw/main/deploy/update/manifest.json";

    /** 解压总量与文件数上限，防止异常包撑爆磁盘。 */
    private static final long MAX_TOTAL_BYTES = 300L * 1024 * 1024;
    private static final int MAX_FILES = 20000;
    /** 保留最近 N 个版本目录，更旧的自动清理。 */
    /**
     * 保留最近若干个版本目录。不能太少：webview 可能缓存旧 index.html 并引用旧 hash 资源，
     * 清理过早会导致这些资源 404 白屏。多留几份（每份约 600KB）作为缓存缓冲，代价可忽略。
     */
    private static final int KEEP_VERSION_DIRS = 8;

    private final RestClient rest;
    private final UiAssetLocator ui;
    private final ObjectMapper mapper;
    private final String manifestUrl;
    /** Gitee 私人令牌（私有仓库访问 raw 文件用；公开仓库留空即可）。 */
    private final String accessToken;
    public UpdateService(RestClient rest, UiAssetLocator ui, ObjectMapper mapper,
                         @Value("${app.update.manifest-url:}") String manifestUrl,
                         @Value("${app.update.token:}") String accessToken) {
        this.rest = rest;
        this.ui = ui;
        this.mapper = mapper;
        this.manifestUrl = (manifestUrl == null || manifestUrl.isBlank()) ? DEFAULT_MANIFEST_URL : manifestUrl.trim();
        this.accessToken = accessToken == null ? "" : accessToken.trim();
    }

    public record CurrentView(String version, String uiDir) {
    }

    public record CheckView(boolean updatable, String current, String latest, String notes, String url) {
    }

    public record ApplyView(boolean applied, String version, boolean backendUpdated) {
    }

    /** 当前生效的前端版本：UI 目录里 version.json 的 version 字段；没有就是 bundled。 */
    public CurrentView current() {
        return new CurrentView(readLocalVersion(), ui.dir() == null ? null : ui.dir().toString());
    }

    /** 拉取远端 manifest 并与本地版本比较。远端不可达/格式不对会抛业务异常由控制器转错误响应。 */
    public CheckView check() {
        JsonNode manifest;
        try {
            String body = authorizedGet(manifestUrl, String.class);
            manifest = mapper.readTree(body == null ? "" : body);
        } catch (Exception e) {
            throw new IllegalStateException("检查更新失败：无法获取更新清单（" + manifestUrl + "）", e);
        }
        String latest = manifest.path("version").asText("").trim();
        if (latest.isEmpty()) {
            throw new IllegalStateException("更新清单格式不正确：缺少 version 字段");
        }
        String zipUrl = firstNonBlank(manifest.path("url").asText(""), manifest.path("zipUrl").asText(""));
        if (zipUrl.isEmpty()) {
            throw new IllegalStateException("更新清单格式不正确：缺少 url 字段");
        }
        String notes = manifest.path("notes").asText("");
        String currentVersion = readLocalVersion();
        return new CheckView(isNewer(latest, currentVersion), currentVersion, latest, notes, zipUrl);
    }

    /**
     * 启动时自动检查并应用热更：重启应用就等于「更新到最新前端」，
     * 不需要用户手动点检查更新。
     *
     * <p>放后台线程跑：网络慢不能拖住启动；失败只记日志，下次启动再试。
     * 切换生效目录后前端还需要刷新一次，App 侧会轮询版本变化自动 reload。
     */
    /**
     * 注意：这里刻意不做「启动自动应用」。
     * 用户要求更新可控：启动只静默检查（前端挂红点），必须由用户点「重启更新」才会下载并重启，
     * 否则会出现「后台悄悄换掉前端、重启后行为对不上」的情况。
     */

    /** 下载 zip → 解压到 ui-update/<版本>/ → 校验 → 切换生效目录 → 清理旧版本。 */
    public ApplyView apply(CheckView check) {
        if (check == null || !check.updatable() || check.url() == null || check.url().isBlank()) {
            throw new IllegalStateException("没有可应用的更新，请先调用 check");
        }
        byte[] zip;
        try {
            zip = authorizedGet(check.url(), byte[].class);
        } catch (Exception e) {
            throw new IllegalStateException("下载更新包失败：" + e.getMessage(), e);
        }
        if (zip == null || zip.length < 1000) {
            throw new IllegalStateException("更新包为空或损坏");
        }
        if (zip.length > MAX_TOTAL_BYTES) {
            throw new IllegalStateException("更新包超过大小上限");
        }

        return applyZip(zip, check.latest());
    }

    /**
     * 解压热更包、切换生效前端目录；包里若带 soartv-backend.jar，暂存到数据目录，
     * 等下次重启时由桌面外壳替换安装目录里的后端 jar（见 main.rs 启动逻辑）。
     */
    ApplyView applyZip(byte[] zip, String version) {
        Path root = ui.overrideRoot();
        if (root == null) {
            throw new IllegalStateException("无法确定数据目录，热更新不可用");
        }
        String dirName = ("v" + version + "-" + System.currentTimeMillis()).replaceAll("[^A-Za-z0-9._-]", "_");
        Path target = root.resolve(dirName).normalize();
        Path pendingJar = null;
        boolean backendUpdated = false;
        try {
            Files.createDirectories(target);
            extractZip(zip, target);
            if (!Files.isRegularFile(target.resolve("index.html"))) {
                throw new IllegalStateException("更新包内容不完整：缺少 index.html");
            }
        } catch (IOException e) {
            deleteQuietly(target);
            throw new UncheckedIOException("解压更新包失败", e);
        } catch (RuntimeException e) {
            deleteQuietly(target);
            throw e;
        }

        // 更新包若带后端 jar：先校验体积，再挪到数据目录暂存。
        // 重启时由外壳把它复制到安装目录，替换掉旧的 soartv-backend.jar。
        try {
            Path jarInZip = target.resolve("soartv-backend.jar");
            if (Files.isRegularFile(jarInZip)) {
                long size = Files.size(jarInZip);
                if (size < 1_000_000L) {
                    throw new IllegalStateException("更新包里的后端 jar 异常（" + size + " 字节），已放弃应用");
                }
                Path dataDir = root.getParent();
                if (dataDir == null) {
                    throw new IllegalStateException("无法确定数据目录，后端热更不可用");
                }
                pendingJar = dataDir.resolve("backend-pending.jar");
                Files.move(jarInZip, pendingJar, StandardCopyOption.REPLACE_EXISTING);
                backendUpdated = true;
                log.info("热更包包含后端 jar（{} MB），已暂存待重启替换：{}", size / 1024 / 1024, pendingJar);
            }
        } catch (IOException e) {
            deleteQuietly(target);
            throw new UncheckedIOException("暂存后端 jar 失败", e);
        } catch (RuntimeException e) {
            deleteQuietly(target);
            throw e;
        }

        if (!ui.switchTo(target)) {
            deleteQuietly(target);
            if (pendingJar != null) {
                try {
                    Files.deleteIfExists(pendingJar);
                } catch (IOException ignored) {
                    // 删不掉也只是留一个待替换文件，下次更新的 jar 会覆盖它
                }
            }
            throw new IllegalStateException("切换 UI 目录失败");
        }
        cleanupOldVersions(root, dirName);
        log.info("热更新完成：{}（{}）{}", version, target, backendUpdated ? "，含后端 jar" : "");
        return new ApplyView(true, version, backendUpdated);
    }

    /**
     * 带可选令牌的 GET：私有仓库（Gitee）访问 raw 文件需要 Authorization 头。
     * 公开仓库 token 为空，等价于普通 GET。
     */
    private <T> T authorizedGet(String url, Class<T> type) {
        RestClient.RequestHeadersSpec<?> spec = rest.get().uri(URI.create(url));
        if (!accessToken.isEmpty()) {
            spec = spec.header("Authorization", "token " + accessToken);
        }
        return spec.retrieve().body(type);
    }

    private String readLocalVersion() {
        Path dir = ui.dir();
        if (dir == null) {
            return "unknown";
        }
        try {
            Path file = dir.resolve("version.json");
            if (!Files.isRegularFile(file)) {
                return "bundled";
            }
            JsonNode node = mapper.readTree(Files.readString(file, StandardCharsets.UTF_8));
            String v = node.path("version").asText("").trim();
            return v.isEmpty() ? "bundled" : v;
        } catch (Exception e) {
            return "bundled";
        }
    }

    /** 语义比较（1.2.10 > 1.2.9）；本地未知版本（bundled/dev/unknown）一律视为可更新。 */
    static boolean isNewer(String remote, String current) {
        if (remote == null || remote.isBlank()) {
            return false;
        }
        String c = current == null ? "" : current.trim().toLowerCase();
        if (c.isEmpty() || c.equals("bundled") || c.equals("dev") || c.equals("unknown")) {
            return true;
        }
        int[] a = parse(remote), b = parse(current);
        for (int i = 0; i < Math.max(a.length, b.length); i++) {
            int x = i < a.length ? a[i] : 0;
            int y = i < b.length ? b[i] : 0;
            if (x != y) {
                return x > y;
            }
        }
        return false;
    }

    private static int[] parse(String version) {
        String v = version.trim().toLowerCase();
        if (v.startsWith("v")) {
            v = v.substring(1);
        }
        String[] parts = v.split("\\.");
        List<Integer> nums = new ArrayList<>();
        for (String part : parts) {
            String digits = part.replaceAll("^\\D+", "").replaceAll("\\D.*$", "");
            nums.add(digits.isEmpty() ? 0 : Integer.parseInt(digits));
        }
        return nums.stream().mapToInt(Integer::intValue).toArray();
    }

    /** 带 zip-slip 与总量/数量上限防护的解压。 */
    private void extractZip(byte[] zip, Path target) throws IOException {
        long total = 0;
        int files = 0;
        try (ZipInputStream zin = new ZipInputStream(new java.io.ByteArrayInputStream(zip), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zin.getNextEntry()) != null) {
                if (files++ > MAX_FILES) {
                    throw new IOException("更新包文件数超限");
                }
                String name = entry.getName().replace('\\', '/');
                if (name.startsWith("/") || name.contains("..")) {
                    throw new IOException("更新包包含不安全的路径：" + name);
                }
                if (entry.isDirectory()) {
                    Files.createDirectories(target.resolve(name).normalize());
                    continue;
                }
                Path out = target.resolve(name).normalize();
                if (!out.startsWith(target)) {
                    throw new IOException("更新包包含不安全的路径：" + name);
                }
                Files.createDirectories(out.getParent());
                long size = 0;
                byte[] buf = new byte[8192];
                try (java.io.OutputStream fos = Files.newOutputStream(out)) {
                    int n;
                    while ((n = zin.read(buf)) != -1) {
                        size += n;
                        total += n;
                        if (total > MAX_TOTAL_BYTES) {
                            throw new IOException("更新包解压总量超限");
                        }
                        fos.write(buf, 0, n);
                    }
                }
                if (entry.getTime() != -1) {
                    Files.setLastModifiedTime(out, FileTime.fromMillis(entry.getTime()));
                }
            }
        }
        log.info("更新包解压完成：{} 个文件，{} bytes", files, total);
    }

    /** 只保留最近 KEEP_VERSION_DIRS 个版本目录（含刚应用的这个）。 */
    private void cleanupOldVersions(Path root, String keep) {
        try (var stream = Files.list(root)) {
            List<Path> dirs = stream
                    .filter(Files::isDirectory)
                    .sorted(Comparator.comparingLong((Path p) -> {
                        try {
                            return Files.getLastModifiedTime(p).toMillis();
                        } catch (IOException e) {
                            return 0L;
                        }
                    }).reversed())
                    .toList();
            for (int i = KEEP_VERSION_DIRS; i < dirs.size(); i++) {
                Path old = dirs.get(i);
                // 指针指向的目录不删（可能是回退目标）
                if (ui.overrideDir() != null && ui.overrideDir().normalize().equals(old.normalize())) {
                    continue;
                }
                deleteQuietly(old);
            }
        } catch (Exception e) {
            log.debug("清理旧版本目录失败（忽略）：{}", e.getMessage());
        }
    }

    private static void deleteQuietly(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (var stream = Files.walk(dir)) {
            stream.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // 清理失败不打断主流程
                }
            });
        } catch (IOException ignored) {
            // 同上
        }
    }

    private static String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) {
            return a.trim();
        }
        return b == null ? "" : b.trim();
    }
}
