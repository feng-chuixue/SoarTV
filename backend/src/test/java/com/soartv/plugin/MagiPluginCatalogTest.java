package com.soartv.plugin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** MAGI（SandAI 官网）内置插件：注册、manifest 结构、parts 拼装与模型目录。 */
class MagiPluginCatalogTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void registeredInBuiltinIndex() {
        BuiltinCatalog catalog = new BuiltinCatalog(mapper);
        BuiltinCatalog.Builtin builtin = catalog.find("magi");
        assertNotNull(builtin, "magi 必须在 builtin-index.json 里注册");
        assertEquals("MAGI 官网", builtin.name());
        assertTrue(builtin.capabilities().contains("video"));
        assertTrue(builtin.providerIds().contains("magi"));
    }

    @Test
    void manifestUsesNativeV2Endpoint() {
        BuiltinCatalog catalog = new BuiltinCatalog(mapper);
        JsonNode provider = catalog.manifest("magi").path("contributes").path("providers").path(0);
        assertEquals("POST", provider.path("create").path("method").asText());
        assertEquals("/v2/generations", provider.path("create").path("path").asText());
        assertEquals("/v2/generations/{{taskId}}", provider.path("poll").path("path").asText());
        assertEquals("https://api.sandai.cn", provider.path("baseUrl").asText());
        assertEquals("bearer", provider.path("auth").path("type").asText());
    }

    @Test
    void partsCarryTextAndReferences() {
        BuiltinCatalog catalog = new BuiltinCatalog(mapper);
        JsonNode body = catalog.manifest("magi").path("contributes").path("providers").path(0)
                .path("create").path("body");
        PluginExpression expr = new PluginExpression(mapper);

        Map<String, Object> image = new LinkedHashMap<>();
        image.put("url", "https://cdn.example.com/a.png");
        image.put("order", 0);
        Map<String, Object> audio = new LinkedHashMap<>();
        audio.put("url", "https://cdn.example.com/a.mp3");
        audio.put("order", 1);
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("model", "magi-2");
        request.put("prompt", "镜头缓慢推进");
        request.put("images", List.of(image));
        request.put("videos", List.of());
        request.put("audios", List.of(audio));
        request.put("duration", "5");
        request.put("aspectRatio", "16:9");
        request.put("resolution", "1080p");
        Map<String, Object> env = Map.of("request", request);

        Object parts = expr.eval(body.get("parts"), env);
        assertTrue(parts instanceof List<?>);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> list = (List<Map<String, Object>>) parts;
        assertEquals(3, list.size(), "text + 1 图 + 1 音频");
        assertEquals("text", list.get(0).get("type"));
        assertEquals("镜头缓慢推进", list.get(0).get("text"));
        assertEquals("reference_image", list.get(1).get("type"));
        assertEquals("reference_audio", list.get(2).get("type"));
        assertEquals(5, expr.eval(body.get("duration"), env), "duration 要按整数提交");
        assertEquals("16:9", expr.eval(body.get("aspectRatio"), env));
    }

    @Test
    void modelCatalogCarriesLimitsAndPrice() {
        BuiltinCatalog catalog = new BuiltinCatalog(mapper);
        JsonNode models = catalog.resource("magi", "models.json").path("models");
        assertEquals(1, models.size());
        JsonNode model = models.get(0);
        assertEquals("magi-2", model.path("id").asText());
        assertEquals("VIDEO", model.path("capability").asText());
        assertEquals("per_second", model.path("billing").asText());
        assertEquals(0.5, model.path("price").asDouble());
        assertEquals(27, model.path("seconds_allowed").size(), "4..30 共 27 档");
        assertEquals(6, model.path("ratios").size());
        assertTrue(model.path("resolutions").toString().contains("1080p"));
        assertFalse(model.path("priceText").asText().isBlank());
    }
}
