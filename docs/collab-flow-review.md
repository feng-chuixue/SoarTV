# SoarTV 协作机制现状与「加入协作」按钮改造说明

> 整理时间：2026-11-28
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
