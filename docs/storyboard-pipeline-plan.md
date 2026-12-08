# 剧本 → 分镜 → 导演台白膜 → 批量视频节点：可行性方案

> 状态：P0–P3 已实现（2026-12-07），P4 资产提取 / P5 技能分层未做
> 适用版本：SoarTV 2.2.243 代码基线
> 关联文档：[分镜 skill](../README.md)、[接口插件编写指南](plugin-authoring.md)

---

## 0. 结论摘要

**可行，基础设施已具备约七成。** 真正卡住的不是流程设计，而是四个具体问题：

1. **技能文档是"人读交付物"**：`storyboardSkill` 产出九项分镜表与编译后的镜头行，没有机器可解析的 JSON，更没有坐标/机位；
2. **文本链路不传图**：`runText()` 只发纯文本，`references` 里的场景图进不了请求，"看图分镜"在当前代码里不存在；
3. **导演台没有无人值守录制**：`recordPreview()` 是交互式、固定 1.6s/机位；
4. **没有批量编排**：派生、建节点、提交都是单条。

**推荐路线**：复用现有 `SCRIPT` 节点（一场一节点），分镜模型一次输出「镜头表 + 导演台脚本 + 白膜脚本」；前端自动建导演台节点、自动录白膜、批量派生视频节点。不新造节点类型，不建后端编排引擎。

> 说明：机位库**已随画布保存**（`serializeStage()` 包含 `shots`，`restoreStage()` 会恢复），localStorage 只是"新建导演台尚未保存"时的临时值。此前的担忧不成立。

---

## 1. 背景与目标

### 1.1 目标链路

```text
剧本文本
  → 拆场 + 提取资产（角色 / 场景 / 道具 + 提示词）
  → 生成场景图（空间结构、门窗方位、家具位置）
  → 分镜：剧本 + 场景图（+ 角色图）→ 镜头表 + 空间布局 + 角色站位 + 机位
  → 3D 导演台自动摆位（角色/体块/机位），人工可微调
  → 白膜视频（自动录制）+ 每镜机位截图
  → 批量派生视频节点（自动分配模型/参数/参考素材）
  → 批量提交生成 → 回填画布
```

### 1.2 非目标

- 时间线剪辑、ffmpeg 成片导出（README 已声明不在范围）；
- 多集/多剧本的项目级编排（先按「项目 = 一集、画布 = 若干场」组织）；
- 自动改剧本、自动定剪辑点；
- 后端工作流引擎（与"画布即工作区"的定位冲突）。

---

## 2. 现状盘点（代码事实，已核对）

| 环节 | 已具备 | 位置 |
|---|---|---|
| 分镜节点 | `SCRIPT` 类型 + 7 列表格（镜号/时长/景别/画面/台词/运镜）+ 增删 + 单镜派生 | [nodeRegistry.ts:109](../frontend/src/components/canvas/nodeRegistry.ts#L109-L118)、[CanvasNodeCard.vue:283](../frontend/src/components/canvas/CanvasNodeCard.vue#L283-L313) |
| 模型出分镜 | `SCRIPT` 走 `TEXT` 能力；`parseShots()` 从输出里扣 JSON 数组，兼容字段别名，**最多 24 镜** | [CanvasPage.vue:5248](../frontend/src/pages/CanvasPage.vue#L5248-L5300) |
| 单镜派生 | `spawnFromShot()` 建图片/视频节点并连线，提示词取该镜字段 | [CanvasPage.vue:5330](../frontend/src/pages/CanvasPage.vue#L5330-L5355) |
| 生成参数 | `buildParams()` + `collectContext()`：上游连线素材进 `references`（带类型），技能/配置节点合并 | [CanvasPage.vue:4885](../frontend/src/pages/CanvasPage.vue#L4885-L5010) |
| 生成提交 | `generate()` → `jobApi.create` → 轮询回填；失败/取消/协同均已闭环 | [CanvasPage.vue:5087](../frontend/src/pages/CanvasPage.vue#L5087) |
| 3D 导演台 | `Stage3DData = { objects, shots, camera }`；角色/体块/模型/分组；机位带 `position/target/fov` | [actions.ts:42](../frontend/src/components/canvas/actions.ts#L42-L46) |
| 场景保存/恢复 | `serializeStage()` 含 shots；`restoreStage()` 打开即恢复 | [Canvas3DStage.vue:2617](../frontend/src/components/canvas/Canvas3DStage.vue#L2617-L2626)、[2672](../frontend/src/components/canvas/Canvas3DStage.vue#L2672-L2705) |
| 按分镜估机位 | `applyStoryboard()` 按景别/俯仰/偏左偏右关键词估**一台**机位 | [Canvas3DStage.vue:2637](../frontend/src/components/canvas/Canvas3DStage.vue#L2637-L2662) |
| 白膜录制 | `recordPreview()` 在机位间 `lerp` + 缓入缓出，录制 webm；至少 2 机位，固定 1.6s/段 | [Canvas3DStage.vue:2738](../frontend/src/components/canvas/Canvas3DStage.vue#L2738-L2983) |
| 截图 | `capture()`、`captureAll()`、`renderShotBlob()` | [Canvas3DStage.vue:2850](../frontend/src/components/canvas/Canvas3DStage.vue#L2850-L2990) |
| 素材回填 | 截图/预演视频上传素材后建 IMAGE/VIDEO 节点 | [CanvasPage.vue:5440](../frontend/src/pages/CanvasPage.vue#L5440-L5470) |
| 技能存储 | `skill` + `skill_version.content_md`（MEDIUMTEXT） | [V3__skills.sql:28](../backend/src/main/resources/db/migration/V3__skills.sql#L28) |
| 技能注入 | `promptWithSkill()` 把整份技能正文拼在【技能指令】里 | [JobService.java:610](../backend/src/main/java/com/soartv/job/JobService.java#L610-L617) |
| 技能接口 | market / mine / detail / install / status / rollback / fork / updateContent / uninstall；**无新建/导入** | [SkillController.java](../backend/src/main/java/com/soartv/skill/SkillController.java) |
| 文本生成 | `runText()` 只发 `messages: [{role:user, content:prompt}]`，**参考图不参与** | [JobExecutor.java:229](../backend/src/main/java/com/soartv/job/JobExecutor.java#L229-L251) |
| 资产表 | `asset`（type 仅 IMAGE/VIDEO/AUDIO…，`meta` JSON 空闲） | [Asset.java](../backend/src/main/java/com/soartv/asset/entity/Asset.java) |
| 模型档案 | `model_entry.meta` JSON 可放扩展标记（如 vision） | [ModelEntry.java](../backend/src/main/java/com/soartv/model/entity/ModelEntry.java) |

### 2.1 硬约束

- `generation_job.prompt` 是 `TEXT`（64KB）——[V1__init_schema.sql:174](../backend/src/main/resources/db/migration/V1__init_schema.sql#L174)；
- `storyboard.md` 单份 53KB、`scene-extraction.md` 50KB，两份一起挂必超限；单份也几乎占满；
- 参考素材必须用原始地址（`asset.url` / `node.data.url`），禁止转码/缩略图派生地址进生成（[AGENTS.md](../AGENTS.md) 第 1 条）；
- `parseShots()` 单场上限 24 镜；
- 上游视频模型多数不吃 webm / video-to-video。

---

## 3. 方案对比与选型

| 方案 | 内容 | 改动面 | 优点 | 缺点 |
|---|---|---|---|---|
| **A（推荐）** | 扩展现有 `SCRIPT` 节点，一场一节点，字段全放 `node.data` | 前端 2 个文件 + 后端少量 | 零新表、复用表格/派生/生成/协同；约 1 周出闭环 | 场次间关联弱；表格会变宽 |
| B | 新增「剧本/场次」实体，后端建 `script/scene/shot` 表 | 3–4 张表 + 新节点 + 新接口 | 场次可跨集复用、可查询 | 工作量大 3 倍；协同与快照兼容成本高 |
| C | 后端工作流编排引擎 | 大 | 可断点续跑、批量调度 | 与产品定位冲突；双写状态 |

**选型：A，数据字段按 B 的形状预留**（`sceneId`、`layout` 均为 JSON，将来迁表不改前端契约）。

---

## 4. 端到端流程（含场景图）

### 4.1 主流程（有场景图）

```text
① 剧本
   └─→ skill: 场景与资产（拆场 + 实体 + 空间骨架 + 提示词）
        └─→ 生成场景图（IMAGE 节点）、角色三视图（IMAGE 节点）

② 分镜
   ├─ 输入：剧本正文 + 场景图（references 图片1）+ 角色图（图片2..n）
   └─→ skill: 分镜执行
        └─→ shots（镜头表）+ stage3d（导演台脚本）+ render（白膜脚本）

③ 导演台
   ├─ 自动建 STAGE3D 节点，data.stage3d = stage3d
   ├─ 打开即摆好角色/体块/机位（restoreStage 现成）
   ├─ 一键录白膜（按 render 播放）+ 每镜首帧截图
   └─ 人工可微调后重录

④ 批量节点
   ├─ 遍历 shots → 建 VIDEO 节点（网格布局 + FRAME 分组）
   ├─ 参考分配：白膜首帧 → 角色/场景资产图
   └─ 参数分配：CONFIG 上游优先，模型走默认视频模型

⑤ 生成
   └─ 用户点「批量生成」→ 串行队列（并发 2）→ 轮询回填
```

### 4.2 无场景图时

- 第一轮只出「拆场 + 场景骨架草稿 + 场景图提示词」；
- 生成场景图后，第二轮分镜带图重跑，**以图为准覆盖草稿**；
- 分镜 JSON 里 `notes` 标「缺少场景图，空间为推断」。

> 分镜需要的是**场景图本身**，不是文字描述。只有剧本时，`stage3d` 坐标基本不可用，只能进"预览"。

---

## 5. 数据契约

### 5.1 分镜板节点 data（v2 存档；v3 见 5.1.1）

> v3 起，**整场导演台与白膜计划提到顶层**，与分镜组同级：总分镜节点存 `stage3d`（含 `states[]` 走位池）、`whiteModels[]`、`storyboardContract`、`stageShots[]`；每个分镜组节点只存本组的 `shots` / `render` / `storyboardFrom` / `storyboardTo`。下面的整对象结构是 v2 形态，保留作字段对照。

```jsonc
{
  "sceneId": "SC001",
  "sceneName": "维修间",
  "scriptText": "本场剧本文本…",
  "layout": {
    "unit": "m",
    "ground": [10, 8],
    "props": [
      { "prop": "wall", "position": [0, 0, -4], "rotation": [0, 0, 0], "scale": [10, 3, 0.2] }
    ],
    "people": [
      { "name": "修表师", "assetId": 12, "pose": "stand",
        "place": { "anchor": "door", "side": "left", "dist": 1.5, "facing": "center" } }
    ],
    "cameraDefault": { "position": [0, 1.6, 6], "target": [0, 1, 0], "fov": 40 }
  },
  "shots": [{
    "no": 1, "duration": 3, "shotSize": "近景",
    "frame": "主体偏左三分 · 中景偏上",
    "description": "…", "action": "…", "dialogue": "…", "sound": "…",
    "cameraMove": "缓推",
    "refs": [12, 5],
    "stage": { "position": [1.2, 1.5, 5], "target": [1, 1, 0], "fov": 30 }
  }],
  "render": {
    "fps": 30, "aspect": "16:9", "width": 1280, "height": 720,
    "showGround": true, "showBones": false,
    "shots": [{
      "no": 1, "holdMs": 3000,
      "from": { "position": [1.2, 1.5, 5.0], "target": [1, 1, 0], "fov": 30 },
      "to":   { "position": [1.2, 1.45, 3.6], "target": [1, 1, 0], "fov": 26 }
    }]
  },
  "whiteModel": { "videoAssetId": 88, "stillAssetIds": [89, 90] }
}
```

### 5.1.1 模型产出契约 v3（当前）

一场戏一次读取，顶层固定三件；导演台只出现一次，不在组内重复：

```jsonc
{
  "stage3d": {
    "objects": [ /* 整场基准摆位：场景体块、道具、人物开场位置 */ ],
    "states": [
      { "id": "S1", "name": "甲走到桌南侧站定",
        "people": [{ "name": "甲", "position": [-1.2,0,1.4], "rotation": [0,0.9,0], "pose": "stand",
                     "gaze": "看向乙", "hands": "右手扶桌沿", "contact": "右手掌压住桌沿" }],
        "props": [{ "name": "红工具箱", "holder": "甲", "contact": "左手搭在箱盖上" }] }
    ],
    "shots": [{ "id": "C1", "name": "A1 过肩", "position": [0.8,1.5,4.6], "target": [-0.6,1.1,1.0], "fov": 30 }],
    "camera": { "position": [0,1.6,5], "target": [0,1,0], "fov": 40 }
  },
  "storyboards": [{
    "no": 1, "name": "A", "duration": 12,
    "from": { "stateId": "S1", "cameraId": "C1" },
    "to":   { "stateId": "S2", "cameraId": "C2" },
    "shots": [ /* 九项字段 + stateId/cameraId + videoPrompt（站位展开描述） */ ],
    "render": { "shots": [ /* 每镜 holdMs + from/to */ ] }
  }],
  "whiteModels": [ { "storyboard": 1, "shots": [1], "purpose": "进门到桌边的连续走位" } ]
}
```

- `states[]` 是整场走位池：按事件顺序编号 `S1…`，只写本状态变化的人与物；A 的出点与 B 的入点共用同一 `stateId`，换机位只换 `cameraId`。
- `from` / `to` 必填，`stateId` / `cameraId` 必须命中 `stage3d.states` / `stage3d.shots`。
- `videoPrompt` 必填：写展开后的站位（从哪来、经过哪、停在哪；跨组接续写已在哪、面向谁、手接触什么），不出现编号。
- `whiteModels` 只列需要预演的组号与镜号；`[]` 表示整场不录，简单对白全部用导演台站位图。

画布落地：

| 模型字段 | 画布节点 / 数据 | 说明 |
|---|---|---|
| 顶层 `stage3d` | 总分镜节点下游一个 STAGE3D | `data.stage3d` 带 `states`，整场共用；objects 必须含人物 |
| `whiteModels[]` | 总分镜节点下游一个「白膜计划」TEXT 节点 | 未录显示预演清单；**空数组不建节点**（已有则删） |
| `storyboards[]` | 各组分镜视频卡（VIDEO，`studioRole: storyboard`） | 带 `shots`/`render`/`from`/`to`，生成整组视频 |
| 总分镜节点 | 一场一个 TEXT（`storyboardContainer`） | 只做总汇，不承载某一组镜头 |
| `stateId + cameraId` | 导演台自动出站位图（IMAGE，连导演台） | 登记在总分镜 `data.stageShots` |
| 站位图 | 分镜视频卡的参考 + 画布连线 | 按本组入点/出点（镜级点名优先） |

### 5.2 空间骨架（场景资产）

```jsonc
"space": {
  "ground": [10, 8],
  "anchors": [
    { "id": "door",   "type": "door",   "position": [0, 0, -4],   "rotation": [0, 0, 0] },
    { "id": "window", "type": "window", "position": [-4, 1.2, 0], "rotation": [0, 1.57, 0] },
    { "id": "bench",  "type": "desk",   "position": [1.5, 0.75, -0.5], "rotation": [0, 0, 0] }
  ]
}
```

- `type` 必须使用导演台已有 prop 枚举：`wall / door / window / desk / bed / car`；
- 人物的 `pose` 以 `Canvas3DStage` 的 `PersonPose` 为准（stand/sit/run/lie 等）；
- 规则：**每个锚点必须有坐标与尺寸，否则视为空间未定**。

### 5.3 坐标约定（写死）

- **Y 向上、单位米、原点在场景中心、+Z 为默认主视角方向、默认机位在 +Z 侧**；
- 角色原点在脚底；
- 人物位置优先用语义方位 `{anchor, side, dist, facing}`，由前端 `resolvePlacement()` 转绝对坐标；
- 同一场所有镜头共享同一套坐标：**切景别、换机位、反打都不改人物坐标**（对应 skill 第 4 节"切景别不改变位置"）。

### 5.4 九项分镜表 → JSON 映射

| 九项 | JSON 字段 | 规则 |
|---|---|---|
| 镜号 `2-3` | `shots[].no` | 场内从 1 连续编号 |
| 时长 | `shots[].duration` / `render.shots[].holdMs` | 秒 → 毫秒 |
| 景别 | `shots[].shotSize` + `fov` | 见 5.5 |
| 构图/画面位置 | `shots[].frame` | 左/中/右 × 上/中/下，可加占比 |
| 画面内容 | `shots[].description` | 原文，不重述陈设 |
| 人物状态与动作 | `shots[].action` + `objects[].pose` | 姿势映射到现有 pose id |
| 台词 | `shots[].dialogue` | 原文，无台词填 `""` |
| 环境与声音 | `scene.environment` + `shots[].sound` | 只写影响剧情项 |
| 镜头运动 | `render.shots[].from/to` | 见 5.6 |

### 5.5 景别 → FOV / 机位距离

| 景别 | FOV | 机位距离（米） |
|---|---|---|
| 大特写 | 16–18 | 0.6–0.8 |
| 特写 | 22–26 | 1.2–1.5 |
| 近景 | 28–32 | 2.0–2.4 |
| 中景 | 38–42 | 3.2–3.8 |
| 中全 | 44–48 | 4.2–4.8 |
| 全景 | 50–54 | 6.0–7.0 |
| 远景 | 54–58 | 8.5–10 |

### 5.6 运镜 → `from/to`

| 运镜 | 起止机位规则 |
|---|---|
| 固定 | `to = from` |
| 缓推 | 沿视线前进 1.2–2.5m，FOV −4° |
| 缓拉 | 反向退缩，FOV +4° |
| 摇（左/右） | position 不变，target 绕主体 ±20–40° |
| 移（横移/跟移） | position 侧移 1–2m，target 随主体 |
| 升降 | position.y ±0.5–1.0m |
| 环绕 | target 固定，position 绕主体 60–90° |
| 变焦 | position 不变，FOV ±10° |

### 5.7 兼容策略

- 旧数据无 `layout` / `stage3d` / `render`：按现有逻辑走，不报错；
- `shots[].stage` 缺失：退回 `applyStoryboard()` 关键词估算；
- 旧 `shots[]`（扁平）继续可读；解析器优先读 v2 字段。

---

## 6. 技能接入

### 6.1 现状机制

- 存储：`skill` + `skill_version.content_md`（MEDIUMTEXT）；
- 安装后节点挂 `SKILL`，生成时 `promptWithSkill()` 把**整份正文**拼到提示词前；
- 无「新建技能 / 导入 Markdown」接口，只能 fork 已有技能再 `PUT /content`。

### 6.2 「导入本地技能」接口设计（已选定）

**后端**

```text
POST /api/skills/import
{
  "name": "分镜执行 · SoarTV",
  "summary": "读场景图输出 shots + stage3d + render",
  "category": "STORYBOARD",
  "version": "1.0.0",
  "contentMd": "<markdown 全文>",
  "updateIfExists": true
}
→ 返回 SkillView（自动安装到当前用户）
```

实现要点：

1. 校验 `contentMd` 非空、建议 ≤ 60KB（`generation_job.prompt` 为 TEXT 64KB）；
2. 写 `skill`（`official=0`、`visibility=0`、`ownerId=当前用户`）+ `skill_version` + `user_skill`（默认启用）；
3. 同名私有技能：`updateIfExists=true` 时新增版本（复用 `updateContent` 逻辑并 bump），否则 409；
4. 只允许自己的私有技能，内容只存不执行。

**前端**：`SkillsPage` 顶部加「导入技能」按钮 → 选 `.md` → 填名称/分类 → 调接口 → 列表刷新。

### 6.3 两个 skill 的拆分

| skill | 输入 | 输出 | 何时用 |
|---|---|---|---|
| **场景与资产**（scene-extraction 执行版） | 剧本文本 | `assets` + `space` + 场景图提示词 | 剧本首次进系统 |
| **分镜执行**（storyboard 执行版） | 剧本 + **场景图（references）** + 资产摘要 | `shots` + `stage3d` + `render` | 场景图生成之后 |

分镜 skill 开头必须声明输入约定：

```md
## 输入
- 用户消息中的剧本正文。
- 参考图（按【参考素材对照】编号）：
  - 图片1：场景全景图 —— 空间结构、门窗方位、家具位置以其为准
  - 图片2..n：角色三视图 —— 只用于形象与服装一致性
- 缺少场景图时：stage3d 只给粗骨架，并在 json.notes 标注「缺少场景图，空间为推断」。
```

### 6.4 上下文限制（硬约束）

- 两份原版 md 合计 103KB，`generation_job.prompt` 为 TEXT 64KB，**一起挂必超**；
- 单份 53KB 也几乎占满，模型输出会被截断；
- 因此执行版删掉示例、表格模板、文件落点与附录：`backend/src/main/resources/skills/storyboard-exec.md` 约 37KB，**原版规则、约束、质量门、判定标准全量保留**；`backend/src/main/resources/skills/scene-extraction-exec.md` 约 21KB，**只输出资产提示词**（人物/道具/场景）与空间骨架，场次表、资产登记表、参考图规则、质量门清单不进执行版；
- 实际提交 = 技能正文 + 单场剧本（约 2–8KB）+ 任务说明 ≈ 40–50KB，仍在 64KB 内；
- 画布一次只挂一个技能节点，两份不会同时进同一次请求（各自用在「场景与资产」与「分镜」两个阶段）。

---

## 7. 系统改造清单

| 优先级 | 改动 | 位置 | 说明 |
|---|---|---|---|
| P0 | 导入技能接口 + 前端按钮 | `SkillController` / `SkillService` / `SkillsPage.vue` | 技能进系统 |
| P0 | `runText` 支持参考图 | `JobExecutor.java:229` | 有图时拼多模态 `content` 数组 |
| P1 | `parseShots` 解析 `stage3d`/`render` | `CanvasPage.vue:5260` | 存到 `node.data` |
| P1 | 分镜完成自动建 STAGE3D 节点 | `CanvasPage.vue:5248` `applyResult` | `addNode('STAGE3D')` + 连线 |
| P1 | 布局 → `Stage3DData` | 新增纯函数 `layoutToStage3D` | 与数据结构同构，零翻译 |
| P2 | 导演台按 `render` 自动录制 | `Canvas3DStage.vue` | 新增 `recordScript()`，参数化时长/起止机位 |
| P2 | 白膜回填 | `CanvasPage.vue:5470` | 上传素材 → 建 VIDEO 节点 → 写 `whiteModel` |
| P3 | 批量派生 + 分配 + 布局 | `CanvasPage.vue` | `spawnBatch()`：参考/参数/模型/网格排布 |
| P3 | 批量提交队列 | `CanvasPage.vue` | 串行、并发 2、总价预估 |
| P4 | 资产提取 + 资产 meta 分类 | `CanvasPage.vue` + `AssetService` | 复用 TEXT 能力 |
| P5 | 技能分层（可选） | `skill` 表加 `promptMd`/`docMd` | 长度与展示分离 |

---

## 8. 白膜录制方案

### 8.1 录制脚本（`render`）

- 每镜一段：`from → to` 插值，`holdMs` 为该段时长；
- 记录时隐藏 gizmo / 机位辅助线，可选显示地面网格；
- 录制驱动**用定时器而非 `requestAnimationFrame`**：页面切后台时 rAF 会被节流，录制会断；
- 结束 `emit('capture-video')`，父组件上传素材。

### 8.2 产物与用途

| 产物 | 用途 |
|---|---|
| 每镜机位截图（PNG） | **视频节点首帧参考（首选）**；原始素材入库，不用派生地址 |
| 整场白膜视频（webm） | 画布对照；模型支持 video-to-video 时可作参考视频（必须 `asset.url` 原始地址） |

**推荐**：首帧截图为主、白膜视频为辅——绕开 webm 兼容问题与原始地址约束。

### 8.3 录制失败兜底

- `webglcontextlost` 监听 → 提示重录；
- 录制前检查 `MediaRecorder` 与 `captureStream` 可用性；
- 单场超过 20 镜时提示拆分（录制太长、画布节点太多）。

---

## 9. 批量派生与分配

`spawnBatch(sceneNodeId)`：

1. 遍历 `shots` → `addNode('VIDEO', { prompt: videoPrompt || description, title: '01 · 中景' })`；
2. 参考分配顺序：**白膜首帧 → 角色图 → 场景图**（与提示词里编号一致）；
3. 参数分配：继承上游 `CONFIG`（画幅/时长/负面词）；模型留空走「设置默认视频模型」；
4. 连线：`SCRIPT → 每个 VIDEO`；按场次放进 `FRAME` 背板；
5. 布局：网格排布（每行 4 个，间距 48），自动避开已有节点；
6. **建完不自动提交**：用户点「批量生成」再串行排队（并发 2），显示预计总价。

---

## 10. 风险与对策

| 风险 | 影响 | 对策 |
|---|---|---|
| 模型坐标/方位幻觉 | 摆位离谱 | 语义方位转坐标；绝对坐标可选；导演台可微调 |
| 文本链路无法读图 | 场景图参考失效 | P0 必须改 `runText`；模型档案标 `vision`，不支持时降级文本 |
| webm 上游不认 | 白膜参考失败 | 首帧截图为主，视频仅对照 |
| 派生地址违规 | 生成被阻断 | 只传 `asset.url`；截图走原生 PNG 入库 |
| 技能文档超长 | 请求被截断/成本高 | 执行版 ≤ 6KB；长文档留详情 |
| 录制时切后台 | 录制中断 | 定时器驱动 + 提示停留页面 |
| 批量提交烧钱 | 成本失控 | 只建节点不提交；并发上限；总价预估 |
| 表格列膨胀 | 卡片拥挤 | 场次/机位列收进检查器或双击放大 |
| 24 镜上限 | 长场次丢失 | 按场拆分，超限提示 |
| 协同 | 数据一致性 | 全部写 `node.data`，随快照与 op 同步 |

---

## 11. 分期与验收

| 期 | 内容 | 验收标准 | 粗估 |
|---|---|---|---|
| **P0** | 导入技能接口 + `runText` 读图 | 上传 md 能导入并挂到节点；带图分镜请求里能看到 `image_url` | 1–2 天 |
| **P1** | SCRIPT v2 解析 + 自动建导演台 | 分镜出来自动多一个已摆好的导演台节点 | 2–3 天 |
| **P2** | 白膜自动录制 + 首帧回填 | 点一次「一键预演」出白膜视频和每镜首帧 | 2 天 |
| **P3** | 批量派生 + 分配 + 队列 | 一场 10 镜一键建 10 个节点，参考/参数已挂好，串行提交 | 2–3 天 |
| **P4** | 资产提取（可选） | 贴剧本能出角色/场景清单并派生三视图节点 | 1–2 天 |
| **P5** | 技能分层（可选） | 长文档不占 prompt，注入与展示分离 | 1–2 天 |

**最小闭环**：P0 + P1 + P2 简化版（只截首帧），即可跑通「剧本 → 分镜 → 导演台 → 视频节点」。

---

## 12. 待定事项

1. 分镜 skill 的场景图输入：一张全景图，还是"全景 + 2 个细节角度"？
2. 同名导入语义：新增版本（推荐）还是拒绝并提示？
3. 白膜产物：首帧参考为主（推荐），还是必须把视频本身作参考提交？
4. 场次组织：一场一个 `SCRIPT` 节点（推荐），还是一个节点管多场？
5. 批量生成是否允许自动提交（成本与限流）？

---

## 附录 A：分镜输出完整示例

```jsonc
{
  "notes": "缺少场景图，空间为推断",
  "scene": { "id": "SC001", "name": "维修间", "place": "室内" },
  "layout": {
    "unit": "m",
    "ground": [8, 6],
    "props": [
      { "prop": "wall",    "position": [0, 0, -3], "rotation": [0, 0, 0], "scale": [8, 3, 0.2] },
      { "prop": "door",    "position": [-2.5, 1, -2.9], "rotation": [0, 0, 0] },
      { "prop": "desk",    "position": [1.5, 0.75, -0.5], "rotation": [0, 0, 0] },
      { "prop": "window",  "position": [-3.9, 1.2, 0], "rotation": [0, 1.57, 0] }
    ],
    "people": [
      { "name": "修表师", "assetId": 12, "pose": "stand",
        "place": { "anchor": "door", "side": "left", "dist": 1.5, "facing": "center" } }
    ],
    "cameraDefault": { "position": [0, 1.6, 5], "target": [0, 1, 0], "fov": 40 }
  },
  "shots": [{
    "no": 1, "duration": 3, "shotSize": "近景",
    "frame": "主体偏左三分 · 中景偏上",
    "description": "修表师从门口走进，停在操作台前",
    "action": "推门、进入、停在台前，低头看工具箱",
    "dialogue": "",
    "sound": "门轴声、脚步回响",
    "cameraMove": "缓推",
    "refs": [12],
    "stage": { "position": [-1.2, 1.5, 4.2], "target": [-1.0, 1.1, 0], "fov": 30 }
  }],
  "stage3d": {
    "objects": [
      { "kind": "prop", "prop": "wall", "position": [0, 0, -3], "rotation": [0, 0, 0], "scale": [8, 3, 0.2], "color": "#6f7682" },
      { "kind": "person", "name": "修表师", "gender": "male", "pose": "stand",
        "position": [-1.2, 0, 0.5], "rotation": [0, 3.14, 0], "scale": [1, 1, 1], "color": "#6a7080" }
    ],
    "shots": [{ "id": "s1", "name": "镜头1", "position": [-1.2, 1.5, 4.2], "target": [-1.0, 1.1, 0], "fov": 30 }],
    "camera": { "position": [0, 1.6, 5], "target": [0, 1, 0], "fov": 40 }
  },
  "render": {
    "fps": 30, "aspect": "16:9", "width": 1280, "height": 720,
    "showGround": true, "showBones": false,
    "shots": [{
      "no": 1, "holdMs": 3000,
      "from": { "position": [-1.2, 1.5, 4.2], "target": [-1.0, 1.1, 0], "fov": 30 },
      "to":   { "position": [-1.2, 1.45, 2.8], "target": [-1.0, 1.1, 0], "fov": 26 }
    }]
  }
}
```

## 附录 B：skill 执行版章节草案（可直接粘贴）

### B.1 `storyboard.md` 新增 §21「机器产出契约（v3）」

```md
## 21. 机器产出契约（v3）

只输出一个 JSON 代码块，不夹带 Markdown 表格、说明或分析过程。字段名固定，缺失填 null，数值保留 1–2 位小数，坐标单位米。

### 21.1 总结构
{ "scene", "layout", "stage3d": { "objects", "states", "shots", "camera" },
  "storyboards": [{ "no", "name", "duration", "from", "to", "shots", "render" }],
  "whiteModels": [{ "storyboard", "shots", "purpose" }] }

导演台只在顶层出现一次；分镜组用 stateId + cameraId 指定入点/出点。

### 21.2 九项 → JSON
镜号→shots[].no；时长→duration / render.shots[].holdMs；
景别→shotSize + fov；构图/画面位置→frame；画面内容→description；
人物状态与动作→action + states[].people[].pose；台词→dialogue；
环境与声音→scene.environment + sound；镜头运动→render.shots[].from/to；
站位展开描述→shots[].videoPrompt（不写编号）。

### 21.3 景别与机位
大特写 16–18°/0.6–0.8m；特写 22–26°/1.2–1.5m；近景 28–32°/2.0–2.4m；
中景 38–42°/3.2–3.8m；中全 44–48°/4.2–4.8m；全景 50–54°/6.0–7.0m；远景 54–58°/8.5–10m。

### 21.4 运镜
固定 to=from；缓推前进 1.2–2.5m、FOV−4°；缓拉反向、FOV+4°；
摇 target 绕主体 ±20–40°；移 position 侧移 1–2m；升降 position.y ±0.5–1m；
环绕 position 绕主体 60–90°；变焦 position 不变、FOV±10°。

### 21.5 空间与走位
layout.people 写语义方位 { anchor, side, dist, facing }；
stage3d.states[].people 写绝对坐标 position + rotation（弧度），直接摆进导演台；
同场所有镜头共享同一坐标，换机位不改人物位置；
连续剪辑 A.to.stateId === B.from.stateId；换机位只换 cameraId；
场景图存在时以图为准，冲突只改 JSON 不改分镜描述，并在 notes 标注。
```

### B.2 `scene-extraction.md` 新增 §16「空间骨架（机器可读）」

```md
## 16. 空间骨架

从场景图（或剧本空间描写）提取可进 3D 导演台的结构：

{ "ground": [宽, 深],
  "anchors": [ { "id": "door", "type": "door", "position": [x,y,z], "rotation": [x,y,z] } ] }

- type 只用：wall / door / window / desk / bed / car；
- 每个锚点必须有坐标与尺寸，否则视为空间未定；
- 人物位置用语义方位 { anchor, side, dist, facing }，不直接编坐标；
- 剧本与场景图冲突时以场景图为准。
```

---

## 附录 C：实现落点（P0–P3，已落地）

待定事项按 §12 的推荐项执行：同名导入**新增版本**、白膜产物**首帧为主**、场次组织**一场一个 SCRIPT 节点**、批量生成**不自动提交**。

| 期 | 改动 | 落点 |
|---|---|---|
| P0 | 导入技能接口 | `backend/.../skill/SkillController.java` `POST /api/skills/import`；`SkillService.importSkill()`（同名私有技能默认新增版本，60KB 上限）；`SkillDtos.ImportRequest` |
| P0 | 技能导入入口 | `frontend/src/pages/SkillsPage.vue`「导入技能」按钮 + 对话框；`skillApi.importSkill()` |
| P0 | TEXT 任务读参考图 | `JobExecutor.runText()` 有图时发多模态 `content`（text + image_url，最多 6 张）；`resolveReferenceUrl()` 负责本地 `/files` 转 data URL，**只用原始素材地址** |
| P0 | 分镜节点收上游图 | `CanvasPage.collectContext()` 对 `SCRIPT` 也收直连 IMAGE，参考图才会进 `references`、进而被 `runText` 带成多模态 |
| P1 | 契约解析 | `CanvasPage.parseStoryboard()`：优先读 v2 对象（scene/layout/shots/stage3d/render），旧版裸数组兜底；`toShotRow()` / `toRenderScript()` |
| P1 | 空间骨架 → 导演台 | `CanvasPage.layoutToStage3D()` + `resolvePlacement()`（语义方位转坐标，不采信模型编的绝对坐标） |
| P1 | 自动建导演台 | `CanvasPage.ensureStage3DNode()`：一个分镜只建一个 STAGE3D，重新出分镜时覆盖脚本并连线 |
| P2 | 按 render 录白膜 | `Canvas3DStage.recordScript()`：每镜 `from→to` 插值、`holdMs` 为时长；**setInterval 驱动**（切后台不断）；录制前逐镜截首帧 |
| P2 | 白膜回填 | `CanvasPage.insertStageCapture/insertStageVideo` + `finishWhiteModel()`：首帧并发上传后统一写入 `SCRIPT.data.whiteModel`，整场视频落一个对照 VIDEO 节点 |
| P3 | 批量派生 | `CanvasPage.spawnBatch()`：每镜一个 VIDEO 节点、参考顺序「白膜首帧 → 角色/场景图」、CONFIG 画幅/负面词继承、网格排布、`wrapNodesInFrame()` 放进场次背板 |
| P3 | 批量生成 | `CanvasPage.batchGenerate()`：只提交该分镜下游的 VIDEO 节点，并发 2，已生成/生成中的跳过。**总价预估未做**：`ModelView` 不带价格（价格在插件目录），当前以「先建不提交 + 提示任务数」控成本 |
| — | 工作流入口 | `CanvasNodeCard.vue` 分镜卡片「工作流 / 批量派生 / 批量生成」；`CanvasPage.runWorkflow()` = 建导演台 → 自动录白膜 → 自动批量派生（**仍不自动提交**） |
| — | 执行版技能 | `backend/src/main/resources/skills/storyboard-exec.md`（约 37KB）、`backend/src/main/resources/skills/scene-extraction-exec.md`（约 21KB，只输出资产提示词）：由 `docs/storyboardSkill/` 原版压缩而来，**规则与约束全量保留**，只删示例/模板/附录；单份 + 单场剧本仍在 64KB 提示词上限内 |

### 未做（P4 / P5）

- P4 资产提取：仍靠「场景与资产」技能产出 `assets[]` + 提示词，未做自动建图节点；
- P5 技能分层（`promptMd` / `docMd` 分列）：执行版靠精简正文解决长度，没改表结构。

### 使用顺序

1. 技能页导入两份执行版技能（一份用于场景与资产阶段，一份用于分镜阶段；两份不要同时挂到同一次生成）；
2. 画布上新建「分镜脚本」节点，上游连**场景图 + 角色图（IMAGE）**与**场景要素（TEXT 节点，贴 assets 里的 `features` 与 `space`，标题即块名）**，选「分镜执行」技能，生成 → 自动多一个摆好的导演台；`collectContext()` 会把直连 TEXT 正文拼成【场景要素】块放在剧本前，坐标与场景图同源；
3. 分镜卡片点「工作流」→ 导演台自动录白膜 → 自动派生视频节点；
4. 检查参考与参数，点「批量生成」（并发 2，不自动烧钱）。
