# 接口插件编写文档

> 面向：要给新渠道 / 新服务商接入生成能力的人。
> 依据：`backend/src/main/java/com/soartv/plugin/` 下的实现（`PluginRuntime`、`PluginExpression`、`PluginParamGuard`、`MediaReferenceResolver`）与 68 份内置清单。
> 一句话原理：**插件是一份声明式 JSON，描述「把画布上的参数翻译成上游请求、再把上游返回翻译回统一结果」的映射规则，不含代码。**

---

## 0. 先搞清楚边界

| 归插件管 | 不归插件管 |
| --- | --- |
| 上游的路径、方法、鉴权方式 | 各模型的档位取值（分辨率枚举、时长范围）→ 来自服务商模型目录 `param_schema` |
| 请求体字段名与拼装表达式 | 参考素材的地址转换（本地 `/files/` → 公网 URL / data URL）→ `MediaReferenceResolver` |
| 轮询路径与结果字段 | 字段合法性校验的通用规则（时长夹取、比例归一）→ `PluginParamGuard` |
| 响应映射（状态 / 任务号 / 产物地址） | 计费、任务调度、画布联动 |

写插件时**只看上游文档**，不要去抄模型档位——档位由模型目录在运行时提供。

---

## 1. 包结构与文件

一个插件是一个目录，目录里至少一个 `manifest.json`：

```
my-provider/
├── manifest.json      必填。插件身份 + 接口定义
├── models.json        选填。随插件发布的模型目录（模型 ID / 能力 / 推荐接口）
└── interfaces.json    选填。接口格式的对外说明（给「接口格式」列表用）
```

分发格式（插件中心「安装」支持）：

- `.json` —— 直接粘一份 manifest；
- `.zip` / `.beeftv-plugin` —— zip 包，**根目录**必须有 `manifest.json`。

> 内置插件的 `models.json` / `interfaces.json` 在运行时通过
> `GET /api/plugins/builtin/{id}/resource/{file}` 读取，只有这两个文件名被放行。

---

## 2. manifest.json 顶层字段

```json
{
  "apiVersion": "beeftv.plugin/v2",
  "id": "my-provider",
  "name": "我的服务商",
  "version": "1.0.0",
  "author": "you",
  "description": "一句话说明这是哪个服务商的哪个接口",
  "permissions": ["generation.run", "media.read"],
  "configuration": { "fields": [ ... ] },
  "variables": [ ... ],
  "validations": [ ... ],
  "contributes": {
    "providers": [ ... ]
  },
  "documentation": "Markdown 说明，会显示在插件详情里"
}
```

| 字段 | 必填 | 说明 |
| --- | --- | --- |
| `apiVersion` | 是 | 固定 `beeftv.plugin/v2` |
| `id` | 是 | 全局唯一。**与内置插件同 id 时作为覆盖层**，官方版本更高会自动回收覆盖 |
| `version` | 是 | 语义化版本。覆盖内置插件时建议高于官方版本 |
| `permissions` | 建议 | `generation.run`（执行生成）、`media.read`（读本地素材） |
| `configuration.fields` | 选填 | 插件级配置项（`name` / `type: secret|string` / `label` / `required`），运行时可在 `request.providerOptions.<providerId>.<name>` 读到 |
| `variables` | 选填 | `[{ "name": "...", "value": <表达式> }]`，求值后放进 `env.vars`，后续表达式用 `$ref: "vars.xxx"` 读 |
| `validations` | 选填 | `[{ "assert": <布尔表达式>, "message": "不满足时的提示" }]`，在请求组装前执行，不满足直接报错 |
| `documentation` | 选填 | Markdown。**强烈建议写**：每种接口格式、字段映射、常见错误 |

`variables` 和 `validations` **同时**支持写在顶层和 `providers[].` 里，provider 内的优先。

---

## 3. provider（接口格式）—— 这是插件的主体

`contributes.providers[]` 里每一项就是一种「接口格式」，用户在建渠道时选的、模型级覆盖的就是它。

```json
{
  "id": "my-video",
  "label": "我的服务商 · 视频统一入口",
  "capabilities": ["video"],
  "scopes": ["admin.system-channel", "user.custom-channel", "canvas", "creation", "agent"],
  "baseUrl": "https://api.example.com/v1",
  "requiresPublicMediaUrls": true,
  "auth": { "type": "bearer", "field": "apiKey" },
  "mediaUpload": { ... },
  "parameters": [ ... ],
  "variables": [ ... ],
  "validations": [ ... ],
  "create": { ... },
  "poll": { ... },
  "result": { ... },
  "response": { ... }
}
```

| 字段 | 必填 | 说明 |
| --- | --- | --- |
| `id` | 是 | 接口格式 ID。`legacyAliases` 可声明旧 ID 兼容 |
| `label` | 是 | 界面上显示的名字 |
| `capabilities` | 是 | `text` / `image` / `video` / `audio` 中的一个或多个 |
| `scopes` | 选填 | 允许出现的场景；内置插件一般四个都写全 |
| `baseUrl` | 是 | 该服务商默认网关。用户在渠道里填的地址优先 |
| `auth.type` | 是 | `bearer` / `header` / `api-key` / `query` / `basic` / `anthropic` / `none` |
| `auth.field` | 选填 | 取哪个密钥字段：`apiKey`（默认）或 `secretKey` |
| `auth.header` / `auth.query` / `auth.prefix` | 选填 | 自定义头名、query 参数名、`Bearer` 前缀替换 |
| `requiresPublicMediaUrls` | 建议 | `true` 表示上游只认公网 HTTPS 地址，本地素材必须先上传或转 data URL |
| `mediaUpload` | 选填 | 声明渠道的素材上传接口，见 §7 |
| `parameters` | 是 | 见 §4，**决定哪些参数字段能活到请求阶段** |
| `create` / `poll` / `result` | 是/视情况 | 见 §6 |
| `response` | 是 | 见 §6.4 |

---

## 4. parameters —— 要提取的字段清单（最容易写错的地方）

`parameters` 是插件的**参数白名单**。字段核对（`PluginParamGuard`）会拿它和模板里出现的 `request.*` 合并成「插件认识的字段集」，**不在这个集合里、也不是内置管道字段的参数会被静默丢弃**。

所以：**模板里用到的每个 `request.xxx`，都要在这里声明**，否则运行时取不到值。

```json
{
  "name": "images",
  "type": "media[]",
  "required": false,
  "mapping": "images / params.images",
  "description": "参考图公网链接。"
}
```

| 字段 | 说明 |
| --- | --- |
| `name` | **必须与 `request.<name>` 一致**（大小写敏感，见下表的标准名） |
| `type` | `string` / `integer` / `number` / `boolean` / `object` / `array` / `media[]` / `message[]` |
| `required` | 仅用于说明与前端提示，运行时不做强制 |
| `mapping` | 给人看的：这个参数最终落到上游哪个字段 |
| `description` | 给人看的；`$ref` 之外，模型目录也靠它做说明 |

### 4.1 标准参数名（运行时由引擎提供）

**这些名字是固定的，插件必须用这套写法去取**，改名就取不到：

| 参数 | 类型 | 含义 |
| --- | --- | --- |
| `model` | string | 模型 ID |
| `prompt` | string | 提示词（已拼接技能、上游配置节点的后缀） |
| `capability` | string | `text` / `image` / `video` / `audio`（小写） |
| `images` | media[] | 参考图（含首帧） |
| `videos` | media[] | 参考视频 |
| `audios` | media[] | 参考音频 |
| `aspectRatio` | string | 比例，如 `16:9` |
| `ratio` | string | 同 `aspectRatio` |
| `pixelSize` / `size` | string | 像素尺寸，如 `1280x720` |
| `sizeAsterisk` | string | 同尺寸但用 `*` 分隔，如 `1280*720` |
| `resolution` | string | 清晰度档位，如 `1080p` |
| `duration` | string | 时长（秒，字符串） |
| `quality` | string | 质量档位 |
| `qualityLevel` | string | 质量档位的归一值 |
| `mode` | string | 生成模式，**由画布的参考模式推导**，见 §5.2 |
| `imageCount` | integer | 输出数量 |
| `voice` | string | 音色 |
| `format` | string | 音频格式 |
| `negativePrompt` | string | 负面提示词 |
| `generateAudio` / `watermark` | boolean | 开关 |
| `providerOptions` | object | `{ "<providerId>": { ...插件配置字段... } }` |
| `output` | object | 用户提交的全部原始参数 |
| `extra` | object | 同上（旧写法） |
| `fields` | object | 模型目录里声明过的字段名集合 |
| `modelParams` | object | 引擎按目录预先拼好的参数包 |

### 4.2 最重要的三条

1. **`request.xxx` 必须在 `parameters` 里声明**，否则字段核对阶段被丢弃；
2. **不要直接 `$ref: "request.images"`** —— 那是一个对象数组（见 §7.1），上游要的是 URL 字符串数组，必须 `$map → media.value`；
3. **不要把本该可变的字段写成 `$literal`** —— 写了就是硬编码，用户选什么都不生效（内置的聚创插件就踩过：`mode` 写成 `$literal: "text-to-video"`，带参考图也被判成文生）。

---

## 5. 表达式引擎

请求体、路径、响应映射全部是表达式，单键 `$xxx` 视为运算符。

### 5.1 操作符全表

| 类别 | 操作符 |
| --- | --- |
| 取值 | `$ref`（`"request.prompt"` / `"response.data.0.url"` / `"vars.x"` / `"media.value"`）、`$literal` |
| 兜底 | `$coalesce`（取第一个非空）、`$default`、`$omitEmpty`（值为空时删掉该键） |
| 条件 | `$if`（`{condition, then, else}`）、`$switch`（`{cases:[{when,then}], default}`） |
| 比较 | `$eq` `$ne` `$gt` `$gte` `$lt` `$lte` `$in`（`[值, [候选...]]`） |
| 逻辑 | `$and` `$or` `$not` |
| 集合 | `$len` `$first` `$last` `$at` `$concatArrays` `$map` `$filter` `$flatMap` `$sortByOrder` `$sortBy` `$merge` `$indexObject` |
| 字符串 | `$concat` `$split` `$lower` `$upper` `$trim` |
| 数值 | `$add` `$multiply` `$divide` `$min` `$max` `$ceilStep` |
| 类型 | `$toString` `$toInt` `$toFloat` `$toBool` |
| 数据 | `$dataMime` `$dataPayload`（拆 data URL） |

`$map` 的标准写法：

```json
{
  "$map": {
    "from": { "$sortByOrder": { "$ref": "request.images" } },
    "as": "media",
    "in": { "$ref": "media.value" }
  }
}
```

`$filter` 多一个 `where`，`$flatMap` 会把 `in` 的结果摊平。

### 5.2 环境变量（表达式里能读到什么）

| 变量 | 何时可用 | 内容 |
| --- | --- | --- |
| `request.*` | create / poll / result | §4.1 的全部参数 |
| `vars.*` | 全程 | `variables` 求值结果 |
| `workflow.*` | 全程 | 工作流默认值（有 `contributes.workflows` 时） |
| `taskId` | poll / result | 上游任务号（`{{taskId}}` 占位等价） |
| `response.*` | response 映射 | 上游原始响应 |

`response` 里的路径可以省前缀：写 `data.url`，引擎会自动补成 `response.data.url`。

### 5.3 mode 是怎么来的

`request.mode` 由画布参数面板的「参考模式」决定，**不看参考图数量**：

| 面板 | 有参考素材 | 无参考素材 |
| --- | --- | --- |
| 全能参考 | `reference` | `text-to-video` |
| 首帧 | `first-frame` | `text-to-video` |
| 首尾帧 | `first-last` | `text-to-video` |
| 主体参考 | `reference` | `text-to-video` |

前端下拉的选项来自该模型目录里 `param_schema.mode.enum`，所以插件的 `mode` 字段直接 `$ref: "request.mode"` 即可，**不要自己再推断**。

---

## 6. 请求生命周期

### 6.1 create（必填）

```json
"create": {
  "method": "POST",
  "path": "/v1/videos/generations",
  "contentType": "application/json",
  "headers": { "X-Foo": { "$ref": "request.providerOptions.my-provider.xfoo" } },
  "query": { "version": "2024-01-01" },
  "body": { ...表达式... }
}
```

- `path` 支持 `{{taskId}}`、`{{model}}` 占位；
- `contentType` 支持 `application/json`、`application/x-www-form-urlencoded`；**声明 `multipart/form-data` 且没有本地文件时，引擎会自动按 JSON 发送等价字段**；
- 鉴权由 `auth` 自动加到 headers / query，不用手写 `Authorization`。

### 6.2 poll（异步必填）

```json
"poll": {
  "method": "GET",
  "path": "/v1/tasks/{{taskId}}",
  "query": { "model": { "$ref": "request.model" } }
}
```

只要声明了 `poll`，引擎就会按任务配置的间隔轮询，直到 `response.status` 归一为终态。

### 6.3 result（可选）

产物不在轮询响应里、需要单独再取一次时使用（比如先返回 task_id，再请求下载地址）：

```json
"result": { "method": "GET", "path": "/v1/files/{{taskId}}/content" }
```

配合 `response.resultKind`（`image` / `video` / `audio`）决定二进制如何落盘。

### 6.4 response（必填）—— 把上游翻译成统一结果

```json
"response": {
  "taskId": {
    "$coalesce": [
      { "$ref": "response.task_id" },
      { "$ref": "response.id" },
      { "$ref": "response.data.task_id" }
    ]
  },
  "status": { "$coalesce": [{ "$ref": "response.status" }, "pending"] },
  "errorPaths": ["error", "error.code"],
  "messagePaths": ["error.message", "message", "msg"],
  "text": { "$ref": "response.data.text" },
  "videos": { "$coalesce": [{ "$ref": "response.data.video_url" }, { "$ref": "response.url" }] },
  "resultKind": "video"
}
```

| 字段 | 作用 |
| --- | --- |
| `taskId` / `taskIdPaths` | 取任务号，供后续 poll |
| `status` / `statusPaths` | 状态；引擎按关键字归一：success/completed/done → `SUCCEEDED`，fail/error/expired → `FAILED`，cancel → `CANCELED`，其余 → `PENDING` |
| `text` / `textPaths` | 文本结果（文本模型用） |
| `images` / `videos` / `audios` | 产物地址：字符串、字符串数组、`{url}`、`{b64_json}` 都支持 |
| `resultPaths` / `resultUrlPaths` | 同上，按路径列表取第一个非空 |
| `errorPaths` | 命中即抛错（值非空且不为 `0` / `null`） |
| `messagePaths` | 错误消息来源 |
| `resultKind` | 产物类型，二进制响应时用于推断 mime 与扩展名 |
| `resultEphemeral` | 产物地址是临时的，需要尽快转存 |

---

## 7. 参考素材

### 7.1 内部结构

`request.images` / `videos` / `audios` 里的每一项**都是对象**，不是字符串：

```json
{
  "value": "https://cdn.example.com/a.png",
  "url": "https://cdn.example.com/a.png",
  "dataUrl": "",
  "role": "reference",
  "mimeType": "image/png",
  "name": "a.png",
  "order": 0
}
```

- `value` 是**引擎已经处理好的可提交地址**：配了云存储就是云端 URL，声明了 `mediaUpload` 就是渠道返回的公网地址，都没有时是 data URL；
- `role` 由画布连线决定（`first_frame` / `last_frame` / `reference` …）；
- `sortByOrder` 保证顺序与画布上的顺序一致。

### 7.2 三种取法

```json
// 只要 URL 字符串数组（最常用）
"images": {
  "$omitEmpty": {
    "$map": {
      "from": { "$sortByOrder": { "$ref": "request.images" } },
      "as": "media",
      "in": { "$ref": "media.value" }
    }
  }
}

// 首帧单独一个字段
"image": {
  "$omitEmpty": {
    "$first": {
      "$map": {
        "from": { "$sortByOrder": { "$ref": "request.images" } },
        "as": "media",
        "in": { "$ref": "media.value" }
      }
    }
  }
}

// 只要参考类（排除首尾帧），用 role 过滤
"references": {
  "$map": {
    "from": {
      "$filter": {
        "from": { "$sortByOrder": { "$ref": "request.images" } },
        "as": "media",
        "where": { "$in": [{ "$ref": "media.role" }, ["reference", "subject_reference"]] }
      }
    },
    "as": "media",
    "in": { "$ref": "media.value" }
  }
}
```

> **绝对不要**写 `"images": { "$ref": "request.images" }`。
> 那会把对象数组原样发给上游，Go/Python 的强类型网关会直接报
> `cannot unmarshal object into ... images of type string`。

### 7.3 mediaUpload（可选）

上游不接受 data URL、只认自己域内的地址时，声明上传接口，引擎会先把本地文件传上去：

```json
"mediaUpload": {
  "method": "POST",
  "path": "/v1/files",
  "fileField": "file",
  "urlPath": "url"
}
```

返回体按 `urlPath` → `/data/url` → `/file/url` → `/files/0/url` → `/result/url` 依次尝试取公网地址。
鉴权固定用 `Bearer <apiKey>`。

---

## 8. models.json / interfaces.json（选填）

```json
// models.json
{
  "models": [
    {
      "id": "my-video-v1",
      "name": "My Video V1",
      "capability": "VIDEO",
      "interfaceType": "my-video",
      "alternates": ["my-video-alt"],
      "params": ["aspect_ratio", "duration", "images", "mode", "resolution"],
      "featured": false,
      "description": "…"
    }
  ]
}
```

- `interfaceType` 决定「读取模型」后该模型默认落到哪种接口格式；
- `params` 只是说明，**不要在这里写死档位**（档位随模型目录实时变化）；
- `interfaces.json` 是接口格式的对外说明，用于「接口格式」列表展示。

---

## 9. 写完之后：会被怎样核对

提交生成前，`PluginParamGuard` 会做一遍检查，理解它才能少踩坑：

| 检查 | 行为 |
| --- | --- |
| 参数不在插件声明里 | **丢弃**，并记日志 `字段核对 ... dropped` |
| `resolution` 不在允许档位 | 拦截并报错，提示可选值 |
| `duration` 超范围 | 夹到合法区间（视频 5–15 秒） |
| `aspectRatio` 写法不规范 | 归一成 `16:9` 这类 |
| `mode` | 按 §5.3 推导后交给插件 |

模型目录（`param_schema`）只对声明了目录的渠道生效（当前是聚创线路），目录读取已改为**后台刷新**，不会阻塞创建任务。

---

## 10. 三个可直接抄的骨架

### 10.1 同步图片生成

```json
{
  "id": "sync-image",
  "label": "同步文生图",
  "capabilities": ["image"],
  "baseUrl": "https://api.example.com",
  "auth": { "type": "bearer", "field": "apiKey" },
  "parameters": [
    { "name": "model", "type": "string", "required": true },
    { "name": "prompt", "type": "string", "required": true },
    { "name": "images", "type": "media[]", "required": false },
    { "name": "aspectRatio", "type": "string", "required": false },
    { "name": "imageCount", "type": "integer", "required": false }
  ],
  "create": {
    "method": "POST",
    "path": "/v1/images/generations",
    "body": {
      "model": { "$ref": "request.model" },
      "prompt": { "$ref": "request.prompt" },
      "n": { "$coalesce": [{ "$ref": "request.imageCount" }, 1] },
      "size": { "$omitEmpty": { "$ref": "request.pixelSize" } },
      "image": {
        "$omitEmpty": {
          "$map": {
            "from": { "$sortByOrder": { "$ref": "request.images" } },
            "as": "media",
            "in": { "$ref": "media.value" }
          }
        }
      }
    }
  },
  "response": {
    "status": "succeeded",
    "images": { "$ref": "response.data" },
    "errorPaths": ["error", "error.code"],
    "messagePaths": ["error.message", "message"]
  }
}
```

### 10.2 异步视频（创建 + 轮询）

```json
{
  "id": "async-video",
  "label": "异步视频",
  "capabilities": ["video"],
  "baseUrl": "https://api.example.com",
  "auth": { "type": "bearer", "field": "apiKey" },
  "requiresPublicMediaUrls": true,
  "parameters": [
    { "name": "model", "type": "string", "required": true },
    { "name": "prompt", "type": "string", "required": true },
    { "name": "images", "type": "media[]", "required": false },
    { "name": "duration", "type": "string", "required": false },
    { "name": "mode", "type": "string", "required": false },
    { "name": "resolution", "type": "string", "required": false },
    { "name": "aspectRatio", "type": "string", "required": false }
  ],
  "create": {
    "method": "POST",
    "path": "/v1/videos",
    "body": {
      "model": { "$ref": "request.model" },
      "prompt": { "$ref": "request.prompt" },
      "mode": { "$omitEmpty": { "$ref": "request.mode" } },
      "duration": { "$omitEmpty": { "$ref": "request.duration" } },
      "resolution": { "$omitEmpty": { "$ref": "request.resolution" } },
      "aspect_ratio": { "$omitEmpty": { "$ref": "request.aspectRatio" } },
      "images": {
        "$omitEmpty": {
          "$map": {
            "from": { "$sortByOrder": { "$ref": "request.images" } },
            "as": "media",
            "in": { "$ref": "media.value" }
          }
        }
      }
    }
  },
  "poll": { "method": "GET", "path": "/v1/videos/{{taskId}}" },
  "response": {
    "taskId": { "$coalesce": [{ "$ref": "response.id" }, { "$ref": "response.data.id" }] },
    "status": { "$coalesce": [{ "$ref": "response.status" }, { "$ref": "response.data.status" }] },
    "videos": { "$coalesce": [{ "$ref": "response.data.video_url" }, { "$ref": "response.video_url" }] },
    "errorPaths": ["error"],
    "messagePaths": ["error.message", "message"],
    "resultKind": "video"
  }
}
```

### 10.3 带校验与变量

```json
{
  "variables": [
    { "name": "defaultRatio", "value": "16:9" }
  ],
  "validations": [
    {
      "assert": { "$lte": [{ "$len": { "$ref": "request.images" } }, 3] },
      "message": "该接口最多支持 3 张参考图"
    },
    {
      "assert": {
        "$or": [
          { "$ne": [{ "$ref": "request.model" }, "fast-x"] },
          { "$eq": [{ "$lower": { "$ref": "request.resolution" } }, "720p"] }
        ]
      },
      "message": "fast-x 只支持 720p"
    }
  ]
}
```

---

## 11. 常见坑（都是实际踩过的）

| 现象 | 原因 | 正确做法 |
| --- | --- | --- |
| `cannot unmarshal object into ... images of type string` | 直接 `$ref: "request.images"` | `$map → media.value` |
| 用户改了模式/分辨率，请求里却没变 | 模板写成了 `$literal` | 用 `$ref: "request.mode"` |
| 参考图为空时上游报错 | 把空数组/空字符串发了出去 | 外层套 `$omitEmpty` |
| 参数明明传了，插件里读不到 | `parameters` 没声明该字段，被核对丢弃 | 补进 `parameters` |
| 上游 400 说缺必填字段 | 字段名写错（如 `aspect_ratio` vs `aspectRatio`） | 严格按上游文档，`request.*` 用 §4.1 的标准名 |
| 请求一直 PENDING | `status` 关键字不在归一表里 | 用 `$switch` 把上游状态映射成 success/failed |
| 产物是空的 | `videos` / `images` 路径写错，或需要先走 `result` | 对着真实响应体调路径 |
| 首帧被当成参考图 | 没有按 `role` 过滤 | 用 `$filter` + `media.role` |

---

## 12. 上线前自检清单

- [ ] `id` 唯一；覆盖内置插件时 `version` 更高
- [ ] 模板里出现的每个 `request.xxx` 都在 `parameters` 里声明
- [ ] 所有媒体字段都是 `$map → media.value`，不是整段 `$ref`
- [ ] 可变字段没有被写成 `$literal`
- [ ] 可选字段外层有 `$omitEmpty`
- [ ] `mode` 用 `$ref: "request.mode"`，不自己推断
- [ ] 异步接口有 `poll`，`status` 能被归一
- [ ] `errorPaths` / `messagePaths` 对着真实错误响应验证过
- [ ] `requiresPublicMediaUrls` 与上游实际要求一致
- [ ] 在插件中心「离线试跑」里看过拼出来的请求体
- [ ] `documentation` 写清接口格式、字段映射与常见错误
