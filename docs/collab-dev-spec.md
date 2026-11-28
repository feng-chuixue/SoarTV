# 云端协同改造 —— 开发执行单

> 目标读者：执行编码的模型。
> 本文件只写「改什么、怎么改、验收标准」。所有结论均已在当前代码中核实，附文件路径与行号。
> 生成时间：2026-11-28

---

## 0. 需求确认（用户原话，按此为准）

1. 项目库「新建项目」**左边**新增「加入协作」按钮。
2. **加入协作不需要先有本地项目**（当前代码强制要求，是缺陷）。
3. **邀请方必须先有项目**（当前行为正确，保持不变）。
4. 加入成功后，**从云端拉取一个协同项目**（不是建空项目）。
5. 邀请成功后，**把项目数据同步到协同伙伴那里**。

核心语义：**邀请方推、加入方拉**。

---

## 1. 现状问题清单（已核实的缺陷）

| 编号 | 问题 | 位置 | 后果 |
| --- | --- | --- | --- |
| P1 | 加入协作强制要求本地 `projectId` | `CloudBindController.java:241-243` | 项目库无法直接加入 |
| P2 | 加入时是 `pushImmediately()` 推本地画布，不拉云端 | `CloudBindController.java:382-389` | 加入方看不到邀请方内容，甚至用空画布覆盖云端 |
| P3 | 桥接首次连接不带 `since`，不回放历史 op | `CloudBridgeService.java`（`long since = cloudSeq.get()` 初始 -1） | 首次进房拿不到历史变更 |
| P4 | 加入协作只写云端 `project_member`，不写本地 | `InviteController` 是 `@Profile("cloud")`；`ProjectService.list()` 查本地表 | 加入方项目列表看不到协作项目 |
| P5 | 画布按名称对齐 | `CloudBindController.bind():343-370` | 重名/改名会串画布 |

---

## 2. 改造任务（按依赖顺序执行）

### 任务 A：后端 —— 加入协作支持自动建承接项目

**文件**：`backend/src/main/java/com/soartv/cloud/client/CloudBindController.java`
**方法**：`joinInvite(JoinInviteRequest req)`（约 233-270 行）

**改法**：

1. 删除这段强制校验：
   ```java
   if (req.projectId() == null) {
       throw BizException.badRequest("请先打开一个项目再加入协作");
   }
   ```

2. 调整执行顺序：**先调云端 join 拿到 `cloudProjectId` + `projectName`**，再决定本地项目。

3. 本地项目选择逻辑：
   - `req.projectId() != null` → 用该项目的 `Project`（校验存在）
   - `req.projectId() == null`：
     - 先查是否已有项目绑定到同一个 `cloudProjectId`（避免重复加入产生多份副本）：
       ```java
       projectMapper.selectOne(new LambdaQueryWrapper<Project>()
           .eq(Project::getUserId, userId)
           .eq(Project::getCloudProjectId, cloudProjectId)
           .eq(Project::getDeleted, 0)
           .last("limit 1"));
       ```
     - 没有则按云端项目名新建：
       ```java
       Project p = new Project();
       p.setUserId(userId);
       p.setName(remoteName.isBlank() ? "协作项目" : remoteName);
       p.setDescription("通过邀请码加入的协作项目");
       p.setFolder("默认");
       p.setStatus("ACTIVE");
       projectMapper.insert(p);
       ```

4. 返回值增加 `projectId`、`projectName`，供前端跳转：
   ```java
   out.put("projectId", localProject.getId());
   out.put("projectName", localProject.getName());
   ```

**注意**：
- `bind()` 内部会校验 `project.getUserId() == userId`，自动建的项目必然满足。
- `Project` 实体若 `createdAt/updatedAt` 需手动赋值，参考 `ProjectService.create()` 的实现，**不要漏**（否则可能插入 null 报错）。
- 需要 `java.time.LocalDateTime` 导入（若使用手动赋值）。

### 任务 A0：补充依赖注入（必须先做）

`CloudBindController` 当前只注入了 7 个依赖（见构造函数 64-75 行），**缺少任务 B、C 需要的两个**：

| 需要注入 | 用途 | 任务 |
| --- | --- | --- |
| `ProjectService` | 调用 `saveGraph()` 写入拉取到的整图 | B |
| `ProjectMemberMapper` | 写本地 `project_member` | C |

改法：在构造函数加两个参数并赋值：

```java
private final ProjectService projectService;
private final ProjectMemberMapper memberMapper;

public CloudBindController(ProjectMapper projectMapper, CanvasMapper canvasMapper,
                           CloudSyncClient client, CloudSyncService syncService,
                           CloudBridgeService bridgeService, CloudSyncSettings settings,
                           ObjectMapper objectMapper,
                           ProjectService projectService,        // 新增
                           ProjectMemberMapper memberMapper) {   // 新增
    // ... 原有赋值
    this.projectService = projectService;
    this.memberMapper = memberMapper;
}
```

需要新增导入：
```java
import com.soartv.project.ProjectService;
import com.soartv.project.mapper.ProjectMemberMapper;
import com.soartv.project.entity.ProjectMember;   // 任务 C 用
```

**检查循环依赖**：`ProjectService` 若间接依赖 `CloudBindController` 会造成启动失败。当前 `ProjectService` 只依赖 Mapper 层，无循环风险。若启动报 `BeanCurrentlyInCreationException`，改用 `ObjectProvider<ProjectService>` 延迟获取（参考同文件已有 `bridgeProvider` 的写法）。

**验收**：`POST /api/cloud/join-invite` body 只带 `{"code":"XXXXXXXX"}` 也能成功，返回含 `projectId`。

---

### 任务 B：后端 —— bind 改为「先拉后推」

**文件**：同文件，`bind(BindRequest req)`（约 324-399 行）
**重点**：第 382-389 行那段 `pushImmediately` + `startBridge` 的循环。

**改法**：

对每张画布，按以下顺序处理（替换原循环体）：

```
1. 拉云端最新快照：client.latestSnapshot(cloudCanvasId)
2. 判断快照是否有效：
   - snapshot != null 且 payload 非空 且 节点数 > 0
     → 走「拉取」分支
   - 否则 → 走「推送」分支（保持原行为）
3. 拉取分支：
   a. 解析 payload（结构为 {nodes, edges, viewport}）
   b. 调 projectService.saveGraph(ownerUserId, canvasId,
        new SaveGraphRequest(nodes, edges, viewport, null))
   c. 记日志「已从云端拉取画布 X：N 个节点」
4. 推送分支：
   a. syncService.pushImmediately(canvasId)   ← 原逻辑
5. 无论哪支，最后都 startBridge(canvasId, cloudCanvasId)
```

**关键约束**：

- 快照 payload 结构（来自 `CloudSyncService.buildPayload()`）：
  ```json
  { "nodes": [...], "edges": [...], "viewport": {...} }
  ```
  注意 `viewport` 是**对象**，而 `SaveGraphRequest.viewport` 是 **String**——需要 `objectMapper.writeValueAsString()` 转换。

- `latestSnapshot()` 返回的是 `JsonNode`，可能为 `null`（云端无快照）。判空必须做。

- `saveGraph` 的 `baseVersion` 传 `null`（强制覆盖，不做冲突检测），因为这是初始化拉取。

- `saveGraph` 需要 `userId` 做权限校验，传入项目 owner（`project.getUserId()`）。

**为什么必须这么做**：当前加入方若本地是空画布，`pushImmediately` 会把空数据推上云端，污染邀请方的画布。这是**数据破坏性缺陷**，优先级最高。

**验收**：
- A 方画布有 10 个节点，B 方执行加入后，B 的画布也应有这 10 个节点。
- 云端快照节点数不得因为 B 的加入而减少。

---

### 任务 C：后端 —— 加入时写本地 project_member

**文件**：同文件，`joinInvite`
**目的**：修复 P4，让加入方在项目列表能看到协作项目。

**改法**：`bind()` 成功后，往本地 `project_member` 插入（若不存在）一条记录：

```java
ProjectMember existing = memberMapper.selectOne(new LambdaQueryWrapper<ProjectMember>()
    .eq(ProjectMember::getProjectId, localProject.getId())
    .eq(ProjectMember::getUserId, userId)
    .last("limit 1"));
if (existing == null) {
    ProjectMember m = new ProjectMember();
    m.setProjectId(localProject.getId());
    m.setUserId(userId);
    m.setRole(role == null ? "EDITOR" : role);   // role 来自云端 join 返回
    memberMapper.insert(m);
}
```

**注意**：
- `ProjectMember` / `ProjectMemberMapper` 已存在（`backend/src/main/java/com/soartv/project/`）。
- 需要注入 `ProjectMemberMapper`（若未注入）。
- 当 `localProject.getUserId().equals(userId)` 时（自己创建的项目）**不要插**，避免 owner 同时是 member 造成角色判断混乱。

**验收**：B 加入后，`GET /api/projects` 返回列表中包含该协作项目，且 `role` 字段为 `EDITOR`（或只读码对应的 `VIEWER`）。

---

### 任务 D：后端 —— 桥接首次连接带 since

**文件**：`backend/src/main/java/com/soartv/cloud/client/CloudBridgeService.java`
**位置**：`Bridge.connect()` 中构造 URL 的部分

**现状**：
```java
long since = cloudSeq.get();          // 初始 -1
url = ... + (since > 0 ? "&since=" + since : "");
```
首次连接不带 `since`，云端视为首次进房，不回放历史。

**改法（二选一，推荐方案 2）**：

- 方案 1：首次连接也带 `since=0`，让云端从历史队列头开始补发。
  风险：若云端历史已截断，会收到 `resync=true`，需前端重新拉整图。

- 方案 2（推荐）：**不依赖 op 回放**。因为任务 B 已经在 bind 阶段拉了整图，桥接只需处理此后的增量。保持现状即可，但要确保 `resync=true` 时本地能重新拉一次整图：
  ```java
  case "welcome" -> {
      cloudSeq.set(node.path("seq").asLong(cloudSeq.get()));
      if (node.path("resync").asBoolean(false)) {
          // 触发一次整图重拉（复用任务 B 的拉取逻辑）
      }
  }
  ```

**建议**：如果任务 B 做扎实了，本任务可以简化——只补 `resync` 处理，不加 `since=0`。

---

### 任务 E：前端 —— 项目库「加入协作」按钮

**文件**：`frontend/src/pages/ProjectsPage.vue`

**改动 1：加按钮**（约 27 行，`新建项目` 之前）

```vue
<button class="btn-ghost" :disabled="joining" @click="openJoinDialog">
  <el-icon><Link /></el-icon>
  {{ joining ? '加入中…' : '加入协作' }}
</button>
```

注意：
- 需要从 `@element-plus/icons-vue` 补导入 `Link`
- 空状态区块（约 63 行）也加一份，保持一致
- 图标 `Link` 若与其他组件冲突，可用 `Connection`

**改动 2：加弹窗**（页面末尾，`</div></template>` 之前）

```vue
<el-dialog v-model="joinOpen" title="加入协作" width="min(92vw, 460px)"
           :close-on-click-modal="!joining" class="join-collab-dialog">
  <p class="join-tip">输入同事发给你的 8 位邀请码，加入后会自动同步对方的项目内容。</p>
  <el-input v-model="joinCode" placeholder="例如 7K3M9QXZ" maxlength="32"
            size="large" :disabled="joining" @keyup.enter="doJoin" />
  <p v-if="joinError" class="join-error">{{ joinError }}</p>
  <template #footer>
    <div class="join-foot">
      <button class="btn-ghost" :disabled="joining" @click="joinOpen = false">取消</button>
      <button class="btn-primary" :disabled="joining || !joinCode.trim()" @click="doJoin">
        {{ joining ? '加入中…' : '加入' }}
      </button>
    </div>
  </template>
</el-dialog>
```

**改动 3：加状态**（`const creating = ref(false)` 附近）

```ts
const joinOpen = ref(false)
const joinCode = ref('')
const joinError = ref('')
const joining = ref(false)
```

**改动 4：加方法**（`createProject` 之后）

```ts
function openJoinDialog() {
  joinCode.value = ''
  joinError.value = ''
  joinOpen.value = true
}

async function doJoin() {
  const code = joinCode.value.trim()
  if (!code || joining.value) return
  joining.value = true
  joinError.value = ''
  try {
    // projectId 传 null：后端会凭码拉取云端项目并自动建本地承接项目
    const result = await desktopApi.cloudJoinInvite({ code, projectId: null })
    joinOpen.value = false
    ElMessage.success(`已加入「${result.cloudProjectName || '协作项目'}」`)
    await reload()
    if (result.projectId != null) {
      const canvases = await projectApi.canvases(result.projectId)
      if (canvases.length > 0) router.push(`/canvas/${canvases[0].id}`)
    }
  } catch (e) {
    joinError.value = apiErrorMessage(e)
  } finally {
    joining.value = false
  }
}
```

**改动 5：类型定义**

`frontend/src/api/types.ts` 的 `CloudJoinInvite` 增加可选字段（后端已返回）：
```ts
projectName?: string
```

**改动 6：样式**（文件末尾独立 `<style>` 块，因为 `el-dialog` append-to-body，scoped 够不到）

```css
.join-collab-dialog .join-tip { margin: 0 0 14px; font-size: 13px; color: var(--text-2, #8a8f9c); }
.join-collab-dialog .join-input input { letter-spacing: .14em; text-transform: uppercase; font-family: ui-monospace, Menlo, monospace; }
.join-collab-dialog .join-error { margin: 10px 0 0; font-size: 12.5px; color: var(--danger, #e5484d); }
.join-collab-dialog .join-foot { display: flex; justify-content: flex-end; gap: 10px; }
```

**依赖确认**：
- `desktopApi.cloudJoinInvite` 已存在（`frontend/src/api/index.ts:179`），签名 `{ code, projectId: number | null, url? }`
- `projectApi.canvases(id)` 已存在
- `reload()` 是页面内已有函数
- `apiErrorMessage` 已导入

**验收**：
- 项目列表页按钮顺序为「导入画布 / 导入画布包 / 加入协作 / 新建项目」
- 点击弹出输码框，空码时「加入」按钮禁用
- 输错码，弹窗内显示错误文案（不要用 toast 飘走）

---

### 任务 F：前端 —— 画布内加入协作（已按「新建协同项目」语义落地）

> **2026-11-28 修订**：原执行单写的是「画布内加入保持 `projectId`，不新建项目」。
> 实测用户从画布内「协作 → 云端协同 · 加入协作」加入时，期望本地新增一个与云端同名的协同项目；
> 传 `projectId` 会把对方的内容塞进当前本地画布，项目库也不会多出协同项目，出现
> 「提示已加入、回项目库却找不到」的现象。现在两条入口统一：都传 `projectId: null`。

**文件**：`frontend/src/pages/CanvasPage.vue`
**方法**：`doJoinCollab()`

**现在的行为**：

1. 加入前先把当前画布落库（`saveState === 'dirty'` 时 `await save()`），避免切换后丢改动。
2. `desktopApi.cloudJoinInvite({ code, projectId: null })` —— 后端凭码从云端拉项目，并在本地新建一个
   「与云端同名」的承接项目，画布按云端画布列表补齐后拉整图。
3. 成功后不再 `reloadFromServer()` 当前画布，而是 `router.push('/canvas/{新项目第一张画布}')`。
4. 弹窗与「协作方式」里的文案同步改成「加入后会在项目库新建一个与云端同名的协同项目并自动进入，当前画布不受影响」。

**后端配套（`CloudBindController.joinInvite`）**：

- 承接项目去重条件 = `user_id + cloud_project_id + name(云端项目名)`，SQL 里直接带名字匹配，
  避免 `limit 1` 随机命中旧项目导致连续加入各建一个。
- 新建承接项目时，把同一 `cloud_project_id` 下**名字不同**的历史项目解绑（旧版「塞进当前画布」留下的），
  否则两个本地项目会同时桥接同一张云端画布互相覆盖。
- `unbind` 与解绑逻辑改用 `LambdaUpdateWrapper.set(..., null)`：MyBatis-Plus 的 `updateById`
  会忽略 null 字段，原来那两处「置空绑定」实际上从没写进库。


---

## 3. 数据流（改造后）

```
【A 邀请方】
本地项目 + 画布
   ↓ bind(projectId, null)
云端建同名项目
   ↓ 用户编辑画布 → 每次保存触发
pushSnapshot(cloudCanvasId, version, {nodes,edges,viewport}, nodeCount)
   ↓ createInvite
8 位邀请码 → 发给 B

【B 加入方】
项目库点「加入协作」→ 输码
   ↓ POST /api/cloud/join-invite { code }        projectId 为 null
ensureCloudAccount()                             自动建云端账号
   ↓ client.joinInvite(code)
云端返回 { projectId, projectName, role }         写云端 project_member
   ↓ 无 projectId → 按 projectName 建本地承接项目
   ↓ bind(localProjectId, cloudProjectId)
   ├─ 画布按名称对齐（云端无则建同名）
   ├─ [新增] latestSnapshot() → 拉到 nodes>0 就用 saveGraph 覆盖本地
   ├─ [新增] 往本地 project_member 插一行
   └─ startBridge(localCanvasId, cloudCanvasId)   WebSocket 增量同步
   ↓ 返回 { projectId, projectName, canvases }
前端刷新列表 → 跳转 canvas/{id} → 看到 A 的内容
```

---

## 4. 验收清单

按顺序全部通过才算完成：

| # | 验收项 | 验证方式 |
| --- | --- | --- |
| 1 | 项目列表按钮顺序正确 | 打开 `/projects` 看 header |
| 2 | 空码时「加入」禁用 | 打开弹窗不输入 |
| 3 | 错误码显示在弹窗内 | 输 `WRONGCODE` 点加入 |
| 4 | 后端接受 `projectId: null` | `curl -X POST /api/cloud/join-invite -d '{"code":"XXX"}'` |
| 5 | 自动建本地项目，名字 = 云端项目名 | 查 `GET /api/projects` |
| 6 | B 的画布拿到 A 的节点 | A 建 5 节点 → B 加入 → B 打开画布数节点 |
| 7 | 云端快照不被空画布覆盖 | 加入前后查云端 nodeCount |
| 8 | B 的项目列表能看到协作项目 | `GET /api/projects` 含该项目的非 OWNER role |
| 9 | 双向同步仍工作 | B 改节点 → A 那边刷新能看到 |
| 10 | 前后端构建通过 | `npm --prefix frontend run build` + `mvn -o package -DskipTests` |

---

## 5. 硬性约束（违反会出事）

1. **不要动 `start-invite`**。邀请方必须已有项目，这是正确行为，用户明确要求保留。
2. **不要删本地素材**。素材双写策略不变（本地留一份 + 云端一份）。
3. **`saveGraph` 的 `viewport` 是 String**，云端 payload 里是对象，必须转换。
4. **`baseVersion` 传 null**，初始化拉取不做冲突检测。
5. **幂等**：同一邀请码重复加入不得产生多个本地项目（按 `cloudProjectId` 去重）。
6. **失败要清理**：若 bind 失败，自动建的本地项目应删除，避免垃圾（用 `projectMapper.deleteById`，或标记 `deleted=1`，与现有软删逻辑保持一致）。
7. **不改 `InviteController`**，那是云端 profile 的代码，本地不生效也不需要动。

---

## 6. 涉及文件汇总

```
backend/src/main/java/com/soartv/cloud/client/CloudBindController.java   ← 主要改动
backend/src/main/java/com/soartv/cloud/client/CloudBridgeService.java    ← resync 处理（可选）
frontend/src/pages/ProjectsPage.vue                                      ← 按钮+弹窗
frontend/src/pages/CanvasPage.vue                                        ← 加入后刷新
frontend/src/api/types.ts                                                ← 类型补字段
```

**不需要改**：`InviteController`、`ProjectInviteService`、`CloudSyncService`、`CloudAssetPublisher`。

---

## 7. 开发顺序建议

1. 任务 B（先拉后推）—— **最重要，防数据破坏**
2. 任务 A（自动建项目）—— 解除前置限制
3. 任务 C（本地 member）—— 列表可见性
4. 任务 E + F（前端）—— 按钮与刷新
5. 任务 D（resync）—— 兜底，可选

前 3 步完成后即可端到端测试；前端是最后一层壳。
