package com.soartv.plugin;

import java.net.URI;
import java.util.Locale;

/**
 * 渠道 Base URL 与协议路径的拼接规则，逐行对齐 BeefTV 的 channelurl.Join：
 * 地址里已经写了 /v1 等版本前缀时，协议模板自带的前缀要去掉，避免出现 /v1/v1/xxx；
 * 两边都没写才补默认前缀；地址末尾的 # 表示"按原样使用"，用来接入不带版本前缀的本地服务。
 */
public final class ChannelUrl {

    private static final String[] PREFIXES = {
            "/api/plan/v3", "/api/v3", "/api/v1", "/v1beta", "/v1", "/v2", "/v3", "/v4"
    };

    private ChannelUrl() {
    }

    public static String join(String baseUrl, String path) {
        return join(baseUrl, path, "/v1");
    }

    public static String join(String baseUrl, String path, String defaultPrefix) {
        if (baseUrl == null || baseUrl.isBlank()) {
            return path == null ? "" : path;
        }
        String base = baseUrl.trim();
        boolean raw = base.endsWith("#");
        if (raw) {
            base = base.substring(0, base.length() - 1);
        }
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        String requestPath = path == null ? "" : path.trim();
        if (!requestPath.isEmpty() && !requestPath.startsWith("/")) {
            requestPath = "/" + requestPath;
        }
        String basePrefix = prefixInsideBase(base);
        String pathPrefix = leadingPrefix(requestPath);

        if (basePrefix != null && !raw && pathPrefix != null
                && !pathPrefix.equalsIgnoreCase(basePrefix)
                && requestPath.toLowerCase(Locale.ROOT).startsWith("/api/")) {
            // 地址带 /v1、协议路径却是 /api/v1/...：两者是不同命名空间，
            // 不能把 /api/v1 当版本前缀去掉，否则会拼出 /v1/model-runtime/invoke。
            // 回到域名根拼接完整路径（如聚创的图片真异步入口）。
            return origin(base) + requestPath;
        }
        if (raw || basePrefix != null) {
            return base + stripLeadingPrefix(requestPath);
        }
        // base 以 /api 结尾、协议路径又以 /api/ 开头（聚创这类接口）：去掉路径里的 /api，避免 /api/api/v1
        if (base.toLowerCase(Locale.ROOT).endsWith("/api")
                && requestPath.toLowerCase(Locale.ROOT).startsWith("/api/")) {
            return base + requestPath.substring("/api".length());
        }
        if (pathPrefix != null) {
            return base + requestPath;
        }
        // 显式空前缀：接口本身不带版本前缀（如 LL2 的 /hd/tasks），按原样拼接
        if (defaultPrefix != null && defaultPrefix.isEmpty()) {
            return base + requestPath;
        }
        String prefix = defaultPrefix == null || defaultPrefix.isBlank() ? "/v1" : defaultPrefix.trim();
        if (!prefix.startsWith("/")) {
            prefix = "/" + prefix;
        }
        if (requestPath.isEmpty()) {
            return base;
        }
        return base + prefix + requestPath;
    }

    /** 去掉路径只保留 scheme://host[:port]。 */
    private static String origin(String base) {
        try {
            URI uri = URI.create(base);
            return uri.getScheme() + "://" + uri.getAuthority();
        } catch (Exception e) {
            return base;
        }
    }

    /** 找到地址路径里已经存在的版本前缀。 */
    private static String prefixInsideBase(String base) {
        String path;
        try {
            URI uri = URI.create(base);
            path = uri.getPath();
        } catch (Exception e) {
            int scheme = base.indexOf("://");
            path = scheme >= 0 ? base.substring(scheme + 3) : base;
            int slash = path.indexOf('/');
            path = slash >= 0 ? path.substring(slash) : "";
        }
        if (path == null) {
            return null;
        }
        String lower = path.toLowerCase(Locale.ROOT);
        for (String prefix : PREFIXES) {
            if (lower.contains(prefix + "/") || lower.endsWith(prefix)) {
                return prefix;
            }
        }
        return null;
    }

    private static String leadingPrefix(String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        for (String prefix : PREFIXES) {
            if (lower.equals(prefix) || lower.startsWith(prefix + "/")) {
                return prefix;
            }
        }
        return null;
    }

    private static String stripLeadingPrefix(String path) {
        String prefix = leadingPrefix(path);
        if (prefix == null) {
            return path;
        }
        String rest = path.substring(prefix.length());
        return rest.isEmpty() ? "/" : rest;
    }
}
