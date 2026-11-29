# DMC（LL2）渠道插件

来源：从本机已安装的 `dmc-channel` 1.0.0 导出，补齐 Auto HD 视频超分协议（对齐 BeefTV 官方 ll2 插件的 `ll2-auto-hd-video`）。

## 协议

| Provider | 接口 | 适用模型 |
| --- | --- | --- |
| `dmc-chat` | `POST /v1/chat/completions` | 文本模型 |
| `dmc-video` | `POST /v1/video/generations` | MiniMax-H3、Seedance、Vidu、可灵等生成模型 |
| `dmc-minimax-h3` | `POST /v2/video_generation` | MiniMax-H3（首尾帧/参考素材） |
| `dmc-auto-hd` | `POST /hd/tasks` + `GET /hd/tasks/{taskId}` | `auto-hd`（视频超分，不是生成） |

## 安装

插件中心 → 安装插件 → 粘贴 `manifest.json`（或上传本目录）；也可以直接把 manifest 写入 `plugin_registry.manifest` 后重启。

安装后在「模型服务 → LL2 (DMC)」里把 `auto-hd` 的接口格式改成「DMC · Auto HD 视频超分」。
