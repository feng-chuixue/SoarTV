package com.soartv.plugin;

import com.soartv.model.entity.ModelChannel;
import com.soartv.setting.SettingService;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * 判断这次生成到底用哪个接口插件：模型级「配置使用」优先，其次渠道级高级设置。
 * 没选具体接口时返回 null，生成走原来的内置 Provider，老配置与新渠道都不受影响。
 */
@Component
public class PluginProtocolResolver {

    private final SettingService settings;

    public PluginProtocolResolver(SettingService settings) {
        this.settings = settings;
    }

    public String resolve(Long userId, ModelChannel channel, String modelKey) {
        String baseUrl = channel.getBaseUrl() == null ? "" : channel.getBaseUrl().trim();
        Object profiles = settings.read(userId, "model-profiles");
        String modelLevel = pick(profiles, baseUrl + "::" + modelKey);
        if (modelLevel != null) {
            return modelLevel;
        }
        Object channelLevel = settings.read(userId, "channel-plugins");
        return pick(channelLevel, channel.getName());
    }

    private String pick(Object scope, String key) {
        if (!(scope instanceof Map<?, ?> map)) {
            return null;
        }
        Object value = map.get(key);
        if (!(value instanceof Map<?, ?> config)) {
            return null;
        }
        Object plugin = config.get("plugin");
        if (plugin == null || String.valueOf(plugin).isBlank()) {
            return null;
        }
        return String.valueOf(plugin).trim();
    }
}
