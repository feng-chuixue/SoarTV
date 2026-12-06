#!/usr/bin/env bash
# 发布一个前端热更新包：构建 → 写版本信息 → 打 zip → 更新 manifest。
#
#   ./tools/pack-webui-update.sh 1.0.1 "修复画布吸附；新增检查更新"
#   ./tools/pack-webui-update.sh 1.2.64 "含后端更新" --with-backend   # 后端 jar 一起打进包
#
# 产物（需 git commit + push 到 Gitee 才对用户生效）：
#   deploy/update/webui.zip        前端构建产物 zip
#   deploy/update/manifest.json    {"version","notes","url"}
#
# 用户端流程：桌面端「检查更新」→ 后端下载 zip 解压到数据目录 → 切换生效目录
# → 前端刷新页面即用上新版本，全程无需重装 .app / 重启服务。
set -euo pipefail

version=""
notes=""
with_backend=0
for arg in "$@"; do
  case "$arg" in
    --with-backend) with_backend=1 ;;
    *)
      if [ -z "$version" ]; then version="$arg"
      elif [ -z "$notes" ]; then notes="$arg"
      fi
      ;;
  esac
done

if [ -z "$version" ]; then
  echo "用法: $0 <版本号> [更新说明]" >&2
  echo "示例: $0 1.0.1 \"修复若干问题\"" >&2
  exit 1
fi

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
frontend="$root/frontend"
out_dir="$root/deploy/update"

echo "==> 构建前端"
(cd "$frontend" && npm run build)

echo "==> 写入 version.json（版本 ${version}）"
printf '{"version":"%s","builtAt":"%s"}\n' "$version" "$(date -u +%FT%TZ)" > "$frontend/dist/version.json"

if [ "$with_backend" = 1 ]; then
  jar_src="$(ls "$root"/backend/target/soartv-backend-*.jar 2>/dev/null | head -1 || true)"
  if [ -z "$jar_src" ] || [ ! -f "$jar_src" ]; then
    echo "==> 没有现成后端 jar，先打包后端"
    # 必须 clean：迁移脚本改名/删除后，target/classes 里会残留旧文件，
    # 打包进 jar 后 Flyway 会报 "Found more than one migration with version X"，
    # 后端直接启动失败（2.2.121 事故根因）。
    (cd "$root/backend" && JAVA_HOME="$(/usr/libexec/java_home -v 21 2>/dev/null || echo "$JAVA_HOME")" mvn -q -o clean package -DskipTests)
    jar_src="$(ls "$root"/backend/target/soartv-backend-*.jar 2>/dev/null | head -1)"
  fi
  cp "$jar_src" "$frontend/dist/soartv-backend.jar"
  # 发布前硬校验：同一迁移目录里不能有两个同版本号的脚本。
  # 迁移脚本改名后 target/classes 的旧文件会残留，打进来就是 Flyway
  # "Found more than one migration with version X" → 后端启动失败（2.2.121 事故）。
  python3 - "$frontend/dist/soartv-backend.jar" <<'PYCHECK'
import collections, re, sys, zipfile
jar = zipfile.ZipFile(sys.argv[1])
found = collections.defaultdict(list)
for name in jar.namelist():
    m = re.match(r'BOOT-INF/classes/db/([^/]+)/(V[0-9]+)__.*\.sql$', name)
    if m:
        found[(m.group(1), m.group(2))].append(name)
bad = {k: v for k, v in found.items() if len(v) > 1}
if bad:
    print('迁移脚本版本号重复，拒绝打包：', file=sys.stderr)
    for (dir_name, version), names in sorted(bad.items()):
        print(' - %s %s: %s' % (dir_name, version, names), file=sys.stderr)
    sys.exit(1)
print('==> 迁移脚本校验通过：%d 个脚本，无重号' % sum(len(v) for v in found.values()))
PYCHECK
  echo "==> 更新包包含后端 jar：$(basename "$jar_src")（$(du -h "$jar_src" | cut -f1 | tr -d ' ')）"
fi

echo "==> 打包 webui.zip"
mkdir -p "$out_dir"
rm -f "$out_dir/webui.zip"
if command -v zip >/dev/null; then
  (cd "$frontend/dist" && zip -rq "$out_dir/webui.zip" .)
else
  # 没有 zip 命令时用 ditto（macOS 自带）
  (cd "$frontend/dist" && ditto -c -k --keepParent . "$out_dir/webui.zip.tmp" && mv "$out_dir/webui.zip.tmp" "$out_dir/webui.zip")
  # ditto --keepParent 会多套一层 dist/，重新打：直接用 python 兜底
  rm -f "$out_dir/webui.zip"
  (cd "$frontend/dist" && python3 -c "
import shutil
shutil.make_archive('$out_dir/webui', 'zip', '.')
")
fi

rm -f "$frontend/dist/soartv-backend.jar"

echo "==> 更新 manifest.json"
url="https://gitee.com/mrbo_luoli/soar-tv/raw/main/deploy/update/webui.zip"
python3 - "$out_dir/manifest.json" "$version" "$notes" "$url" <<'PYEOF'
import json, sys
path, version, notes, url = sys.argv[1], sys.argv[2], sys.argv[3], sys.argv[4]
manifest = {"version": version, "notes": notes, "url": url}
with open(path, "w", encoding="utf-8") as f:
    json.dump(manifest, f, ensure_ascii=False, indent=2)
    f.write("\n")
PYEOF

size="$(du -h "$out_dir/webui.zip" | cut -f1 | tr -d ' ')"
echo ""
echo "完成："
echo "  $out_dir/webui.zip      ($size)"
echo "  $out_dir/manifest.json  (version=$version)$( [ "$with_backend" = 1 ] && echo '  [含后端 jar]' )"
echo ""
echo "下一步：git add deploy/update && git commit && git push 推到 Gitee 后，用户端「检查更新」即可收到。"
