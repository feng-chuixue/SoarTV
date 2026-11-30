package com.soartv.cloud.client;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.soartv.common.ApiResponse;
import com.soartv.project.ProjectDtos;
import com.soartv.asset.AssetService;
import com.soartv.asset.FileStorageService;
import com.soartv.project.CanvasTombstoneService;
import com.soartv.project.ProjectService;
import com.soartv.project.entity.Canvas;
import com.soartv.project.mapper.CanvasMapper;
import com.soartv.project.mapper.ProjectMapper;
import com.soartv.project.mapper.ProjectMemberMapper;
import com.soartv.security.AuthUser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.when;

/**
 * 云端对齐（merge-snapshot）接口全流程：云端已上云的新产物要能把本地旧地址换掉，
 * 且不覆盖本地标题/位置；本地版本号更大时依然能修地址，但不会把云端旧节点补回来。
 */
class CloudBindControllerMergeFlowTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private CloudBindController controller;
    private CloudSyncClient client;
    private ProjectService projectService;
    private CanvasMapper canvasMapper;
    private AssetService assetService;
    private Canvas canvas;

    @BeforeEach
    void setUp() {
        client = mock(CloudSyncClient.class);
        projectService = mock(ProjectService.class);
        canvasMapper = mock(CanvasMapper.class);
        assetService = mock(AssetService.class);
        controller = new CloudBindController(
                mock(ProjectMapper.class), canvasMapper, client,
                mock(CloudSyncService.class), mock(CloudBridgeService.class), mock(CloudSyncSettings.class),
                mapper, projectService, mock(ProjectMemberMapper.class), assetService,
                mock(CanvasTombstoneService.class), mock(FileStorageService.class));

        AuthUser user = new AuthUser(1L, "admin", Set.of("USER"));
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(user, null, List.of()));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private Canvas canvas(int version) {
        canvas = new Canvas();
        canvas.setId(3L);
        canvas.setProjectId(2L);
        canvas.setCloudCanvasId(3L);
        canvas.setVersion(version);
        return canvas;
    }

    private ProjectDtos.NodeView localNode(String title) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("type", "VIDEO");
        data.put("title", title);
        data.put("url", "https://imgai.nmhmt.com/soartv/2026/11/a5464b5819c34303af6a99069ab6871b.mp4");
        data.put("assetId", 187);
        data.put("status", "IDLE");
        data.put("prompt", "本地提示词");
        data.put("versions", List.of(version("https://imgai.nmhmt.com/soartv/2026/11/a5464b5819c34303af6a99069ab6871b.mp4", 187)));
        return new ProjectDtos.NodeView("video-mx1s2g32-0-j3k", "VIDEO", title, 10d, 20d, 352d, 198d, 0,
                "IDLE", data);
    }

    private ProjectDtos.NodeView remoteNode() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("type", "VIDEO");
        data.put("title", "云端标题");
        data.put("url", "https://imgai.nmhmt.com/soartv/2026/11/1f29b7bcf7b44b7e93c94f0c493cf54b.mp4");
        data.put("assetId", 190);
        data.put("status", "DONE");
        data.put("prompt", "云端提示词");
        data.put("versions", List.of(
                version("https://imgai.nmhmt.com/soartv/2026/11/a5464b5819c34303af6a99069ab6871b.mp4", 187),
                version("https://imgai.nmhmt.com/soartv/2026/11/1f29b7bcf7b44b7e93c94f0c493cf54b.mp4", 190)));
        return new ProjectDtos.NodeView("video-mx1s2g32-0-j3k", "VIDEO", "云端标题", 99d, 99d, 352d, 198d, 0,
                "DONE", data);
    }

    private Map<String, Object> version(String url, long assetId) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("url", url);
        map.put("assetId", assetId);
        return map;
    }

    private ObjectNode latestSnapshot(int cloudVersion, List<ProjectDtos.NodeView> nodes) throws Exception {
        ObjectNode payload = mapper.createObjectNode();
        ArrayNode nodeArray = payload.putArray("nodes");
        for (ProjectDtos.NodeView node : nodes) {
            nodeArray.add(mapper.valueToTree(node));
        }
        payload.putArray("edges");
        ObjectNode latest = mapper.createObjectNode();
        latest.put("version", cloudVersion);
        latest.put("payload", mapper.writeValueAsString(payload));
        return latest;
    }

    private ProjectDtos.CanvasDetail localDetail(int version, List<ProjectDtos.NodeView> nodes) {
        ProjectDtos.CanvasView view = new ProjectDtos.CanvasView(3L, 2L, "资产图", null, 1, version);
        return new ProjectDtos.CanvasDetail(view, new ArrayList<>(nodes), new ArrayList<>(), "OWNER");
    }

    @Test
    void mergeReplacesStaleMediaUrlButKeepsLocalEdits() throws Exception {
        Canvas c = canvas(1);
        when(projectService.requireCanvas(1L, 3L, ProjectService.ROLE_EDITOR)).thenReturn(c);
        doReturn(localDetail(1, List.of(localNode("32-2")))).when(projectService).getCanvas(1L, 3L);
        when(client.latestSnapshot(3L)).thenReturn(latestSnapshot(2099, List.of(remoteNode())));
        when(projectService.saveGraph(eq(1L), eq(3L), any())).thenReturn(2);
        when(canvasMapper.selectById(3L)).thenReturn(c);

        ApiResponse<Map<String, Object>> response = controller.mergeCloudSnapshot(3L);

        Map<String, Object> out = response.data();
        assertEquals(1, out.get("fixedNodes"));
        ArgumentCaptor<ProjectDtos.SaveGraphRequest> captor =
                ArgumentCaptor.forClass(ProjectDtos.SaveGraphRequest.class);
        verify(projectService).saveGraph(eq(1L), eq(3L), captor.capture());
        ProjectDtos.NodeView saved = captor.getValue().nodes().get(0);
        assertEquals("32-2", saved.title());
        assertEquals(10d, saved.x());
        @SuppressWarnings("unchecked")
        Map<String, Object> data = (Map<String, Object>) saved.data();
        assertEquals("https://imgai.nmhmt.com/soartv/2026/11/1f29b7bcf7b44b7e93c94f0c493cf54b.mp4",
                data.get("url"));
        assertEquals(190L, ((Number) data.get("assetId")).longValue());
        assertEquals("DONE", data.get("status"));
        assertEquals("本地提示词", data.get("prompt"));
        assertEquals(2, ((List<?>) data.get("versions")).size());
        assertEquals(1, out.get("assetsQueued"));
        verify(assetService, timeout(2000)).ensureCloudAsset(eq(1L),
                eq("https://imgai.nmhmt.com/soartv/2026/11/1f29b7bcf7b44b7e93c94f0c493cf54b.mp4"), any());
    }

    @Test
    void mergeFixesAddressAndAddsMissingNodesWhenLocalVersionIsNewer() throws Exception {
        // 各端版本号不可比：本地 3000 / 云端 2099 只用于展示，不参与「谁更新」的判断。
        // 同 key 的媒体地址仍要修；本地缺的节点也会补（真删过的由墓碑挡住，见 CloudMergeTombstoneTest）
        Canvas c = canvas(3000);
        when(projectService.requireCanvas(1L, 3L, ProjectService.ROLE_EDITOR)).thenReturn(c);
        doReturn(localDetail(3000, List.of(localNode("32-2")))).when(projectService).getCanvas(1L, 3L);
        ProjectDtos.NodeView extra = new ProjectDtos.NodeView("img-extra", "IMAGE", "旧节点", 0d, 0d, 100d, 100d,
                0, "DONE", Map.of("url", "https://imgai.nmhmt.com/soartv/x.png"));
        when(client.latestSnapshot(3L)).thenReturn(latestSnapshot(2099, List.of(remoteNode(), extra)));
        when(projectService.saveGraph(eq(1L), eq(3L), any())).thenReturn(3001);
        when(canvasMapper.selectById(3L)).thenReturn(c);

        ApiResponse<Map<String, Object>> response = controller.mergeCloudSnapshot(3L);

        Map<String, Object> out = response.data();
        assertEquals(1, out.get("fixedNodes"));
        assertEquals(1, out.get("addedNodes"));
        ArgumentCaptor<ProjectDtos.SaveGraphRequest> captor =
                ArgumentCaptor.forClass(ProjectDtos.SaveGraphRequest.class);
        verify(projectService).saveGraph(eq(1L), eq(3L), captor.capture());
        List<ProjectDtos.NodeView> saved = captor.getValue().nodes();
        assertEquals(2, saved.size());
        @SuppressWarnings("unchecked")
        Map<String, Object> data = (Map<String, Object>) saved.get(0).data();
        assertNotNull(data.get("url"));
        assertEquals("https://imgai.nmhmt.com/soartv/2026/11/1f29b7bcf7b44b7e93c94f0c493cf54b.mp4",
                data.get("url"));
    }
}
