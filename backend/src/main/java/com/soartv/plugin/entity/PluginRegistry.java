package com.soartv.plugin.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("plugin_registry")
public class PluginRegistry {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    private String pluginId;
    private String source;
    private String origin;
    private String name;
    private String version;
    private String author;
    private String description;
    /** 用户安装插件的完整清单；内置接口为 null，从 classpath 资源读取。 */
    private String manifest;
    private String config;
    private Integer enabled;
    private String loadError;
    private LocalDateTime installedAt;
    private LocalDateTime updatedAt;
}
