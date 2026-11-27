package com.soartv.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * 给所有 HTML 响应打上 no-store。
 *
 * <p>热更新只替换 webui 目录内容，HTML 的 URL 不变；如果浏览器/webview 缓存了旧 index.html，
 * 刷新后仍然引用已经被清理的旧 hash 资源，表现就是「更新了没变化，重启才生效」。
 * 首页由 UiIndexController 自己设置了 no-store，但 SPA 深链（/canvas/12）是静态资源
 * 回退成 index.html，走不到那段代码，所以这里统一兜底。
 */
@Component
public class HtmlNoStoreFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        chain.doFilter(request, response);
        String contentType = response.getContentType();
        if (contentType != null && contentType.toLowerCase().contains("text/html")) {
            response.setHeader("Cache-Control", "no-store, no-cache, must-revalidate, max-age=0");
            response.setHeader("Pragma", "no-cache");
            response.setHeader("Expires", "0");
        }
    }
}
