# AGENTS.md

本文件是 SoarTV 仓库给 AI 代理、自动化工具与接手开发者的工程约定。当前用户指令优先于本文件；所有结论须回溯到代码、配置、迁移脚本或运行结果，不用历史印象替代现状。

接手顺序：`AGENTS.md`（本文件）必读；`HANDOFF.md`、`README.md`、`.workbuddy/memory/*.md` 按需查阅，不要一次全读。

## 1. 项目概览

SoarTV 是 BeefTV（`glanderness/BeefTV`，React + Go + Wails + SQLite 桌面版）的 Web 复刻：面向 AI 的视频创作工作台，在无限画布上用节点与连线组织「写提示词 → 生图 → 生视频 → 生配音」。本项目为 Vue 3 + Spring Boot 3 + MySQL 8，浏览器访问、多用户隔离。`ref/BeefTV` 是只读上游参考，不参与构建、不提交。

| 单元                  | 技术栈                                                   | 入口                                                     | 职责                            |
| ------------------- | ----------------------------------------------------- | ------------------------------------------------------ | ----------------------------- |
| `frontend/`         | Vue 3.5、Vite 5、Pinia、Vue Flow、Element Plus、TypeScript | `src/main.ts`、`src/App.vue`、`src/pages/CanvasPage.vue` | 工作区 UI、画布渲染与交互、API 调用         |
| `backend/`          | Java 21、Spring Boot 3.3、MyBatis-Plus、Flyway、MySQL 8   | `com.soartv.SoarTvApplication`                         | 业务 API、任务与资源持久化、模型渠道转发、插件协议执行 |
| `tools/`            | Node.js                                               | `mock-provider.mjs`、`verify-providers.mjs`             | 本地自测（无需真实密钥）与 TokenGo 目录同步    |
| `docs/screenshots/` | PNG                                                   | —                                                      | README 引用的界面截图                |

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

## 3. 安全与脱敏

- `backend/.env` 中的 DB 密码、JWT 密钥、管理员密码，以及任何令牌、真实账号、机器路径，禁止写入代码、文档、提交说明与日志。API Key 用 AES-256-GCM 加密落库，接口只返回掩码。
- `.gitignore` 已排除 `.env`、`uploads/`、`target/`、`node_modules/`、`dist/`、`ref/`；交接包也不要带这些。
- 日志带 `requestId`（`X-Request-Id`），生产环境不返回堆栈；CORS 使用显式白名单。

## 4. 文档同步

改动功能 / API / 限制时同步更新根 `README.md`（中文准稿：功能对照、界面截图、API 一览、已知限制）与 `.workbuddy/memory/YYYY-MM-DD.md`（工作日志，追加不覆盖）。命令、端口、环境变量以当前脚本和 `.env` 为准，不写过期日期。
