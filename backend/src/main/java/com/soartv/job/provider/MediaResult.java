package com.soartv.job.provider;

import java.util.Map;

/**
 * Provider 生成结果，三种形态：远端可下载地址（可带鉴权头）、或直接返回的字节（如 TTS）。
 */
public record MediaResult(String url, Map<String, String> headers, byte[] inlineBytes, String mime, String ext) {

    public static MediaResult remote(String url, Map<String, String> headers, String mime, String ext) {
        return new MediaResult(url, headers == null ? Map.of() : headers, null, mime, ext);
    }

    public static MediaResult inline(byte[] bytes, String mime, String ext) {
        return new MediaResult(null, Map.of(), bytes, mime, ext);
    }

    public boolean hasInlineBytes() {
        return inlineBytes != null && inlineBytes.length > 0;
    }
}
