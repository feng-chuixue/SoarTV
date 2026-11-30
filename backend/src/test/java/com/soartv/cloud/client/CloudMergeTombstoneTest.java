package com.soartv.cloud.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.soartv.asset.AssetService;
import com.soartv.asset.FileStorageService;
import com.soartv.project.CanvasTombstoneService;
import com.soartv.project.ProjectDtos;
import com.soartv.project.ProjectService;
import com.soartv.project.entity.Canvas;
import com.soartv.project.mapper.CanvasMapper;
import com.soartv.project.mapper.ProjectMapper;
import com.soartv.project.mapper.ProjectMemberMapper;
import com.soartv.security.AuthUser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 云端对齐的两条关键规则：
 * <ul>
 *   <li>本机删过的节点（有墓碑）不能被云端旧快照补回来——跨机版本号不可比，不能拿版本号判断；</li>
 *   <li>本地是 /files 但本机没有这个文件（对方机器路径）时，要换成云端公网地址，否则视频永远打不开。</li>
 * </ul>
 */
class CloudMergeTombstoneTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final ProjectMapper projectMapper = mock(ProjectMapper.class);
    private final CanvasMapper canvasMapper = mock(CanvasMapper.class);
    private final CloudSyncClient client = mock(CloudSyncClient.class);
    private final ProjectService projectService = mock(ProjectService.class);
    private final CanvasTombstoneService tombstoneService = mock(CanvasTombstoneService.class);
    private final AssetService assetService = mock(AssetService.class);
    private final FileStorageService storageService = mock(FileStorageService.class);

    private CloudBindController controller;

    @TempDir
    Path storageRoot;

    @BeforeEach
    void setUp() {
        controller = new CloudBindController(projectMapper, canvasMapper, client,
                mock(CloudSyncService.class), mock(CloudBridgeService.class), mock(CloudSyncSettings.class),
                mapper, projectService, mock(ProjectMemberMapper.class), assetService,
                tombstoneService, storageService);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(new AuthUser(1L, "u", Set.of("EDITOR")), null, List.of()));
        when(storageService.root()).thenReturn(storageRoot);
        when(assetService.hasCloudAsset(anyLong(), anyString())).thenReturn(true);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void doesNotRestoreNodesDeletedLocally() throws Exception {
        Canvas canvas = new Canvas();
        canvas.setId(100L);
        canvas.setProjectId(3L);
        canvas.setCloudCanvasId(900L);
        when(projectService.requireCanvas(1L, 100L, ProjectService.ROLE_EDITOR)).thenReturn(canvas);
        when(canvasMapper.selectById(100L)).thenReturn(canvas);

        // 本地：只剩 kept 一个节点，地址还是对方机器的 /files 路径（本机文件不存在）
        Map<String, Object> keptData = new LinkedHashMap<>();
        keptData.put("type", "VIDEO");
        keptData.put("url", "/files/2026/11/remote.mp4");
        // 本地有版本列表：常规的 shouldTakeRemote 判定会保守地"不动"，
        // 只有「本机根本没有这个文件」这条兜底才应该把地址换掉
        keptData.put("versions", List.of(Map.of("url", "/files/2026/11/remote.mp4")));
        ProjectDtos.NodeView kept = new ProjectDtos.NodeView("kept", "VIDEO", "视频", 1, 2, 352d, 198d, 0,
                "DONE", keptData);
        when(projectService.getCanvas(1L, 100L)).thenReturn(new ProjectDtos.CanvasDetail(
                new ProjectDtos.CanvasView(100L, 3L, "画布 1", null, 0, 6),
                List.of(kept), List.of(), "EDITOR"));

        // 云端：kept 已经有公网地址；deleted-1 是用户删掉的；new-1 是本地没有的
        Map<String, Object> remoteKept = new LinkedHashMap<>();
        remoteKept.put("type", "VIDEO");
        remoteKept.put("url", "https://cdn.example.com/remote.mp4");
        Map<String, Object> deletedData = new LinkedHashMap<>();
        deletedData.put("type", "IMAGE");
        Map<String, Object> newData = new LinkedHashMap<>();
        newData.put("type", "IMAGE");
        String payload = mapper.writeValueAsString(Map.of(
                "nodes", List.of(
                        nodeJson("kept", remoteKept),
                        nodeJson("deleted-1", deletedData),
                        nodeJson("new-1", newData)),
                "edges", List.of()));
        JsonNode latest = mapper.readTree("{\"version\":9,\"payload\":" + mapper.writeValueAsString(payload) + "}");
        when(client.latestSnapshot(900L)).thenReturn(latest);
        when(client.listSnapshots(900L, 6)).thenReturn(mapper.readTree("[]"));
        when(tombstoneService.deletedKeys(100L, CanvasTombstoneService.KIND_NODE)).thenReturn(Set.of("deleted-1"));
        when(tombstoneService.deletedKeys(100L, CanvasTombstoneService.KIND_EDGE)).thenReturn(Set.of());
        when(projectService.saveGraph(anyLong(), anyLong(), any())).thenReturn(7);

        Map<String, Object> result = controller.mergeCloudSnapshot(100L).data();

        assertEquals(1, result.get("addedNodes"), "只补本地从未有过的节点");
        assertEquals(1, result.get("skippedDeleted"), "用户删掉的节点要被墓碑挡住");
        assertEquals(1, result.get("fixedNodes"), "本地 /files 在本机不存在，要换成云端公网地址");
        verify(projectService).saveGraph(anyLong(), anyLong(), any());
    }

    private Map<String, Object> nodeJson(String key, Map<String, Object> data) {
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("key", key);
        node.put("type", data.get("type"));
        node.put("title", key);
        node.put("x", 1);
        node.put("y", 2);
        node.put("width", 352);
        node.put("height", 198);
        node.put("zIndex", 0);
        node.put("status", "DONE");
        node.put("data", data);
        return node;
    }
}
