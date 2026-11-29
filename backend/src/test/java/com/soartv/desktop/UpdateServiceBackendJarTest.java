package com.soartv.desktop;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.soartv.config.UiAssetLocator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.client.RestClient;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 热更包携带后端 jar：解压后暂存到数据目录等重启替换，不留在前端产物目录里。
 */
class UpdateServiceBackendJarTest {

    private UpdateService service(UiAssetLocator ui) {
        return new UpdateService(mock(RestClient.class), ui, new ObjectMapper(), "", "");
    }

    private byte[] zip(String indexHtml, byte[] backendJar) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(out)) {
            zos.putNextEntry(new ZipEntry("index.html"));
            zos.write(indexHtml.getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("version.json"));
            zos.write("{\"version\":\"1.2.64\"}".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
            if (backendJar != null) {
                zos.putNextEntry(new ZipEntry("soartv-backend.jar"));
                zos.write(backendJar);
                zos.closeEntry();
            }
        }
        return out.toByteArray();
    }

    @Test
    void stagesBackendJarForNextRestart(@TempDir Path dataDir) throws Exception {
        UiAssetLocator ui = mock(UiAssetLocator.class);
        when(ui.overrideRoot()).thenReturn(dataDir.resolve("ui-update"));
        when(ui.switchTo(any(Path.class))).thenReturn(true);
        byte[] jar = new byte[2_000_000];
        java.util.Arrays.fill(jar, (byte) 1);

        UpdateService.ApplyView view = service(ui).applyZip(zip("<html></html>", jar), "1.2.64");

        assertTrue(view.applied());
        assertTrue(view.backendUpdated());
        Path pending = dataDir.resolve("backend-pending.jar");
        assertTrue(Files.isRegularFile(pending), "应在数据目录暂存待替换 jar");
        assertArrayEquals(jar, Files.readAllBytes(pending));
        // 前端产物目录里不能留 jar（否则会被当作静态资源托管）
        try (var dirs = Files.list(dataDir.resolve("ui-update"))) {
            Path versionDir = dirs.findFirst().orElseThrow();
            assertFalse(Files.exists(versionDir.resolve("soartv-backend.jar")));
        }
    }

    @Test
    void webOnlyUpdateDoesNotTouchBackend(@TempDir Path dataDir) throws Exception {
        UiAssetLocator ui = mock(UiAssetLocator.class);
        when(ui.overrideRoot()).thenReturn(dataDir.resolve("ui-update"));
        when(ui.switchTo(any(Path.class))).thenReturn(true);

        UpdateService.ApplyView view = service(ui).applyZip(zip("<html></html>", null), "1.2.64");

        assertTrue(view.applied());
        assertFalse(view.backendUpdated());
        assertFalse(Files.exists(dataDir.resolve("backend-pending.jar")));
    }

    @Test
    void rejectsSuspiciouslySmallJar(@TempDir Path dataDir) throws Exception {
        UiAssetLocator ui = mock(UiAssetLocator.class);
        when(ui.overrideRoot()).thenReturn(dataDir.resolve("ui-update"));
        when(ui.switchTo(any(Path.class))).thenReturn(true);

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> service(ui).applyZip(zip("<html></html>", new byte[1024]), "1.2.64"));

        assertTrue(error.getMessage().contains("后端 jar"));
        assertFalse(Files.exists(dataDir.resolve("backend-pending.jar")));
        try (var dirs = Files.list(dataDir.resolve("ui-update"))) {
            assertEquals(0, dirs.count(), "失败的版本目录应被清理");
        }
    }
}
