package com.soartv.model;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.List;
import java.util.Map;

public final class ModelDtos {

    private ModelDtos() {
    }

    public record ChannelRequest(
            @NotBlank(message = "不能为空") @Size(max = 128, message = "最多 128 个字符") String name,
            @NotBlank(message = "不能为空") String protocol,
            @NotBlank(message = "不能为空")
            @Pattern(regexp = "^https?://.+", message = "必须是 http(s) 地址") String baseUrl,
            String apiKey,
            Boolean enabled,
            Boolean isDefault) {
    }

    public record ModelView(Long id, Long channelId, String channelName, String modelKey, String displayName,
                            String capability, boolean enabled, boolean isDefault) {
    }

    public record DefaultRequest(Boolean isDefault) {
    }

    public record ChannelTestResult(boolean reachable, int statusCode, long latencyMs, String message,
                                    int modelCount) {
    }

    public record DefaultsView(List<ModelView> models) {
    }

    public record ChannelView(Long id, String name, String protocol, String baseUrl, boolean enabled,
                              boolean isDefault, boolean hasApiKey, String keyPreview, List<ModelView> models) {
    }

    /** 编辑已挂模型：只允许改展示名称与能力，模型标识（原名）不可改。 */
    public record ModelUpdateRequest(
            @Size(max = 160, message = "最多 160 个字符") String displayName,
            String capability) {
    }

    public record ModelRequest(
            @NotNull(message = "不能为空") Long channelId,
            @NotBlank(message = "不能为空") @Size(max = 160, message = "最多 160 个字符") String modelKey,
            @Size(max = 160, message = "最多 160 个字符") String displayName,
            @NotBlank(message = "不能为空") String capability) {
    }

    public record SyncResult(int added, int total) {
    }

    /** 连接服务的第二步：只读取目录，不落库，让用户可以先勾选再保存。 */
    public record CatalogRequest(
            @NotBlank(message = "不能为空") String baseUrl,
            String apiKey,
            String protocol,
            /** 编辑已有渠道时传渠道 ID：apiKey 留空就用库里存的那把 */
            Long channelId) {
    }

    public record CatalogItem(String id, String capability) {
    }

    public record CatalogResult(List<CatalogItem> models) {
    }

    /** 生成前的价格预估：按当前模型、能力与配置计算，1 ⚡ = ¥1。 */
    public record EstimateRequest(Long channelId, String modelKey, String capability,
                                  Map<String, Object> params) {
    }

    public record EstimateResult(double amount, String label, String source, String detail) {
    }

    /** 模型可选参数的一个选项：value 是发给服务商的值，label 是界面显示名。 */
    public record OptionItem(String value, String label, boolean isDefault, String description) {
    }

    /** 单个模型按官方目录给出的可选项：画幅 / 清晰度 / 时长 / 生成模式 / 素材上限 / 能力标签。 */
    public record ModelOptions(
            String modelKey,
            String source,
            List<OptionItem> ratios,
            List<OptionItem> qualities,
            List<OptionItem> durations,
            List<OptionItem> modes,
            Integer maxImages,
            List<String> capabilities) {
    }
}
