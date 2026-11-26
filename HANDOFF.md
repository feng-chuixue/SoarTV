# HANDOFF.md — SoarTV 交接快照

> 生成时间：2026-11-25 · 交接对象：接手继续开发的 AI 代理 / 开发者
> 阅读顺序：`AGENTS.md`（工程约定）→ 本文件 → `README.md`（功能与 API 全表）→ `.workbuddy/memory/*.md`（逐日日志，按需查）

## 当前状态（一句话）

已从零复刻 BeefTV 的大部分核心能力，前后端可运行、构建通过、21 项自测通过；但项目**尚未纳入 git**，**真实密钥只在本机 `.env`**，**未容器化**，**画布仍是整图保存（快照）+ 节点级实时增量**。多用户协同两层都已完成：成员 / 角色 / 保存冲突 409，以及 WebSocket 实时同屏（在线成员、光标、节点级 op 广播、版本号广播、断线补发）。

## 跑起来的最短路径

```bash
# 1) 建库
mysql -uroot -p -e "CREATE DATABASE IF NOT EXISTS soartv CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;"

# 2) 后端（JDK 21 / Maven 3.9+）
cd backend && cp .env.example .env
#   在 .env 里填 DB_PASSWORD、JWT_SECRET（≥32 字节），按需改 SERVER_PORT
mvn spring-boot:run

# 3) 前端（Node 20+）
cd frontend && npm install && npm run dev

# 或者：主机模式（一个端口跑完整应用，局域网协作直接用这个）
cd frontend && npm run build && cd .. && ./tools/host.sh
```

| 项 | 值 |
| --- | --- |
| 后端 | `http://127.0.0.1:8081`（以 `.env` 为准） |
| 前端 | `http://localhost:5173`，Vite 代理 `/api`、`/files` → 8081 |
| 健康检查 | `/health`、`/ready`；Swagger `/swagger-ui.html` |
| 默认账号 | `admin` / `Admin@123456`（仅新建库生效，以 `.env` 为准） |
| 本地 mock | `node tools/mock-provider.mjs`（9099）+ `node tools/verify-providers.mjs` |

Flyway 启动时自动建表并播种管理员与官方技能，迁移已到 `V8__fix_video_model_capability.sql`。

## 架构地图

| 关注点 | 关键文件 |
| --- | --- |
| 画布主页面 | `frontend/src/pages/CanvasPage.vue`（约 3241 行，编排核心） |
| 提示词条 | `frontend/src/components/canvas/CanvasPromptBar.vue`（约 1060 行） |
| 节点规格 | `frontend/src/components/canvas/nodeRegistry.ts`（9 类节点、16:9 尺寸） |
| 撤销重做 | `frontend/src/composables/useGraphHistory.ts`（60 步内存快照） |
| 画布协同 | `backend/.../collab/`（票据 / 房间表 / WS 处理器）、`frontend/src/utils/collab.ts`、`CanvasPage.vue` 的「实时协同」段 |
| 生成状态广播 | `backend/.../project/NodeStateService.java` → `CanvasCollabHub.publishNodeState`；前端 `applyNodeState()` |
| 主机模式（单进程托管前端） | `backend/.../config/StaticResourceConfig.java`、`UiAssetLocator.java`、`UiIndexController.java`；一键启动 `tools/host.sh` |
| 桌面端（Tauri） | `frontend/src-tauri/`（`src/main.rs` 拉起子进程 + 开窗、`tauri.conf.json`、`splash.html` 在 `frontend/public/`）；打包 `tools/desktop-build.sh` |
| 嵌入式库 | `backend/src/main/resources/application-local.yml`（profile=local）+ `db/migration-h2/`（V1 合并结构、V2 角色与技能种子） |
| 局域网共享开关 | `backend/.../desktop/LanShareService.java`（运行时 addConnector/removeConnector）、`DesktopController.java`；前端 `components/settings/DesktopSharePanel.vue` |
| 公网中继 | 中继服务 `relay/server.mjs`（+ `relay/README.md`）；隧道客户端 `backend/.../desktop/RelayTunnelService.java`；优雅退出/孤儿保护 `DesktopController.quit` + `DesktopSupervisor.java` |
| Windows 打包 | `tools/desktop-build.ps1`、`tauri.conf.json` 的 `bundle.windows.nsis`、`.github/workflows/desktop.yml`（双平台矩阵） |
| 请求层 | `frontend/src/api/http.ts` + `types.ts` |
| 后端入口 | `backend/src/main/java/com/soartv/SoarTvApplication.java`（共 102 个 Java 文件） |
| 生图/生视频链路 | `backend/.../job/JobService.java`、`JobExecutor.java`、`job/provider/*` |
| 插件协议引擎 | `backend/.../plugin/PluginExpression.java`、`PluginRuntime.java`、`PluginProtocolResolver.java` |
| 内置插件资源 | `backend/src/main/resources/plugins/builtin/`、`builtin-index.json` |
| 数据库迁移 | `backend/src/main/resources/db/migration/V1__…V9__*.sql`（桌面端另有 `db/migration-h2/`） |
| 配置样例 | `backend/.env.example`、`backend/src/main/resources/application.yml` |

完整 API 表见 `README.md` 末尾「API 一览」。

## 已完成

桌面端（Tauri 2 外壳 + 裁剪 JRE + Spring Boot jar + 嵌入式 H2，macOS `.app/.dmg` 与 Windows `.exe` 两套脚本，数据在应用支持目录；含局域网共享开关与公网中继）、多用户协同（项目成员 / 三种角色 / 版本冲突条 / 实时同屏 / 生成状态跨端可见 / 单进程主机模式：一个 jar 同时提供页面、REST、`/ws` 与素材）、首页工作台、项目库与多画板、无限画布（9 类节点 / 曲线连线 / 拖线建节点 / 右键菜单 / Dock / 撤销重做 / 外观切换）、节点下方提示词条（含通用提示词、按模型估价）、文本 / 图片 / 视频 / 音频生成、模型渠道两步向导、声明式插件引擎与插件中心、聚创引擎（TokenGo）合作伙伴插件、技能市场、素材库、生成历史、设置页（渠道 / 默认模型 / 存储 / 诊断）、管理后台、JWT + RBAC、本地 mock 自测。逐项对照见 `README.md` 的「功能对照」表。

## 未完成（README 标记为 ⏳）

媒体加工（裁切 / 局部重绘 / 放大 / 拆分）、批量生成与版本历史、3D 导演台与分镜辅助、工作流模板、JS `module` 型插件宿主与画布挂点、Agent 与 MCP 外部接入、云存储真正上传（当前只存配置）、Docker 打包、把画布协同升级成 Yjs 文档（当前是自研 op 中继，冲突粒度为字段级 last-write-wins）。桌面端已能打包运行、能开关局域网共享、能接自托管中继，还差：签名/公证、单实例锁、首次启动引导改密码。

## 关键决策与踩坑（摘自逐日工作日志）

- **认证与安全**：access 30 分钟仅内存；refresh 随机串哈希入库 + httpOnly Cookie，刷新即旋转；API Key AES-256-GCM 加密落库只回掩码；所有资源按 user_id 归属校验。
- **生成链路**：`JobService` 建任务 → `JobExecutor` 异步调 Provider 或插件协议 → 产物下载落 `uploads/` → 回写节点。踩过的坑：成功回写必须补 `url`，否则刷新后看不到产物；已 CANCELED 的任务失败回调不得改写状态；`JobService ↔ JobExecutor` 循环依赖靠抽 `NodeStateService` 解决。
- **画布**：端口在节点左右两侧居中、贝塞尔曲线连线；`Vue received a Component that was made a reactive object` 用 `markRaw` 解决；连线落到节点任意位置靠自研 `@connect-start/end` + `elementFromPoint`；`commit()` 与 watcher 曾重复记录历史，统一走 320ms 防抖的 `scheduleHistory()`；提示词条永远在节点下方，空间不足自动平移画布。
- **模型渠道与插件**：`inferCapability()` 按模型名推断能力，seedance / minimax-h3 / vidu / vega / auto-hd 等归为 VIDEO；`ChannelUrl.join(base, path)` 统一 URL 拼接，处理 `/v1` 去重与 `/api/` 前缀；聚创模型的图片走 `tokengo-image-async`、视频走 `tokengo-video-flat`；模型目录是公开接口快照，上新模型需跑 `tools/sync-tokengo-catalog.mjs` 并重新打包。
- **数据**：`canvas 7` 是用户自己的画布，不要改动；示例与截图统一用 `canvas 8`。
- **桌面端**：Tauri 只当外壳，页面仍由本机后端托管（同源，REST + WS 都不改）；JRE 用 jlink 裁到 55MB，`legal/` 是只读文件，tauri-build 用 `fs::copy` 覆盖时会 EACCES，打包脚本先 `chmod -R u+w`。DMG 不用 Tauri 自带脚本（新版 macOS 上解析 hdiutil 输出会报 `bad regex`），改用 `hdiutil create`。
- **桌面共享**：不要用「把 `server.address` 改成 0.0.0.0」来实现局域网共享——那是从开机起就对外。开关走的是 Tomcat 运行时 `addConnector/removeConnector`，关掉后端口立刻从网卡消失；开之前强制要求改掉默认管理员密码（`AuthService.isUsingInitPassword` 比对配置里的初始密码）。共享是明文 HTTP，只适合可信局域网。
- **中继**：中继只做字节透传（`[type][sid][payload]` 帧），不认识业务；每房间一个公网端口，避免泛域名与 SNI；主机主动连出，所以不需要公网 IP。中继是可信的（终止访客 TLS），不要用别人的中继传敏感素材。
- **桌面退出**：Windows 没有 SIGTERM，`child.kill()` 会跳过关闭钩子。统一改成外壳先 POST `/api/desktop/quit`（`X-Desktop-Token` 校验）让 Spring 自己关停，等 12 秒再硬杀；另加 `DesktopSupervisor` 盯父进程，窗口被强杀时子进程 15 秒内自杀，避免 H2 文件锁把下次启动挡住。
- **协同**：客户端只发「变了哪些字段」的 op，服务端房间表（`CanvasCollabHub`）只做转发和历史补发，不存业务真相；保存仍是整图快照 + `version` 乐观锁。`status/progress/jobId` 不进 op 流，由服务端 `publishNodeState` 直接广播——否则生成中的节点在别人屏幕上会永远转圈。重连顶号靠「两参 `members.remove(k,v)`」区分新旧连接，别改回按 clientId 无条件删。测试产生的渠道 / 项目 / 节点会由验证脚本清理。
- **自测**：`tools/mock-provider.mjs` 覆盖 OpenAI / 火山方舟 / 可灵 / TTS，可注入失败与永不完成；`verify-providers.mjs` 跑 21 项断言后自动清理。

## 交接包：带什么、不带什么

| 必须带 | 不要带 |
| --- | --- |
| 全部源码、`README.md`、`AGENTS.md`、`HANDOFF.md` | `backend/.env`（含真实密码与密钥） |
| `.env.example`、`pom.xml`、`package.json` + lock | `backend/uploads/`（用户素材与产物） |
| `db/migration/`、`plugins/builtin/`、`tools/` | `backend/target/`、`frontend/node_modules/`、`frontend/dist/` |
| `docs/screenshots/`、`.workbuddy/memory/` | `ref/BeefTV/`（2.7GB 只读参考）、`.DS_Store` |

**先 `git init` 再做首次提交**，提交前确认 `.env` 未被 `git add`（`.gitignore` 已排除，但 `git add -f` 会绕过）。

## 建议接手方式

1. 把项目纳入 git 并完成首次提交，后续改动用 diff 交接。
2. 从 `.env.example` 重建 `.env`，填自己的数据库与 JWT 密钥。
3. 跑通 build / health / ready / 21 项自测，确认基线后再动代码。
4. 从下面待办里选一项，先写清验收标准再实现；每轮结束追加 `.workbuddy/memory/YYYY-MM-DD.md`，并同步 `README.md`。
5. 改后端记得重新打包并重启；改前端记得过 `vue-tsc` 与 build。

## 待办候选

1. **云存储真正落地**：把 S3 / OSS / COS / 七牛的「只保存配置」升级为真实上传与回读，优先复用现有 `FileStorageService` 抽象。
2. **工作流模板**：把画布子图保存为模板并复用，是 16:9 节点与拖线建节点的自然延伸。
3. **批量生成与版本历史**：当前只有整图替换和 60 步内存撤销，需要后端的节点级版本表。
4. **媒体加工**：裁切 / 局部重绘 / 放大，注意与「不做时间线剪辑」的边界保持一致。
5. **工程化**：Docker Compose 打包、并发任务线程池调优、增量画布保存。
6. **桌面端收尾**：签名与公证（Windows 用 EV 证书过 SmartScreen）、单实例锁、首次启动引导设置密码。
7. **中继增强**：按房间配额与过期时间、`/stats` 面板、多中继/就近接入；目前房间表在内存里，重启全体断开（主机端会自动重连）。

完整「已知限制」清单见 `README.md` 末尾。
