package com.soartv.desktop;

import com.soartv.common.ApiResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 不鉴权的运行形态探测：前端据此决定要不要显示「共享」设置页（浏览器访问普通服务端时没有这个能力）。
 */
@RestController
@RequestMapping("/api/public")
public class DesktopPublicController {

    private final boolean desktop;

    public DesktopPublicController(@Value("${app.desktop.enabled:false}") boolean desktop) {
        this.desktop = desktop;
    }

    @GetMapping("/desktop")
    public ApiResponse<Map<String, Object>> desktop() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("desktop", desktop);
        body.put("lanShare", desktop);
        body.put("relay", desktop);
        return ApiResponse.ok(body);
    }
}
