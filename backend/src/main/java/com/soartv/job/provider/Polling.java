package com.soartv.job.provider;

import com.soartv.common.BizException;

import java.util.function.Supplier;

/**
 * 各家视频接口都是「先建任务、再轮询」的异步模型，这里统一超时、进度与取消语义。
 */
public final class Polling {

    private Polling() {
    }

    public enum State { PENDING, DONE, FAILED }

    public record Outcome(State state, String message) {

        public static Outcome pending() {
            return new Outcome(State.PENDING, null);
        }

        public static Outcome done() {
            return new Outcome(State.DONE, null);
        }

        public static Outcome failed(String message) {
            return new Outcome(State.FAILED, message == null || message.isBlank() ? "生成失败" : message);
        }
    }

    public static void await(ProviderRequest request, Supplier<Outcome> probe) {
        long deadline = System.currentTimeMillis() + Math.max(30, request.timeoutSeconds()) * 1000L;
        int attempt = 0;
        while (true) {
            request.checkAborted();
            Outcome outcome = probe.get();
            if (outcome.state() == State.DONE) {
                return;
            }
            if (outcome.state() == State.FAILED) {
                throw BizException.badRequest(outcome.message());
            }
            if (System.currentTimeMillis() > deadline) {
                throw BizException.badRequest("生成超时（已等待 " + request.timeoutSeconds() + " 秒），请稍后重试或换用更快的模型");
            }
            attempt++;
            request.report(Math.min(85, 20 + attempt * 5));
            sleep(request.pollIntervalMillis(), request);
        }
    }

    /**
     * 可中断的等待：把轮询间隔切成 250ms 小片，每片先问一次取消标记。
     * 整段 Thread.sleep 会让「取消」最多要等一个完整轮询间隔才生效。
     */
    private static void sleep(long millis, ProviderRequest request) {
        long end = System.currentTimeMillis() + Math.max(200L, millis);
        long remaining = end - System.currentTimeMillis();
        while (remaining > 0) {
            request.checkAborted();
            try {
                Thread.sleep(Math.min(250L, remaining));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new JobCanceledException();
            }
            remaining = end - System.currentTimeMillis();
        }
        request.checkAborted();
    }
}
