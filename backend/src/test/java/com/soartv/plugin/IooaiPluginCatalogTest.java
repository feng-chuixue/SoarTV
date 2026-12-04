package com.soartv.plugin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * IOOAI 内置插件：索引注册、manifest 结构与模型目录完整性。
 *
 * <p>模型目录是发布物的一部分（时长/比例/分辨率/价格/专属字段都写在里面），
 * 这里锁住关键字段，避免以后改模型清单时把价格或档位漏掉。
 */
class IooaiPluginCatalogTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void registeredInBuiltinIndex() {
        BuiltinCatalog catalog = new BuiltinCatalog(mapper);
        BuiltinCatalog.Builtin builtin = catalog.find("iooai");
        assertNotNull(builtin, "iooai 必须在 builtin-index.json 里注册");
        assertTrue(builtin.capabilities().contains("video"));
        assertTrue(builtin.capabilities().contains("image"));
        assertTrue(builtin.providerIds().contains("iooai"));
        assertTrue(builtin.providerIds().contains("iooai-image"));
    }

    @Test
    void manifestHasBothProviders() {
        BuiltinCatalog catalog = new BuiltinCatalog(mapper);
        JsonNode manifest = catalog.manifest("iooai");
        assertEquals("beeftv.plugin/v2", manifest.path("apiVersion").asText());
        JsonNode providers = manifest.path("contributes").path("providers");
        assertEquals(2, providers.size());

        JsonNode video = providers.get(0);
        assertEquals("iooai", video.path("id").asText());
        assertEquals("POST", video.path("create").path("method").asText());
        assertEquals("/v1/videos", video.path("create").path("path").asText());
        assertEquals("/v1/videos/{{taskId}}", video.path("poll").path("path").asText());
        assertEquals("https://api.iooai.cn", video.path("baseUrl").asText());

        JsonNode image = providers.get(1);
        assertEquals("iooai-image", image.path("id").asText());
        assertEquals("/v1/images/generations", image.path("create").path("path").asText());
    }

    @Test
    void referenceArraysCarryUrlsNotNulls() {
        // 回归：参考素材解析结果是 {url,type,name,order}，没有 value 字段。
        // 之前这里写成 {"$ref":"media.value"}，提交给上游的是 [null, null...]，
        // 上游就会报 Reference preparation failed before video submission。
        BuiltinCatalog catalog = new BuiltinCatalog(mapper);
        JsonNode body = catalog.manifest("iooai").path("contributes").path("providers").path(0)
                .path("create").path("body");
        PluginExpression expr = new PluginExpression(mapper);

        Map<String, Object> media = new LinkedHashMap<>();
        media.put("url", "https://cdn.example.com/a.png");
        media.put("type", "image");
        media.put("order", 0);
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("model", "m");
        request.put("prompt", "p");
        request.put("images", List.of(media));
        request.put("videos", List.of());
        request.put("audios", List.of());
        Map<String, Object> env = Map.of("request", request);

        assertEquals(List.of("https://cdn.example.com/a.png"), expr.eval(body.get("images"), env));
        assertEquals(PluginExpression.OMIT, expr.eval(body.get("videos"), env));
        assertEquals(PluginExpression.OMIT, expr.eval(body.get("audios"), env));
    }

    @Test
    void modelCatalogCarriesPricingAndLimits() {
        BuiltinCatalog catalog = new BuiltinCatalog(mapper);
        JsonNode models = catalog.resource("iooai", "models.json").path("models");
        assertEquals(77, models.size(), "IOOAI 线上模型清单是 77 个（66 视频 + 11 图片）");

        Set<String> ids = new HashSet<>();
        int video = 0;
        int image = 0;
        for (JsonNode model : models) {
            String id = model.path("id").asText("");
            assertFalse(id.isBlank());
            assertTrue(ids.add(id), "模型 id 不能重复: " + id);
            assertTrue(model.hasNonNull("price"), "缺价格: " + id);
            assertTrue(model.has("billing"), "缺计费方式: " + id);
            assertTrue(model.has("ratios"), "缺比例: " + id);
            assertTrue(model.has("resolutions"), "缺分辨率: " + id);
            assertTrue(model.has("seconds_allowed") || model.has("seconds"), "缺时长: " + id);
            assertTrue(model.path("interfaceType").asText("").startsWith("iooai"), "缺接口类型: " + id);
            if ("VIDEO".equals(model.path("capability").asText())) {
                video++;
            } else {
                image++;
            }
        }
        assertEquals(66, video);
        assertEquals(11, image);
    }
}
