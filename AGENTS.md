# SoarTV 开发约束（AI 必读）

> 本文件是硬性约束。任何 AI / 协作者修改代码前必须先读；违背这些规则的改动一律视为 bug。

## 1. 提交给模型的参考素材必须是原始地址

**规则**：凡是随生成请求提交给模型（上游服务商）的参考素材（图片 / 视频 / 音频 URL），必须使用**原始素材地址**：

- `node.data.url`（节点当前产物的原始地址）
- `node.data.references[].url`（关联资产的原始地址）
- `node.data.versions[].url`（多版本历史里的原始地址）
- 资产表 `asset.url`（上传/生成的原始文件地址）

**禁止**把以下任何派生地址作为参考素材提交：

- 七牛转码/处理参数：`?vframe/jpeg/offset/0`、`?imageView2/...`、`?imageMogr2/...` 等；
- 画布封面 / 缩略图 / poster / 截图地址；
- 本机未上云的 `/files/...` 路径（生成前必须由后端解析成公网地址，见 `resolveCloudAssetUrls()`）。

**允许**在显示层使用派生地址（例如视频节点封面用 `?vframe/jpeg/offset/0` 加速加载），但显示地址**不得写回节点数据、不得进入生成参数、不得落库、不得进快照**。

涉及代码位置：

- 前端显示层：`frontend/src/components/canvas/CanvasNodeCard.vue` 的 `cloudPosterFor()` / `posterUrl`（仅用于 `<img>` 封面）；
- 前端生成参数：`frontend/src/pages/CanvasPage.vue` 的 references 构造（`node.data.url` / `data.references` / `versions`）；
- 后端：`backend/src/main/java/com/soartv/asset/AssetService.java` 的 `resolveCloudAssetUrls()`、`keepCloudAssetUrl()`，以及模型请求前的参考素材解析。

**自检方式**：`grep -rn "vframe\\|imageView\\|imageMogr"` 的结果只允许出现在显示层（封面/预览），不得出现在生成请求构造、快照 payload、资产表写入路径。

## 2. 协同项目与本地项目的边界

- 云端同步（保存推云、打开拉云、实时 op 桥接）只作用于**协同项目**（画布绑定了 `cloud_canvas_id`）；
- 本地项目不推云、不拉云、无桥接、不自动上云；
- 素材自动上云（每 5 分钟补传）只处理协同画布，且只保留最近一次成功的云端地址。

## 3. 同步链路

- 保存：先同步推云端快照，成功才落本地；失败回滚并提示（同步失败不保存）；快照版本撞号时自动 +1 重推；
- 打开画布：拉云端最新快照整图覆盖本地；空快照拒绝覆盖；
- 实时 op：携带 `canvasId`（云端画布 id），发送端/接收端双向校验，跨画布 op 一律丢弃。

## 3.5 生成任务必须保存上游任务号（硬性）

**规则**：今后任何新增的生成模型 / 接口类型（内置 Provider、插件协议、桥接转发），凡是上游返回异步任务号的，**必须持久化到 `generation_job.remote_task_id`**，否则任务失败/应用重启后无法「查询结果」。

实现要求：

- 内置 Provider：提交拿到 taskId 后立即 `request.reportTaskId(taskId)`（JobExecutor 会落库）；
- 插件协议：`PluginRuntime.generate(...)` 必须传 `onTaskId` 回调（JobExecutor 已接好，新增 provider 模板天然支持）；
- 任何绕过 `ProviderRequest` / `PluginRuntime` 的新提交路径，都要自己把 taskId 写回 job；
- 任务中心「查询结果」（`POST /api/jobs/{id}/requery`）依赖它：内置走 `VideoProvider.fetchResult`，插件走 `PluginRuntime.resume`；
- 生成结果回填节点时，只有资产名含 `#任务号` 的产物才允许覆盖节点 url（防 assetId 错位覆盖）。

## 4. 发布方式（热更）

完整流程见 [`docs/hot-update.md`](docs/hot-update.md)，要点：

- 发版走 `tools/pack-webui-update.sh` + `tools/upload-update-qiniu.sh`（七牛）+ Gitee manifest；
- 只改前端：`pack-webui-update.sh <版本> "<说明>"`；改到后端：加 `--with-backend`（包内带 `soartv-backend.jar`）；
- 客户端（含本机）统一用应用内「检查更新 → 应用更新 → 重启」生效：前端热更立即生效，后端 jar 由外壳在重启时替换；
- **本机 App 的更新操作由用户手动执行**：AI 只负责发布（打包 / 上传七牛 / 推 Gitee），**不得调用本机的 `/api/desktop/update/check`、`/api/desktop/update/apply`，不得 pkill、不得 open 重启**；
- **不要手动替换已安装 App 里的后端 jar、不要替用户杀进程重启**，除非用户明确要求；
- 回滚：`ui-update/current.txt` 切回旧版本目录 / 拷回 `soartv-backend.jar.bak`，然后正常重启（不要强杀，H2 需要正常落盘）。
