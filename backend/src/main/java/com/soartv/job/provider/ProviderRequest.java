package com.soartv.job.provider;

import com.soartv.model.entity.ModelChannel;

import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;

/**
 * 一次媒体生成请求所需的全部上下文，避免各 Provider 重复依赖 JobService。
 */
public record ProviderRequest(
        ModelChannel channel,
        String apiKey,
        String modelKey,
        String prompt,
        Map<String, Object> params,
        IntConsumer progress,
        BooleanSupplier aborted,
        long timeoutSeconds,
        long pollIntervalMillis) {

    public String stringParam(String key, String fallback) {
        Object value = params == null ? null : params.get(key);
        if (value == null || String.valueOf(value).isBlank()) {
            return fallback;
        }
        return String.valueOf(value);
    }

    public int intParam(String key, int fallback) {
        Object value = params == null ? null : params.get(key);
        if (value instanceof Number n) {
            return n.intValue();
        }
        try {
            return value == null ? fallback : Integer.parseInt(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    public void report(int percent) {
        if (progress != null) {
            progress.accept(Math.max(0, Math.min(100, percent)));
        }
    }

    /** 轮询期间被用户取消时立即中断，不再占用线程。 */
    public void checkAborted() {
        if (aborted != null && aborted.getAsBoolean()) {
            throw new JobCanceledException();
        }
    }
}
