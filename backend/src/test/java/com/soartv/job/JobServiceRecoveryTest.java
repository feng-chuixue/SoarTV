package com.soartv.job;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import com.soartv.skill.SkillService;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 应用重启后卡在 QUEUED/RUNNING 的任务：进程一死就没人执行了，不收尾的话本机节点和
 * 跨机协作者都会一直转圈。这里锁住「标失败 + 广播节点 ERROR」这条收尾路径。
 */
class JobServiceRecoveryTest {

    private final GenerationJobMapper jobMapper = mock(GenerationJobMapper.class);
    private final NodeStateService nodeStateService = mock(NodeStateService.class);

    private final JobService service = new JobService(jobMapper,
            mock(ModelChannelMapper.class), mock(ModelEntryMapper.class), nodeStateService,
            mock(AssetService.class), mock(JobExecutor.class), mock(SkillService.class),
            new ObjectMapper(), mock(ProjectService.class), mock(PluginProtocolResolver.class),
            mock(PluginService.class), mock(PluginParamGuard.class));

    @Test
    void finishesInterruptedJobsAndBroadcastsNodeError() {
        GenerationJob running = job(1L, "RUNNING", 100L, "n1");
        GenerationJob queued = job(2L, "QUEUED", null, null);
        when(jobMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(running, queued));

        service.recoverInterruptedJobs();

        assertEquals("FAILED", running.getStatus());
        assertNotNull(running.getFinishedAt());
        assertEquals("FAILED", queued.getStatus());
        verify(jobMapper).updateById(running);
        verify(jobMapper).updateById(queued);
        // 挂在画布上的任务还要把节点推到 ERROR，否则协同方永远转圈
        verify(nodeStateService).update(eq(100L), eq("n1"), eq("ERROR"), anyMap(), eq(1L));
    }

    @Test
    void doesNothingWhenNoStaleJobs() {
        when(jobMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());

        service.recoverInterruptedJobs();

        verify(jobMapper, never()).updateById(any(GenerationJob.class));
        verify(nodeStateService, never()).update(any(), any(), any(), anyMap(), any());
    }

    private GenerationJob job(long id, String status, Long canvasId, String nodeKey) {
        GenerationJob job = new GenerationJob();
        job.setId(id);
        job.setUserId(1L);
        job.setStatus(status);
        job.setCanvasId(canvasId);
        job.setNodeKey(nodeKey);
        return job;
    }
}
