package com.soartv.job;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.soartv.asset.AssetDtos;
import com.soartv.asset.AssetService;
import com.soartv.asset.FileStorageService;
import com.soartv.common.BizException;
import com.soartv.common.CryptoService;
import com.soartv.config.AppProperties;
import com.soartv.job.entity.GenerationJob;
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

import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 「查询结果」回填的产物归属校验。
 *
 * <p>事故形态：任务的结果被错位关联到旧素材（名字不含任务号），
 * 用户点「查询结果」时绝不能拿那张旧素材的 url 覆盖节点——否则新片会被旧片替换。
 */
class JobExecutorRequeryGuardTest {

    @TempDir
    Path root;

    private final GenerationJobMapper jobMapper = mock(GenerationJobMapper.class);
    private final AssetService assetService = mock(AssetService.class);
    private final NodeStateService nodeStateService = mock(NodeStateService.class);

    private JobExecutor executor() {
        FileStorageService storage = mock(FileStorageService.class);
        when(storage.root()).thenReturn(root);
        AppProperties props = mock(AppProperties.class);
        when(props.getJob()).thenReturn(mock(AppProperties.Job.class));
        return new JobExecutor(jobMapper, mock(ModelChannelMapper.class),
                mock(CryptoService.class), storage, assetService, nodeStateService,
                mock(ProviderHttp.class), new ObjectMapper(), props, List.of(), List.of(),
                mock(PluginProtocolResolver.class), mock(PluginService.class), mock(PluginRuntime.class),
                mock(MediaReferenceResolver.class), mock(PluginParamGuard.class));
    }

    private GenerationJob succeededJob(long id, long userId, long resultAssetId) {
        GenerationJob job = new GenerationJob();
        job.setId(id);
        job.setUserId(userId);
        job.setCanvasId(100L);
        job.setNodeKey("n" + id);
        job.setCapability("VIDEO");
        job.setStatus("SUCCEEDED");
        job.setProgress(100);
        job.setResultAssetId(resultAssetId);
        return job;
    }

    private AssetDtos.AssetView asset(long id, String name, String url) {
        return new AssetDtos.AssetView(id, "VIDEO", name, url, null,
                "video/mp4", 2048L, 1, 1, 3, "GENERATED", LocalDateTime.now());
    }

    @Test
    void refusesToRefillNodeWithMisattributedAsset() {
        when(jobMapper.selectById(7L)).thenReturn(succeededJob(7L, 1L, 13L));
        // 资产名不含 #7：是错位关联到旧素材（比如 12-01 的 40-4）
        when(assetService.listByIds(1L, List.of(13L)))
                .thenReturn(List.of(asset(13L, "40-4", "https://cdn.example.com/old.mp4")));

        BizException ex = assertThrows(BizException.class, () -> executor().requery(7L, 1L));

        assertTrue(ex.getMessage().contains("产物归属校验失败"), ex.getMessage());
        verify(nodeStateService, never()).update(any(), anyString(), anyString(), anyMap(), any());
    }

    @Test
    void refillsNodeWhenAssetBelongsToJob() {
        when(jobMapper.selectById(7L)).thenReturn(succeededJob(7L, 1L, 13L));
        when(assetService.listByIds(1L, List.of(13L)))
                .thenReturn(List.of(asset(13L, "生成的视频 #7", "https://cdn.example.com/ok.mp4")));

        Map<String, Object> out = executor().requery(7L, 1L);

        assertEquals("SUCCEEDED", out.get("status"));
        assertEquals(true, out.get("refilled"));
        verify(nodeStateService).update(eq(100L), eq("n7"), eq("DONE"), anyMap(), eq(1L));
    }
}
