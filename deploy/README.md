# SoarTV 云端部署

两种方式二选一：**A. jar 直接部署**（传统方式，下面 1–5 步）或 **B. Docker Compose**（见文末）。Nginx / HTTPS / 测试清单两种方式通用。

一台 2C4G 的 VPS 起步够用（MySQL + 应用 + 最多十来人协同）。目标形态：

```
浏览器/桌面端 ──HTTPS/WSS──> Nginx:443 ──> 应用:8080 ──> MySQL
                                            └── /opt/soartv/data：uploads + 日志
```

## 方式 A：jar 直接部署

### 1. 服务器装 JDK 21 与 MySQL 8

```bash
# Ubuntu/Debian
sudo apt update && sudo apt install -y openjdk-21-jre-headless mysql-server
sudo systemctl enable --now mysql
```

### 2. 建库建号

**方式一（推荐）：直接导入现成 SQL**——`deploy/soartv-mysql.sql` 是 Flyway 全量迁移后的完整结构（21 张表 + 角色种子 + admin 账号 + Flyway 历史记录），导入后应用启动会校验通过、不再重复建表：

```bash
mysql -uroot -p -e "CREATE DATABASE soartv DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;"
mysql -uroot -p --default-character-set=utf8mb4 soartv < soartv-mysql.sql
```

数据库连接账号随后建（密码已固化在 jar 里，与之一致即可）：

```sql
-- mysql -uroot -p 里执行
CREATE USER 'soartv'@'localhost' IDENTIFIED BY 'DyXCzzm7mSA6Rnrz';
GRANT ALL PRIVILEGES ON soartv.* TO 'soartv'@'localhost';
FLUSH PRIVILEGES;
```

**方式二：空库交给应用自动迁移**——只建库建号，什么都不导，首次启动时 Flyway 自动建全部表：

```sql
CREATE DATABASE soartv DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
CREATE USER 'soartv'@'localhost' IDENTIFIED BY 'DyXCzzm7mSA6Rnrz';
GRANT ALL PRIVILEGES ON soartv.* TO 'soartv'@'localhost';
FLUSH PRIVILEGES;
```

> 应用账号密码已直接固化在 jar 里（`application-cloud.yml`），按上面原样执行即可，**不需要再配 `.env`**。以后要换密码：先 `ALTER USER` 改 MySQL，再改 jar 里的默认值重新打包；或者不改 jar、只在 `/opt/soartv/.env` 里写 `DB_PASSWORD=新密码` 覆盖（`.env` 优先级更高）。

### 3. 传文件

把本机打好的**云端专用 jar** 传上去（`tools/build-cloud-jar.sh` 产出，cloud profile 已固化，启动不需要任何 profile 参数），目录长这样：

```
/opt/soartv/
├── soartv-cloud-1.0.0.jar       ← backend/target/soartv-cloud-1.0.0.jar（账号密码 + cloud 身份已固化）
└── data/
    ├── uploads/                 ← 素材
    └── logs/
```

```bash
sudo useradd -r -s /usr/sbin/nologin soartv
sudo mkdir -p /opt/soartv/data/uploads /opt/soartv/data/logs
sudo cp soartv-cloud-1.0.0.jar /opt/soartv/
sudo chown -R soartv:soartv /opt/soartv
```

`.env` 不是必需的（账号密码已固化在 jar 内）。要覆盖某项配置时，在 `/opt/soartv/.env` 写对应条目即可（properties 格式，应用启动时自动读取，优先级高于 jar 内默认值）。

### 4. 装 systemd 服务

```bash
sudo cp deploy/soartv.service /etc/systemd/system/
sudo systemctl daemon-reload
sudo systemctl enable --now soartv
journalctl -u soartv -f        # 看到 "Started SoarTvApplication" 即成功
```

systemd 会把 `/opt/soartv/.env` 显式注入进程环境变量（`EnvironmentFile`），所以配置文件跟 jar 是否同目录、从哪里启动都不影响读取。

**验证 `.env` 真的被读了**（改过密码/端口后自查用）：

```bash
# 进程环境里能看到 DB_* 变量 = systemd 注入成功
sudo cat /proc/$(pgrep -f soartv-backend)/environ | tr '\0' '\n' | grep DB_

# 或反过来验证：把 .env 里 DB_PASSWORD 改成错误值并重启，应用应报「连接失败」；
# 改回正确值重启恢复。会报错才说明真的在读。
```

注意：账号密码已固化在 jar 里，**即使 .env 没读到、甚至没有 .env，应用也照样能启动**——
不能拿「启动成功」判断 .env 是否生效，要用上面的 `environ` 检查或「故意改错」法。

首次启动自动：Flyway 迁移（V1..V11，含 `canvas_snapshot`、云端绑定列）→ 种入 admin 账号。

```bash
curl http://127.0.0.1:8080/actuator/health     # {"status":"UP"}
```

### 5. 升级版本

```bash
sudo scp 新jar /opt/soartv/soartv-cloud-1.0.0.jar   # 用 tools/build-cloud-jar.sh 重新产出，覆盖即可
sudo systemctl restart soartv
```

Flyway 会自动把新迁移跑掉，无需手工改库。

## HTTPS（Nginx + certbot，两种方式通用）

```bash
sudo apt install -y nginx certbot python3-certbot-nginx
sudo cp nginx.conf /etc/nginx/sites-available/soartv.conf
sudo ln -sf /etc/nginx/sites-available/soartv.conf /etc/nginx/sites-enabled/
# 先把 nginx.conf 里 server_name 改成你的域名，再：
sudo certbot certonly --webroot -w /var/www/certbot -d tv.example.com
sudo nginx -t && sudo systemctl reload nginx
```

防火墙只放行 80/443（MySQL 3306 只绑了 127.0.0.1，应用 8080 同理）。

## 测试清单（拿到手后按顺序过一遍）

| # | 动作 | 预期 |
| --- | --- | --- |
| 1 | `curl https://tv.example.com/actuator/health` | `{"status":"UP"}` |
| 2 | 管理员 `admin` / `Admin@123456` 登录 | 成功；**立刻** `POST /api/auth/password` 改掉默认密码 |
| 3 | `POST /api/auth/register` 随便注册 | 被拒（40300 未开放注册） |
| 4 | 管理员 `POST /api/admin/users` 建一个同事账号 | 成功；对方用初始密码登录 + 改密 |
| 5 | 建项目 → 建画布 → 画布上加两个节点保存 | 正常，`version` 递增 |
| 6 | `PUT /api/cloud/canvas/{id}/snapshot` 推一版 | `{"accepted":true}`；重复推同版本返回 `duplicate` |
| 7 | `GET /api/cloud/canvas/{id}/snapshot/latest` | 返回刚推的版本 |
| 8 | 打开两个浏览器分别登录，进同一画布 | 光标互见、节点拖动实时同步（走 `wss://`） |
| 9 | 上传一张 50MB 图片，节点里引用 | 能预览；URL 是 `https://tv.example.com/files/...` |
| 10 | 重启服务（jar：`sudo systemctl restart soartv`；Docker：`docker compose down && up -d`） | 账号/项目/快照都在；协同会话断了自动重连 |

## 管理员常用操作

```bash
# 建号（注册关闭时的唯一入口）
curl -X POST https://tv.example.com/api/admin/users \
  -H "Authorization: Bearer <管理员token>" -H 'Content-Type: application/json' \
  -d '{"username":"zhangsan","nickname":"小张","password":"临时密码123"}'

# 重置密码（同事忘记密码）
curl -X POST https://tv.example.com/api/admin/users/5/password \
  -H "Authorization: Bearer <管理员token>" -H 'Content-Type: application/json' \
  -d '{"password":"新临时密码123"}'

# 禁用 / 恢复账号
curl -X PATCH .../api/admin/users/5/status -d '{"status":0}'   # 0 禁用 1 恢复

# 看在线协同 / 存储占用
curl .../api/admin/stats
curl .../api/diagnostics
```

## 可选：云端直接托管网页版

云端也能把前端构建产物一起托管，浏览器访问 `https://tv.example.com` 就是完整界面（与桌面端同源，无 CORS 问题）：

```bash
cd frontend && npm run build          # 产出 dist/
```

然后在 `docker-compose.yml` 的 app 服务里加两行：

```yaml
    environment:
      UI_DIR: /webui
    volumes:
      - ../frontend/dist:/webui:ro    # 放在已有 volumes 旁边
```

不配置也不影响 API 与协同（桌面端和后端部署是主要形态）。

## 快照契约（桌面端对接时用）

| 端点 | 说明 |
| --- | --- |
| `PUT /api/cloud/canvas/{id}/snapshot` | body `{version, payload, nodeCount}`；payload = `{nodes,edges,viewport}`；同版本幂等（`accepted:false, reason:"duplicate"`） |
| `GET /api/cloud/canvas/{id}/snapshot/latest` | 最新一版，带全文；云端没有时 `data` 为 null |
| `GET /api/cloud/canvas/{id}/snapshot/{version}` | 指定版本 |
| `GET /api/cloud/canvas/{id}/snapshots?limit=20` | 版本列表（不含 payload） |

快照语义：**本地是真相，云端只是备份**。晚到的旧版本也会收下（各自独立成行），恢复时用户挑版本。每张画布只保留 `SNAPSHOT_KEEP` 版，写入时自动裁剪。

## 方式 B：Docker Compose（可选）

不想手装 JDK/MySQL 的话用这个：

```bash
cd /opt/soartv/deploy
cp env.example .env && vi .env        # 改掉全部密码、JWT_SECRET、PUBLIC_BASE_URL
docker compose up -d --build
```

`docker-compose.yml` 会拉起 MySQL 8.4 + 应用两个容器（首次自动建库迁移），`backend/Dockerfile` 负责编译打包。日志 `docker compose logs -f app`；备份 `docker exec <db容器> mysqldump ...`。Nginx 配置与 jar 方式完全相同（应用同样只绑 127.0.0.1:8080）。

## 已知边界

- 房间表在内存：应用重启全体协同断开，客户端自动重连（快照 + since 补发收敛）。
- 云端不开视频生成：ffmpeg 在桌面端，`generation_job` 在云端只会排队失败。要远程渲染农场是另一个话题。
- 快照上限默认 32MB（`SNAPSHOT_MAX_BYTES`），画布节点数万级以内不会碰到。
- 备份策略自备：`docker exec db mysqldump -usoartv -p... soartv | gzip > backup.sql.gz` + `/data` 卷里是素材。
