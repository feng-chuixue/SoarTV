package com.soartv.plugin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 随应用发布的接口（各家模型的请求格式）。
 * 清单来自 BeefTV 的 plugin-packages/*&#47;manifest.json，只含声明式协议，不含密钥与代码。
 * 索引让列表页不必解析 68 份完整清单，详情与执行时按 id 懒加载。
 */
@Component
public class BuiltinCatalog {

    private static final Logger log = LoggerFactory.getLogger(BuiltinCatalog.class);
    private static final Set<String> ALLOWED_RESOURCES = Set.of("models.json", "interfaces.json");

    public record Builtin(String dir, String id, String name, String version, String author,
                          String description, String apiVersion, List<String> capabilities,
                          List<String> providerIds, int presetCount, List<String> permissions,
                          boolean hasDocumentation) {
    }

    private final ObjectMapper mapper;
    private final List<Builtin> items = new ArrayList<>();
    private final Map<String, Builtin> byId = new LinkedHashMap<>();
    /**
     * 懒加载的清单缓存。必须是并发安全的：模型向导会在一个页面里并发拉 presets / catalog / 渠道，
     * 两个线程同时对普通 HashMap 做 computeIfAbsent 会抛 ConcurrentModificationException（曾是 500 的来源）。
     */
    private final Map<String, JsonNode> manifests = new ConcurrentHashMap<>();

    public BuiltinCatalog(ObjectMapper mapper) {
        this.mapper = mapper;
        load();
    }

    private void load() {
        try (InputStream in = new ClassPathResource("plugins/builtin-index.json").getInputStream()) {
            JsonNode index = mapper.readTree(in.readAllBytes());
            for (JsonNode node : index) {
                List<String> caps = strings(node.path("capabilities"));
                List<String> providers = new ArrayList<>();
                if (node.path("providers").isArray()) {
                    for (JsonNode p : node.path("providers")) {
                        providers.add(p.path("id").asText(""));
                    }
                }
                Builtin item = new Builtin(
                        node.path("dir").asText(""),
                        node.path("id").asText(""),
                        node.path("name").asText(node.path("id").asText("")),
                        node.path("version").asText("1.0.0"),
                        node.path("author").asText(""),
                        node.path("description").asText(""),
                        node.path("apiVersion").asText("beeftv.plugin/v1"),
                        caps,
                        providers,
                        node.path("presets").asInt(0),
                        strings(node.path("permissions")),
                        node.path("hasDocumentation").asBoolean(false));
                items.add(item);
                byId.put(item.id(), item);
            }
            log.info("已加载内置接口插件 {} 个", items.size());
        } catch (Exception e) {
            log.error("内置接口清单加载失败，插件中心将只有用户安装的插件", e);
        }
    }

    public List<Builtin> items() {
        return items;
    }

    public Builtin find(String id) {
        return byId.get(id);
    }

    /**
     * 读取内置插件自带的附属资源（模型目录、接口类型目录等）。
     * 只允许白名单文件名，避免把 pluginId/file 当路径穿越用。
     */
    public JsonNode resource(String pluginId, String file) {
        if (!ALLOWED_RESOURCES.contains(file) || byId.get(pluginId) == null) {
            return mapper.missingNode();
        }
        Builtin item = byId.get(pluginId);
        try (InputStream in = new ClassPathResource(
                "plugins/builtin/" + item.dir() + "/" + file).getInputStream()) {
            return mapper.readTree(in.readAllBytes());
        } catch (Exception e) {
            log.warn("读取内置插件资源失败 id={} file={} err={}", pluginId, file, e.getMessage());
            return mapper.missingNode();
        }
    }

    /** 插件是否带了某个附属资源（不读内容、不打日志，用于批量扫描）。 */
    public boolean hasResource(String pluginId, String file) {
        Builtin item = byId.get(pluginId);
        if (item == null || !ALLOWED_RESOURCES.contains(file)) {
            return false;
        }
        return new ClassPathResource("plugins/builtin/" + item.dir() + "/" + file).exists();
    }

    /** 读取一份完整 manifest；资源缺失时返回 MissingNode。 */
    /** 插件声明的模型目录实时地址（清单里的 modelCatalogUrl），没有就返回 null。 */
    public String modelCatalogUrl(String pluginId) {
        String url = manifest(pluginId).path("modelCatalogUrl").asText("");
        return url.isBlank() ? null : url;
    }

    public JsonNode manifest(String id) {
        return manifests.computeIfAbsent(id, key -> {
            Builtin item = byId.get(key);
            if (item == null) {
                return mapper.missingNode();
            }
            try (InputStream in = new ClassPathResource(
                    "plugins/builtin/" + item.dir() + "/manifest.json").getInputStream()) {
                return mapper.readTree(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            } catch (Exception e) {
                log.warn("读取内置接口清单失败 id={} err={}", key, e.getMessage());
                return mapper.missingNode();
            }
        });
    }

    private List<String> strings(JsonNode node) {
        List<String> out = new ArrayList<>();
        if (node.isArray()) {
            for (JsonNode child : node) {
                out.add(child.asText(""));
            }
        }
        return out;
    }
}
