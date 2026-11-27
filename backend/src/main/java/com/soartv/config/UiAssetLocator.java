package com.soartv.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/**
 * 前端构建产物（frontend/dist）的位置。找不到就是没开主机模式，只提供 API。
 *
 * <p>解析顺序：
 * <ol>
 *   <li>热更新覆盖目录（数据目录 ui-update/ 下 current.txt 指向的版本目录，含 index.html 才生效）；
 *   <li>显式配置（app.ui.dir / UI_DIR 环境变量）；
 *   <li>开发习惯位置（../frontend/dist、frontend/dist）。
 * </ol>
 *
 * <p>{@link #dir()} 返回的是 volatile 的「当前生效目录」，热更新流程会在运行中切换它，
 * 所以静态资源解析必须每次请求都取一次（见 StaticResourceConfig）。
 */
@Component
public class UiAssetLocator {

    private static final Logger log = LoggerFactory.getLogger(UiAssetLocator.class);
    private static final Pattern BUILT_AT = Pattern.compile("\"builtAt\"\\s*:\\s*\"([^\"]+)\"");

    /** 指针文件名：内容是 ui-update/ 下某个版本目录名。 */
    public static final String POINTER_FILE = "current.txt";

    private final Path bundledDir;
    private final Path overrideRoot;

    /** 当前生效的 UI 目录（volatile：热更新切目录时无需加锁，读多写少）。 */
    private volatile Path current;

    public UiAssetLocator(@Value("${app.ui.dir:}") String configured) {
        this.bundledDir = resolveBundled(configured);
        this.overrideRoot = resolveOverrideRoot();
        Path override = overrideDir();
        // 覆盖安装后，数据目录里的旧热更新版本不能盖掉新 dmg 自带的前端。
        // 两边都有 version.json 时按 builtAt 取新；任一边没有就维持原来的「热更新优先」。
        if (isNewer(bundledDir, override)) {
            this.current = bundledDir;
            log.info("包内前端比热更新版本更新，已忽略旧覆盖目录：{} > {}", bundledDir, override);
        } else {
            this.current = firstValid(override, bundledDir);
        }
    }

    /** 当前生效的含 index.html 的目录；没找到时为 null。 */
    public Path dir() {
        return current;
    }

    public Path indexHtml() {
        Path dir = current;
        return dir == null ? null : dir.resolve("index.html");
    }

    public boolean available() {
        return current != null;
    }

    /** 热更新覆盖目录的根（<数据目录>/ui-update）；判断不出数据目录时为 null。 */
    public Path overrideRoot() {
        return overrideRoot;
    }

    /**
     * 切换到新目录（热更新生效点）：校验 index.html 存在 → 换 volatile 引用 → 写指针文件。
     * 指针写失败只影响下次启动（会回退到包内版本），不影响本次已切换的内存状态。
     *
     * @return 是否切换成功
     */
    public boolean switchTo(Path newDir) {
        if (newDir == null || !Files.isRegularFile(newDir.resolve("index.html"))) {
            return false;
        }
        Path normalized = newDir.toAbsolutePath().normalize();
        this.current = normalized;
        if (overrideRoot != null) {
            try {
                Files.createDirectories(overrideRoot);
                Path pointer = overrideRoot.resolve(POINTER_FILE);
                Path tmp = overrideRoot.resolve(POINTER_FILE + ".tmp");
                Files.writeString(tmp, normalized.getFileName().toString(), StandardCharsets.UTF_8);
                Files.move(tmp, pointer, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (Exception e) {
                return true; // 内存中已生效；指针落盘失败下次启动回退包内版本
            }
        }
        return true;
    }

    /** 当前指针指向的覆盖目录（含 index.html 才返回），没有则 null。 */
    public Path overrideDir() {
        if (overrideRoot == null) {
            return null;
        }
        try {
            Path pointer = overrideRoot.resolve(POINTER_FILE);
            if (!Files.isRegularFile(pointer)) {
                return null;
            }
            String name = Files.readString(pointer, StandardCharsets.UTF_8).trim();
            if (name.isEmpty() || name.contains("..") || name.contains("/")) {
                return null;
            }
            Path dir = overrideRoot.resolve(name).normalize();
            if (!dir.startsWith(overrideRoot) || !Files.isRegularFile(dir.resolve("index.html"))) {
                return null;
            }
            return dir;
        } catch (Exception e) {
            return null;
        }
    }

    private static Path resolveBundled(String configured) {
        List<Path> candidates = new ArrayList<>();
        if (configured != null && !configured.isBlank()) {
            candidates.add(Paths.get(configured));
        } else {
            candidates.add(Paths.get("../frontend/dist"));
            candidates.add(Paths.get("frontend/dist"));
        }
        for (Path candidate : candidates) {
            Path dir = candidate.toAbsolutePath().normalize();
            if (Files.isRegularFile(dir.resolve("index.html"))) {
                return dir;
            }
        }
        return null;
    }

    /** 数据目录与应用保持同一套约定：SOARTV_DATA_DIR 优先，回退 ~/.soartv。 */
    private static Path resolveOverrideRoot() {
        String dataDir = System.getenv("SOARTV_DATA_DIR");
        if (dataDir == null || dataDir.isBlank()) {
            dataDir = Paths.get(System.getProperty("user.home"), ".soartv").toString();
        }
        return Paths.get(dataDir, "ui-update");
    }

    /** candidate 的 version.json.builtAt 明显晚于 baseline 时才返回 true。 */
    private static boolean isNewer(Path candidate, Path baseline) {
        if (candidate == null || baseline == null) {
            return false;
        }
        Instant a = builtAt(candidate);
        Instant b = builtAt(baseline);
        return a != null && b != null && a.isAfter(b);
    }

    private static Instant builtAt(Path dir) {
        Path versionFile = dir.resolve("version.json");
        if (!Files.isRegularFile(versionFile)) {
            return null;
        }
        try {
            Matcher matcher = BUILT_AT.matcher(Files.readString(versionFile, StandardCharsets.UTF_8));
            return matcher.find() ? Instant.parse(matcher.group(1)) : null;
        } catch (DateTimeParseException | java.io.IOException e) {
            return null;
        }
    }

    private static Path firstValid(Path a, Path b) {
        if (a != null && Files.isRegularFile(a.resolve("index.html"))) {
            return a;
        }
        return b;
    }
}
