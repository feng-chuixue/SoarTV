package com.soartv.config;

import com.soartv.asset.FileStorageService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.resource.PathResourceResolver;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 静态资源：素材目录 + 可选的前端构建产物。
 *
 * <p>托管前端产物是为了「主机模式」——一台机器跑一个 jar，同一局域网的人用浏览器直接加入画布，
 * 不必再起 Vite。协同用的 WebSocket 和 REST 在同一个进程、同一个端口，同源，不用配跨域。
 */
@Configuration
public class StaticResourceConfig implements WebMvcConfigurer {

    private static final Logger log = LoggerFactory.getLogger(StaticResourceConfig.class);

    private final FileStorageService storage;
    private final UiAssetLocator ui;
    private final String serverPort;

    public StaticResourceConfig(FileStorageService storage,
                                UiAssetLocator ui,
                                @Value("${server.port:8081}") String serverPort) {
        this.storage = storage;
        this.ui = ui;
        this.serverPort = serverPort;
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        Path storageRoot = storage.root();
        registry.addResourceHandler("/files/**")
                // 挂载点只是占位；用户在设置页切换目录后由下面的 resolver 动态解析
                .addResourceLocations("file:" + storageRoot + "/")
                .setCachePeriod(3600)
                .resourceChain(true)
                .addResolver(new PathResourceResolver() {
                    @Override
                    protected Resource getResource(String resourcePath, Resource location) throws IOException {
                        Path dir = storage.root();
                        Path file = dir.resolve(resourcePath == null ? "" : resourcePath).normalize();
                        // 防路径穿越：解析结果必须仍留在当前素材目录内
                        if (!file.startsWith(dir) || !Files.isRegularFile(file) || !Files.isReadable(file)) {
                            return null;
                        }
                        return new FileSystemResource(file);
                    }
                });

        Path uiDir = ui.dir();
        if (uiDir == null) {
            return;
        }
        registry.addResourceHandler("/**")
                // 挂载点只是占位：热更新会在运行中切换 UI 目录，
                // 真正的文件解析在下面的 resolver 里按「当前目录」动态进行
                .addResourceLocations("file:" + uiDir + "/")
                .setCachePeriod(0)
                .resourceChain(true)
                .addResolver(new PathResourceResolver() {
                    @Override
                    protected Resource getResource(String resourcePath, Resource location) throws IOException {
                        // 接口路径绝不回退成 index.html，否则前端拿到 200 的 HTML 会把 404 当成成功
                        if (isBackendPath(resourcePath)) {
                            return null;
                        }
                        // 每次请求都取当前生效目录（volatile），热更新切换后无需重启
                        Path dir = ui.dir();
                        if (dir == null) {
                            return null;
                        }
                        String relative = resourcePath == null || resourcePath.isBlank() ? "index.html" : resourcePath;
                        Path file = dir.resolve(relative).normalize();
                        // 防路径穿越：解析结果必须仍留在 UI 目录内
                        if (!file.startsWith(dir)) {
                            return null;
                        }
                        if (Files.isRegularFile(file) && Files.isReadable(file)) {
                            return new FileSystemResource(file);
                        }
                        // 前端是 history 路由：刷新 /canvas/12 这类深链一律回 index.html
                        Path index = dir.resolve("index.html");
                        return Files.isRegularFile(index) ? new FileSystemResource(index) : null;
                    }
                });
        log.info("前端构建产物已挂载：{} → /（局域网内用 本机IP:{} 直接访问）", uiDir, serverPort);
    }

    private boolean isBackendPath(String resourcePath) {
        String path = resourcePath == null ? "" : resourcePath;
        return path.startsWith("api/") || path.startsWith("ws/") || path.startsWith("actuator/")
                || path.startsWith("files/") || path.startsWith("swagger-ui") || path.startsWith("v3/api-docs");
    }
}
