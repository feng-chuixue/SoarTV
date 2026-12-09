# SoarTV

**面向 AI 时代的视频创作工作台**。
在无限画布上用节点与连线组织创意、素材与模型调用，把「写提示词 → 生图 → 生视频 → 生配音」收进同一个工作区。

- 技术栈：**Vue 3 + Spring Boot 3 + MySQL 8**，浏览器访问，多用户隔离；桌面端 Tauri 打包，数据可完全留在本机

> **换模型 / 接手开发**：按 `.workbuddy/memory/` 的逐日日志追溯过程与踩坑记录。交接包不要带 `backend/.env`。

---

## 本地项目与协同项目

SoarTV 有两种项目形态：**本地项目**只在本机，**协同项目**多端同步。两者在同一个应用里，按项目分别处理。

| | 本地项目（默认） | 协同项目 |
|---|---|---|
| 数据存放 | 本机 H2 数据库 + 本地素材目录 | 本机为主，云端存画布快照与项目/成员数据 |
| 是否上云 | **不推云、不拉云、不桥接、不自动上传素材** | 保存推云、打开拉云、实时协同 |
| 素材文件 | 本机 | 上传到**你自配的云存储**（S3 / 阿里云 OSS / 腾讯云 COS / 七牛 Kodo），协同服务器不存素材 |
| 适合 | 个人创作、离线、素材敏感 | 团队一起改同一张画布 |

### 本地项目

- 画布、节点、连线、生成参数、生成历史全部保存在本机数据库；
- 图片 / 视频 / 音频保存在本机素材目录，参考图是本地相对地址；
- 打开、编辑、生成都不需要联网（模型调用本身除外）；
- 不参与实时协同，不会因为登录或更新自动上云；
- 换电脑需要手动导出画布包（`.soartv.zip`，含素材）再导入。

桌面端数据位置：macOS `~/Library/Application Support/com.soartv.desktop/`，Windows `%APPDATA%\com.soartv.desktop\`（`db/soartv.mv.db` 是数据库，素材按日期归档）。

### 协同项目

协同项目是邀请制的：邀请方先有项目，在画布顶栏「协作」面板按用户名邀请；加入方在项目库「加入协作」输入信息，**不需要先有本地项目**，加入后自动从云端拉一份完整画布（邀请方推、加入方拉）。

- **成员与角色**：`OWNER`（邀请/改角色/移除）、`EDITOR`（可编辑可生成）、`VIEWER`（只读，服务端校验，保存状态显示「只读」）。
- **保存与快照**：编辑先落本地（同步），再异步推云端快照（保留最近 20 版）；推云失败进重试队列，不阻塞编辑；关闭窗口前强制补推一次；换电脑登录后拉最新快照继续编辑。云端存的是备份，不是权威副本。
- **实时同屏**：一张画布一条 WebSocket（`/ws/canvas/{id}`，短时票据鉴权）；拖动/改字段/增删节点只发节点级增量 op，不发整图；顶栏显示在线成员，画布上能看到对方光标与选中框。
- **版本冲突**：保存带 `baseVersion`，服务端版本被别人推进时返回 409，提示「画布已被其他成员修改」并暂停自动保存，可选「载入最新」或「覆盖保存」。
- **生成状态跨端可见**：任务开始/进度/完成/失败由服务端广播到画布房间，协作者节点一起转圈、出结果自动出现；发起端关掉页面也不影响别人收到结果；生成历史按画布共享。
- **素材与云存储**：协同画布的素材上传到**你自己在「设置 · 存储」里配置的云存储**（S3 / OSS / COS / 七牛），只保留最近一次成功的云端地址，节点里存公网地址而不是 `localhost`；**云端协同服务不参与素材存储**，只保存画布快照（节点里存素材地址）与项目、成员数据。
- **断线重连**：指数退避重连，按 `since` 补发错过的 op，补不齐提示重新拉整图；被移出项目或角色变更直接踢线转只读。
- **局域网与公网协作**：设置 →「共享」可在本机开一个局域网端口；公网用自托管中继（`relay/`），主机主动连出，访客的 HTTP、`/ws` 协同、素材上传走同一条隧道。

## 功能总览

| 功能 | 说明 | 状态 |
|---|---|---|
| 首页工作台（创作入口 + 最近项目） | 首页：Hero + 6 个创作入口 + 最近项目 + 渠道/技能状态 | ✅ |
| 项目库 / 多画板 | 项目库 + 多画板，自动保存 | ✅ |
| 新建项目 / 画布备份迁移 | 「新建项目」无弹框，点击直接建项目+画布并进入（默认名 `新建项目 MM-DD HH:mm`）；画布顶部「导出」和画布菜单「导出画布（含素材）」由后端打包成 `.soartv.zip`——`canvas.json`（节点/连线/视口，素材地址改写为 `assets/xxx`）+ `assets/` 里的全部图片/视频/音频（本地文件直接拷、外部 http 素材先下载，同一文件只打一份，下载失败的记 `ok:false` 不阻断导出）；首页与项目库的「导入画布」可直接选这个 zip：解包 → 逐个素材上传入库 → 把 `assets/xxx` 换回新地址并回填 `assetId` → 新建项目+画布原样回填（也仍兼容单个 `.soartv.json`，校验格式、过滤无效节点与悬空边） | ✅ |
| 外部画布包导入（infinite-canvas） | 首页/项目库的「导入画布包」选整个导出目录（`projects.json` + `projects/*/files/`），识别 `app=infinite-canvas` v4：按 `workspaceProjectId` 归组为一个项目、每个画布一张画板，节点 `metadata.prompt/size/naturalWidth` 映射到卡片、`connections` 映射连线、`imageHistory` 映射多版本；目录内 `resource%3A<hash>.png` 批量上传成 SoarTV 素材并回填 URL（带进度提示，缺失图片留空并计数），只做导入，导出仍是 SoarTV 自家的 `.soartv.zip` 格式 | ✅ |
| 无限画布、节点、连线 | Vue Flow 画布：拖拽/缩放/小地图/框选/抓手/吸附网格/连线显隐；节点左右两侧居中「＋」端口，端口中心正好落在卡片边框上，连线是细的贝塞尔曲线（不再是折线），两端零缝隙；拖动预览线同样是曲线；旧 demo 的 PROMPT / STORYBOARD 节点自动折算，不再退化出白点端口；**只有框选工具（V）下滚轮才缩放节点，抓手工具（H）滚轮只平移画布不缩放，空格临时抓手同理；框选＝在空白处拖出选框（与节点相交即选中，与 Shift/⌘ 点选叠加多选），多选后可整体拖动、⌘D 复制、Delete 删除；双击图片节点不再下载文件，下载走悬浮工具条或右键菜单** | ✅ |
| 拖线建节点 | 从「＋」拖到空白处松手，在落点弹出「引用该节点生成」菜单：文本 / 图片 / 视频 / 智能剪辑 Beta / 导演台 NEW / 逐帧拉片 SD 2.5 / 音频 / 脚本 / 参考节点；选中就在落点长出新节点并自动连上（从左端口拖出则是「添加上游输入」） | ✅ |
| 浮动 Dock 工具栏 | 底部 Dock：添加节点、**选取工具（V）与抓手（H）两个独立按钮**、撤销重做、素材、生成历史、画布外观、快捷键、适应画布、小地图、选中批量操作（N 个选中 / 复制 / 删除） | ✅ |
| 节点类型 text/prompt/image/video/audio/character/storyboard | 9 类节点：文本 / 图片 / 视频 / 音频 / 分镜脚本 / 技能 / 生成配置 / 画框 / 文件夹 | ✅ |
| 节点内联编辑 + 悬浮工具条 | 标题、分镜表格、配置就地编辑；下载 / 存素材（已入库时显示「已入库」）/ 上传 / 复制 / 删除 | ✅ |
| 媒体节点多版本翻页 | 图片 / 视频 / 音频节点重新生成或一次上传多个素材后，头部右上角出现「‹ [图层] n/m ›」徽章，点左右箭头在历次产物间循环切换；`url/assetId` 跟随当前版本，下载、存素材、作参考都取当前那一版 | ✅ |
| 生成状态自愈 | 打开/刷新画布时对账所有 RUNNING 节点与后端 job 真实状态：已成功则补回填产物并置 DONE，失败则报错，仍在跑则续轮询；避免「已生成成功却一直显示生成中」 | ✅ |
| 节点比例跟随画幅 | 图片/视频节点按产物真实像素比例（无产物则用生成画幅）同时决定宽高：横屏基准宽 352、竖屏取一半即 176，另一边按比例推算，所以竖屏节点明显比横屏窄；素材用 `contain` 完整显示不裁切，标题栏浮在卡片外、图片区域等于整个节点。改画幅即时生效，加载画布时也会异步校正老节点。生成参数 `size` 仍保留接口档位，显示比例用 `mediaSize` | ✅ |
| 节点胶囊工具栏 | 媒体节点悬浮时出现胶囊工具条：信息（类型·尺寸·模型·提示词）/ 下载 / 存素材（已入库则显示「已入库」）或截取 \| 上传 / 复制 / 删除，**「预览」固定在工具栏最右侧**；视频节点额外有「关键帧截取」「视频处理」两个下拉，工具栏相对节点水平居中；**胶囊按 1/zoom 反向缩放，画布滚轮放大缩小时工具条与下拉菜单在屏幕上的尺寸、间距恒定不变**（12%–260% 实测均为 676×36） | ✅ |
| 音视频截取 | 音频/视频节点工具栏的「截取」（替代原本的「存素材」，视频的「视频处理 → 视频裁剪」也进同一入口）：点开节点下方浮条，左侧 ✕ + 「截取」，中间可编辑时间区间（`mm:ss - mm:ss`，打开时默认整段），右侧「生成」；后端 ffmpeg 按 `-ss/-to` 裁剪，视频转 mp4（H.264/AAC）、音频转 mp3，区间越界会提示素材时长。产出同类型节点放到原节点右侧并连一条边；Esc 或点 ✕ 收起浮条 | ✅ |
| 模型下拉显示渠道 | 节点提示词条与检查器的模型下拉都按「渠道 · 模型」展示（后端 `/api/models` 返回 `channelName`），不同渠道的同名模型不再混淆 | ✅ |
| 视频关键帧截取 | 视频节点「关键帧截取」下拉：截取当前帧 / 首帧 / 尾帧，后端 ffmpeg 抓帧存成图片资产，前端生成图片节点并连一条「视频 → 图片」边；当前帧可带播放器时间，首帧/尾帧按 0 与时长定位 | ✅ |
| 视频提取音频（音视频分离） | 视频节点「视频处理」下拉的「音视频分离」：后端用 ffprobe 探测音轨 + ffmpeg 转 mp3（`-vn -map 0:a:0 -c:a libmp3lame`）入库，前端把产物作为音频节点放到视频右侧并连一条「视频 → 音频」边；无音轨的 AI 视频会明确提示「这个视频没有音轨」。ffmpeg 路径可用 `FFMPEG_PATH` / `FFPROBE_PATH` 配置（默认 `ffmpeg` / `ffprobe`）；该下拉里其余加工项暂未接入并会明确提示 | ✅ |
| 复制节点带关联关系 | 复制节点（含多选 ⌘D）时一并复制连线：入边（上游参考 → 副本）按原上游重建、内部边（选中节点之间）两端映射到副本；出边（副本 → 原有下游）不复制，避免原有引用被改指向副本 | ✅ |
| 媒体节点外观 | 图片节点的标题整行移到卡片外上方（图标 + 标题），卡内只剩画面；有图时素材按节点比例完整显示（`object-fit: contain`，不裁切），空态是极简卡片：中间大占位图标 + 左下「尝试：图生图 / 图片高清」；写了提示词还没生成时，回到卡片内标题栏 + 虚线框居中显示提示词 | ✅ |
| 分镜脚本表格与派生 | 表格增删行 + 「派生分镜图 / 视频」，自动建节点并连线 | ✅ |
| 节点提示词条（配置全部平铺） | 选中节点就在它正下方展开（宽度 820–960，放大编辑最宽 1200）：上传 / 画布参考 / 预设提示词 / **通用提示词（读取「设置 · 默认模型」里按能力配置的条目，默认含三视图 / 无头三视图；点击插入到正文上方并换行，切换时替换上一条）** / 点选连线、**关联资产条（把连进当前节点的上游图片 / 视频 / 音频缩略图直接列出来，点缩略图定位源节点，「加入参考」一键并入参考素材）**、编号参考素材条、字号 11–20、放大编辑、拖动手柄调高度；下游生成时这些上游素材也会自动作为 references 提交，连线不再只是画着看。下方空间不够时自动平移画布，**不再翻到节点上方**，也不会遮住节点。右侧参数面板已移除，模型、画幅、清晰度、数量、时长 / 音色 / 格式、总字数与 ⚡ 生成按钮一次全显示，并随画布一起保存。生成按钮旁的价格按**当前模型与配置**实时估算：服务商支持时调官方估价接口取实时价，否则按模型/时长/分辨率本地估算，鼠标悬停可见来源 | ✅ |
| 节点尺寸（默认 16:9） | 9 类节点都按 16:9 横版出图：文本 / 音频 / 技能 336×189，图片 352×198，视频 384×216，生成配置 400×225，背板 560×315，文件夹 256×144，分镜脚本 720×405；高度按宽度推算，画幅默认也是 16:9（图片 1792×1024、视频 1280×720），右下角手柄可拖拽改尺寸并随画布保存 | ✅ |
| 项目 / 画布命名与管理 | 画布左上角点项目名就地改名（回车保存、Esc 取消）；画布名点开是画布菜单：标题「画布」+ 右侧「+」新建，列表里当前画布打勾、其余点击即切换，行内「…」展开画布管理——在新窗口打开 / 重命名（行内输入框直接改）/ 复制（整张图连到新画布）/ 导出（单张画布 `.soartv.zip`，图数据 + 素材一起打包）/ 删除（二次确认，删的是当前画布则自动跳到同项目下一张） | ✅ |
| 多用户协同基础（成员 / 角色 / 版本冲突） | 项目新增成员表：`OWNER`（建项目的自己）、`EDITOR`（改画布）、`VIEWER`（只读）；画布顶栏「协作」面板里所有者按用户名邀请同事、改角色、移除成员，其他角色只能看名单。项目库把自己项目和共享项目放在一起列，共享的卡片打「协作中 / 只读共享」标、不给删除按钮。画布加载时带回角色与 `version`：只读成员的节点拖不动、加不了节点、连线/拖文件/Agent 全部拦下并提示，保存状态直接显示「只读」；编辑者保存时带 `baseVersion`，服务端版本已被别人推进就返回 409，顶栏弹出「画布已被其他成员修改」并暂停自动保存，可选择「载入最新」或「覆盖保存」 | ✅ |
| 画布实时协同（同屏编辑 / 在线状态） | 一张画布一条 WebSocket（`/ws/canvas/{id}`，握手用 REST 换的短时票据鉴权）。节点级增量：拖动/改尺寸/改字段/增删节点与连线都按「变了哪些字段」发 op，不发整图；远端改动本地应用时不回发、不重复保存、不进撤销栈。在线状态：顶栏显示在线成员（颜色 + 首字），画布上能看到对方光标和选中的节点框。保存仍是带 `baseVersion` 的整图快照，保存成功后中继广播新版本号，其他人跟着抬高版本，两人交替编辑不会再互相 409。断线自动重连（退避 0.8s→15s），重连按 `since` 补发错过的 op，补不齐则提示重新拉整图；被移出项目或角色变更时直接踢线并转只读 | ✅ |
| 协同中的生成状态（跨端可见） | 生成是「一个人点、全员看」：任务开始 / 进度 / 完成 / 失败 / 取消由**服务端直接广播**到画布房间（`status`/`progress`/`jobId` 刻意不走 op 流，免得各端自己转发造成假进度）。协作者的节点会跟着转圈、进度条一起走、出结果直接出现，发起端关掉页面也不影响别人收到结果；进度广播按 2.5s 节流且值不变不重发。生成历史按画布共享，协作者能看到彼此的任务与产物，也能读到对方任务的状态（对账用） | ✅ |
| 协同素材存储（自配云存储） | 协同画布的图片/视频上传到「设置 · 存储」里配置的 S3 / 阿里云 OSS / 腾讯云 COS / 七牛云 Kodo，只保留最近一次成功的云端地址；**云端协同服务不存素材**，只保存画布快照（节点里存素材地址）与项目/成员数据；本地项目素材只在本机 | ✅ |
| 桌面端打包（Tauri + 嵌入式库） | `tools/desktop-build.sh`（macOS）/ `tools/desktop-build.ps1`（Windows）一条命令出安装包：包内带裁剪 JRE 与后端 jar，启动时拉起到随机端口、主窗口指向本机后端；数据落在系统应用支持目录的 H2 文件里，不依赖 MySQL。退出时先请求 `/api/desktop/quit` 让 Spring 正常关停（H2 落盘），等不到才硬杀 —— Windows 上没有 SIGTERM，硬杀会跳过关闭钩子。首次启动建库约 1–2 秒 | ✅ |
| 桌面端局域网共享开关 | 设置 →「共享」里一个开关：开启时在运行中的 Tomcat 上**动态挂一个监听 `0.0.0.0` 的 connector**，关闭即刻释放端口（不是靠应用层 403 假装关掉）。面板直接列出本机局域网地址可复制。默认管理员密码没改时开关被锁住（默认密码随包公开，开了共享等于把数据交出去），面板里可原地改密；改密会作废其它设备的长期会话 | ✅ |
| 公网中继（不在同一网络也能协作） | 主机主动连出到自托管中继（`relay/`，Node 单文件），中继按房间开一个公网端口，把访客的字节流原样经隧道送回本机 —— HTTP、`/ws` 协同、200MB 素材上传都是同一条管道，后端一行都没为公网改动。断线指数退避重连（2s→20s），中继分配端口变化会自动更新展示地址；面板里可填中继地址 / 房间号 / 令牌 / 端口 | ✅ |
| 主机模式（单进程 + 局域网协作） | `npm run build` 之后启动后端，`http://本机IP:8081` 就是完整前端：页面、REST、`/ws` 协同、`/files` 素材同一个端口、同源，不用再起 Vite、不用配跨域或反代。history 深链（`/canvas/12`、`/login`）刷新由 `index.html` 兜底，`/api/**`、`/ws/**` 仍走各自的鉴权；`UI_DIR` 可指定产物目录，留空自动找 `../frontend/dist`。这是「数据在本机、同事从局域网加入」的形态，也是桌面端主机模式的前置 | ✅ |
| 画布外观（主题/背景/吸附/连线/滚轮） | 深 / 浅主题、点阵 / 网格 / 空白底、吸附网格、连线显隐、滚轮缩放（只在框选工具下生效；抓手工具滚轮改为平移画布；关掉后所有工具滚轮都平移，⌘+滚轮仍可缩放），本地持久化 | ✅ |
| 右键菜单 + 快捷键 | 空白处右键＝创作节点分组（图片/视频/文本/音频/导演台/分镜脚本）+ 导入资源（上传/从生成历史选择/素材库）；节点上右键＝生成/复制/下载/删除。快捷键 ⌘Z / ⇧⌘Z / ⌘D / ⌘F / ⌘0 / V / H / Delete | ✅ |
| 生成历史浮层 | 按画布过滤、按类型筛选、缩略图预览、一键插入画布 | ✅ |
| 拖拽素材导入 | 文件拖进画布即建节点，选中节点可直接上传替换 | ✅ |
| 节点搜索 | ⌘F 搜索节点标题并聚焦 | ✅ |
| 文本生成（LLM） | OpenAI 兼容 `/chat/completions` | ✅ |
| 图片生成 | OpenAI 兼容 `/images/generations`（URL 与 b64 均支持） | ✅ |
| 视频生成 | OpenAI 视频（Sora 兼容）/ 火山方舟 Seedance / 可灵，异步任务 + 轮询 | ✅ |
| 音频生成 | OpenAI 兼容 `/audio/speech`，音色与格式可选 | ✅ |
| 模型渠道自配（Base URL + Key） | 渠道 CRUD + 目录同步（「目录接口格式」二选一：OpenAI 兼容 `GET /v1/models`；Gemini 原生 `GET /v1beta/models` + `x-goog-api-key`，`models/` 前缀自动剥掉、按 `supportedGenerationMethods` 归能力）+ AES-GCM 加密存库；OpenAI 兼容目录按模型 ID 推断 TEXT/IMAGE/VIDEO/AUDIO，`seedance`、`MiniMax-H3`、`auto-hd`、`viduq3`、`Super Vega` 等归为视频 | ✅ |
| 连接服务 → 选择模型 | 两步向导：第一步左侧「合作伙伴 / 通用与直连 / 更多服务商」选服务商，右侧填连接名称、API Key、服务地址，选中项自动带入名称（默认与服务商同名、可手动改），服务地址、协议与接口格式一起切换到该服务商的关联值（合作伙伴地址取自内置渠道插件的服务商默认地址），高级设置自动展开且协议/接口格式并排显示，仍可手动改、可设启用与默认；底部「手动添加模型」直接进第二步、「读取模型」拉目录。第二步只读预览 `/models`（不落库），搜索 / 按能力筛选 / 勾选 / 逐模型改能力与接口格式 / 测试状态 / 手动输入模型 ID；接口格式只列本渠道能用的协议（聚创只列聚创自己的接口，BeefTV / DMC 这类内置接口只列 OpenAI 兼容系，不再混进 AWS Bedrock / Ollama 等别家端点），改能力后协议若与新能力不匹配会自动退回「跟随渠道默认」；编辑已有渠道时先列出已挂模型、再静默重读全量目录（复用库里密钥，失败只在标题栏提示），目录里没勾选的模型也一并列出，直接补勾即可；行尾齿轮打开「配置使用」，可看完整请求地址、按图片/视频/音频设参考素材传输并发起连接测试；最后「保存并使用」一次建渠道 + 登记模型 + 落能力档案 | ✅ |
| 个人资产库 | 上传/生成入库、按类型筛选、插入画布 | ✅ |
| 异步任务与进度 | 线程池执行 + 前端轮询 + 失败原因回传 | ✅ |
| Skills 技能市场 | 市场 / 我的技能 / 安装 / 版本回退 / 复制为私有 / 编辑生成新版本 | ✅ |
| 技能套用到生成 | 画布节点可挂技能，指令排在提示词之前一起发给模型 | ✅ |
| 接口格式（插件目录驱动） | 模型向导「高级设置」从插件目录拉取 76 个接口格式，可选内置接口或已装接口插件；「配置使用」可按单个模型覆盖，选中后生成请求按清单执行 | ✅ |
| 聚创引擎合作伙伴插件 | 左侧「合作伙伴」新增「聚创引擎 (TokenGo)」：内置 7 种接口类型与 155 个模型目录（图片 31 / 视频 42），按官方 API 文档整理；「读取模型」免密钥列出全部模型及各模型接口类型（含点名的 5 个 GT/GM 图片模型、字节跳动 Seedance 全系、MiniMax H3、MU Video），模型级「配置使用」自动落到推荐接口 | ✅ |
| 插件中心（接口插件） | 内置接口 / 接口插件 / 应用插件三组，搜索与状态·来源筛选、启停、安装（上传包或粘贴清单）、设置、详情文档、导出清单、卸载；**内置插件可用同 id 的包覆盖**（清单作为本地覆盖层落库，插件仍归「内置接口」组），应用发布的官方版本更高时自动回收覆盖层（版本策略 A），也可在卡片上点「还原官方」手动回退；官方版本更高时同步名称/版本/作者/描述 | ✅ |
| 接口格式目录与离线试跑 | 按能力/关键词筛选接口，查看请求路径，按清单拼出 method / URL / headers / body 而不真的调用服务商 | ✅ |
| 服务商预设 | 随接口清单发布的 19 个服务商（DeepSeek、Kimi、OpenRouter、本机 NewAPI 等），新建渠道一键带入名称、地址与接口格式 | ✅ |
| 声明式协议执行 | 表达式引擎求值 create / poll / result / response，支持同步、异步轮询、二进制结果与状态归一；文本/图片/视频/音频四类任务均可由插件驱动 | ✅ |
| 参考素材传输 | 图片 / 视频 / 音频分别选「自动按协议 / 直接传素材（文件·Base64）/ 上传到我的对象存储 / 手填 HTTPS 链接」 | ✅ |
| 关联资产地址归一与请求参数对齐文档 | 生成前把画布里的 `/files/...` 相对地址换成上游能读的地址：插件声明了 `mediaUpload`（聚创 `/v1/files`）就先上传拿公网 URL，渠道没开上传权限或没有上传接口时转 data URL，同一文件一条请求只处理一次；参数按模型官方 `param_schema` 归一——`aspect_ratio` 用 `16:9` 这类比例、像素尺寸走 `size`、清晰度进 `resolution` / `quality`、`mode` 按参考图数量自动切（文生图 / 图生图 / 多图融合、文生视频 / 首帧 / 首尾帧），不再把对象数组或像素串塞给枚举字段 | ✅ |
| 存储设置（含云存储） | 本地素材占用与目录，云存储可配 S3 / 阿里云 OSS / 腾讯云 COS / **七牛云 Kodo**：服务商切换自动带入默认 Endpoint 与 Region（七牛为存储区域 z0/z1/z2/na0/as0，上传域名可选）、Bucket、AK/SK、公开访问域名、路径前缀，带「检查配置」与开关。当前版本只保存配置，素材仍写本地目录 | ✅ |
| 设置：渠道 + 请求地址探测 | `/settings` 页签，一键探测 `/models` 并计时，区分 401/404/网络不通 | ✅ |
| 设置：默认模型网格 | 按 TEXT/IMAGE/VIDEO/AUDIO 指定默认模型，任务自动优先使用；下拉按**模型渠道分组**显示渠道名与模型，占位直接标可选数量，无模型时给出去渠道页的入口；同页可自由增删各能力的**通用提示词**，画布节点按自己的能力读取 | ✅ |
| 设置：存储与诊断 | 数据库版本、存储路径/占用、任务计数、渠道与技能状态 | ✅ |
| 媒体加工（裁切/局部重绘/放大/拆分） | 未实现 | ⏳ |
| 批量生成 / 版本历史 | 未实现 | ⏳ |
| 3D 导演台 / 分镜辅助 | 未实现 | ⏳ |
| 工作流模板（编排复用） | 未实现 | ⏳ |
| JS 插件宿主（module 型生成服务 / 画布挂点） | 未实现；当前只执行声明式清单接口，不运行第三方代码 | ⏳ |
| Agent 与 MCP 外部接入 | 未实现 | ⏳ |

> 时间线剪辑与 ffmpeg 导出**不在本项目范围内**，不做实现。

---

## 界面

画布是主界面：中间无限画布，底部一条浮动 Dock，顶栏只有「返回 / 项目 › 画布 / 保存状态 / 素材 / 历史」，右侧检查器和各种浮层按需出现。

| 画布（深色） | 画布（浅色 + 提示词条） |
|---|---|
| ![画布](docs/screenshots/canvas.png) | ![浅色画布](docs/screenshots/canvas-light.png) |

| 节点提示词条（配置全平铺） | 贴边的曲线连线 |
|---|---|
| ![提示词条](docs/screenshots/canvas-prompt-inline.png) | ![曲线连线](docs/screenshots/canvas-edges-curve.png) |

| 图片节点空态（“尝试”入口） | 图片节点有画面（标题外置 + 素材铺满） |
|---|---|
| ![图片节点空态](docs/screenshots/canvas-image-empty.png) | ![图片节点有画面](docs/screenshots/canvas-image-filled.png) |

| 添加节点 | 画布外观 |
|---|---|
| ![添加节点](docs/screenshots/canvas-add.png) | ![画布外观](docs/screenshots/canvas-appearance.png) |

| 拖线到空白：引用该节点生成 | 右键菜单 |
|---|---|
| ![连线建节点菜单](docs/screenshots/canvas-connect-menu.png) | ![右键菜单](docs/screenshots/canvas-context.png) |

| 生成历史 | 设置 · 参考素材传输 |
|---|---|
| ![生成历史](docs/screenshots/canvas-history.png) | ![参考素材传输](docs/screenshots/settings-reference.png) |

| 设置 · 存储与云存储 | 模型配置向导 · 选择模型 |
|---|---|
| ![存储设置](docs/screenshots/settings-storage.png) | ![模型向导](docs/screenshots/models-wizard.png) |

| 七牛云 Kodo 配置 | |
|---|---|
| ![七牛云存储](docs/screenshots/settings-storage-qiniu.png) | |

| 模型能力配置 | 提示词条配置全展开 |
|---|---|
| ![模型能力](docs/screenshots/models-capability.png) | ![提示词条](docs/screenshots/canvas-prompt-inline.png) |

| 插件中心 | 接口格式目录 |
|---|---|
| ![插件中心](docs/screenshots/plugins-center.png) | ![接口格式目录](docs/screenshots/plugins-catalog.png) |

| 插件详情与使用说明 | 安装插件 |
|---|---|
| ![插件详情](docs/screenshots/plugins-detail.png) | ![安装插件](docs/screenshots/plugins-install.png) |

| 连接服务（左侧服务商 + 右侧表单） | 选中服务商自动带入名称/地址/协议/接口格式 |
|---|---|
| ![连接服务](docs/screenshots/models-connect-service.png) | ![选中 OpenAI](docs/screenshots/models-connect-openai.png) |

| 选中合作伙伴：连接名称同名、可改 | 说明 |
|---|---|
| ![选中 LL2 (DMC)](docs/screenshots/models-connect-partner.png) | 选中服务商后「连接名称」默认与服务商同名，输入框仍可自由修改；手动改过之后切换服务商不再覆盖，清空名称后会重新带入。 |

| 服务地址 + 关联协议自动切换 | 说明 |
|---|---|
| ![选中无限星河 AI](docs/screenshots/models-connect-switch.png) | 服务地址是实际值（不再是占位符），随左侧服务商一起变；高级设置自动展开，协议与接口格式并排显示并切到该服务商关联值。接口格式下拉里关联项置顶并标「当前服务商推荐」。 |

| 读取模型后进入第二步 | 接口格式下拉展开 |
|---|---|
| ![读取模型](docs/screenshots/models-connect-read.png) | ![接口格式下拉](docs/screenshots/models-plugin-dropdown.png) |

| 聚创合作伙伴（连接服务） | 读取插件模型目录 |
|---|---|
| ![选中聚创](docs/screenshots/models-tokengo-connect.png) | ![聚创模型目录](docs/screenshots/models-tokengo-catalog.png) |

| 字节跳动视频模型与接口类型 | 模型级接口类型自动匹配 |
|---|---|
| ![Seedance 全系](docs/screenshots/models-tokengo-seedance.png) | ![配置使用](docs/screenshots/models-tokengo-profile.png) |

| 聚创插件详情文档 | |
|---|---|
| ![聚创插件详情](docs/screenshots/plugins-tokengo-detail.png) | |

| DMC 视频模型能力标注 | |
|---|---|
| ![DMC 视频模型](docs/screenshots/settings-dmc-video-capability.png) | |

| 默认模型按渠道分组 | 设置页配置通用提示词 |
|---|---|
| ![默认模型](docs/screenshots/settings-defaults-groups.png) | ![通用提示词设置](docs/screenshots/settings-common-prompts.png) |

| 画布读取设置里的通用提示词 | |
|---|---|
| ![节点通用提示词](docs/screenshots/canvas-common-prompts-from-settings.png) | |

| 提示词条：始终在节点下方展开 | 右侧参数面板已移除 |
|---|---|
| ![节点下方提示词条](docs/screenshots/canvas-prompt-below-node.png) | ![无右侧面板](docs/screenshots/canvas-no-inspector.png) |

| 提示词条加宽（编辑框 794px） | |
|---|---|
| ![加宽提示词条](docs/screenshots/canvas-prompt-wide.png) | |

| 通用提示词下拉 | 点击后插入到正文上方，切换时替换旧文案 |
|---|---|
| ![通用提示词菜单](docs/screenshots/canvas-common-prompt-menu.png) | ![通用提示词切换](docs/screenshots/canvas-common-prompt-switch.png) |

| 生成按钮右对齐、无字数统计 | 参考素材条仅在有参考时出现，空态不再占位 |
|---|---|
| ![底部配置行](docs/screenshots/canvas-prompt-footer.png) | |

| 尺寸/清晰度按模型从官方目录获取 | 模型下拉直接显示实际默认模型名 |
|---|---|
| 视频/图片节点的画幅、清晰度、时长不再写死：按当前模型调官方公开目录（聚创 `/v1/logical-models` 的 `param_schema`）取枚举，例：Seedance 2.5 给 6 种画幅（16:9/9:16/21:9/3:4/1:1/4:3）、3 档清晰度（480P/720P/1080P）、4~30s 时长；官方无数据的渠道（如 DMC）回退内置档位。目录缓存 30 分钟 | 下拉第一项从「默认模型」占位改为「默认模型 · 实际模型名」，例如「默认模型 · doubao-seedance-2-0-fast」，不用点开就知道会用哪个模型 |

| 提示词条：无负面词/技能，价格按模型配置估算 | |
|---|---|
| ![价格估算](docs/screenshots/canvas-prompt-price-model.png) | |

其他页面截图在 `docs/screenshots/`：`login.png`、`home.png`、`projects.png`、`jobs.png`、`skills.png`、`settings-channels.png`、`settings-defaults.png`、`settings-diagnostics.png`、`admin.png`、`models-plugin-formats.png`。

---

## 技术栈

- **前端**：Vue 3.5 · TypeScript · Vite 5 · Pinia · Vue Router · Vue Flow · Element Plus
- **后端**：Java 21 · Spring Boot 3.3 · Spring Security（JWT + RBAC）· MyBatis-Plus · Flyway · RestClient
- **数据库**：MySQL 8（utf8mb4）

## 目录结构

```
soarTV/
├── backend/                     Spring Boot 服务
│   ├── src/main/java/com/soartv/
│   │   ├── auth/                注册/登录/刷新/登出（JWT + httpOnly refresh cookie）
│   │   ├── project/             项目、画板、节点、连线
│   │   ├── model/               模型渠道与模型条目（Key 加密）
│   │   ├── plugin/              插件注册表、65 份内置接口清单、协议目录、表达式引擎与执行器
│   │   ├── job/                 生成任务与异步执行
│   │   ├── asset/               素材存储与上传
│   │   ├── skill/               技能市场与已安装技能（含版本）
│   │   ├── admin/               管理后台与诊断接口
│   │   ├── collab/              画布协同（票据、WebSocket 房间、op 扇出与补发）
│   │   ├── desktop/             桌面端专属：局域网共享开关、公网中继隧道、优雅退出
│   │   ├── common/              统一响应、错误码、异常、请求 ID、加密
│   │   └── config/              安全、CORS、MyBatis、OpenAPI、存储
│   └── src/main/resources/
│       ├── db/migration/        Flyway 迁移脚本（V1 建表 … V9 项目成员与画布版本）
│       └── plugins/builtin/     65 份内置接口 manifest.json + builtin-index.json（含聚创的 interfaces.json / models.json）
├── frontend/                    Vue 3 应用
│   └── src/
│       ├── pages/               登录、首页、项目库、画布、资产、技能、插件中心、设置、任务、后台
│       ├── components/canvas/   节点卡片、Dock、添加菜单、检查器、外观面板、生成历史、右键菜单、快捷键
│       ├── composables/         useGraphHistory（画布快照撤销重做）
│       ├── api/                 类型化接口封装（401 自动刷新重试）
│       └── stores/              认证状态
├── relay/                       自托管协作中继（Node，单文件；见 relay/README.md）
├── tools/                       构建与本地工具（host.sh、desktop-build.sh/.ps1、mock-provider）
└── README.md
```

---

## 快速启动

### 0. 前置

- JDK 21、Maven 3.9+、Node 20+、MySQL 8 已运行

### 1. 建库

```bash
mysql -uroot -p -e "CREATE DATABASE IF NOT EXISTS soartv CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;"
```

### 2. 后端（默认 8081）

```bash
cd backend
cp .env.example .env      # 首次：填入 DB_PASSWORD / JWT_SECRET
mvn spring-boot:run
```

启动时 Flyway 自动建表，并创建初始管理员。健康检查：

```bash
curl http://127.0.0.1:8081/health   # {"status":"UP","service":"soartv"}
curl http://127.0.0.1:8081/ready    # {"status":"UP","database":"UP"}
```

> 端口由 `.env` 的 `SERVER_PORT` 控制。默认 8081，避免与本机已在跑的 8080 服务冲突。

### 3. 前端（5173）

```bash
cd frontend
npm install
npm run dev     # http://localhost:5173
```

Vite 已把 `/api`、`/files` 代理到 `http://127.0.0.1:8081`，`/ws` 以 `ws: true` 代理到同一后端（画布协同通道）。

### 3.5 主机模式（不起 Vite，局域网直接协作）

```bash
cd frontend && npm run build        # 生产产物到 frontend/dist
cd .. && ./tools/host.sh            # 后端同端口托管页面 + /api + /ws + /files
```

打开 `http://<本机IP>:8081`，同事在同一局域网用这个地址就能登录、进同一张画布实时协作（需要你先把他们加进项目成员）。脚本会自己找 JDK 21、缺产物则构建、缺 jar 则打包；改完前端记得重新 `npm run build`。产物目录也可用 `UI_DIR` 指定。

### 3.6 桌面端（Tauri，数据在本机）

需要 JDK 21、Node 20+、Rust 工具链（rustup，≥1.77）。一条命令出安装包：

```bash
./tools/desktop-build.sh          # macOS：后端 jar → 裁剪 JRE → 前端产物 → .app / .dmg
```

```powershell
.\tools\desktop-build.ps1        # Windows：同样的流程 → .exe（NSIS 安装包）
```

Windows 侧还需要 Visual Studio Build Tools（Rust 的链接器）与 WebView2（Win11 自带）。两边的脚本只差 jlink 产物与安装包格式：**必须在目标平台本地构建**（jlink 裁的是本机 JDK，交叉编译不出另一套运行时）。仓库带了 `.github/workflows/desktop.yml`，打 tag 时两个平台各出一份产物。

| 项 | 值 |
| --- | --- |
| 应用 | `frontend/src-tauri/target/release/bundle/macos/SoarTV.app`（约 108MB） |
| 安装包 | `.../bundle/dmg/SoarTV_1.0.0_aarch64.dmg`（约 81MB） |
| 包内 | Tauri 外壳（6.8MB）+ 裁剪 JRE（55MB）+ 后端 jar（44MB）+ 前端产物（2.1MB） |
| 数据 | `~/Library/Application Support/com.soartv.desktop/`：`db/soartv.mv.db` + `uploads/` |
| 数据库 | 嵌入式 H2（`MODE=MySQL`，脚本 `db/migration-h2/`），不需要装 MySQL |

启动过程：先出「正在启动本地服务」页 → 挑一个空闲端口拉起包内的 `java -jar soartv-backend.jar --spring.profiles.active=local` → 端口通了开主窗口指向 `http://127.0.0.1:<port>` → 关窗口时先 SIGTERM 让 Spring 与 H2 正常收尾。

注意：

- 主服务默认只在 `127.0.0.1` 上监听；要让同事进来，用设置里的「共享」开关（见 3.7），不要把 `SERVER_ADDRESS` 改成 `0.0.0.0` —— 那样是从开机起就对外，而开关只是临时开一个端口。
- 应用没有签名与公证，首次打开要右键 →「打开」（Windows 是 SmartScreen 提示「仍要运行」）；只在本机自用/内测分发够用。
- 打包时若报 `Permission denied (os error 13)`：jlink 的 `legal/` 是只读文件，脚本已经 `chmod` 过；换机器打包同样由脚本处理。
- 单实例没做：连开两个会各起一个后端，H2 的文件锁会挡住第二个（表现为启动页报错）。

### 3.7 局域网共享与公网中继

桌面端「设置 → 共享」有两块，都只在桌面形态（`app.desktop.enabled=true`）出现：

**局域网共享**：开关一开，后端在运行中的内嵌 Tomcat 上挂一个监听 `0.0.0.0` 的 connector，端口从空闲端口里挑，面板把 `http://192.168.x.x:<port>` 列出来。关掉即 `stop + removeConnector`，端口立刻从网卡上消失。同事用这个地址登录后，把他们的账号加进项目成员就能一起编辑。

**公网中继**：给不在同一网络的人用。仓库里的 `relay/` 是可自托管的中继（Node，单文件，唯一依赖 `ws`）：

```bash
cd relay && npm install
RELAY_TOKEN=你的长随机串 TLS_CERT=/path/fullchain.pem TLS_KEY=/path/privkey.pem node server.mjs
```

然后在面板里填中继地址（`wss://tv.example.com/agent`）、房间号、同一个令牌即可。数据流是「访客 → 中继某端口 → 隧道 → 你本机的后端」，中继只认识房间与连接编号，不存任何业务数据。部署、systemd 单元、防火墙与证书续期见 [`relay/README.md`](relay/README.md)。

### 4. 登录

| 账号 | 密码 |
|---|---|
| `admin` | `Admin@123456` |

首次启动自动创建，可在 `.env` 的 `ADMIN_USERNAME` / `ADMIN_PASSWORD` 中修改（仅对新建库生效）。

---

## 使用流程

1. **配置模型**：`模型配置` → 添加渠道（Base URL 例如 `https://api.openai.com/v1`）→ 填 API Key → 「同步模型」或手动添加模型条目。
2. **建项目**：`项目库` → 新建项目，自动创建第一张画板。
3. **搭画布**：底部 Dock 点「添加节点」，或者双击空白处 / 空白处右键 / ⌘F 搜索 / 直接把素材文件拖进来；节点里就能改标题、写提示词、填分镜表格；从节点左右两侧的「＋」端口拖出，松手落在另一个节点的任意位置就能连上；拖到空白处松手会弹出「引用该节点生成」，选一个类型就在落点长出新节点并连好。`V` 选取（空白处拖框多选，Shift/⌘ 点选加减，选中多个可一起拖 / 复制 / `Delete` 删除；滚轮缩放）、`H` 抓手（滚轮平移，不缩放）、`⌘Z` 撤销；按住 `⌘` 滚轮在任意工具下都能缩放。
4. **生成**：点一下节点，它正下方会浮出提示词条——写提示词（大字可用「字号」调）、选模型、按发送或 `⌘↵`。条上的「点选连线」开着时，点另一个节点就把它连过来；「放大编辑」把输入区撑大。分镜脚本节点填好表格后，每行右侧点「派生分镜图 / 视频」会直接长出下游节点并连好线，提示词自动带上该行画面描述。
5. **改参数**：直接在节点下方的提示词条里改模型、画幅、清晰度、数量、时长 / 音色 / 格式；右侧参数面板已移除，双击节点也不会再弹出；双击图片节点只吞掉事件，不下载文件、不放大画布，下载请用悬浮工具条或右键菜单。
6. **管素材 / 找历史**：Dock 的「素材」统一管理上传与生成结果；「生成历史」按当前画布过滤，缩略图可一键插回画布。
7. **调外观**：Dock 的「画布外观」切深/浅主题、点阵/网格/空白底，开关吸附网格、连线与滚轮缩放（该开关只在框选工具下控制滚轮缩放），选择存在本机。

画布改动 900ms 防抖自动保存，顶栏显示「保存中 / 已保存 / 有未保存改动」。

---

## 技能（Skills）怎么用

1. 「技能」页进入市场，安装一个技能（官方技能自带完整方法说明与版本历史）。
2. 回到画布，选中任意节点，在右侧「套用技能」里选它。
3. 点生成时，技能正文会以「【技能指令】…【本次任务】…」的形式排在提示词之前一起发给模型，任务记录里能看到完整 prompt。

| 官方技能 | 用途 |
|---|---|
| 双镜头文字分镜 | 把场景拆成两镜，写清画面、声音、剪辑依据与待确认项（两个版本，可回退对比） |
| 短剧三幕结构 | 钩子—升级—反转，标每幕时长、冲突与结尾钩子 |
| 镜头提示词规范 | 六段式提示词：主体/动作/镜头/光线/风格/负面项 |
| 采访提纲 | 三个开放问题 + 条件追问 + 补拍与授权清单 |
| 素材清单整理 | 用途/授权/时长/声音缺口四栏表 |

- 官方技能只读：想改就点「复制为我的版本」，编辑保存会自动生成新版本（如 1.0.0 → 1.0.1），历史版本可回退。
- 停用技能后不再出现在画布的可选列表里，但已安装记录与版本都保留。
- **导入本地技能**：「技能」页右上角「导入技能」，选一份 `.md` 正文（≤60KB），直接建成你的私有技能并自动安装；同名默认覆盖为新版本（可关）。
- **内置官方技能包**：「分镜执行 · SoarTV」与「场景与资产 · SoarTV」随应用发布（正文在后端 `resources/skills/*.md`），启动时自动同步成官方最新版。官方技能**不可删除、不可直接修改**（我的技能里只能停用）；要改造就「复制为我的版本」，改的是副本。应用升级后市场会显示「可更新」，由你自己点升级。

## 剧本 → 分镜 → 白膜 → 批量视频

画布上的「分镜脚本」节点支持一条工作流（完整设计见 [`docs/storyboard-pipeline-plan.md`](docs/storyboard-pipeline-plan.md)）：

1. 「技能」页安装内置官方技能「分镜执行 · SoarTV」与「场景与资产 · SoarTV」（正文随应用发布，源文件在 [`resources/skills/`](backend/src/main/resources/skills/)）；
2. 分镜节点上游连三样：**场景图**（IMAGE）、**角色图**（IMAGE）、**场景要素**（TEXT 节点，把「场景与资产」技能产出的 `features` 与 `space` 贴进去，标题写成「场景要素 · 维修间」）。选「分镜执行」技能生成——场景图是视觉依据，要素是文字依据（锚点 id 与坐标），两份一起提交；模型只回一个 JSON（v3：顶层 `stage3d` 整场走位 + `storyboards[]` 分镜组 + `whiteModels[]` 白膜计划）。画布上一个**总分镜文本节点**（这一集总汇）往下长出**各分镜视频卡**、**白膜计划文本**（`whiteModels` 为空就不建）与**整场 3D 导演台**；
3. 分镜卡片上点「工作流」：按各组的 `stateId + cameraId` 自动出**站位参考图**（连到导演台，并按用途连到对应的分镜视频卡），再按 `whiteModels[]` 只录需要预演的段，首帧按组写进视频卡的 `whiteModel`；简单对白不录白膜，直接用站位图；
4. 「批量派生」按镜头各建一个视频节点（参考顺序：本组站位图 → 白膜首帧 → 角色/场景图，自动放进场次背板）；
5. 检查提示词与参数后点「批量生成」：只提交这一场的下游视频节点，**并发 2，建完从不自动提交**。

> 参考素材只用原始地址（节点/资产 URL），转码与缩略图地址不会进生成请求。

## 接口插件怎么用

插件分三层：

| 层 | 是什么 | 在哪儿 |
|---|---|---|
| 内置接口 | 随应用发布的 65 份声明式清单（OpenAI / Gemini / Anthropic / 火山方舟 / 可灵 / 聚创引擎 / 各类生图与视频服务），描述「怎么发请求」 | 插件中心「内置接口」组；在模型服务的「接口格式」里选 |
| 接口插件 | 你自己上传或粘贴的接口包，安装后同样出现在接口格式里 | 插件中心「接口插件」组，可启停、设置、导出、卸载 |
| 模型渠道 | 你填的连接实例（Base URL、API Key、模型 ID） | 设置 · 模型渠道 |

**要自己写一个接口插件**：见 [docs/plugin-authoring.md](docs/plugin-authoring.md) —— 包结构、manifest 全部字段、`request.*` 标准参数名、表达式操作符、请求/轮询/响应映射、参考素材取法、常见坑与上线自检清单。

**选一个接口让它真正生效**：设置 → 模型渠道 → 添加渠道 → 高级设置 → 「接口格式」选一条（例如 `chat-completion`、`openai-image`、`newapi`、`openai-audio`），保存。模型层面还能在第二步「配置使用」里为该模型单独覆盖。生成时后端按清单拼请求，认不出的接口直接报「接口类型未安装或已停用」，不会偷偷回退到别的格式。

没选接口格式时仍走原来的内置 Provider，老渠道不受影响。渠道级配置写在 `app_setting(channel-plugins)`，模型级优先读 `app_setting(model-profiles)`。

### 聚创引擎 (TokenGo) 合作伙伴插件

依据 [官方 API 文档](https://nexhub.token6688.com/zh-CN/api-docs) 与 [模型与价格](https://nexhub.token6688.com/zh-CN/api-docs/models/) 整理。网关就是文档站域名 `https://nexhub.token6688.com`（向导里填 `https://nexhub.token6688.com/v1`），官方文档「3 步接入」里的 `https://api.tokengo.love/v1` 是等价别名，指向同一服务；鉴权 `Authorization: Bearer sk-xxx`。资源在 `backend/src/main/resources/plugins/builtin/tokengo-engine/`：

| 文件 | 内容 |
|---|---|
| `manifest.json` | 7 个声明式 provider（`create / poll / response` 表达式）+ 使用说明文档：接口类型表、图片模型表、字节跳动视频表、其它视频表 |
| `interfaces.json` | 文档里的 7 种接口类型：`chat` / `responses` / `messages` / `media` / `video_flat` / `image_sync` / `image_async`，含方法、路径、适用范围、请求示例与轮询地址 |
| `models.json` | 公开目录 `GET /v1/logical-models` 快照：155 个模型（图片 31 / 视频 42 / 文本 73 / 音频 9），每条带能力、厂商、推荐接口类型、备选接口与参数名 |

接口类型与模型的对应：图片 → `tokengo-image-async`（官方推荐的真异步；`image_sync` 是同步路径，出图需挂 40~50 秒，经网关容易被断连）；所有视频模型 → `tokengo-video-flat`（字节跳动 Seedance 2.5 / 2.0 全系、MiniMax H3、MU Video 等）；文本 → `tokengo-chat`；`tokengo-media-generate` 是图片/视频/音频通用的信封写法，与扁平入口能力等价但请求体形状不同。

**用法**：设置 → 模型渠道 → 添加渠道 → 左栏「合作伙伴」选 **聚创引擎** → 填 API Key → 点「读取模型」。地址、协议、接口格式自动带入；第二步免密钥列出 155 个模型，每行显示该模型的接口类型与厂商，文档点名的模型带 ★。保存后模型级配置自动采用各自接口类型。

**刷新目录**：`node tools/sync-tokengo-catalog.mjs` 会重新拉取公开的 guide 与 logical-models 并重建三份资源与内置索引（`--models` / `--guide` 可指定本地快照离线复现），随后重新打包后端即可。

**自己做一份接口插件**：插件包根目录放 `manifest.json`，字段遵循内置接口清单 schema：

```json
{
  "apiVersion": "beeftv.plugin/v2",
  "id": "my-image-service",
  "name": "我的生图服务",
  "version": "1.0.0",
  "configuration": { "fields": [{ "name": "apiKey", "type": "secret", "label": "API Key" }] },
  "contributes": { "providers": [{
    "id": "my-image-v1", "label": "我的生图服务", "capabilities": ["image"],
    "baseUrl": "https://api.example.com/v1",
    "auth": { "type": "bearer", "field": "apiKey" },
    "create": { "method": "POST", "path": "/images/generations", "contentType": "application/json",
      "body": { "model": { "$ref": "request.model" }, "prompt": { "$ref": "request.prompt" } } },
    "response": { "status": "succeeded",
      "images": { "$map": { "from": { "$ref": "response.data" }, "as": "item",
        "in": { "url": { "$omitEmpty": { "$ref": "item.url" } } } } } }
  }] }
}
```

支持 `.beeftv-plugin` / `.zip` / `.json` 上传，也可在「粘贴清单」里直接写。安装前会要求勾选风险确认；密钥仍存在你自己的模型渠道里，清单本身不含密钥、不含可执行代码。详情弹窗里的「离线试跑」会按清单拼出实际要发出的 method / URL / headers / body，方便核对字段位置。

表达式引擎实现了接口清单用到的全部 40 个运算符（`$ref`、`$coalesce`、`$if`、`$switch`、`$map`、`$filter`、`$merge`、`$omitEmpty`、比较/转换等），支持 `variables`、`validations`、`pathTemplate`、`contentTypeTemplate`、`legacyAliases` 旧 ID、URL 版本前缀去重、同步响应、`create → poll → result` 异步生命周期与二进制结果。目前不运行 JS `module` 型生成服务，也不注入画布挂点。

## 视频 / 音频渠道怎么配

| 协议 | Base URL 示例 | 模型示例 | 实际路径 |
|---|---|---|---|
| OpenAI 兼容 | `https://api.openai.com/v1` | `sora-2` / `tts-1` / `gpt-4o-mini` | `/videos`、`/audio/speech`、`/chat/completions` |
| 火山方舟 | `https://ark.cn-beijing.volces.com/api/v3` | `doubao-seedance-1-0-pro-250528` | `/contents/generations/tasks` |
| 可灵 Kling | `https://api-beijing.klingai.com/v1` | `kling-v2` | `/videos/text2video` |

- 加完渠道后点渠道卡片的「同步模型」，或手动添加模型并选择能力（TEXT / IMAGE / VIDEO / AUDIO）。
- 可灵若走自建网关要求 JWT，把签好的 token 填进 API Key 即可（后端统一按 `Authorization: Bearer` 发送）。
- 方舟的画幅与时长会以 `--ratio 16:9 --duration 5` 追加到提示词，这是它文档里的写法。
- 视频任务默认最多等 15 分钟（`VIDEO_TIMEOUT_SECONDS`），轮询间隔 `JOB_POLL_INTERVAL_MS`（默认 3000ms）；超时明确报错，不会一直转圈。
- 生成中可在「任务中心」取消，取消会让轮询立即跳出并释放线程，状态保持 `CANCELED` 不会被回写成失败。
- 生成结果会下载到本地 `uploads/`（不依赖第三方临时链接），同时入库为素材并回写画布节点——刷新页面仍能看到产物。

## 本地自测（不需要真实厂商 Key）

仓库自带一个模拟渠道服务，覆盖上面几套接口，并可注入「失败」与「永不完成」两种故障：

```bash
node tools/mock-provider.mjs       # 终端 A：起在 127.0.0.1:9099
node tools/verify-providers.mjs    # 终端 B：跑完整 21 项断言
```

脚本会登录、建三个模拟渠道、在画布上提交视频/音频/文本/图片任务，校验产物落盘、节点回写、失败原因透传、取消不被回写，最后清理自己创建的渠道与项目。

---

## API 一览

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/api/auth/register` | 注册（返回 access token，refresh 走 httpOnly cookie） |
| POST | `/api/auth/login` | 登录 |
| POST | `/api/auth/refresh` | 刷新（cookie 中的 refresh token，旋转失效） |
| POST | `/api/auth/logout` | 登出并吊销 refresh token |
| GET | `/api/auth/me` | 当前用户 |
| GET/POST | `/api/projects` | 项目列表 / 新建 |
| PATCH/DELETE | `/api/projects/{id}` | 更新 / 删除 |
| GET/POST | `/api/projects/{id}/canvases` | 画板列表 / 新建 |
| GET/POST | `/api/projects/{id}/members` | 成员列表 / 按用户名邀请（仅 OWNER 可改） |
| PATCH/DELETE | `/api/projects/{id}/members/{userId}` | 改角色 / 移除成员（踢线并广播） |
| GET | `/api/canvases/{id}` | 画布详情（节点 + 连线） |
| PUT | `/api/canvases/{id}/graph` | 保存整张画布 |
| GET | `/api/canvases/{id}/export` | 导出画布压缩包（`canvas.json` + `assets/`，流式返回 zip） |
| POST | `/api/canvases/{id}/collab-ticket` | 换协同票据（WebSocket 握手带不了 Bearer 头） |
| GET | `/api/public/desktop` | 运行形态探测（是否桌面端，前端据此决定显不显示「共享」页签） |
| GET/POST | `/api/desktop/share` | 局域网共享状态 / 开关（开=动态挂 0.0.0.0 connector，关=释放端口；默认密码未改时拒绝） |
| GET/POST | `/api/desktop/relay` | 公网中继状态 / 保存并开关（地址、房间、令牌、端口） |
| POST | `/api/desktop/quit` | 桌面壳退出前调用（`X-Desktop-Token` 校验），让 H2 与连接池正常收尾 |
| POST | `/api/auth/password` | 修改自己的密码（改完全端 refresh token 作废） |
| WS | `/ws/canvas/{id}?ticket=&client=&since=` | 画布协同：`welcome/join/leave/op/presence/node/saved/error/evicted`，`ping`→`pong` |
| GET/POST | `/api/model-channels` | 渠道列表 / 新建 |
| PATCH/DELETE | `/api/model-channels/{id}` | 更新 / 删除 |
| POST | `/api/model-channels/{id}/sync-models` | 拉取 `/models` 并登记 |
| GET/POST | `/api/model-channels/catalog` | 只读预览服务商模型目录 |
| GET/POST | `/api/models` | 可用模型 / 手动添加 |
| POST | `/api/models/estimate` | 按模型与配置估价（聚创走官方 `/v1/pricing-estimate`，其它按规则估算），返回 ⚡ 金额与来源 |
| GET | `/api/plugins` | 插件列表（内置接口 + 已安装插件 + 启停状态） |
| GET | `/api/plugins/catalog?capability=` | 已启用的接口格式目录（模型向导下拉数据源） |
| GET | `/api/plugins/presets` | 服务商预设 |
| GET | `/api/plugins/{id}/models?capability=` | 插件自带模型目录（ID、能力、厂商、推荐接口类型、参数名） |
| GET | `/api/plugins/{id}/interfaces` | 插件自带接口类型目录（文档 ID、provider、请求/轮询路径） |
| GET | `/api/plugins/{id}` | 详情：清单、文档、配置字段、请求地址 |
| POST | `/api/plugins/install`、`/upload` | 粘贴清单 / 上传插件包安装 |
| PUT | `/api/plugins/{id}/activation`、`/config` | 启停 / 保存插件配置 |
| DELETE | `/api/plugins/{id}` | 卸载（内置接口只能停用） |
| GET | `/api/plugins/{id}/package` | 导出清单 JSON |
| POST | `/api/plugins/try` | 离线试跑：拼出请求，不调用服务商 |
| POST | `/api/plugins/param-check` | 字段核对：按插件清单比一遍待发参数，返回归一结果、丢弃与纠正明细 |
| POST | `/api/jobs` | 提交生成任务（先按插件清单核对字段，参数不可用直接 400） |
| GET | `/api/jobs/{id}`、`/api/jobs?canvasId=` | 任务详情 / 列表（可按画布过滤，供生成历史使用） |
| POST | `/api/jobs/{id}/cancel` | 取消任务 |
| GET/POST | `/api/assets` | 素材列表 / 上传 |
| GET | `/api/admin/stats`、`/users`、`/jobs` | 管理后台（需 ADMIN） |

完整交互式文档：`http://127.0.0.1:8081/swagger-ui.html`

---

## 安全设计

- 访问令牌 30 分钟，仅存前端内存；刷新令牌为随机串，**哈希后**入库，通过 `httpOnly + SameSite=Lax` Cookie 传输，刷新即旋转。
- 模型 API Key 使用 **AES-256-GCM** 加密落库，接口只返回掩码（`sk-a...7890`），不返回明文。
- 所有画布/项目/渠道访问都做归属校验（越权返回 403）。
- CORS 显式白名单（`CORS_ORIGINS`），不使用通配符。
- 统一错误结构，生产不返回堆栈；日志带 `requestId`，可用 `X-Request-Id` 串联。
- 上传类型白名单 + 单文件大小上限（默认 200MB）；文件路径做越界校验。
- 生成失败**显式报错**（如「无法连接模型渠道，请检查 Base URL」），不用默认值掩盖失败。

## 已知限制

- 视频/音频需要你自己在「设置 · 模型渠道」里填真实渠道与 Key；仓库内只带一个本地 mock 用于自测。
- 各厂商对尺寸/时长/画幅取值支持不同，参数超出支持范围时会把渠道原始错误原样回传。
- 聚创插件里的模型目录是公开 `/v1/logical-models` 的快照（生成时记录 `generatedAt`）；服务商上新模型后需跑同步脚本并重新打包，生成请求始终用官方网关的实时目录。
- 画布保存仍是整图替换（适合百级节点），协同 op 只用于实时同步、不落库；冲突粒度为**字段级 last-write-wins**（同一字段两端同时改会丢一侧），要真正无冲突得换 Yjs 之类的 CRDT。
- 离线期间的改动不会补发给别人，靠下次整图快照收敛；重连补不齐 op 时，本地干净就重拉整图，本地有改动就先尝试保存（版本不符走冲突条由人决定）。
- 中继是「可信转发」：访客侧的 TLS 在中继上终止，理论上中继能看到明文；不要用别人的中继传敏感素材。房间表在内存里，中继重启会让所有隧道断开（主机端 2s→20s 退避自动重连，公网端口可能换一个）。单条连接积压超过 16MB 会被断开而不是暂停，大文件上传建议走局域网。
- 撤销重做是内存里的快照栈（最近 60 步），刷新页面后清空；节点位置/尺寸/连线/标题/表格都会进快照。
- 提示词字号与输入框高度存在浏览器 localStorage（`soartv.prompt.*`），换浏览器会回到默认 13px。
- 画布里的图片节点走 `/files/thumb/**?w=1024` 的缩略图（首次请求生成并缓存在素材目录的 `.thumbs/`，原图 ≤400KB 时直接返回原文件）；下载 / 打开大图 / 导出仍用原图。生成图多为 3840×2160、4~6MB，直接渲染原图会让滚动与缩放明显卡顿，因此**不要改回在节点里直接引用原图**。
- 视频任务在轮询期间占用线程（默认池 4~8），并发很高时需要调大 `generationExecutor`。
- 按需求**不做时间线剪辑与 ffmpeg 导出**；Agent / MCP 外部接入、工作流模板、JS module 型插件宿主与画布挂点未实现（插件中心只执行声明式清单接口）。
- 声明式清单的 `multipart/form-data` 在本地无参考素材文件时按 JSON 等价字段发送；签名类鉴权（AK/SK、tc3、jwt-hs256）暂以 Bearer 兜底，需要完整签名请走网关。
- 单机部署形态，未打包 Docker（本机无 Docker 环境）；主机模式（`tools/host.sh`、`.env` 那套）仍需外部 MySQL，桌面端才用嵌入式 H2。
- 桌面端：未签名/未公证（macOS 首次打开需右键，Windows 过 SmartScreen）、未做单实例锁（连开两个会各起一个后端，H2 文件锁会挡住第二个）；`db/migration-h2/` 是与 MySQL 迁移等价的合并脚本，MySQL 侧加表时要手工同步。
- Windows 产物必须在 Windows 上构建（jlink 裁的是本机 JDK，交叉编译不出另一套运行时）；仓库给了 `tools/desktop-build.ps1` 与 GitHub Actions 矩阵，本机是 macOS，没在真机上验证过 .exe 的安装与开机表现。
- 局域网共享开的是**明文 HTTP**：同网段的人能抓到你登录时的密码。只在家里/可信办公网开；要跨公网请用中继（配了证书才有 TLS）。
