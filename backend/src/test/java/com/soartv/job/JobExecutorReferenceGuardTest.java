package com.soartv.job;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.soartv.asset.AssetService;
import com.soartv.asset.FileStorageService;
import com.soartv.common.BizException;
import com.soartv.common.CryptoService;
import com.soartv.config.AppProperties;
import com.soartv.job.mapper.GenerationJobMapper;
import com.soartv.job.provider.ProviderHttp;
import com.soartv.model.mapper.ModelChannelMapper;
import com.soartv.plugin.MediaReferenceResolver;
import com.soartv.plugin.PluginParamGuard;
import com.soartv.plugin.PluginProtocolResolver;
import com.soartv.plugin.PluginRuntime;
import com.soartv.plugin.PluginService;
import com.soartv.project.NodeStateService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 提交前参考素材校验：素材取不到时必须阻断提交，且不能把素材从参考列表里静默删掉。
 */
class JobExecutorReferenceGuardTest {

    @TempDir
    Path root;

    private JobExecutor executor() {
        FileStorageService storage = mock(FileStorageService.class);
        when(storage.root()).thenReturn(root);
        AppProperties props = mock(AppProperties.class);
        when(props.getJob()).thenReturn(mock(AppProperties.Job.class));
        return new JobExecutor(mock(GenerationJobMapper.class), mock(ModelChannelMapper.class),
                mock(CryptoService.class), storage, mock(AssetService.class), mock(NodeStateService.class),
                mock(ProviderHttp.class), new ObjectMapper(), props, List.of(), List.of(),
                mock(PluginProtocolResolver.class), mock(PluginService.class), mock(PluginRuntime.class),
                mock(MediaReferenceResolver.class), mock(PluginParamGuard.class));
    }

    private Map<String, Object> paramsWith(Object... urlsAndNames) {
        java.util.List<Map<String, Object>> refs = new java.util.ArrayList<>();
        for (int i = 0; i < urlsAndNames.length; i += 2) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("url", urlsAndNames[i]);
            item.put("name", urlsAndNames[i + 1]);
            refs.add(item);
        }
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("references", refs);
        return params;
    }

    @Test
    void dropsReferenceWithoutUrl() {
        // 没有地址的引用不是素材：跳过不提交，也不因为它挡住整次生成
        assertDoesNotThrow(() -> executor().ensureReferencesReachable(paramsWith("", "魏总")));
    }

    @Test
    void attachImagesDropsReferenceWithoutUrl() {
        Map<String, Object> params = paramsWith("", "魏总");

        executor().attachReferenceImages(params);

        assertNull(params.get("images"));
    }

    @Test
    void blocksMissingLocalFile() {
        BizException ex = assertThrows(BizException.class,
                () -> executor().ensureReferencesReachable(paramsWith("/files/2026/12/missing.png", "场景图")));
        assertTrue(ex.getMessage().contains("本地素材不存在"), ex.getMessage());
    }

    @Test
    void passesWhenLocalFileExists() throws Exception {
        Path dir = root.resolve("2026/12");
        Files.createDirectories(dir);
        Files.write(dir.resolve("ok.png"), new byte[]{1, 2, 3});

        assertDoesNotThrow(() -> executor().ensureReferencesReachable(paramsWith("/files/2026/12/ok.png", "场景图")));
    }

    @Test
    void attachImagesBlocksMissingLocalFileInsteadOfDroppingIt() {
        Map<String, Object> params = paramsWith("/files/2026/12/missing.png", "场景图");
        BizException ex = assertThrows(BizException.class, () -> executor().attachReferenceImages(params));
        assertTrue(ex.getMessage().contains("本机不存在"), ex.getMessage());
    }

    @Test
    void attachImagesConvertsExistingLocalFileWithoutDroppingIt() throws Exception {
        Path dir = root.resolve("2026/12");
        Files.createDirectories(dir);
        Files.write(dir.resolve("ok.png"), new byte[]{1, 2, 3});
        Map<String, Object> params = paramsWith("/files/2026/12/ok.png", "场景图");

        executor().attachReferenceImages(params);

        @SuppressWarnings("unchecked")
        List<String> images = (List<String>) params.get("images");
        assertEquals(1, images.size());
        assertTrue(images.get(0).startsWith("data:image/png;base64,"), images.get(0));
    }
}
