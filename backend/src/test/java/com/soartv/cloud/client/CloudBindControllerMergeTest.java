package com.soartv.cloud.client;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.soartv.project.ProjectDtos;
import com.soartv.asset.AssetService;
import com.soartv.asset.FileStorageService;
import com.soartv.project.CanvasTombstoneService;
import com.soartv.project.ProjectService;
import com.soartv.project.mapper.CanvasMapper;
import com.soartv.project.mapper.ProjectMapper;
import com.soartv.project.mapper.ProjectMemberMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * 云端对齐的同 key 节点合并规则。
 *
 * <p>重点保护两种情况：
 * <ul>
 *   <li>另一台机器重新生成并上云后，旧机器点一次「云端对齐」能把节点地址换到云端新产物；</li>
 *   <li>本地刚生成、还没上云的产物（/files 地址、版本更长）不能被云端旧地址盖回去。</li>
 * </ul>
 */
class CloudBindControllerMergeTest {

    private CloudBindController controller;
    private Method shouldTakeRemote;
    private Method withRemoteMedia;

    @BeforeEach
    void setUp() throws Exception {
        controller = new CloudBindController(
                mock(ProjectMapper.class),
                mock(CanvasMapper.class),
                mock(CloudSyncClient.class),
                mock(CloudSyncService.class),
                mock(CloudBridgeService.class),
                mock(CloudSyncSettings.class),
                new ObjectMapper(),
                mock(ProjectService.class),
                mock(ProjectMemberMapper.class),
                mock(AssetService.class),
                mock(CanvasTombstoneService.class),
                mock(FileStorageService.class));
        shouldTakeRemote = CloudBindController.class.getDeclaredMethod(
                "shouldTakeRemote", ProjectDtos.NodeView.class, ProjectDtos.NodeView.class);
        shouldTakeRemote.setAccessible(true);
        withRemoteMedia = CloudBindController.class.getDeclaredMethod(
                "withRemoteMedia", ProjectDtos.NodeView.class, ProjectDtos.NodeView.class);
        withRemoteMedia.setAccessible(true);
    }

    private boolean take(ProjectDtos.NodeView local, ProjectDtos.NodeView remote) throws Exception {
        return (boolean) shouldTakeRemote.invoke(controller, local, remote);
    }

    private ProjectDtos.NodeView node(String title, String url, Long assetId, List<Map<String, Object>> versions) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("type", "VIDEO");
        data.put("title", title);
        data.put("url", url);
        if (assetId != null) {
            data.put("assetId", assetId);
        }
        if (versions != null) {
            data.put("versions", new ArrayList<>(versions));
        }
        data.put("prompt", "prompt-" + title);
        return new ProjectDtos.NodeView("video-1", "VIDEO", title, 10d, 20d, 352d, 198d, 0, "DONE", data);
    }

    private Map<String, Object> version(String url, long assetId) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("url", url);
        map.put("assetId", assetId);
        return map;
    }

    @Test
    void takesRemoteWhenCloudHasNewProductVersion() throws Exception {
        // 本地停在旧视频，云端版本列表多出一条新产物（另一台机器生成并上云）
        ProjectDtos.NodeView local = node("32-2", "https://imgai.nmhmt.com/soartv/a.mp4", 187L,
                List.of(version("https://imgai.nmhmt.com/soartv/a.mp4", 187)));
        ProjectDtos.NodeView remote = node("32-2", "https://imgai.nmhmt.com/soartv/b.mp4", 190L,
                List.of(version("https://imgai.nmhmt.com/soartv/a.mp4", 187),
                        version("https://imgai.nmhmt.com/soartv/b.mp4", 190)));

        assertTrue(take(local, remote));
    }

    @Test
    void keepsLocalWhenLocalGeneratedNewVideoNotYetUploaded() throws Exception {
        // 本地刚生成的新视频还是 /files 路径、版本更多；云端只有旧地址
        ProjectDtos.NodeView local = node("32-2", "/files/2026/11/63d0.mp4", 190L,
                List.of(version("https://imgai.nmhmt.com/soartv/a.mp4", 187),
                        version("/files/2026/11/63d0.mp4", 190)));
        ProjectDtos.NodeView remote = node("32-2", "https://imgai.nmhmt.com/soartv/a.mp4", 187L,
                List.of(version("https://imgai.nmhmt.com/soartv/a.mp4", 187)));

        assertFalse(take(local, remote));
    }

    @Test
    void takesRemoteWhenSameAssetWasUploaded() throws Exception {
        // 同一份素材（assetId 相同）本地还是 /files，云端已是公网地址
        ProjectDtos.NodeView local = node("32-2", "/files/2026/11/63d0.mp4", 190L,
                List.of(version("/files/2026/11/63d0.mp4", 190)));
        ProjectDtos.NodeView remote = node("32-2", "https://imgai.nmhmt.com/soartv/b.mp4", 190L,
                List.of(version("https://imgai.nmhmt.com/soartv/b.mp4", 190)));

        assertTrue(take(local, remote));
    }

    @Test
    void ignoresSameUrl() throws Exception {
        ProjectDtos.NodeView local = node("32-2", "https://imgai.nmhmt.com/soartv/a.mp4", 187L,
                List.of(version("https://imgai.nmhmt.com/soartv/a.mp4", 187)));
        ProjectDtos.NodeView remote = node("32-2", "https://imgai.nmhmt.com/soartv/a.mp4", 187L,
                List.of(version("https://imgai.nmhmt.com/soartv/a.mp4", 187)));

        assertFalse(take(local, remote));
    }

    @Test
    void takesRemoteForLegacyLocalPathWithoutVersions() throws Exception {
        // 老数据没有 versions：本地还是 /files 时，仍用云端公网地址修掉
        ProjectDtos.NodeView local = node("图", "/files/2026/11/a.png", null, null);
        ProjectDtos.NodeView remote = node("图", "https://imgai.nmhmt.com/soartv/a.png", null, null);

        assertTrue(take(local, remote));
    }

    @Test
    void keepsLocalEditsWhenApplyingRemoteMedia() throws Exception {
        ProjectDtos.NodeView local = node("本地标题", "https://imgai.nmhmt.com/soartv/a.mp4", 187L,
                List.of(version("https://imgai.nmhmt.com/soartv/a.mp4", 187)));
        ProjectDtos.NodeView remote = node("云端标题", "https://imgai.nmhmt.com/soartv/b.mp4", 190L,
                List.of(version("https://imgai.nmhmt.com/soartv/a.mp4", 187),
                        version("https://imgai.nmhmt.com/soartv/b.mp4", 190)));
        @SuppressWarnings("unchecked")
        Map<String, Object> localData = (Map<String, Object>) local.data();
        localData.put("status", "IDLE");

        ProjectDtos.NodeView merged =
                (ProjectDtos.NodeView) withRemoteMedia.invoke(controller, local, remote);

        assertEquals("本地标题", merged.title());
        assertEquals(10d, merged.x());
        @SuppressWarnings("unchecked")
        Map<String, Object> data = (Map<String, Object>) merged.data();
        assertEquals("prompt-本地标题", data.get("prompt"));
        assertEquals("https://imgai.nmhmt.com/soartv/b.mp4", data.get("url"));
        assertEquals(190L, ((Number) data.get("assetId")).longValue());
        assertEquals("DONE", data.get("status"));
        assertEquals(2, ((List<?>) data.get("versions")).size());
    }

    @Test
    void doesNotTouchNodeThatIsGeneratingLocally() throws Exception {
        // 本地正在生成时，云端旧地址不能被采用，否则会打断本地产物回填
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("url", "/files/2026/11/running.mp4");
        ProjectDtos.NodeView local = new ProjectDtos.NodeView("video-1", "VIDEO", "32-2", 10d, 20d,
                352d, 198d, 0, "RUNNING", data);
        ProjectDtos.NodeView remote = node("32-2", "https://imgai.nmhmt.com/soartv/a.mp4", 187L,
                List.of(version("https://imgai.nmhmt.com/soartv/a.mp4", 187)));

        assertFalse(take(local, remote));
    }
}
