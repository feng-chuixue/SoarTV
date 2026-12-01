package com.soartv.project;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.soartv.asset.mapper.AssetMapper;
import com.soartv.project.entity.Canvas;
import com.soartv.project.entity.CanvasNode;
import com.soartv.project.entity.Project;
import com.soartv.project.mapper.CanvasEdgeMapper;
import org.springframework.beans.factory.ObjectProvider;
import com.soartv.project.mapper.CanvasMapper;
import com.soartv.project.mapper.CanvasNodeMapper;
import com.soartv.project.mapper.ProjectMapper;
import com.soartv.project.mapper.ProjectMemberMapper;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 保存画布时的删除墓碑：删掉的节点/连线要留痕，云端对齐才不会把它们补回来。
 */
class ProjectServiceTombstoneTest {

    private final ProjectMapper projectMapper = mock(ProjectMapper.class);
    private final CanvasMapper canvasMapper = mock(CanvasMapper.class);
    private final CanvasNodeMapper nodeMapper = mock(CanvasNodeMapper.class);
    private final CanvasEdgeMapper edgeMapper = mock(CanvasEdgeMapper.class);
    private final CanvasTombstoneService tombstoneService = mock(CanvasTombstoneService.class);

    private final ProjectService service = new ProjectService(projectMapper, mock(ProjectMemberMapper.class),
            canvasMapper, mock(AssetMapper.class), nodeMapper, edgeMapper, new ObjectMapper(),
            mock(ApplicationEventPublisher.class), tombstoneService, mock(ObjectProvider.class));

    @Test
    void recordsTombstoneWhenNodeIsRemoved() {
        stubEditableCanvas();
        CanvasNode old = new CanvasNode();
        old.setId(9L);
        old.setCanvasId(100L);
        old.setNodeKey("old-node");
        when(nodeMapper.selectList(any())).thenReturn(List.of(old));
        when(edgeMapper.selectList(any())).thenReturn(List.of());
        when(canvasMapper.bumpVersionUnchecked(100L)).thenReturn(1);
        when(canvasMapper.selectVersion(100L)).thenReturn(2);

        // 整图里没有 old-node：等于删除
        service.saveGraph(1L, 100L, new ProjectDtos.SaveGraphRequest(List.of(), List.of(), null, null));

        verify(nodeMapper).hardDelete(9L);
        verify(tombstoneService).recordDeleted(eq(100L), eq(CanvasTombstoneService.KIND_NODE),
                eq(List.of("old-node")));
    }

    @Test
    void clearsTombstoneWhenNodeComesBack() {
        stubEditableCanvas();
        when(nodeMapper.selectList(any())).thenReturn(List.of());
        when(edgeMapper.selectList(any())).thenReturn(List.of());
        when(canvasMapper.bumpVersionUnchecked(100L)).thenReturn(1);
        when(canvasMapper.selectVersion(100L)).thenReturn(2);

        ProjectDtos.NodeView node = new ProjectDtos.NodeView("n1", "VIDEO", "视频", 1d, 2d, 352d, 198d, 0,
                "IDLE", Map.of("type", "VIDEO"));
        service.saveGraph(1L, 100L, new ProjectDtos.SaveGraphRequest(List.of(node), List.of(), null, null));

        verify(tombstoneService).clearDeleted(eq(100L), eq(CanvasTombstoneService.KIND_NODE), eq(Set.of("n1")));
        verify(tombstoneService, never()).recordDeleted(anyLong(), anyString(), any());
    }

    private void stubEditableCanvas() {
        Canvas canvas = new Canvas();
        canvas.setId(100L);
        canvas.setProjectId(3L);
        when(canvasMapper.selectById(100L)).thenReturn(canvas);
        Project project = new Project();
        project.setId(3L);
        project.setUserId(1L);
        when(projectMapper.selectById(3L)).thenReturn(project);
    }
}
