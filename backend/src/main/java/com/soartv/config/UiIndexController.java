package com.soartv.config;

import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 主机模式下的首页。{@code /**} 的资源处理器管不到根路径（Spring 的 welcome page
 * 只认 classpath 里的 index.html），所以这里单独把 index.html 发出去。
 */
@Controller
public class UiIndexController {

    private final UiAssetLocator ui;

    public UiIndexController(UiAssetLocator ui) {
        this.ui = ui;
    }

    @GetMapping({"/", "/index.html"})
    public ResponseEntity<Resource> index() {
        Path index = ui.indexHtml();
        if (index == null || !Files.isRegularFile(index)) {
            return ResponseEntity.notFound().build();
        }
        // 入口页必须禁止缓存：热更新会换掉带 hash 的资源文件名并清理旧版本目录，
        // 若 webview 复用了旧 index.html，就会引用已删除的旧 hash 资源而白屏。
        // WKWebView 对 meta 标签支持很弱，必须以 HTTP 响应头为准。
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, "no-store, no-cache, must-revalidate, max-age=0")
                .header(HttpHeaders.PRAGMA, "no-cache")
                .header(HttpHeaders.EXPIRES, "0")
                .contentType(MediaType.TEXT_HTML)
                .body(new FileSystemResource(index));
    }
}
