package com.soartv.plugin;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.soartv.model.ModelOptionsService;
import com.soartv.plugin.PluginService;
import com.soartv.plugin.PluginDtos.ProviderDef;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 参考素材按类型分拣：视频/音频不能混进 images，否则上游会当成「参考图格式不支持」。 */
class PluginRuntimeReferenceSplitTest {

    private PluginRuntime runtime() {
        ObjectMapper mapper = new ObjectMapper();
        return new PluginRuntime(new PluginExpression(mapper), mapper,
                new ModelOptionsService(RestClient.create(), org.mockito.Mockito.mock(PluginService.class)));
    }

    private ProviderDef emptyDef() {
        ObjectMapper mapper = new ObjectMapper();
        return new ProviderDef("test", "test-video", mapper.createObjectNode(),
                mapper.createObjectNode(), false, "");
    }

    private Map<String, Object> params(Object references) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("references", references);
        params.put("count", 1);
        params.put("duration", "5");
        return params;
    }

    @Test
    void splitsImagesVideosAndAudiosByDeclaredType() {
        Map<String, Object> request = runtime().buildRequest(
                "", "prompt", "VIDEO",
                params(List.of(
                        Map.of("url", "/files/a.png", "type", "IMAGE"),
                        Map.of("url", "/files/b.mp4", "type", "VIDEO"),
                        Map.of("url", "/files/c.mp3", "type", "AUDIO"))),
                emptyDef());

        List<?> images = (List<?>) request.get("images");
        List<?> videos = (List<?>) request.get("videos");
        List<?> audios = (List<?>) request.get("audios");
        assertEquals(1, images.size(), "图片只该进 images");
        assertEquals(1, videos.size(), "视频该进 videos");
        assertEquals(1, audios.size(), "音频该进 audios");
        assertEquals("reference_image", ((Map<?, ?>) images.get(0)).get("role"));
        assertEquals("reference_video", ((Map<?, ?>) videos.get(0)).get("role"));
        assertEquals("reference_audio", ((Map<?, ?>) audios.get(0)).get("role"));
    }

    @Test
    void fallsBackToExtensionWhenTypeMissing() {
        Map<String, Object> request = runtime().buildRequest(
                "", "prompt", "VIDEO",
                params(List.of(
                        "https://cdn.example.com/clip.mp4?token=abc",
                        "https://cdn.example.com/voice.m4a",
                        "https://cdn.example.com/pic.webp")),
                emptyDef());

        assertEquals(1, ((List<?>) request.get("images")).size());
        assertEquals(1, ((List<?>) request.get("videos")).size());
        assertEquals(1, ((List<?>) request.get("audios")).size());
    }

    @Test
    void keepsExplicitRoleAndMimeDetection() {
        Map<String, Object> firstFrame = new LinkedHashMap<>();
        firstFrame.put("url", "/files/frame.png");
        firstFrame.put("role", "first_frame");
        Map<String, Object> videoByMime = new LinkedHashMap<>();
        videoByMime.put("url", "/files/noext");
        videoByMime.put("mimeType", "video/mp4");

        Map<String, Object> request = runtime().buildRequest(
                "", "prompt", "VIDEO", params(List.of(firstFrame, videoByMime)), emptyDef());

        Map<?, ?> image = (Map<?, ?>) ((List<?>) request.get("images")).get(0);
        assertEquals("first_frame", image.get("role"), "显式 role 不能被覆盖");
        assertEquals(1, ((List<?>) request.get("videos")).size(), "mime 为 video 时应进 videos");
        assertTrue(((List<?>) request.get("images")).size() == 1);
    }
}
