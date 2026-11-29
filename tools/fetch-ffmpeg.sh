#!/usr/bin/env bash
# 下载静态 ffmpeg / ffprobe（macOS arm64）到 frontend/src-tauri/bin，供打包进 App。
# 只在 macOS arm64 上自动下载；其他平台请手动把自己的静态二进制放到同目录。
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
bin="$root/frontend/src-tauri/bin"

if [ -x "$bin/ffmpeg" ] && [ -x "$bin/ffprobe" ]; then
  echo "==> ffmpeg/ffprobe 已存在，跳过下载"
  exit 0
fi

if [ "$(uname -s)" != "Darwin" ] || [ "$(uname -m)" != "arm64" ]; then
  echo "==> 非 macOS arm64，跳过自动下载；请把 ffmpeg、ffprobe 放进 $bin" >&2
  exit 0
fi

mkdir -p "$bin"
base="https://ffmpeg.martin-riedl.de/redirect/latest/macos/arm64/release"
for tool in ffmpeg ffprobe; do
  echo "==> 下载 $tool"
  curl -sL -o "/tmp/soartv-$tool.zip" "$base/$tool.zip"
  unzip -o "/tmp/soartv-$tool.zip" -d "$bin" >/dev/null
  chmod +x "$bin/$tool"
done
echo "==> ffmpeg/ffprobe 已就绪：$bin"
