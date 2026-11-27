package com.soartv.asset;

import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;

/**
 * 画布预览缩略图：{@code GET /files/thumb/2026/11/abc.png?w=1024}。
 *
 * <p>放在 /files/** 下，沿用已有的匿名访问白名单与防路径穿越校验；
 * 只做“把原图缩到 w 宽并缓存”，不改变 /files/** 返回原图的行为。
 */
@RestController
public class ThumbnailController {

    private final ThumbnailService thumbnails;

    public ThumbnailController(ThumbnailService thumbnails) {
        this.thumbnails = thumbnails;
    }

    @GetMapping("/files/thumb/{*path}")
    public ResponseEntity<Resource> thumb(@PathVariable String path,
                                          @RequestParam(name = "w", defaultValue = "1024") int width) {
        // {*path} 会带上开头的 "/"，去掉后再拼相对路径
        String relative = path == null ? "" : (path.startsWith("/") ? path.substring(1) : path);
        ThumbnailService.Thumb thumb = thumbnails.thumbnail(relative, width);
        if (thumb == null) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok()
                // 内容按原文件名寻址，同一路径永远对应同一张缩略图，可以长缓存
                .cacheControl(CacheControl.maxAge(Duration.ofDays(30)).cachePublic().immutable())
                .contentType(MediaType.parseMediaType(thumb.contentType()))
                .body(new FileSystemResource(thumb.file()));
    }
}
