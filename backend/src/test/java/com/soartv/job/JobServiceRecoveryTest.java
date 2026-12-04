package com.soartv.job;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.soartv.asset.AssetDtos;
import com.soartv.asset.AssetService;
import com.soartv.job.entity.GenerationJob;
import com.soartv.job.mapper.GenerationJobMapper;
import com.soartv.model.mapper.ModelChannelMapper;
import com.soartv.model.mapper.ModelEntryMapper;
import com.soartv.plugin.PluginParamGuard;
import com.soartv.plugin.PluginProtocolResolver;
import com.soartv.plugin.PluginService;
import com.soartv.project.NodeStateService;
import com.soartv.project.ProjectService;
import com.soartv.project.entity.CanvasNode;
import com.soartv.project.mapper.CanvasMapper;
import com.soartv.project.mapper.CanvasNodeMapper;
import com.soartv.project.mapper.ProjectMapper;
import com.soartv.skill.SkillService;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import org.mockito.ArgumentCaptor;

/**
 * 应用重启后的任务收尾。
 *
 * <p>核心语义：「没跑完」不等于「没生成」。崩溃前产物可能已经落盘 / 入库 / 写进节点，
 * 收尾必须按产物恢复成成功，而不是一律判失败（旧版就是一律失败，导致
 * 「视频明明生成好了，任务里却写着应用重启导致生成中断」）。
 */
class JobServiceRecoveryTest {

    private final GenerationJobMapper jobMapper = mock(GenerationJobMapper.class);
    private final NodeStateService nodeStateService = mock(NodeStateService.class);
    private final AssetService assetService = mock(AssetService.class);
    private final CanvasNodeMapper nodeMapper = mock(CanvasNodeMapper.class);

    private final JobService service = new JobService(jobMapper,
            mock(ModelChannelMapper.class), mock(ModelEntryMapper.class), nodeStateService,
            assetService, mock(JobExecutor.class), mock(SkillService.class),
            new ObjectMapper(), mock(ProjectService.class), mock(PluginProtocolResolver.class),
            mock(PluginService.class), mock(PluginParamGuard.class), nodeMapper,
            mock(CanvasMapper.class), mock(ProjectMapper.class));

    @Test
    void marksTrulyInterruptedJobAsFailed() {
        GenerationJob running = job(1L, "RUNNING", 100L, "n1", null);
        GenerationJob queued = job(2L, "QUEUED", null, null, null);
        // 收尾会依次查三次：QUEUED/RUNNING、历史误判、成功任务补节点；后两次为空
        when(jobMapper.selectList(any(LambdaQueryWrapper.class)))
                .thenReturn(List.of(running, queued), List.of(), List.of());

        service.recoverInterruptedJobs();

        assertEquals("FAILED", running.getStatus());
        assertNotNull(running.getFinishedAt());
        verify(jobMapper).updateById(running);
        // 从未开始执行（QUEUED + started_at 为空）的任务：不留在任务中心，直接删记录
        verify(jobMapper).deleteById(2L);
        verify(jobMapper, never()).updateById(queued);
        // 挂在画布上的任务还要把节点推到 ERROR，否则协同方永远转圈
        verify(nodeStateService).update(eq(100L), eq("n1"), eq("ERROR"), anyMap(), eq(1L));
    }

    @Test
    void restoresInterruptedJobThatAlreadyHasProduct() {
        GenerationJob running = job(3L, "RUNNING", 100L, "n3", 9L);
        when(jobMapper.selectList(any(LambdaQueryWrapper.class)))
                .thenReturn(List.of(running), List.of(), List.of());
        when(assetService.listByIds(1L, List.of(9L))).thenReturn(List.of(
                new AssetDtos.AssetView(9L, "VIDEO", "视频", "https://cdn.example.com/a.mp4", null,
                        "video/mp4", 1024L, 1, 1, 2, "GENERATED", LocalDateTime.now())));
        CanvasNode node = node(100L, "n3", "{}");
        when(nodeMapper.selectOne(any())).thenReturn(node);

        service.recoverInterruptedJobs();

        assertEquals("SUCCEEDED", running.getStatus());
        assertEquals(100, running.getProgress());
        assertNull(running.getErrorMessage());
        // 节点要被回填成 DONE + 产物地址，否则前端还是看不见视频
        verify(nodeStateService).update(eq(100L), eq("n3"), eq("DONE"), anyMap(), eq(1L));
    }

    @Test
    void restoresNodeThatStillHasMediaEvenWithoutAssetId() {
        // 崩溃在「节点已写、任务状态没更新」之间：节点上有 url 就足够判定成功
        GenerationJob running = job(4L, "RUNNING", 100L, "n4", null);
        when(jobMapper.selectList(any(LambdaQueryWrapper.class)))
                .thenReturn(List.of(running), List.of(), List.of());
        when(nodeMapper.selectOne(any())).thenReturn(node(100L, "n4",
                "{\"url\":\"https://cdn.example.com/a.mp4\"}"));

        service.recoverInterruptedJobs();

        assertEquals("SUCCEEDED", running.getStatus());
        verify(nodeStateService).update(eq(100L), eq("n4"), eq("DONE"), anyMap(), eq(1L));
    }

    @Test
    void fixesPreviouslyMisjudgedRestartFailure() {
        GenerationJob misjudged = job(5L, "FAILED", 100L, "n5", 11L);
        misjudged.setErrorMessage("应用重启导致生成中断，请重新生成");
        // 第一次查 QUEUED/RUNNING 为空；第二次查历史误判命中这条；第三次补节点扫描为空
        when(jobMapper.selectList(any(LambdaQueryWrapper.class)))
                .thenReturn(List.of(), List.of(misjudged), List.of());
        when(nodeMapper.selectOne(any())).thenReturn(node(100L, "n5", "{}"));

        service.recoverInterruptedJobs();

        assertEquals("SUCCEEDED", misjudged.getStatus());
        assertNull(misjudged.getErrorMessage());
        verify(nodeStateService).update(eq(100L), eq("n5"), eq("DONE"), anyMap(), eq(1L));
    }

    @Test
    void backfillsNodeForSucceededJobWithoutMedia() {
        GenerationJob done = job(6L, "SUCCEEDED", 100L, "n6", 12L);
        when(jobMapper.selectList(any(LambdaQueryWrapper.class)))
                .thenReturn(List.of(), List.of(), List.of(done));
        when(nodeMapper.selectOne(any())).thenReturn(node(100L, "n6", "{}"));
        when(assetService.listByIds(1L, List.of(12L))).thenReturn(List.of(
                new AssetDtos.AssetView(12L, "VIDEO", "视频", "https://cdn.example.com/b.mp4", null,
                        "video/mp4", 2048L, 1, 1, 3, "GENERATED", LocalDateTime.now())));

        service.recoverInterruptedJobs();

        verify(nodeStateService).update(eq(100L), eq("n6"), eq("DONE"), anyMap(), eq(1L));
        verify(jobMapper, never()).updateById(any(GenerationJob.class));
    }

    @Test
    void doesNotOverwriteNodeWithMisattributedAsset() {
        // 事故形态：任务的结果被错位关联到旧素材（名字不含任务号），
        // 启动收尾绝不能把旧素材的 url 写进节点，否则刚生成的新片就被旧片替换。
        GenerationJob done = job(7L, "SUCCEEDED", 100L, "n7", 13L);
        when(jobMapper.selectList(any(LambdaQueryWrapper.class)))
                .thenReturn(List.of(), List.of(), List.of(done));
        when(nodeMapper.selectOne(any())).thenReturn(node(100L, "n7", "{}"));
        when(assetService.listByIds(1L, List.of(13L))).thenReturn(List.of(
                new AssetDtos.AssetView(13L, "VIDEO", "40-4", "https://cdn.example.com/old.mp4", null,
                        "video/mp4", 2048L, 1, 1, 13, "GENERATED", LocalDateTime.now())));

        service.recoverInterruptedJobs();

        ArgumentCaptor<Map> captor = ArgumentCaptor.forClass(Map.class);
        verify(nodeStateService).update(eq(100L), eq("n7"), eq("DONE"), captor.capture(), eq(1L));
        Map<?, ?> extra = captor.getValue();
        assertFalse(extra.containsKey("url"), "错位素材不能覆盖节点 url");
        assertFalse(extra.containsKey("assetId"), "错位素材不能覆盖节点 assetId");
    }

    @Test
    void keepsCopyVersionsWhenAssetMisattributed() {
        // 副本节点（duplicated）遇到错位产物：不能清空版本历史，否则节点既丢旧片又补不进新片，直接变空。
        GenerationJob done = job(8L, "SUCCEEDED", 100L, "n8", 14L);
        when(jobMapper.selectList(any(LambdaQueryWrapper.class)))
                .thenReturn(List.of(), List.of(), List.of(done));
        when(nodeMapper.selectOne(any())).thenReturn(node(100L, "n8",
                "{\"url\":\"https://cdn.example.com/new.mp4\",\"duplicated\":true,"
                        + "\"versions\":[{\"url\":\"https://cdn.example.com/new.mp4\",\"assetId\":99}]}"));
        when(assetService.listByIds(1L, List.of(14L))).thenReturn(List.of(
                new AssetDtos.AssetView(14L, "VIDEO", "生成的视频 #9", "https://cdn.example.com/other.mp4", null,
                        "video/mp4", 2048L, 1, 1, 13, "GENERATED", LocalDateTime.now())));

        service.recoverInterruptedJobs();

        ArgumentCaptor<Map> captor = ArgumentCaptor.forClass(Map.class);
        verify(nodeStateService).update(eq(100L), eq("n8"), eq("DONE"), captor.capture(), eq(1L));
        Map<?, ?> extra = captor.getValue();
        assertFalse(extra.containsKey("versions"), "归属校验失败时不能清空副本的版本历史");
        assertFalse(extra.containsKey("duplicated"));
        assertFalse(extra.containsKey("url"));
    }

    @Test
    void backfillsUrlOnlyWhenAssetBelongsToJob() {
        GenerationJob done = job(9L, "SUCCEEDED", 100L, "n9", 15L);
        when(jobMapper.selectList(any(LambdaQueryWrapper.class)))
                .thenReturn(List.of(), List.of(), List.of(done));
        when(nodeMapper.selectOne(any())).thenReturn(node(100L, "n9", "{}"));
        when(assetService.listByIds(1L, List.of(15L))).thenReturn(List.of(
                new AssetDtos.AssetView(15L, "VIDEO", "生成的视频 #9", "https://cdn.example.com/ok.mp4", null,
                        "video/mp4", 2048L, 1, 1, 3, "GENERATED", LocalDateTime.now())));

        service.recoverInterruptedJobs();

        ArgumentCaptor<Map> captor = ArgumentCaptor.forClass(Map.class);
        verify(nodeStateService).update(eq(100L), eq("n9"), eq("DONE"), captor.capture(), eq(1L));
        Map<?, ?> extra = captor.getValue();
        assertEquals("https://cdn.example.com/ok.mp4", extra.get("url"));
        assertEquals(15L, extra.get("assetId"));
        assertTrue(extra.containsKey("jobId"));
    }

    @Test
    void doesNothingWhenNoStaleJobs() {
        when(jobMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());

        service.recoverInterruptedJobs();

        verify(jobMapper, never()).updateById(any(GenerationJob.class));
        verify(nodeStateService, never()).update(any(), any(), any(), anyMap(), any());
    }

    private GenerationJob job(long id, String status, Long canvasId, String nodeKey, Long assetId) {
        GenerationJob job = new GenerationJob();
        job.setId(id);
        job.setUserId(1L);
        job.setStatus(status);
        job.setCanvasId(canvasId);
        job.setNodeKey(nodeKey);
        job.setResultAssetId(assetId);
        return job;
    }

    private CanvasNode node(long canvasId, String nodeKey, String data) {
        CanvasNode node = new CanvasNode();
        node.setId(1L);
        node.setCanvasId(canvasId);
        node.setNodeKey(nodeKey);
        node.setData(data);
        node.setStatus("RUNNING");
        return node;
    }
}
