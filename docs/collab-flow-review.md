# SoarTV 协作机制现状与「加入协作」按钮改造说明

> 整理时间：2026-11-28
> 更新：2026-11-30（第四节生成状态跨端；第七节任务镜像 / 重启收尾 / 重连对齐；第八节云端对齐的删除恢复与视频地址）
> 用途：说明当前协作流程的实际行为、已发现的问题，以及「项目库新增加入协作按钮」的改造方案。
> 全部结论均基于代码静态分析（文件与行号已标注），未做运行时验证的部分已明确标注。

---

## 一、当前协作流程（代码实际行为）

### 1.1 两种协作方式

代码里存在两套并行的协作能力，它们**互不相同**：

| | 局域网共享 | 云端协同 |
| --- | --- | --- |
| 后端接口 | `/api/collab/*`（WebSocket） | `/api/cloud/start-invite`、`/api/cloud/join-invite` |
| 数据落在哪 | 本机，同网段直连 | 云端 `soarapi.nmhmt.com` |
| 需要联网 | 否 | 是 |
| 入口 | 画布工具栏「协作」→ 局域网共享 | 画布工具栏「协作」→ 云端创建/加入 |

本轮关注的是**云端协同**。

### 1.2 创建协作（A 方）走什么流程

入口：画布工具栏「协作」→「云端协同 · 创建协作」

```
① ensureCloudAccount(url)
   为本机建一个独立云端账号 stv_<本地用户名>_<8位随机>
   随机码存 cloud-sync.json，重启复用；密码由账号派生
   → 用户全程不注册、不填密码

② 检查本地项目是否已绑定云端
   未绑定 → bind(projectId, null)：调云端 createProject，建同名云端项目
   已绑定 → resumeBridgesOnBoot()：确保桥接还在

③ client.createInvite(cloudProjectId, "EDITOR", false)
   云端写 project_invite 表，生成 8 位大写邀请码（去掉易混字符）
   一项目一码，已有则复用

④ 前端弹出「协作已创建」，展示邀请码可复制
```

### 1.3 加入协作（B 方）走什么流程

入口：画布工具栏「协作」→「云端协同 · 加入协作」→ 输码

```
① ensureCloudAccount(url)
   B 也建自己的独立云端账号（和 A 不同账号）

② 校验本地已有项目
   ⚠️ req.projectId() == null 直接报错「请先打开一个项目再加入协作」
   → 必须先打开/新建一个本地项目才能加入

③ client.joinInvite(code)
   云端 InviteController.join()：
     - 按码查 project_invite（active=1），无效报「邀请码无效或已失效」
     - 所有者自己兑换 → 直接返回，不加成员行
     - 已是成员 → 按邀请码角色更新（只读码可降级）
     - 不是成员 → 往云端 project_member 插一行，角色默认 EDITOR
   → 返回云端 projectId、projectName、role

④ bind(本地projectId, 云端projectId)
   - 本地 project.cloud_project_id 改成对方的云端项目 id
   - 画布按【名称】对齐：
       本地「画布 1」→ 云端同名「画布 1」
       云端没有同名 → 新建一个同名的
   - 写入 canvas.cloud_canvas_id

⑤ pushImmediately(canvasId)
   ⚠️ 把 B 的本地画布整图推到云端

⑥ startBridge(localCanvasId, cloudCanvasId)
   建 WebSocket 连到云端房间 /ws/canvas/{id}，双向转接

⑦ 前端只弹一句「已加入「XX」，该项目改动会自动同步」
   → 不跳转、不刷新、不新建项目
```

### 1.4 实时同步靠什么

两层结构：

| 层 | 文件 | 作用 |
| --- | --- | --- |
| 本地协作总线 | `backend/src/main/java/com/soartv/collab/CanvasCollabHub.java` | 维护房间、seq、历史环形队列 |
| 云端桥接 | `backend/src/main/java/com/soartv/cloud/client/CloudBridgeService.java` | 把本地画布与云端房间双向转接 |

同步方式：**WebSocket 增量 op 广播**（增删节点、改属性、光标位置、选区）。

重连补发机制（`CanvasCollabHub.join`）：
- 连接参数带 `since=<seq>`
- `since` 有效且落后 → 从历史环形队列补发缺失的 op
- `since` 太旧（早于队列最老一条）→ 返回 `welcome.resync=true`，前端重新拉整图

---

## 二、已发现的问题

### 问题 1（严重）：项目列表看不到协作项目

**现象**：B 加入协作后，回到项目列表，看不到 A 的项目。

**原因**：项目列表查的是**本地** `project_member` 表，但加入协作只写了**云端**的。

证据链：

```
ProjectService.list()  backend/.../project/ProjectService.java:81-92
  ↓ 查询条件
  WHERE user_id = 我  OR  id IN (SELECT project_id FROM project_member WHERE user_id = 我)
  ↓ 查的是本地 H2 的 project_member

InviteController      backend/.../project/InviteController.java:17
  @Profile("cloud")   ← 只在云端启用
  join() 写的是云端的 project_member

CloudBindController.joinInvite()  backend/.../cloud/client/CloudBindController.java:233-270
  只调用了 client.joinInvite()（云端） + bind()（本地绑定）
  → 全程没有往【本地】 project_member 插记录
```

**结论**：B 的本地项目列表不会因为「加入协作」而多出 A 的项目。B 看到的只是自己本来就有的那个项目（被 `bind()` 改了 `cloud_project_id` 而已）。

### 问题 2（严重）：首次进入是「推送」不是「拉取」

**现象**：B 加入后打开画布，看不到 A 已经画好的内容。

**原因**：`bind()` 的第一个动作是 `pushImmediately()`——把 **B 的本地画布**推上云端。

```
bind()  backend/.../cloud/client/CloudBindController.java:382-389
  for (每个画布) {
      syncService.pushImmediately(canvasId);   ← 先推
      bridgeService.startBridge(canvasId, cloudCanvasId);
  }
```

而桥接首次连接时 `since = cloudSeq.get()` 初始值是 **-1**：

```
CloudBridgeService.connect()  :  long since = cloudSeq.get();   // -1
  url = ... + (since > 0 ? "&since=" + since : "");   ← -1 时不带 since
  → 云端视为「首次进房」，不回放历史 op
```

**结论**：如果 B 本地是空画布，很可能把空数据推上去；然后拿不到 A 的历史内容，只能等后续新操作的增量同步。**这是"加入协作后画布是空的"最可能的原因。**

### 问题 3：加入协作必须先有本地项目

```
CloudBindController.joinInvite()  :239-243
  if (req.projectId() == null) throw "请先打开一个项目再加入协作"
```

这意味着「加入协作」这个动作**无法独立存在**——用户必须先手动建一个项目、进到画布、点协作、再输码。这是本次要改造的核心痛点。

### 问题 4：画布按名称对齐，重名会串

```
bind()  :343-370
  云端画布按 name 建 Map，本地画布用 canvas.getName() 去匹配
```

如果本地有多张同名画布（比如都叫「画布 1」），或多人的画布命名习惯不同，会出现映射到错误云端画布的情况。改名也会导致重新新建而非复用。

---

## 三、「项目库新增加入协作按钮」改造方案

### 3.1 目标交互

在项目列表页「新建项目」按钮**左边**加一个「加入协作」按钮。点击后：

1. 弹出输码框
2. 用户输入 8 位邀请码
3. 系统**自动创建一个本地承接项目**（不需要用户先手动建）
4. 自动完成绑定
5. 成功后直接进入该项目

### 3.2 需要改的地方

#### 前端 `frontend/src/pages/ProjectsPage.vue`

新增按钮（约 27 行「新建项目」之前）：

```vue
<button class="btn-ghost" :disabled="joining" @click="openJoinDialog">
  <el-icon><Link /></el-icon>
  {{ joining ? '加入中…' : '加入协作' }}
</button>
```

新增弹窗与逻辑：

```ts
const joinDialogOpen = ref(false)
const joinCode = ref('')
const joining = ref(false)

function openJoinDialog() {
  joinCode.value = ''
  joinDialogOpen.value = true
}

async function doJoin() {
  const code = joinCode.value.trim()
  if (!code) return
  joining.value = true
  try {
    // 关键：先建承接项目 + 一张默认画布，再拿项目 id 去加入协作
    // （projectApi.create 返回 ProjectView；画布要单独建，见 ProjectsPage.vue:203-204 现有写法）
    const created = await projectApi.create({ name: `协作项目 ${dayjs().format('MM-DD HH:mm')}` })
    const canvas = await projectApi.createCanvas(created.id)
    const r = await desktopApi.cloudJoinInvite({ code, projectId: created.id })
    joinDialogOpen.value = false
    ElMessage.success(`已加入「${r.cloudProjectName || '协作项目'}」`)
    await loadProjects()
    router.push(`/canvas/${canvas.id}`)
  } catch (e) {
    // 加入失败要清理刚建的占位项目，避免留下垃圾
    ElMessage.error(apiErrorMessage(e))
  } finally {
    joining.value = false
  }
}
```

#### 后端 `CloudBindController.joinInvite()`

当前强制要求 `projectId`。改造建议二选一：

- **方案 A（推荐，改动小）**：前端先建项目再调用，后端不变。
- **方案 B（体验更好）**：后端允许 `projectId` 为空时自动建一个本地项目（名字用云端返回的 `projectName`），返回其 id。这样"加入协作"是真正的原子操作，也不会产生垃圾项目。

方案 B 的伪代码：

```java
Long localProjectId = req.projectId();
if (localProjectId == null) {
    // 先加入云端，拿到云端项目名
    JsonNode joined = client.joinInvite(code);
    // 再按云端项目名建本地项目
    Project p = projectService.create(userId, joined.path("projectName").asText("协作项目"));
    localProjectId = p.getId();
}
bind(new BindRequest(localProjectId, cloudProjectId));
```

#### 需要一并修的问题

如果只加按钮不改 `bind()`，用户点了按钮后**还是看不到对方内容**（问题 2）。建议在 `bind()` 里改成「先拉后推」：

```
当前：pushImmediately() → startBridge()
建议：先探测云端画布是否已有内容
       有 → 拉整图覆盖本地空画布
       无 → 保持现状（推送本地）
      然后再 startBridge()
```

### 3.3 改造后的完整流程

```
B 在项目库点「加入协作」
  ↓
输码 → POST /api/cloud/join-invite（projectId 可空）
  ↓
后端：建本地承接项目（或用传入的）→ 云端 join → bind
  ↓
bind：探测云端有内容 → 拉整图到本地 → 建桥接
  ↓
前端：刷新列表 + 跳转到该项目画布
  ↓
B 看到 A 的项目内容，双方实时同步
```

---

## 四、待确认事项

以下需要你的云端服务器实际环境才能验证，本机无 SSH 权限：

1. **云端 `soarapi.nmhmt.com` 当前是否已部署含 `V12__project_invite.sql` 的 jar**——若还是旧 jar，`/api/invites/*` 接口不存在，加协作会报 404。
2. **`/opt/soartv/.env` 里 `OPEN_REGISTRATION` 是否为 false**——若是 false，云端自动注册会静默失败，报 40300。
3. **A 方创建协作时是否真的出码成功**——需要实际点一次看是否弹出 8 位码。

---

## 五、改造优先级建议

| 优先级 | 事项 | 原因 |
| --- | --- | --- |
| P0 | 加「加入协作」按钮 + 自动建承接项目 | 你的直接需求，且解决"必须先手动建项目"的门槛 |
| P0 | `bind()` 改「先拉后推」 | 不修的话加了按钮也用不了（看不到对方内容） |
| P1 | 加入后跨端可见性（本地写 project_member 或改列表查询） | 决定 B 能否在列表里持续看到该协作项目 |
| P2 | 画布对齐从「按名称」改为「按 id 或首次绑定锁定」 | 重名/改名场景会串画布 |

---

## 六、生成产物跨端链路（2026-11-30 修复）

### 6.1 现象

云端协同（两台机器、各自跑本地后端）下，A 点「生成视频」：

- A 的节点正常转圈、出视频；
- B 的节点**没有任何反应**——不转圈、不出产物，等多久都没有。

局域网共享（同一后端、同一 Hub）不受影响，所以问题只在「跨机器」这一层。

### 6.2 完整链路（op 与 node 是两条不同的通道）

```
A 前端 ──WS── A 本地后端 Hub ──RoomListener── A 桥接 ──WS── 云端 Hub ──WS── B 桥接
                                                                      │
                                                         ingestBroadcast（不触发监听器）
                                                                      ↓
                                                        B 本地后端 Hub ──WS── B 前端
```

- **op 通道**（节点增删改、光标）：`t=op` / `t=presence`，走上面整条链路，一直是通的。
- **node 通道**（生成开始 / 进度 / 完成 / 失败 / 取消）：`t=node`，由服务端直接产生
  （`NodeStateService` → `CanvasCollabHub.publishNodeState`），**不是**前端发的 op。
  它绕开了前端的转发，所以桥接层必须单独照顾。

关键代码位置：

| 环节 | 文件 | 修复前行为 |
| --- | --- | --- |
| 产生 | `backend/.../project/NodeStateService.java:75` | 写库后 `publishNodeState`，只广播给本机房间 |
| 本机扇出 | `backend/.../collab/CanvasCollabHub.java:333` | `broadcastRaw` 给本机成员；`notifyListeners` 仅终态 |
| **本机 → 云** | `backend/.../cloud/client/CloudBridgeService.java:414` | **只转发 `op` / `presence`，`node` 被丢弃** ❌ |
| **云房间入口** | `backend/.../collab/CanvasCollabWebSocketHandler.java:84` | **只认 `op` / `presence` / `ping`，`node` 落 default 忽略** ❌ |
| 云 → 对端 | `CloudBridgeService.handleCloudMessage` `case "node"` | 已实现（`ingestBroadcast`），但永远收不到 |
| 对端前端 | `frontend/src/utils/collab.ts:261` → `CanvasPage.vue:2259` | 已实现（更新 status/progress/data） |

结论：**接收端两层都是写好的，唯独发送端两处缺口**，导致跨机协同的生成状态彻底不通。
（README 第 41 行「生成是『一个人点、全员看』」在局域网成立，跨机器此前不成立。）

### 6.3 修复内容

1. **桥接转发 node**（`CloudBridgeService.onLocalEvent`）：把 `t=node` 的白名单字段
   （`nodeKey` / `status` / `progress` / `data` / `by`）原样送进云端房间。
2. **云端房间接收 node**（`CanvasCollabWebSocketHandler` + `CanvasCollabHub.publishForwardedNodeState`）：
   校验成员身份与角色（VIEWER 不能伪造），限制 `nodeKey` 长度与 `data` 体积（64KB），
   扇出给房间其他成员；**不触发 RoomListener**，避免 A→云→B→云 回环。
3. **进度也过云**（`CanvasCollabHub.publishNodeState`）：原来只有终态通知桥接，
   B 端连"转圈"都看不到；现在 RUNNING / 进度 / 终态全转发（进度本身已按 2.5s + 值变化节流）。
4. **终态补推云端快照**（`NodeStateService.update`）：生成完成/失败/取消后
   `CloudSyncService.pushImmediately(canvasId)`。这样即使桥接当时断线、事件丢了，
   B 重新打开画布拉快照也能看到产物，不依赖实时通道。
5. **回归测试**：`backend/src/test/java/com/soartv/collab/CanvasCollabHubNodeStateTest.java`
   锁住「能扇出给他人 / 只读不能伪造 / 超大 data 丢弃」三条。

### 6.4 仍然存在的风险（与本次修复无关，需单独排期）

| 风险 | 说明 | 建议 |
| --- | --- | --- |
| **素材可达性** | `data.url` 若是 `A 本机 /files/...`，B 的浏览器打不开（B 访问的是 B 自己的后端）。只有桥接在线 + 七牛云存储配置完整时，`AssetService.publishGenerated` 才会换成公网 URL；>100MB 的视频不上云 | 生成前确认「存储」设置已启用且可上传；必要时把大文件上限调高或改分片 |
| **生成历史不共享** | 已修：改为「本机只读镜像」（见第七节 7.3），不再需要云端任务表 | — |
| **桥接断线期间的状态** | 已修：重连成功后主动对齐一次云端快照（见第七节 7.2）；对齐前要求本地已保存，避免冲掉编辑中的内容 | — |
| **同字段并发** | 生成结果与用户手动改同一字段时，字段级 last-write-wins（`docs/cloud-mode.md` 已声明） | 换 CRDT 才能根治，当前不在计划内 |



---

## 七、协同「在线感」补齐（2026-11-30 第二批）

第一批发的是「终态能到」，这一批解决「到了以后看起来还像坏了」的三类问题。

### 7.1 应用重启后任务永远转圈

任务跑在内存执行器里，进程一死就没人接手，DB 里却仍是 QUEUED/RUNNING。

- 现状：本机节点停在「生成中」，跨机协作者同样一直转圈，看起来和「事件没到」一模一样。
- 修复：`JobService.recoverInterruptedJobs()`（`@EventListener(ApplicationReadyEvent)`）
  启动时把 QUEUED/RUNNING 统一标 FAILED，并把节点推到 ERROR（走 `NodeStateService`，
  顺带广播终态 + 推云端快照）。
- 测试：`backend/src/test/java/com/soartv/job/JobServiceRecoveryTest.java`。

### 7.2 断线重连后不自我收敛

- 现状：`onJoined` 只补发本地差异；断线期间对方出的产物、丢掉的终态都不回来，
  只有用户手动刷新/重进画布才会拉快照。
- 修复：前端 `CanvasPage.vue` 的 `onJoined` 区分首次进房与重连；重连且
  `saveState === 'saved'`、无冲突时，重置 `cloudAlignDone` 并调 `autoCloudAlign()`
  再对齐一次云端快照。本地有未保存改动时不动，避免 `load()` 冲掉正在编辑的内容。

### 7.3 任务胶囊 / 任务中心看不到对方在生成什么

- 现状：任务表在发起端机器上，协作者本机没有行，`JobService.list` 自然查不到。
- 修复：新增 `RemoteJobMirror`——云桥接收到 `t=node` 时，在本地落一条只读镜像：
  - `generation_job.remote = 1`（迁移 `V15` / `V8`）：不执行、不可取消；
  - 产物地址存 `remote_url`（本机没有对应资产行，不能按 `assetId` 查）；
  - 同一画布同一节点只保留一条「未结束」镜像，终态后再生成会新开一条；
  - `JobService.cancel` 明确拒绝镜像行：「请让对方在那边取消」；
  - 任务胶囊、生成历史、任务中心都标「协作者」。
- 测试：`backend/src/test/java/com/soartv/job/RemoteJobMirrorTest.java`。

### 7.4 前端对账会误伤对方任务（本轮发现并修）

- 现状：`reconcileRunningJobs()` 对节点上 `data.jobId` 直接调 `jobApi.get`：
  - 协作者的节点带着**对方机器**的 jobId，本机查不到 → catch 里把节点标成 ERROR
    并 `commit()`（保存 + 广播），等于把对方正在生成的任务改成失败；
  - jobId 在各自本地库自增，**可能撞号** → 查到本机另一个任务，拿错产物覆盖节点。
- 修复：只有 `job.canvasId === 当前画布` 且 `job.nodeKey === 节点 id` 才允许对账；
  查不到任务时保持 RUNNING，交给实时 node 事件/云端快照收敛（不再标 ERROR）。
  `pollJob` 加同一套校验。

### 7.5 这一批之后仍然没解决的

| 问题 | 说明 |
| --- | --- |
| 素材可达性 | 仍是前置条件：协同画布下产物必须公网可达（七牛/云端资产）。>100MB 不上云、未配置 storage 时，事件到了也是碎图 |
| 镜像行断线缺失 | 桥接断线期间对方的任务不会补镜像（没有事件来源）；重连后靠快照补节点，任务列表不会补历史 |
| 取消对方任务 | 现在只能提示「让对方取消」；跨机取消需要另开协同控制通道 |
| 产物版本条 | `node` 终态只带当前 url，不带 `data.versions`，对方看不到历史版本 |


---

## 八、云端对齐：删除被恢复 & 视频地址拿不到（2026-11-30 第三批）

### 8.1 现象

1. 在画布上删掉节点 → 点「云端对齐」→ 删掉的节点又回来了。
2. 另一台机器生成的视频，点「云端对齐」后节点还是没有可播放的地址（一直是碎图/黑块）。

### 8.2 根因

**删除恢复**：

- 画布保存是整图替换，删除节点走的是物理删除（`ProjectService.saveGraph` → `nodeMapper.hardDelete`），
  库里没有任何"我删过它"的痕迹。
- 云端对齐补缺失节点的条件是 `cloudVersion > localVersion`。但**各端本地版本号各自自增，跨机不可比**：
  A 的本地版本到 80、B 只有 6，云端最新快照常常是 A 推的 → B 对齐时 80 > 6 → 把 B 刚删的节点整套补回来。
- 反过来也有错：B 本地版本比云端大时，云端确实有、本地真缺的节点又补不进来。

**视频地址拿不到**：

- 对齐只取"最新一版"快照。最新一版只代表**最后写入的那台机器**：如果它是没拿到产物的那端推的，
  视频节点在快照里就是空的/旧地址，另端对齐自然拿不到。
- 同 key 节点是否换地址由 `shouldTakeRemote` 判定，规则偏保守（怕把本地刚生成、还没上云的产物盖回去）。
  当本地 `data.url` 是对方机器的 `/files/...` 时，本机根本不可能有这个文件，
  但判定可能仍然返回"不动"，于是地址永远修不回来。

### 8.3 修复

1. **删除墓碑**（迁移 `V16` / `V9`，表 `canvas_tombstone`）
   - 保存画布时，把这次被移除的节点/连线 key 记入墓碑；节点重新出现时清掉；
   - 墓碑保留 30 天（不永久封死恢复路径）；
   - 云端对齐补节点/连线时跳过墓碑 key；端点被删的连线也不补。
2. **补节点不再看版本号**
   - 条件改为「本地没有 + 没有墓碑 + 云端最新一版里有」；
   - 版本号只作为诊断信息返回，不再参与"谁更新"的判断。
3. **媒体地址多版回填**
   - 对齐时拉最新一版 + 最近几版（`SNAPSHOT_MERGE_VERSIONS=6`，按新到旧去重）；
   - 补节点只用最新一版的节点集合；**地址回填**用最近几版里该 key 最新出现的节点——
     视频产物常见于"另一台机器先推的那一版"。
4. **本地文件不存在判定**
   - `localMediaMissing`：本地 `/files/` 或 `/uploads/` 地址在本机存储里找不到文件；
   - 这种地址换成云端公网地址（哪怕它是旧产物，版本列表里还能切回去），
     否则协作者永远打不开。
5. **结果提示**
   - 返回 `skippedDeleted`（被墓碑挡掉的节点/连线）与 `needsPublisher`
     （本地仍是对方本机路径、云端也没有公网地址的节点数）；
   - 前端对齐完成时提示"跳过 N 个已删除的节点/连线"、
     "仍有 N 个媒体是对方机器的本机路径，需要生成方点一次「素材上云」"。

### 8.4 已知边界

| 边界 | 说明 |
| --- | --- |
| 历史删除没有墓碑 | 本次修复**之前**删掉的节点，库里没有墓碑记录，仍可能被补回一次；重新删一次即可（之后有墓碑）。 |
| 另一端删除不传播 | A 删了节点、B 没见过，B 的墓碑为空：B 对齐时按"补齐"语义不会删；这是"合并只加不减"的既有语义。 |
| 墓碑 30 天 | 超过 30 天再对齐仍可能补回，属有意的恢复通道。 |
| 视频未上云 | 若云端所有版本里该节点都还是 `/files`，说明生成方从未上云；对齐只能提示 `needsPublisher`，必须由生成方点「素材上云」（>100MB 会被跳过）。 |


---

## 九、重启中断的任务把已生成的产物判成了失败（2026-11-30 第四批）

### 9.1 现象

热更重启后，任务胶囊里出现：

```
失败  视频  16:33
应用重启导致生成中断，请重新生成
```

但视频其实已经生成好了（文件在 `uploads/`，或资产已入库），画布节点上却没有产物。

### 9.2 根因

- 第三批加的「启动收尾」太粗暴：只要任务还是 QUEUED/RUNNING，一律标 FAILED + 节点 ERROR。
- 但生成任务的完成顺序是：

```
下载/落盘 → 上传云存储 → 资产入库(createGenerated) → 写 job.result_asset_id
          → job.status = SUCCEEDED → syncNode(写节点)
```

  崩溃点可能在这条链的任意两环之间：
  - 资产已入库 / 节点已写，但状态还没落 → 被误判失败（产物白丢）；
  - 任务已 SUCCEEDED，但节点没写 → 任务中心成功、画布上没有视频（更隐蔽）。

### 9.3 修复

1. **收尾按产物分档**（`JobService.recoverInterruptedJobs`）：
   - `result_asset_id` / `result_text` 有值，或节点上已有媒体 url → 恢复 **SUCCEEDED** 并回填节点 DONE；
   - 确实没有产物 → 才标 FAILED + 节点 ERROR。
2. **修正历史误判**：启动时扫 `FAILED` 且错误信息是「应用重启导致生成中断」、但 `result_asset_id` 非空的任务，恢复成功并回填节点（升级后自动生效）。
3. **补写「成功但节点没回写」**：启动时扫最近 7 天 `SUCCEEDED`、有 `result_asset_id`、节点 url 为空或仍 RUNNING 的任务，补写节点。
4. **缩短崩溃窗口**（`JobExecutor.storeMedia`）：改成「先入库、再上云」——
   文件落盘后立刻 `createGenerated` 写本地 url 并落 `result_asset_id`，然后才上传云存储、
   成功后用 `updateAssetUrl` 把资产地址换成公网地址。这样进程在「上传/回写节点」阶段被杀，
   重启也能凭 `result_asset_id` 恢复，而不是丢掉产物。
5. 上传失败不再影响任务成功：`publishGenerated` 一直返回本地地址（已有行为），
   资产地址保持本地，协作者可由「素材上云」补。

### 9.4 边界

| 情况 | 结果 |
| --- | --- |
| 崩溃在「文件落盘 → 资产入库」之间（窗口极小） | 无 `result_asset_id`，仍判失败；文件在 `uploads/` 里，需要手动找回 |
| 历史上已被误判失败、且 `result_asset_id` 为空 | 自动救不回，需从 `uploads/` 按时间找文件重新挂节点 |
| 成功任务节点被用户手动改过 | 补写只处理「节点无 url / 仍 RUNNING」，不覆盖已有内容 |
