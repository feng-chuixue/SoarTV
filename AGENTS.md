# AGENTS.md

本文件是 SoarTV 仓库给 AI 代理、自动化工具与接手开发者的工程约定。当前用户指令优先于本文件；所有结论须回溯到代码、配置、迁移脚本或运行结果，不用历史印象替代现状。

接手顺序：`AGENTS.md`（本文件）必读；`HANDOFF.md`、`README.md`、`.workbuddy/memory/*.md` 按需查阅，不要一次全读。

## 1. 项目概览

SoarTV 是 BeefTV（`glanderness/BeefTV`，React + Go + Wails + SQLite 桌面版）的 Web 复刻：面向 AI 的视频创作工作台，在无限画布上用节点与连线组织「写提示词 → 生图 → 生视频 → 生配音」。本项目为 Vue 3 + Spring Boot 3 + MySQL 8，浏览器访问、多用户隔离。`ref/BeefTV` 是只读上游参考，不参与构建、不提交。

| 单元 | 技术栈 | 入口 | 职责 |
| --- | --- | --- | --- |
| `frontend/` | Vue 3.5、Vite 5、Pinia、Vue Flow、Element Plus、TypeScript | `src/main.ts`、`src/App.vue`、`src/pages/CanvasPage.vue` | 工作区 UI、画布渲染与交互、API 调用 |
| `backend/` | Java 21、Spring Boot 3.3、MyBatis-Plus、Flyway、MySQL 8 | `com.soartv.SoarTvApplication` | 业务 API、任务与资源持久化、模型渠道转发、插件协议执行 |
| `tools/` | Node.js | `mock-provider.mjs`、`verify-providers.mjs` | 本地自测（无需真实密钥）与 TokenGo 目录同步 |
| `docs/screenshots/` | PNG | — | README 引用的界面截图 |

## 2. 目录职责与依赖方向

**前端 `frontend/src/`**

- `pages/`：路由页面。`CanvasPage.vue` 是画布编排核心（约 3200 行），负责流程编排，不直接拼装模型协议。
- `components/canvas/`：画布组件群。`CanvasPromptBar.vue`（约 1060 行）是节点下方的提示词条，承载模型/画幅/清晰度/数量/时长/音色/格式/估价；`nodeRegistry.ts` 定义 9 类节点与 16:9 尺寸；`actions.ts` 是画布动作总线；`appearance.ts`、`toolMode.ts`、`commonPrompts.ts`、`contextMenu.ts` 是横切关注点。
- `api/`：`http.ts` 是唯一请求入口，解包 `{ code, data, msg, reason }`；`types.ts` 放共享类型。业务侧禁止再建 axios 实例。
- `stores/auth.ts`：access token 只存内存；refresh token 走 httpOnly Cookie。
- `composables/useGraphHistory.ts`：撤销重做快照栈（最近 60 步，刷新即清空）。
- `styles/global.css`：设计变量与第三方组件覆盖。

**后端 `backend/src/main/java/com/soartv/`**

- `auth/ user/ security/`：JWT 认证、refresh 旋转、RBAC。
- `project/`：项目 / 画板 / 节点 / 边；`PUT /api/canvases/{id}/graph` 为整图替换。
- `model/`：渠道 CRUD、`/models` 同步、能力推断（`inferCapability`）、估价。
- `plugin/`：`BuiltinCatalog`、`PluginExpression`、`PluginRuntime`、`PluginProtocolResolver`，执行声明式清单。
- `job/`：线程池 + `provider/`（OpenAI / 火山方舟 / 可灵 / TTS）+ 插件执行分支。
- `asset/ skill/ setting/ admin/ agent/`：素材落盘、技能市场与版本、app_setting、管理后台、Agent 预留（未接入）。
- `common/`：统一响应、异常、错误码、requestId；`config/`：属性、Flyway、安全、CORS。

调用方向保持单向：`Controller → Service → Mapper/Entity`。模型上游 URL 统一走 `ProviderHttp.url()` / `ChannelUrl.join()`，避免 `/v1/v1/` 与版本前缀重复。

## 3. 运行与验证

前置：JDK 21（`JAVA_HOME` 必须指向 21）、Maven 3.9+、Node 20+。数据库按 profile：`local`（本地 / 桌面端）用 H2，数据在 `~/.soartv/db`，不用装 MySQL；`host`（多用户部署）才需要 MySQL 8。

```bash
# 仅 host 模式：建库；local 模式 H2 自动建，跳过这条
mysql -uroot -p -e "CREATE DATABASE IF NOT EXISTS soartv CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;"

cd backend
cp .env.example .env          # 填 DB_PASSWORD / JWT_SECRET（≥32 字节）
mvn spring-boot:run           # 默认 8081，以实际 .env 的 SERVER_PORT 为准

cd frontend
npm install
npm run dev                   # 5173，Vite 代理 /api 与 /files → 8081
```

默认管理员 `admin` / `Admin@123456`（仅新建库生效，真实密码以 `.env` 为准）。Swagger：`http://127.0.0.1:8081/swagger-ui.html`。

改后端：开发期用 `mvn -o compile` 快速验证，交付时再 `mvn -o package` 并重启；改前端必须通过 build。无法运行验证时如实说明，不把 `git diff` 当运行验证。

热更新必须提交：`deploy/update/webui.zip` 与 `manifest.json` 打好后必须 commit 并 push 到 Gitee，未推送的热更包等于没发。

## 4. 硬性约定

- API 统一信封 `{ code, data, msg, reason }`；`code !== 0` 必须抛错，分支只读 `reason` / `code`，不解析 `msg`。
- 认证：access 30 分钟仅存内存；refresh 随机串哈希入库、通过 httpOnly + SameSite=Lax Cookie 传输，刷新即旋转；所有项目/画布/渠道访问做归属校验。
- Flyway 迁移 `V1__…V8__` 只追加不修改，新增字段写新版本。
- 画布：9 类节点统一 16:9（由 `frame16x9()` 推算）；提示词条固定在节点正下方，下方空间不足时 `setViewport` 上移画布，不翻到节点上方；右侧参数面板已移除，不要重新引入。
- 插件：只执行声明式清单（`beeftv.plugin/v2`，40 个运算符）；不运行 JS `module` 型插件，不注入画布挂点。
- 范围外：时间线剪辑与 ffmpeg 导出、Agent / MCP 外部接入、工作流模板、批量生成 / 版本历史、3D 导演台、媒体加工——明确不做，不顺手加。
- 云存储配置目前只落库，素材仍写本地 `uploads/`；不要把「配置已保存」说成「已上传云端」。
- 生成失败显式报错，不用默认值掩盖；任务取消后状态保持 `CANCELED`，不回写成失败。
- 错误原因必须说明：任何失败都要写清「哪一步、哪个字段、为什么」，禁止只回「失败」「参数错误」「系统繁忙」这类无信息文案。参数不可用要列出可选值（例：`分辨率 2K 不在该接口支持的档位内，可选 480p / 720p / 1080p`）；上游返回的错误保留原文（超长截断），不改写成笼统提示；联调排查也照此，指明是代码、配置还是上游的问题。

## 5. 安全与脱敏

- `backend/.env` 中的 DB 密码、JWT 密钥、管理员密码，以及任何令牌、真实账号、机器路径，禁止写入代码、文档、提交说明与日志。API Key 用 AES-256-GCM 加密落库，接口只返回掩码。
- `.gitignore` 已排除 `.env`、`uploads/`、`target/`、`node_modules/`、`dist/`、`ref/`；交接包也不要带这些。
- 日志带 `requestId`（`X-Request-Id`），生产环境不返回堆栈；CORS 使用显式白名单。

## 6. 文档同步

改动功能 / API / 限制时同步更新根 `README.md`（中文准稿：功能对照、界面截图、API 一览、已知限制）与 `.workbuddy/memory/YYYY-MM-DD.md`（工作日志，追加不覆盖）。命令、端口、环境变量以当前脚本和 `.env` 为准，不写过期日期。

## 7. 已知坑（别重犯）

- 后端编译需 JDK 21；`mvn -o package` 用离线模式。
- `.env.example` 写 `SERVER_PORT=8080`，README 与当前运行用 8081，以实际 `.env` 为准。
- `CanvasPage.vue` 的 `closeFloating` 挂在 window 的 `pointerdown`（capture）；新增浮层必须加入忽略选择器，否则点菜单时先被关掉。
- 节点 icon 与 `nodeTypes` 必须 `markRaw`，否则 Vue 响应式告警。
- `edge_key` 曾因 id 拼接超过 40 字符报 Data too long，V5 已加宽；新 id 仍走 `edgeId()`。
- 自研缩放手柄用 `mousedown` + `updateNode(id, { style })`，`@vue-flow/node-resizer` 对自定义节点无效。
- 浏览器验证要先关浮层再截图；用真实 `mouse.down/up` 验证交互，不要 `el.click()` 绕过 pointerdown。
- `canvas 7` 是用户自己的画布，不要改动；示例与截图用 `canvas 8`。

## 8. 下一步候选

见 `HANDOFF.md` 末尾「待办候选」。
