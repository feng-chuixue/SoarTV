package com.soartv.cloud.client;

import org.springframework.context.ApplicationEvent;

/**
 * 一张画布保存成功（本地库已落盘、版本号已 +1）。
 *
 * <p>用事件而不是直接调用，是为了不让 ProjectService 反向依赖同步器——
 * 同步器要读 ProjectService 读整图，直接互调就是循环依赖。
 */
public final class CanvasSavedEvent extends ApplicationEvent {

    private final Long canvasId;
    private final Long userId;
    private final int version;

    public CanvasSavedEvent(Long canvasId, Long userId, int version) {
        super(canvasId == null ? 0L : canvasId);
        this.canvasId = canvasId;
        this.userId = userId;
        this.version = version;
    }

    public Long canvasId() {
        return canvasId;
    }

    public Long userId() {
        return userId;
    }

    public int version() {
        return version;
    }
}
