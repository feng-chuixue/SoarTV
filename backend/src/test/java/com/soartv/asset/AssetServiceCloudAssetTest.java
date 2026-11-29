package com.soartv.asset;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.soartv.asset.mapper.AssetMapper;
import com.soartv.asset.entity.Asset;
import com.soartv.project.mapper.CanvasMapper;
import com.soartv.project.mapper.CanvasNodeMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 云端对齐补下载：把云端素材拉一份到本地，并登记云端地址（下次对齐不重复下载）。
 */
class AssetServiceCloudAssetTest {

    private static final String CLOUD_URL = "https://imgai.nmhmt.com/soartv/2026/11/a5464b5819c34303af6a99069ab6871b.mp4";

    private AssetService service(AssetMapper assetMapper, FileStorageService storage) {
        return new AssetService(assetMapper, storage, mock(CloudAssetPublisher.class),
                mock(CanvasMapper.class), mock(CanvasNodeMapper.class),
                mock(ObjectProvider.class), mock(com.soartv.collab.CanvasCollabHub.class),
                new ObjectMapper(), "ffmpeg", "ffprobe");
    }

    @Test
    void downloadsMissingCloudAssetAndRecordsCloudUrl() {
        AssetMapper assetMapper = mock(AssetMapper.class);
        FileStorageService storage = mock(FileStorageService.class);
        when(assetMapper.selectOne(any())).thenReturn(null);
        when(assetMapper.insert(any(Asset.class))).thenAnswer(invocation -> {
            ((Asset) invocation.getArgument(0)).setId(7L);
            return 1;
        });
        when(storage.download(eq(CLOUD_URL), anyString())).thenReturn(
                new FileStorageService.StoredFile("/files/2026/11/local.mp4", Path.of("/tmp/local.mp4"),
                        1876826L, "video/mp4", "local.mp4"));

        Long id = service(assetMapper, storage).ensureCloudAsset(1L, CLOUD_URL, "32-2");

        assertEquals(7L, id);
        ArgumentCaptor<Asset> captor = ArgumentCaptor.forClass(Asset.class);
        verify(assetMapper).insert(captor.capture());
        Asset saved = captor.getValue();
        // 记录云端地址，不要记本地 /files，否则下次对齐会认为没素材、反复下载
        assertEquals(CLOUD_URL, saved.getUrl());
        assertEquals("VIDEO", saved.getType());
        assertEquals("CANVAS", saved.getSource());
        assertEquals(1876826L, saved.getSizeBytes());
        assertEquals("32-2", saved.getName());
    }

    @Test
    void skipsWhenAssetAlreadyRegistered() {
        AssetMapper assetMapper = mock(AssetMapper.class);
        FileStorageService storage = mock(FileStorageService.class);
        Asset existing = new Asset();
        existing.setId(9L);
        existing.setUrl(CLOUD_URL);
        when(assetMapper.selectOne(any())).thenReturn(existing);

        Long id = service(assetMapper, storage).ensureCloudAsset(1L, CLOUD_URL, "32-2");

        assertEquals(9L, id);
        verify(storage, never()).download(anyString(), anyString());
    }

    @Test
    void ignoresLocalUrl() {
        AssetMapper assetMapper = mock(AssetMapper.class);
        FileStorageService storage = mock(FileStorageService.class);

        assertNull(service(assetMapper, storage).ensureCloudAsset(1L, "/files/2026/11/a.mp4", "a"));
        verify(assetMapper, never()).insert(any(Asset.class));
    }
}
