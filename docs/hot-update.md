# 热更发布手册（Hot Update）

> 适用于 SoarTV 桌面端（macOS / Windows）。热更能更新**前端产物**，并在包里带 `soartv-backend.jar` 时一并更新**后端**（后端需重启生效）。
> 客户端（包括开发机自己）统一走应用内「检查更新 → 应用更新 → 重启」，不要手动替换已安装 App 里的 jar、不要替用户杀进程。

---

## 1. 版本号

- 递增 `2.2.x`，写进 `deploy/update/manifest.json` 的 `version`；
- 只改前端时版本号也要涨（否则客户端不会判定可更新）；
- 客户端 `check` 用字符串比较版本，只要远端版本号更大就会提示更新。

## 2. 只更新前端（最常见）

```bash
cd /Users/pc/Desktop/AI/soarTV

# 1) 构建前端 + 打 zip + 写 manifest（不带后端）
bash tools/pack-webui-update.sh 2.2.56 "本次更新说明"

# 2) 上传七牛 + 回填 manifest 里的 url
bash tools/upload-update-qiniu.sh 2.2.56

# 3) 提交清单（客户端默认从 Gitee 读 manifest）
git add deploy/update/manifest.json
git commit -m "2.2.56 更新说明"
git push gitee main
```

产物：

- `deploy/update/webui.zip`（约 670KB，纯前端）
- 七牛地址 `https://imgai.nmhmt.com/soartv/update/webui-2.2.56.zip`
- `deploy/update/manifest.json`（version / notes / url）

## 3. 同时更新后端

```bash
# 先打包后端（JDK 21）
cd backend && JAVA_HOME=/Users/pc/Library/Java/JavaVirtualMachines/ms-21.0.11/Contents/Home mvn -q -o package -DskipTests && cd ..

# 打包（--with-backend 会把 soartv-backend.jar 打进 zip，约 42MB）
bash tools/pack-webui-update.sh 2.2.56 "说明" --with-backend

bash tools/upload-update-qiniu.sh 2.2.56
git add deploy/update/manifest.json && git commit -m "2.2.56 ..." && git push gitee main
```

## 4. 客户端如何生效

1. 应用内「检查更新」→ `GET /api/desktop/update/check`，返回 `{updatable, current, latest, notes, url}`；
2. 「应用更新」→ `POST /api/desktop/update/apply`：
   - 下载 zip → 解压到 `~/Library/Application Support/com.soartv.desktop/ui-update/<版本>/`；
   - 切换 `current.txt` 指针，**前端立即生效**（刷新页面即可）；
   - 包内若有 `soartv-backend.jar`，移动到数据目录 `backend-pending.jar` 暂存；
3. **重启应用**：Tauri 外壳启动时把 `backend-pending.jar` 复制到安装目录 `soartv-backend.jar`，后端更新生效；
4. 也可以 `POST /api/desktop/restart`，进程以退出码 75 结束，外壳自动重新拉起。

生效校验：

```bash
curl -s http://127.0.0.1:<端口>/version.json        # 前端版本
ls -la /Applications/SoarTV.app/Contents/Resources/app/soartv-backend.jar   # 后端 jar 时间
```

## 5. 注意事项

| 事项 | 说明 |
|---|---|
| Gitee raw 缓存 | 刚 push 的 manifest 可能几分钟内仍是旧版本，`check` 会看到旧版；等缓存刷新再试（或用 Gitee API 核对） |
| 七牛上传 | 42MB 包含后端的包上传需要时间；脚本末尾会打印上传结果与下载校验 |
| 后端更新必重启 | 前端热更立即生效，后端 jar 必须重启后加载 |
| 不要手动换 jar | 除非用户明确要求；优先用应用内更新 |
| manifest 是唯一入口 | 客户端只认 manifest 的 `version/notes/url`，不要改客户端默认地址除非需要 |

## 6. 回滚

- **前端**：`ui-update/current.txt` 改回上一个版本目录名（保留最近若干版本目录）；重启后端即回到旧前端；
- **后端**：安装目录旁有 `soartv-backend.jar.bak`（`tools/update-installed-backend.sh` 每次替换前备份），拷回即可；改完重启应用；
- 回滚同样建议走“改 current.txt / 换 jar + 正常重启”，不要强杀进程（H2 需要正常落盘）。

## 7. 排障

| 现象 | 处理 |
|---|---|
| `apply` 报“没有可应用的更新，请先调用 check” | 先 `check`；若 `updatable=false`，确认 manifest 版本是否真的更大、Gitee 缓存是否已刷新 |
| 客户端看不到新版本 | 检查 `app.update.manifest-url`（默认 Gitee raw 的 `deploy/update/manifest.json`）是否可达、版本号是否递增 |
| 更新后前端仍是旧界面 | 页面强制刷新（⌘R）；确认 `current.txt` 指向新目录 |
| 更新后后端仍是旧行为 | 检查是否重启过应用；确认 `backend-pending.jar` 已被消费、安装目录 jar 时间已更新 |
| 七牛 403/404 | 确认 `upload-update-qiniu.sh` 打印的 key 与 `publicBaseUrl` 一致；空间是否绑定公开域名 |
