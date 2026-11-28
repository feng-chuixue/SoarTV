# DMC 插件（`dmc-channel`）

给 SoarTV 用的 DMC（ll2 网关）接口插件。装在「插件中心 · 接口插件」里，装完在模型渠道的「接口格式」里就能选到。

## 安装

1. 打开 **插件中心**，切到「接口插件」组，点「安装插件」。
2. 上传本目录里的 `dmc-channel.zip`（或直接把 `manifest.json` 粘到「粘贴清单」里）。
3. 勾选风险确认，安装完成后插件会出现在接口插件列表，默认启用。

插件里不含密钥、不含可执行代码，只有请求怎么拼的声明。

## 建渠道

**设置 → 模型渠道 → 添加渠道**：

| 项 | 填什么 |
| --- | --- |
| 服务商 | 「更多服务商」里的 **DMC（ll2）**，选中后地址自动带入 |
| 连接名称 | 随意，如「DMC」 |
| API Key | `sk-...`，在 https://hub.ll2.cn 控制台「令牌」页创建 |
| 服务地址 | **`https://api.ll2.cn`**（不要带 `/v1`） |
| 接口格式 | 文本模型选 `DMC · 文本对话`；视频模型选 `DMC · 统一视频协议` |

模型单独指定：

- 文本：`deepseek-v4-pro-0813`、`deepseek-v4.1-flash`、`deepseek-v4-flash-0731`、`glm-5.3`、`glm-5.3-flash`、`k3`
- 视频：`MiniMax-H3`、`doubao-seedance-2-0`、`doubao-seedance-2-0-fast`、`doubao-seedance-2-0-mini`、`doubao-seedance-2-5`、`viduq3-pro`、`viduq3-turbo`、`wan3.0-video`、`wan3.0-video-prime`、`magi-2`、`Super Vega 1.0-lite` / `1.0-pro` / `1.0-pro-fast` / `1.0-pro-mini` / `1.5-pro`

模型 ID 区分大小写，以上面为准；DMC 上新模型后以 https://hub.ll2.cn/pricing 的实时目录为准。

## 为什么地址不带 `/v1`

DMC 的网关把接口分成两种前缀：文本与统一视频在 `/v1/...`，MiniMax 原生在 `/v2/...`。SoarTV 拼地址时会做版本前缀去重，Base URL 填域名根、协议路径里自带 `/v1` 或 `/v2`，两种协议才能共用一个渠道。

填 `https://api.ll2.cn/v1` 时文本和统一视频仍然可用，但 MiniMax 原生接口会被拼成 `/v1/v2/video_generation` 而 404。

## 已知边界

- **参考素材必须是公网可读的 HTTPS 地址**。DMC 明确不接受 Base64 和数据地址；画布里接进来的本地图片，需要在「设置 · 存储」里配好对象存储，或者素材本身是外链。
- **结果地址会过期**。部分上游返回的是需要 API Key 的相对地址，生成完成后请立刻在画布上「存素材」转存到本地资产库。
- **`auto-hd` 超分**走的是 `/hd/tasks`，参数（`video_url` + `resolution`）和其他视频模型完全不同，本插件没有内置；需要时可以照 `manifest.json` 的写法再加一个 provider。
- **`Super Vega` / `magi-2` / `wan3.x` 的专用协议**（`/super-vega/tasks`、`/miga/v2/generations`、`/ali/api/v1/...`）都不在 `/v1` 下，SoarTV 当前拼不出这种地址；先按统一视频协议传，网关若对这些模型开了 `openai` 端点就能跑，报 404 说明只开了专用协议。
- 视频参数里 `size`/`duration` 是按模型能力挑的，个别模型对多余字段敏感，报参数错误时先把可选字段删掉重试。
