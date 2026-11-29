#!/usr/bin/env bash
# 只替换已安装 SoarTV.app 里的后端 jar，不重打 dmg、不重装 App。
#
#   ./tools/update-installed-backend.sh                 # 更新 /Applications/SoarTV.app 并重启
#   ./tools/update-installed-backend.sh /path/SoarTV.app
#   ./tools/update-installed-backend.sh --no-restart    # 只换 jar，手动重启
#
# 原理：App 是 ad-hoc 签名、Sealed Resources=none，替换 Contents/Resources/app/soartv-backend.jar
# 不会破坏签名；下次启动时 Tauri 外壳拉起的就是这个新 jar（Flyway 会照常跑迁移）。
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
app="/Applications/SoarTV.app"
restart=1
for arg in "$@"; do
  case "$arg" in
    --no-restart) restart=0 ;;
    -h|--help)
      sed -n '2,12p' "$0"
      exit 0
      ;;
    *)
      app="$arg"
      ;;
  esac
done

if [ ! -d "$app" ]; then
  echo "找不到 App：$app（用第一个参数指定 .app 路径）" >&2
  exit 1
fi
jar_hint="Contents/Resources/app/soartv-backend.jar"
jar_dst="$app/$jar_hint"
if [ ! -f "$jar_dst" ]; then
  echo "这个 App 里没有 $jar_hint，确认路径是否正确" >&2
  exit 1
fi

jar_src="$root/backend/target/soartv-backend-1.0.0.jar"
if [ ! -f "$jar_src" ]; then
  echo "==> 没有现成 jar，先编译后端"
  java_home="$(/usr/libexec/java_home -v 21 2>/dev/null || true)"
  if [ -z "$java_home" ]; then
    echo "需要 JDK 21 才能编译后端" >&2
    exit 1
  fi
  (cd "$root/backend" && JAVA_HOME="$java_home" mvn -q -o package -DskipTests)
fi

# 先备份一份，出问题能回退
cp "$jar_dst" "$jar_dst.bak"

if [ "$restart" = 1 ]; then
  echo "==> 退出 SoarTV 并重新拉起"
  osascript -e 'quit app "SoarTV"' >/dev/null 2>&1 || true
  sleep 2
  # 桌面壳被强杀时 Java 子进程可能残留，按 jar 名兜底清理
  pkill -f "soartv-backend.jar" >/dev/null 2>&1 || true
  sleep 1
fi

cp "$jar_src" "$jar_dst"
echo "==> 后端已更新：$jar_dst"
echo "    旧版本备份在：$jar_dst.bak"

if [ "$restart" = 1 ]; then
  open "$app"
  echo "==> 已打开 $app"
fi
