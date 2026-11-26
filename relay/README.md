# SoarTV 协作中继

一个单文件中继服务：让不在同一局域网的人也能进你的画布，而**数据仍然只存在你自己的机器上**。

```
同事浏览器 ──HTTP/WS──> 中继:19400 ──隧道(WSS)──> 你的机器:随机端口 ──> 本地后端 + H2
                          ▲
                          └── 你主动连出（/agent），不需要公网 IP、不需要端口映射
```

## 为什么是「按房间开端口 + 字节透传」

- **中继不理解业务**：它只认识「房间」和「连接编号」，HTTP、WebSocket 升级、200MB 素材上传都是同一条管道。业务协议以后怎么改，中继都不用动。
- **不需要通配符域名**：每个房间一个公网端口，一张普通证书就能让所有房间走 TLS，省掉 SNI 与泛域名 DNS。
- **房间之间物理隔离**：不同监听端口，不存在「房间号猜错串到别人画布」的可能。
- **主机主动连出**：家里/公司内网都能用，不用动路由器。

## 跑起来

```bash
cd relay
npm install                       # 只有一个依赖：ws
RELAY_TOKEN=换成你的长随机串 node server.mjs
```

启动后：

```
SoarTV 中继已启动：agent 端点 ws://0.0.0.0:19300/agent，公网端口池 19400-19500
```

然后在桌面端「设置 → 共享 → 公网中继」里填：

| 字段 | 值 |
| --- | --- |
| 中继地址 | `ws://你的中继IP:19300`（有证书就 `wss://tv.example.com/agent`） |
| 房间号 | 自己起一个，3-32 位字母/数字/下划线/短横线 |
| 访问令牌 | 与 `RELAY_TOKEN` 一致 |
| 公网端口 | 留空由中继分配，或指定 19400-19500 里的一个 |

连上后面板会显示形如 `http://你的中继IP:19400` 的地址，发给同事即可（他们要先被加进项目成员）。

## 环境变量

| 变量 | 默认 | 说明 |
| --- | --- | --- |
| `RELAY_PORT` | `19300` | agent 隧道与控制接口（`/health`、`/stats`）监听端口 |
| `RELAY_HOST` | `0.0.0.0` | 绑定地址 |
| `RELAY_TOKEN` | 空 | 房间注册令牌；**留空等于不设防**，只建议本机调试 |
| `PUBLIC_PORT_START` / `PUBLIC_PORT_END` | `19400` / `19500` | 分配给房间的公网端口池，池大小就是同时能挂的房间数 |
| `MAX_ROOMS` | 端口池大小 | 房间上限 |
| `RELAY_PUBLIC_HOST` | 空 | 仅用于提示，填域名后 `ready` 消息里会带上 |
| `TLS_CERT` / `TLS_KEY` | 空 | 配置后访客侧走 HTTPS/WSS；证书文件变化会自动热加载（certbot 续期不用重启） |

## 部署（一台 1 核 1G 的 VPS 就够）

```ini
# /etc/systemd/system/soartv-relay.service
[Unit]
Description=SoarTV relay
After=network.target

[Service]
Type=simple
WorkingDirectory=/opt/soartv/relay
Environment=RELAY_TOKEN=替换成长随机串
Environment=RELAY_HOST=0.0.0.0
Environment=PUBLIC_PORT_START=19400
Environment=PUBLIC_PORT_END=19600
Environment=TLS_CERT=/etc/letsencrypt/live/tv.example.com/fullchain.pem
Environment=TLS_KEY=/etc/letsencrypt/live/tv.example.com/privkey.pem
ExecStart=/usr/bin/node server.mjs
Restart=always
RestartSec=3
User=soartv

[Install]
WantedBy=multi-user.target
```

```bash
systemctl daemon-reload && systemctl enable --now soartv-relay
```

防火墙要放行：`19300`（agent，最好只对可信来源）+ 端口池 `19400-19600`。

### 证书

```bash
certbot certonly --standalone -d tv.example.com     # 申请
# 续期钩子里不用做别的：中继监听了证书文件变化，替换后自动 setSecureContext
```

`/health` 不需要鉴权（给探活用），`/stats` 要带 `Authorization: Bearer <RELAY_TOKEN>`。

## 排查

| 现象 | 多半是 |
| --- | --- |
| 面板一直「连接中」 | `RELAY_TOKEN` 与面板里的访问令牌不一致；或 19300 被防火墙挡住 |
| 连上但打不开公网地址 | 端口池没放行；或同事访问的是 `https://` 而中继没配证书 |
| 打开一片空白 | 中继连到了主机，但主机的共享端口没开（中继只是转发，页面由你本机提供） |
| `/stats` 里 connections 一直是 0 | 同事没进来；或他们进来后被浏览器拦在混合内容（http 页面套 https 中继） |

## 已知边界

- **中继是可信的**：它终止访客侧的 TLS，理论上能看到明文。别用别人的中继传敏感素材。
- **单机单进程**：房间表在内存里，重启即全体断开（主机端会自动重连，端口可能换成池里另一个）。
- **没有按用户配额**：谁有 `RELAY_TOKEN` 谁就能占房间。要对外开放时，把令牌当密码管，必要时用 `MAX_ROOMS` 兜底。
- **背压是「断开」而不是「暂停」**：单条连接积压超过 16MB 会被断开，避免一台慢客户端把中继内存拖爆。大文件上传建议走局域网，或以后换成流控版本。
