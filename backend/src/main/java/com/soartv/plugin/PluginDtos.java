package com.soartv.plugin;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;

/** 插件中心与协议目录的数据契约。 */
public final class PluginDtos {

    private PluginDtos() {
    }

    /** 分组：内置接口 / 接口插件 / 应用插件。 */
    public static final String GROUP_BUILTIN = "builtin";
    public static final String GROUP_INTERFACE = "interface";
    public static final String GROUP_APP = "app";

    public record PluginView(Long id, String pluginId, String name, String version, String author,
                             String description, String source, String origin, boolean enabled,
                             boolean builtin, boolean overridden, String group, List<String> capabilities,
                             List<String> providerIds, int presetCount, boolean hasConfig,
                             String installedAt, String updatedAt, String loadError) {
    }

    public record PresetView(String id, String label, String baseUrl, String protocol, String pluginId) {
    }

    /** 接口格式目录里的一个协议，模型向导的「接口格式」下拉直接消费它。 */
    public record ProtocolView(String value, String pluginId, String label, List<String> capabilities,
                               String capability, String request, String path, String contentType,
                               String authType, String baseUrl, List<PresetView> presets,
                               List<String> aliases, boolean module, boolean builtin, String source) {
    }

    public record ConfigField(String name, String type, String label, boolean required, boolean secret,
                              Object defaultValue, List<String> options) {
    }

    public record PluginDetail(PluginView plugin, JsonNode manifest, String documentation,
                               List<ConfigField> configFields, Map<String, Object> config,
                               List<String> permissions, List<String> requestAddresses) {
    }

    public record ProviderDef(String pluginId, String providerId, JsonNode provider, JsonNode manifest,
                              boolean builtin, String source) {
    }

    public record InstallRequest(JsonNode manifest, String manifestText, String source, String origin) {
    }

    public record ActivationRequest(boolean enabled) {
    }

    public record ConfigRequest(Map<String, Object> config) {
    }

    /** 字段核对结果：提交前用插件清单比一遍参数，插件不认识的不发、类型与枚举按声明纠正。 */
    public record ParamCheckResult(Map<String, Object> params, List<String> dropped, List<String> fixed,
                                   List<String> notes, boolean byPlugin, String providerId) {
    }

    /** 离线试跑：只拼出将要发出的请求，不真的调用服务商。 */
    public record TryRequest(String protocol, String baseUrl, String apiKey, String model, String prompt,
                             String capability, Map<String, Object> options) {
    }

    public record TryResult(String method, String url, String contentType, Map<String, String> headers,
                            Object body, String protocol, String pluginId, List<String> notes) {
    }

    /** 插件自带的模型目录条目：模型 ID + 能力 + 该模型适用的接口类型。 */
    public record PluginModelItem(String id, String name, String displayName, String provider,
                                  String providerName, String capability, String interfaceType,
                                  List<String> alternates, List<String> params, boolean featured,
                                  /** 实时/快照价格：单价、中文说明、计费方式（per_call/per_second）、区间 */
                                  String price, String priceText, String billing, String priceRange,
                                  /** 该模型支持的时长档位（秒，字符串；空 = 未声明） */
                                  List<String> durations,
                                  /** 该模型支持的比例与分辨率档位（空 = 未声明，前端回退通用档位） */
                                  List<String> ratios, List<String> resolutions) {
    }

    /** 插件自带的接口类型目录条目：文档 ID + provider ID + 请求路径 + 轮询路径。 */
    public record PluginInterfaceItem(String id, String providerId, String name, String format,
                                      String method, String path, String appliesTo, String pollPath) {
    }
}
