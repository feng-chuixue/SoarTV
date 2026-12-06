package com.soartv.job;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.soartv.job.entity.GenerationJob;
import com.soartv.job.mapper.GenerationJobMapper;
import com.soartv.project.entity.Canvas;
import com.soartv.project.entity.CanvasNode;
import com.soartv.project.entity.Project;
import com.soartv.project.mapper.CanvasMapper;
import com.soartv.project.mapper.CanvasNodeMapper;
import com.soartv.project.mapper.ProjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 跨机协同的任务镜像：协作者本机没有对方的任务表/资产行，只能靠桥接送来的 node 事件
 * 落一条只读记录。锁住三件事：新任务插一条 remote=1、进行中的任务更新而不是重复插、
 * 终态带 remote_url 并收尾。
 */
class RemoteJobMirrorTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final GenerationJobMapper jobMapper = mock(GenerationJobMapper.class);
    private final CanvasNodeMapper nodeMapper = mock(CanvasNodeMapper.class);
    private final CanvasMapper canvasMapper = mock(CanvasMapper.class);
    private final ProjectMapper projectMapper = mock(ProjectMapper.class);
    private final RemoteJobMirror mirror =
            new RemoteJobMirror(jobMapper, nodeMapper, canvasMapper, projectMapper, mapper);

    @Test
    void insertsReadOnlyMirrorForNewRemoteJob() throws Exception {
        stubCanvas(100L, 7L);
        stubNodeData(100L, "n1", "{\"type\":\"VIDEO\",\"prompt\":\"海边日落\"}");
        when(jobMapper.selectOne(any())).thenReturn(null);

        JsonNode data = mapper.readTree("{\"url\":\"https://cdn.example.com/a.mp4\",\"error\":\"\"}");
        mirror.mirror(100L, "n1", "RUNNING", 40, data);

        ArgumentCaptor<GenerationJob> captor = ArgumentCaptor.forClass(GenerationJob.class);
        verify(jobMapper).insert(captor.capture());
        GenerationJob job = captor.getValue();
        assertEquals(1, job.getRemote(), "镜像必须标 remote=1，否则能被本机取消/执行");
        assertEquals(7L, job.getUserId());
        assertEquals(100L, job.getCanvasId());
        assertEquals("n1", job.getNodeKey());
        assertEquals("VIDEO", job.getCapability());
        assertEquals("海边日落", job.getPrompt());
        assertEquals("RUNNING", job.getStatus());
        assertEquals(40, job.getProgress());
    }

    @Test
    void updatesExistingOpenMirrorInsteadOfInserting() throws Exception {
        GenerationJob open = new GenerationJob();
        open.setId(9L);
        open.setCanvasId(100L);
        open.setNodeKey("n1");
        open.setRemote(1);
        open.setStatus("RUNNING");
        open.setProgress(40);
        when(jobMapper.selectOne(any())).thenReturn(open);

        JsonNode data = mapper.readTree("{\"url\":\"https://cdn.example.com/a.mp4\"}");
        mirror.mirror(100L, "n1", "SUCCEEDED", 100, data);

        ArgumentCaptor<GenerationJob> captor = ArgumentCaptor.forClass(GenerationJob.class);
        verify(jobMapper).updateById(captor.capture());
        verify(jobMapper, never()).insert(any(GenerationJob.class));
        GenerationJob job = captor.getValue();
        assertEquals("SUCCEEDED", job.getStatus());
        assertEquals(100, job.getProgress());
        assertEquals("https://cdn.example.com/a.mp4", job.getRemoteUrl());
        assertNotNull(job.getFinishedAt(), "终态要收尾，否则前端一直当它进行中");
    }

    @Test
    void ignoresEventsWithoutStatus() throws Exception {
        mirror.mirror(100L, "n1", null, 40, null);

        verify(jobMapper, never()).insert(any(GenerationJob.class));
        verify(jobMapper, never()).updateById(any(GenerationJob.class));
    }

    @Test
    void mapsNodeStatusToTaskStatus() throws Exception {
        stubCanvas(100L, 7L);
        stubNodeData(100L, "n1", "{\"type\":\"VIDEO\"}");
        when(jobMapper.selectOne(any())).thenReturn(null);

        // node 通道送的是节点状态 DONE，任务表必须落成 SUCCEEDED；
        // 否则镜像行永远不是终态：findOpen 一直复用、finishedAt 不写、任务中心无法清除。
        mirror.mirror(100L, "n1", "DONE", 100, null);

        ArgumentCaptor<GenerationJob> captor = ArgumentCaptor.forClass(GenerationJob.class);
        verify(jobMapper).insert(captor.capture());
        GenerationJob job = captor.getValue();
        assertEquals("SUCCEEDED", job.getStatus());
        assertEquals(100, job.getProgress());
        assertNotNull(job.getFinishedAt(), "节点 DONE 必须当成任务终态收尾");
    }

    @Test
    void mapsNodeErrorToTaskFailed() throws Exception {
        stubCanvas(100L, 7L);
        stubNodeData(100L, "n1", "{\"type\":\"IMAGE\"}");
        GenerationJob open = new GenerationJob();
        open.setId(9L);
        open.setCanvasId(100L);
        open.setNodeKey("n1");
        open.setRemote(1);
        open.setStatus("RUNNING");
        when(jobMapper.selectOne(any())).thenReturn(open);

        mirror.mirror(100L, "n1", "ERROR", 30, mapper.readTree("{\"error\":\"超时\"}"));

        ArgumentCaptor<GenerationJob> captor = ArgumentCaptor.forClass(GenerationJob.class);
        verify(jobMapper).updateById(captor.capture());
        assertEquals("FAILED", captor.getValue().getStatus());
        assertNotNull(captor.getValue().getFinishedAt());
    }

    private void stubCanvas(long canvasId, long ownerId) {
        Canvas canvas = new Canvas();
        canvas.setId(canvasId);
        canvas.setProjectId(3L);
        when(canvasMapper.selectById(canvasId)).thenReturn(canvas);
        Project project = new Project();
        project.setId(3L);
        project.setUserId(ownerId);
        when(projectMapper.selectById(3L)).thenReturn(project);
    }

    private void stubNodeData(long canvasId, String nodeKey, String data) {
        CanvasNode node = new CanvasNode();
        node.setCanvasId(canvasId);
        node.setNodeKey(nodeKey);
        node.setData(data);
        when(nodeMapper.selectOne(any())).thenReturn(node);
    }
}
