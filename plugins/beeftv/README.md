# BeefTV 插件包

从仓库内置插件 `beeftv` 导出（backend/src/main/resources/plugins/builtin/beeftv/manifest.json）。

用途：旧版桌面端（内置插件旧）可在插件中心导入本包覆盖内置版本，获得最新的参考素材处理：
- 参考素材 role 按类型传（reference_image / reference_video / reference_audio）；
- operation 按任意参考判 reference_to_video；
- 只收直接连线的上游媒体。

注意：`/hd/tasks` 等后端 URL 拼接修复在 jar 里，覆盖插件不含这部分。
