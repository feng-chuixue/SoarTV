#!/usr/bin/env bash
# 打包 macOS 桌面端：SoarTV.app / SoarTV.dmg
#
#   ./tools/desktop-build.sh            # 全量（后端 jar + JRE + 前端 + 安装包）
#   SKIP_BACKEND=1 ./tools/desktop-build.sh
#
# Windows 用同目录的 desktop-build.ps1（jlink 与安装包格式都必须是目标平台本地的）。
#
# 产物：frontend/src-tauri/target/release/bundle/macos/SoarTV.app
#       frontend/src-tauri/target/release/bundle/dmg/SoarTV_1.0.0_*.dmg
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
backend="$root/backend"
frontend="$root/frontend"
tauri_dir="$frontend/src-tauri"

# JDK 21：优先 java_home（本机同时装着 8/11/21），其次 JAVA_HOME
java_home="${JAVA_HOME:-}"
if [ -x /usr/libexec/java_home ]; then
  java_home="$(/usr/libexec/java_home -v 21 2>/dev/null || echo "$java_home")"
fi
if [ -z "$java_home" ] || [ ! -x "$java_home/bin/java" ]; then
  echo "需要 JDK 21（jlink 与打包都用它）" >&2
  exit 1
fi

if [ -z "${SKIP_BACKEND:-}" ]; then
  echo "==> 1/4 打包后端 jar"
  # 依赖已在本地仓库时可用 MVN_OFFLINE=1 跳过联网检查（CI 上不要设）
  # 必须 clean：迁移脚本改名后 target/classes 会残留旧文件，打进 jar 会导致 Flyway 重号、后端启动失败
mvn_args="clean package -DskipTests"
  if [ -n "${MVN_OFFLINE:-}" ]; then
    mvn_args="-o $mvn_args"
  fi
  (cd "$backend" && JAVA_HOME="$java_home" mvn -q $mvn_args)
  mkdir -p "$tauri_dir/app"
  cp "$backend"/target/soartv-backend-*.jar "$tauri_dir/app/soartv-backend.jar"
fi

# 音视频处理（音视频分离）随包带 ffmpeg/ffprobe，用户不需要自己装
"$root/tools/fetch-ffmpeg.sh"

if [ ! -x "$tauri_dir/runtime/bin/java" ]; then
  echo "==> 2/4 裁剪 Java 运行时（jlink，约 55MB）"
  "$java_home/bin/jlink" \
    --module-path "$java_home/jmods" \
    --add-modules java.base,java.compiler,java.desktop,java.instrument,java.management,java.naming,java.net.http,java.prefs,java.rmi,java.scripting,java.security.jgss,java.security.sasl,java.sql,java.sql.rowset,java.transaction.xa,java.xml,java.xml.crypto,jdk.crypto.cryptoki,jdk.crypto.ec,jdk.unsupported,jdk.zipfs,jdk.management,jdk.naming.dns \
    --strip-debug --no-header-files --no-man-pages --compress zip-6 \
    --output "$tauri_dir/runtime"
  # jlink 把 legal/ 下的许可证写成只读（444），而 tauri-build 用 fs::copy 覆盖上次的副本时
  # 会因为目标只读而 EACCES。源码侧统一改成可写，后面每次打包才不会莫名失败。
  chmod -R u+w "$tauri_dir/runtime"
else
  echo "==> 2/4 复用已有运行时 $tauri_dir/runtime"
fi

echo "==> 3/4 构建前端产物（同时复制一份给后端，供局域网里的浏览器访问）"
(cd "$frontend" && npm run build)
# 写入构建版本信息：热更新接口用它和远端 manifest 比较（见 UpdateService）
# 版本号取热更清单里的版本，保证安装包与当前热更是同一个版本号
tauri_version="$(python3 -c 'import json,sys;print(json.load(open(sys.argv[1])).get("version") or "1.0.0")' "$root/deploy/update/manifest.json" 2>/dev/null || echo "1.0.0")"
printf '{"version":"%s","builtAt":"%s"}\n' "$tauri_version" "$(date -u +%FT%TZ)" > "$frontend/dist/version.json"
# 用 rsync 同步（带 --delete）：只清理 webui 里过期的旧产物，不会碰到别处
mkdir -p "$tauri_dir/webui"
rsync -a --delete "$frontend/dist/" "$tauri_dir/webui/"

echo "==> 4/4 tauri build（首次会编译 Rust 依赖，慢几分钟）"
# 旧构建里可能留下只读副本，先放开写权限，避免 fs::copy 覆盖时 EACCES
chmod -R u+w "$tauri_dir/target" 2>/dev/null || true
(cd "$frontend" && npx tauri build --bundles app)

# .dmg 用 hdiutil 自己打：Tauri 自带脚本在新版 macOS 上会因为解析 hdiutil 输出失败而中断
app="$tauri_dir/target/release/bundle/macos/SoarTV.app"
dmg_dir="$tauri_dir/target/release/bundle/dmg"
dmg="$dmg_dir/SoarTV_1.0.0_aarch64.dmg"
if [ -d "$app" ] && command -v hdiutil >/dev/null; then
  echo "==> 生成 dmg"
  mkdir -p "$dmg_dir"
  # 上一次打好的 dmg 可能还挂在 /Volumes 里（双击预览过就会挂上），
  # 带着挂载点重打会报 hdiutil: create failed - 目录非空。
  for vol in /Volumes/SoarTV*; do
    [ -d "$vol" ] && hdiutil detach "$vol" -force >/dev/null 2>&1 || true
  done
  rm -f "$dmg"
  # 标准拖拽安装布局：app 旁边放一个 Applications 快捷方式，
  # 用户打开 dmg 就知道把 app 拖进去安装（否则找不到装哪）
  stage="$dmg_dir/.stage-SoarTV"
  rm -rf "$stage"
  mkdir -p "$stage"
  cp -R "$app" "$stage/"
  ln -s /Applications "$stage/Applications"
  hdiutil create -volname "SoarTV" -srcfolder "$stage" -ov -format UDZO "$dmg" >/dev/null
  rm -rf "$stage"
fi

echo
echo "完成："
ls -1d "$tauri_dir"/target/release/bundle/macos/*.app 2>/dev/null || true
ls -1 "$tauri_dir"/target/release/bundle/dmg/*.dmg 2>/dev/null || true
