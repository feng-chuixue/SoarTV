#!/usr/bin/env bash
# 主机模式一键启动：构建前端 → 起后端（同一个端口同时提供页面、/api、/ws 协同与 /files 素材）。
#
#   ./tools/host.sh              # 默认 8081
#   SERVER_PORT=9000 ./tools/host.sh
#
# 同事在同一局域网里用浏览器打开 http://<这台机器的IP>:<端口> 就能加入画布。
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
backend="$root/backend"
frontend="$root/frontend"

if [ ! -f "$backend/.env" ]; then
  echo "缺少 $backend/.env：先 cp .env.example .env 并填好 DB_PASSWORD / JWT_SECRET" >&2
  exit 1
fi

# 1) 前端：没有产物就构建一次（改过前端记得自己再跑 npm run build）
if [ ! -f "$frontend/dist/index.html" ]; then
  echo "构建前端产物 → frontend/dist ..."
  (cd "$frontend" && npm run build)
fi

# 2) 后端：没有 jar 就打包一次
jar="$(ls "$backend"/target/soartv-backend-*.jar 2>/dev/null | head -1 || true)"
if [ -z "$jar" ]; then
  echo "打包后端 ..."
  (cd "$backend" && JAVA_HOME="${JAVA_HOME:-}" mvn -o -q package -DskipTests)
  jar="$(ls "$backend"/target/soartv-backend-*.jar | head -1)"
fi

# 3) JDK：项目要 21+。本机常同时装着 8/11/21，PATH 上的 java 未必是新的，
#    所以先让 java_home 挑 21，挑不到才退回 JAVA_HOME / PATH。
java_bin=""
if [ -x /usr/libexec/java_home ]; then
  if jh21="$(/usr/libexec/java_home -v 21 2>/dev/null)"; then
    java_bin="$jh21/bin/java"
  fi
fi
if [ -z "$java_bin" ] && [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/java" ]; then
  java_bin="$JAVA_HOME/bin/java"
fi
if [ -z "$java_bin" ]; then
  java_bin="$(command -v java || true)"
fi
if [ -z "$java_bin" ]; then
  echo "找不到 java：请安装 JDK 21 或设置 JAVA_HOME" >&2
  exit 1
fi

port="$(grep -E '^SERVER_PORT=' "$backend/.env" | tail -1 | cut -d= -f2)"
port="${SERVER_PORT:-${port:-8081}}"

ip="$(ipconfig getifaddr en0 2>/dev/null || hostname -I 2>/dev/null | awk '{print $1}' || echo 127.0.0.1)"
echo "主机模式启动：http://${ip}:${port}   本机：http://127.0.0.1:${port}"
echo "（前端产物：$frontend/dist，改了前端要重新 npm run build；JDK：${java_bin}）"

cd "$backend"
set -a
# shellcheck disable=SC1091
. ./.env
set +a
export SERVER_PORT="$port"
exec "$java_bin" -jar "$jar"
