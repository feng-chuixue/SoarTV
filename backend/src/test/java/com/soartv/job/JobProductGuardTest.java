package com.soartv.job;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 生成产物归属校验：只有资产名带本次任务号的产物才算「本次任务生成的结果」。
 *
 * <p>事故背景：协同对齐补下载的素材会占用 asset id，一旦任务的结果被错位关联到旧素材，
 * 没有归属校验的回填会把旧片 url 顶掉节点上的新片（画布上看起来就是视频被替换）。
 */
class JobProductGuardTest {

    @Test
    void acceptsAssetNamedWithTaskNumber() {
        assertTrue(JobProductGuard.belongsTo(34L, "生成的视频 #34"));
        assertTrue(JobProductGuard.belongsTo(34L, "生成的视频 #34.mp4"));
        assertTrue(JobProductGuard.belongsTo(34L, "55-1 · 当前帧 00:05 #34.jpg"));
    }

    @Test
    void rejectsAssetWithoutTaskNumber() {
        assertFalse(JobProductGuard.belongsTo(34L, "生成的视频 #35"));
        assertFalse(JobProductGuard.belongsTo(34L, "40-4"));
        assertFalse(JobProductGuard.belongsTo(34L, "视频"));
        assertFalse(JobProductGuard.belongsTo(34L, null));
        assertFalse(JobProductGuard.belongsTo(null, "生成的视频 #34"));
    }

    @Test
    void matchesWholeTaskNumberNotPrefix() {
        // #3 不能匹配 #34：任务号必须完整匹配
        assertFalse(JobProductGuard.belongsTo(3L, "生成的视频 #34"));
        assertTrue(JobProductGuard.belongsTo(3L, "生成的视频 #3"));
    }
}
