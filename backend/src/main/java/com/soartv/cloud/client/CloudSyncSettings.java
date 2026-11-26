package com.soartv.cloud.client;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.soartv.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 云同步连接配置（机器级，可在设置页运行时修改）。
 *
 * <p>桌面端「设置 → 共享 → 云端连接」里填好后落到数据目录的 {@code cloud-sync.json}，
 * 重启仍生效；文件不存在时回退到启动配置 {@code app.cloud-sync.*}（服务端部署形态用环境变量注入）。
 *
 * <p>配置变更通过 {@link #addListener} 通知消费方（客户端清 token、桥接断开重连）。
 */
@Component
public class CloudSyncSettings {

    private static final Logger log = LoggerFactory.getLogger(CloudSyncSettings.class);

    private final Path file;
    private final ObjectMapper mapper;
    private volatile String url;
    private volatile String username;
    private volatile String password;
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();

    public CloudSyncSettings(AppProperties properties, ObjectMapper mapper) {
        this.mapper = mapper;
        String dataDir = System.getenv("SOARTV_DATA_DIR");
        this.file = Path.of((dataDir == null || dataDir.isBlank()
                ? System.getProperty("user.home") + "/.soartv" : dataDir), "cloud-sync.json");
        load(properties);
    }

    public String url() {
        return url;
    }

    public String username() {
        return username;
    }

    public String password() {
        return password;
    }

    /** 地址 + 账号都填了才算配置完成（密码允许为空账号？不允许，登录总要密码）。 */
    public boolean configured() {
        return isNotBlank(url) && isNotBlank(username) && password != null;
    }

    public synchronized void update(String newUrl, String newUsername, String newPassword) throws IOException {
        String normalized = newUrl == null ? "" : newUrl.trim().replaceAll("/+$", "");
        this.url = normalized;
        this.username = newUsername == null ? "" : newUsername.trim();
        this.password = newPassword == null ? "" : newPassword;
        persist();
        for (Runnable listener : listeners) {
            try {
                listener.run();
            } catch (Exception ex) {
                log.warn("云同步配置变更通知失败", ex);
            }
        }
    }

    public void addListener(Runnable listener) {
        listeners.add(listener);
    }

    private void load(AppProperties properties) {
        AppProperties.CloudSync conf = properties.getCloudSync();
        try {
            if (Files.exists(file)) {
                Map<?, ?> saved = mapper.readValue(file.toFile(), Map.class);
                this.url = str(saved.get("url"));
                this.username = str(saved.get("username"));
                this.password = str(saved.get("password"));
                log.info("云同步配置已从 {} 载入 url={} user={}", file, url, username);
                return;
            }
        } catch (Exception ex) {
            log.warn("云同步配置文件读取失败，回退启动配置: {}", ex.getMessage());
        }
        // 文件不存在：沿用启动配置（服务端部署用 env 注入，桌面端默认为空 = 未配置）
        this.url = conf.getUrl();
        this.username = conf.getUsername();
        this.password = conf.getPassword();
    }

    private void persist() throws IOException {
        Files.createDirectories(file.getParent());
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(tmp, mapper.writeValueAsString(Map.of(
                "url", url == null ? "" : url,
                "username", username == null ? "" : username,
                "password", password == null ? "" : password)), StandardCharsets.UTF_8);
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        log.info("云同步配置已保存 url={} user={}", url, username);
    }

    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static boolean isNotBlank(String value) {
        return value != null && !value.isBlank();
    }
}
