package com.soartv.config;

import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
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
        return ResponseEntity.ok()
                .contentType(MediaType.TEXT_HTML)
                .body(new FileSystemResource(index));
    }
}
