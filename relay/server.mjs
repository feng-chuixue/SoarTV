#!/usr/bin/env node
/**
 * SoarTV 协作中继（自托管，单文件）
 *
 * 形态：主机（桌面端 / 自部署的后端）主动连出到中继的 /agent，注册一个房间；中继为这个房间
 * 开一个公网端口，访客用 http(s)://中继地址:公网端口 访问，字节原样经隧道送回主机。
 *
 * 为什么是「按房间开端口 + 字节透传」：
 *   - 中继不理解业务，就不必跟着业务协议改；HTTP、WebSocket 升级、大文件上传都是同一条管道。
 *   - 每房间独立端口，不需要通配符域名和 SNI，一台普通 VPS + 一张证书就能跑。
 *   - 房间之间是不同监听端口，不会串流量。
 *
 * 帧格式（与后端 RelayTunnelService 一致）：[type:1][sid:4 大端][payload]
 *   1 = OPEN  2 = DATA  3 = CLOSE
 *
 * 用法：
 *   RELAY_TOKEN=xxx node server.mjs
 *   RELAY_TOKEN=xxx TLS_CERT=/etc/ssl/tv.pem TLS_KEY=/etc/ssl/tv.key node server.mjs
 */
import http from 'node:http'
import net from 'node:net'
import tls from 'node:tls'
import fs from 'node:fs'
import { WebSocketServer } from 'ws'

const PORT = Number(process.env.RELAY_PORT || 19300)
const HOST = process.env.RELAY_HOST || '0.0.0.0'
const TOKEN = process.env.RELAY_TOKEN || ''
const PORT_START = Number(process.env.PUBLIC_PORT_START || 19400)
const PORT_END = Number(process.env.PUBLIC_PORT_END || 19500)
const PUBLIC_HOST = process.env.RELAY_PUBLIC_HOST || ''
const MAX_ROOMS = Number(process.env.MAX_ROOMS || Math.max(1, PORT_END - PORT_START + 1))
const CERT = process.env.TLS_CERT || ''
const KEY = process.env.TLS_KEY || ''
const HUGE = 16 * 1024 * 1024

const OPEN = 1
const DATA = 2
const CLOSE = 3

/** room -> { room, ws, port, server, sockets: Map<sid, socket>, sid, bytesIn, bytesOut, since } */
const rooms = new Map()
const usedPorts = new Set()

if (!TOKEN) {
  console.warn('[relay] 未设置 RELAY_TOKEN：任何人都能把房间挂上来，仅建议本机调试时这样跑')
}
if (!CERT || !KEY) {
  console.warn('[relay] 未配置 TLS_CERT/TLS_KEY：访客与中继之间是明文 HTTP，公网请务必加证书')
}

const log = (...args) => console.log(new Date().toISOString(), ...args)

/* ---------------- 帧编解码 ---------------- */

function frame(type, sid, payload) {
  const header = Buffer.alloc(5)
  header[0] = type
  header.writeUInt32BE(sid >>> 0, 1)
  return payload ? Buffer.concat([header, payload]) : header
}

function parseFrame(buffer) {
  if (buffer.length < 5) return null
  return {
    type: buffer[0],
    sid: buffer.readUInt32BE(1),
    payload: buffer.subarray(5)
  }
}

function send(room, type, sid, payload) {
  if (!room || room.ws.readyState !== room.ws.OPEN) return
  room.ws.send(frame(type, sid, payload), { binary: true }, () => {})
}

/* ---------------- 房间 ---------------- */

function pickPort(preferred) {
  const candidates = []
  if (preferred && preferred >= PORT_START && preferred <= PORT_END && !usedPorts.has(preferred)) {
    candidates.push(preferred)
  }
  for (let p = PORT_START; p <= PORT_END; p += 1) {
    if (!usedPorts.has(p)) candidates.push(p)
  }
  return candidates.find((p) => !usedPorts.has(p)) || 0
}

function listenPublic(room, port) {
  const cert = CERT && KEY ? { cert: fs.readFileSync(CERT), key: fs.readFileSync(KEY) } : null
  const onConnection = (socket) => handleVisitor(room, socket)
  const server = cert ? tls.createServer(cert, onConnection) : net.createServer(onConnection)
  server.on('error', (err) => log(`[room ${room.room}] 监听 ${port} 失败: ${err.message}`))
  return new Promise((resolve, reject) => {
    server.once('error', reject)
    server.listen(port, '0.0.0.0', () => {
      server.removeListener('error', reject)
      resolve(server)
    })
  })
}

function handleVisitor(room, socket) {
  if (room.ws.readyState !== room.ws.OPEN) {
    socket.destroy()
    return
  }
  const sid = ++room.sid
  room.sockets.set(sid, socket)
  socket.setNoDelay(true)
  socket.setTimeout(0)
  send(room, OPEN, sid, null)

  socket.on('data', (chunk) => {
    room.bytesIn += chunk.length
    if (socket.writableLength > HUGE) {
      // 主机侧收得太慢：宁可断这一条，也不把内存堆爆
      log(`[room ${room.room}] sid=${sid} 背压超限，断开`)
      socket.destroy()
      return
    }
    send(room, DATA, sid, chunk)
  })
  const done = () => {
    if (room.sockets.delete(sid)) {
      send(room, CLOSE, sid, null)
    }
  }
  socket.on('close', done)
  socket.on('error', () => {
    socket.destroy()
    done()
  })
}

function closeRoom(room, reason) {
  rooms.delete(room.room)
  usedPorts.delete(room.port)
  for (const socket of room.sockets.values()) {
    socket.destroy()
  }
  room.sockets.clear()
  try {
    room.server.close()
  } catch {
    /* 已关 */
  }
  log(`[room ${room.room}] 关闭（${reason}），释放端口 ${room.port}`)
}

/* ---------------- Agent 接入 ---------------- */

const httpServer = http.createServer((req, res) => {
  const url = new URL(req.url, 'http://relay.local')
  if (url.pathname === '/health') {
    res.writeHead(200, { 'Content-Type': 'application/json' })
    res.end(JSON.stringify({ status: 'UP', service: 'soartv-relay', rooms: rooms.size }))
    return
  }
  if (url.pathname === '/stats') {
    const provided = req.headers.authorization?.replace(/^Bearer\s+/i, '') || url.searchParams.get('token')
    if (TOKEN && provided !== TOKEN) {
      res.writeHead(401, { 'Content-Type': 'application/json' })
      res.end(JSON.stringify({ error: 'unauthorized' }))
      return
    }
    res.writeHead(200, { 'Content-Type': 'application/json' })
    res.end(JSON.stringify({
      rooms: [...rooms.values()].map((room) => ({
        room: room.room,
        port: room.port,
        connections: room.sockets.size,
        bytesIn: room.bytesIn,
        bytesOut: room.bytesOut,
        since: new Date(room.since).toISOString()
      }))
    }))
    return
  }
  res.writeHead(404, { 'Content-Type': 'application/json' })
  res.end(JSON.stringify({ error: 'not found' }))
})

const wss = new WebSocketServer({ server: httpServer, path: '/agent', maxPayload: 32 * 1024 * 1024 })

wss.on('connection', async (ws, req) => {
  ws.isAlive = true
  ws.on('pong', () => {
    ws.isAlive = true
  })

  const url = new URL(req.url, 'http://relay.local')
  const roomName = (url.searchParams.get('room') || '').trim()
  const token = url.searchParams.get('token') || ''
  const wantedPort = Number(url.searchParams.get('port') || 0)

  const reject = (message) => {
    try {
      ws.send(JSON.stringify({ t: 'error', message }))
    } catch {
      /* ignore */
    }
    ws.close(4000, message.slice(0, 120))
  }

  if (TOKEN && token !== TOKEN) return reject('中继令牌不正确')
  if (!/^[a-zA-Z0-9_-]{3,32}$/.test(roomName)) return reject('房间号只能是 3-32 位字母、数字、下划线或短横线')
  if (rooms.has(roomName)) return reject('该房间号已被占用，请换一个')
  if (rooms.size >= MAX_ROOMS) return reject('中继房间数已达上限')

  const port = pickPort(wantedPort)
  if (!port) return reject('中继没有可用端口了')

  const room = {
    room: roomName,
    ws,
    port,
    server: null,
    sockets: new Map(),
    sid: 0,
    bytesIn: 0,
    bytesOut: 0,
    since: Date.now()
  }
  usedPorts.add(port)
  rooms.set(roomName, room)

  try {
    room.server = await listenPublic(room, port)
  } catch (err) {
    usedPorts.delete(port)
    rooms.delete(roomName)
    return reject(`端口 ${port} 监听失败：${err.message}`)
  }

  log(`[room ${roomName}] 主机已接入，公网端口 ${port}`)
  ws.send(JSON.stringify({ t: 'ready', room: roomName, port, publicHost: PUBLIC_HOST || undefined }))

  ws.on('message', (buffer, isBinary) => {
    if (!isBinary) return
    const parsed = parseFrame(buffer)
    if (!parsed) return
    const socket = room.sockets.get(parsed.sid)
    if (parsed.type === DATA) {
      room.bytesOut += parsed.payload.length
      if (socket && !socket.destroyed) {
        if (!socket.write(parsed.payload)) {
          // 单条连接写不动就先记着，超过阈值直接断，避免整条隧道被拖死
          if (socket.writableLength > HUGE) socket.destroy()
        }
      }
    } else if (parsed.type === CLOSE) {
      if (socket) {
        room.sockets.delete(parsed.sid)
        socket.end()
      }
    }
  })

  ws.on('close', () => closeRoom(room, '主机断开'))
  ws.on('error', () => closeRoom(room, '主机连接异常'))
})

/* 心跳：主机进程被硬杀时 TCP 可能不会马上 FIN，靠 ping/pong 发现死连接 */
const heartbeat = setInterval(() => {
  for (const ws of wss.clients) {
    if (ws.isAlive === false) {
      ws.terminate()
      continue
    }
    ws.isAlive = false
    ws.ping()
  }
}, 30000)

/* 证书轮换：certbot 续期后直接替换文件，不用重启中继 */
if (CERT && KEY) {
  let timer = null
  const reload = () => {
    clearTimeout(timer)
    timer = setTimeout(() => {
      try {
        const options = { cert: fs.readFileSync(CERT), key: fs.readFileSync(KEY) }
        for (const room of rooms.values()) {
          if (room.server && typeof room.server.setSecureContext === 'function') {
            room.server.setSecureContext(options)
          }
        }
        log('TLS 证书已重新加载')
      } catch (err) {
        log(`TLS 证书加载失败：${err.message}`)
      }
    }, 500)
  }
  fs.watchFile(CERT, reload)
  fs.watchFile(KEY, reload)
}

httpServer.listen(PORT, HOST, () => {
  log(`SoarTV 中继已启动：agent 端点 ws://${HOST}:${PORT}/agent，公网端口池 ${PORT_START}-${PORT_END}`)
  if (PUBLIC_HOST) log(`对外域名：${PUBLIC_HOST}`)
})

function shutdown(signal) {
  log(`收到 ${signal}，正在关闭`)
  clearInterval(heartbeat)
  for (const room of [...rooms.values()]) closeRoom(room, '中继停止')
  wss.close()
  httpServer.close(() => process.exit(0))
  setTimeout(() => process.exit(0), 3000).unref()
}

process.on('SIGINT', () => shutdown('SIGINT'))
process.on('SIGTERM', () => shutdown('SIGTERM'))
