# Windows 桌面端打包

一条命令出安装包：`.\tools\desktop-build.ps1`（首次会编译 Rust 依赖，约 5–15 分钟）。
产物：`frontend\src-tauri\target\release\bundle\nsis\SoarTV_1.0.0_x64-setup.exe`。

## 1. 前置工具

| 工具 | 要求 | 说明 |
| --- | --- | --- |
| JDK 21 | 必须 21（jlink 用它裁运行时） | 设 `JAVA_HOME`，或让脚本在 `C:\Program Files\Java` 等目录里找 |
| Maven 3.9+ | `mvn` 在 PATH 里 | 打后端 jar |
| Node 20+ | `node`/`npm` 在 PATH 里 | 构建前端 |
| Rust | rustup + `stable-x86_64-pc-windows-msvc` | `rustup-init.exe -y --profile minimal` |
| VS 2022 生成工具 | 勾 C++ 工作负载（含 MSVC v143 + Windows 11 SDK） | Rust 的链接器与 `rc.exe` |
| WebView2 | Win11 自带；Win10 装 Evergreen Runtime | 桌面壳的浏览器内核 |

一次性装好 VS 生成工具（管理员 PowerShell，约 2–3 GB）：

```powershell
winget install --id Microsoft.VisualStudio.2022.BuildTools --accept-package-agreements --accept-source-agreements `
  --override "--quiet --wait --norestart --add Microsoft.VisualStudio.Workload.VCTools --includeRecommended"
```

## 2. 国内网络下的两个坑

**Maven**：默认拉 central 很慢，建一个 `settings.xml` 用阿里云镜像，再 `mvn -s <settings.xml> package -DskipTests`：

```xml
<settings><mirrors><mirror>
  <id>aliyun</id><url>https://maven.aliyun.com/repository/public</url><mirrorOf>central</mirrorOf>
</mirror></mirrors></settings>
```

**crates.io**：仓库里已带 `frontend/src-tauri/.cargo/config.toml`，把源换成 rsproxy 稀疏索引，直接生效；不需要就删掉这个文件。

**NSIS 工具链**：`tauri build --bundles nsis` 会去 GitHub 下 `nsis-3.13.zip` 和 `nsis_tauri_utils.dll`，国内常超时（报 `failed to bundle project: timeout: global`）。两种办法：

- 能连上 GitHub 时直接重跑一次即可（产物缓存到 `%LOCALAPPDATA%\tauri`）；
- 连不上就手工预置，缓存目录结构：

```
%LOCALAPPDATA%\tauri\
├─ NSIS\                     # 由 nsis-3.13.zip 解压，Bin 目录改名为 NSISBin
│  ├─ NSIS.exe               # SHA1 6D45D4E8CCF18FE1FDAC9164058F356102A2ECF2
│  ├─ NSISBin\makensis.exe
│  ├─ Stubs\  Plugins\  Include\
└─ NSIS\Plugins\x86-unicode\additional\nsis_tauri_utils.dll   # SHA1 75197FEE…（v0.5.3）
```

两个包可走镜像下载：`https://ghfast.top/https://github.com/tauri-apps/binary-releases/releases/download/nsis-3.13/nsis-3.13.zip`、`https://ghfast.top/https://github.com/tauri-apps/nsis-tauri-utils/releases/download/nsis_tauri_utils-v0.5.3/nsis_tauri_utils.dll`。

## 3. 步骤与验证

```powershell
$env:JAVA_HOME='D:\path\to\jdk-21'
.\tools\desktop-build.ps1              # 后端 jar → jlink 运行时 → 前端产物 → NSIS 安装包
.\tools\desktop-build.ps1 -SkipBackend # 后端没改时跳过 mvn
```

改后端必须重打 jar 并重启；只改前端时，已在用的桌面端可以通过「设置 → 检查更新」拉 `deploy/update/webui.zip` 热更新，不必重装。

验证：安装（或直接跑 `target\release\soartv-desktop.exe`，需同目录 `app`/`runtime`/`webui`），主窗口出现说明内嵌后端已起；也可 `curl http://127.0.0.1:<端口>/health` 与 `/ready` 均返回 `UP`。

## 4. 已知坑

- Tauri 在 Windows 返回的资源路径带 `\\?\` 前缀，`java -jar` 不认，会报“找不到主类 JarLauncher”。`main.rs` 的 `locate()` 已用 `strip_verbatim()` 去掉前缀，改动时别去掉。
- `.env.example` 写 `SERVER_PORT=8080`，实际用 8081，以 `.env` 为准。
- Windows 产物只能在 Windows 上构建（jlink 裁的是本机 JDK）。
