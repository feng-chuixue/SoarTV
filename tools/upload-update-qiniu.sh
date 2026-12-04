#!/usr/bin/env bash
# 把 deploy/update/webui.zip 上传到用户配置的七牛云存储，并把 manifest 的 url 指过去。
# Gitee raw 对 >5MB 的文件返回 403，带后端 jar 的热更包只能走对象存储。
#
#   ./tools/upload-update-qiniu.sh 2.0.6
set -euo pipefail

version="${1:?用法: $0 <版本号>}"
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
zip="$root/deploy/update/webui.zip"
manifest="$root/deploy/update/manifest.json"
[ -f "$zip" ] || { echo "缺 $zip，先跑 pack-webui-update.sh" >&2; exit 1; }

db="$HOME/Library/Application Support/com.soartv.desktop/db/soartv.mv.db"
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
cp "$db" "$tmp/soartv.mv.db"

token_info=$(python3 - "$tmp" "$version" <<'PY'
import subprocess, json, hmac, hashlib, base64, time, sys
h2='/Users/pc/.m2/repository/com/h2database/h2/2.2.224/h2-2.2.224.jar'
java='/Users/pc/Library/Java/JavaVirtualMachines/ms-21.0.11/Contents/Home/bin/java'
url='jdbc:h2:file:%s/soartv;MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE' % sys.argv[1]
version=sys.argv[2]
out=subprocess.run([java,'-cp',h2,'org.h2.tools.Shell','-url',url,'-user','sa','-password','',
  '-sql',"select payload from app_setting where scope='storage';"],capture_output=True,text=True).stdout
line=[l for l in out.splitlines() if l.strip().startswith('{')]
if not line:
    sys.exit('没有找到云存储配置（app_setting.storage）')
d=json.loads(line[0])
if d.get('provider')!='qiniu':
    sys.exit('云存储不是七牛：%s' % d.get('provider'))
prefix=d.get('prefix') or ''
key=f"update/webui-{version}.zip"
scope=f"{d['bucket']}:{prefix}{key}"
policy=json.dumps({'scope':scope,'deadline':int(time.time())+3600}, separators=(',',':'))
encoded=base64.urlsafe_b64encode(policy.encode()).decode()
sign=hmac.new(d['secretKey'].encode(), encoded.encode(), hashlib.sha1).digest()
token=f"{d['accessKey']}:{base64.urlsafe_b64encode(sign).decode()}:{encoded}"
print(token)
print(prefix+key)
print(d['publicBaseUrl'].rstrip('/'))
print(d.get('region') or 'z2')
PY
)
token=$(echo "$token_info" | sed -n 1p)
key=$(echo "$token_info" | sed -n 2p)
base=$(echo "$token_info" | sed -n 3p)
region=$(echo "$token_info" | sed -n 4p)
host="https://up-$region.qiniup.com"

echo "==> 上传 $zip → $base/${key}（${host}）"
resp=$(curl -s -m 600 -F "token=$token" -F "key=$key" -F "file=@$zip" "$host")
echo "$resp" | head -c 300; echo
echo "$resp" | grep -q '"key"' || { echo "上传失败" >&2; exit 1; }

python3 - "$manifest" "$base/$key" <<'PY'
import json, sys
p, url = sys.argv[1], sys.argv[2]
d=json.load(open(p))
d['url']=url
json.dump(d, open(p,'w'), ensure_ascii=False, indent=2)
print('manifest url ->', url)
PY
local_size=$(wc -c < "$zip" | tr -d ' ')
remote_check=$(curl -s -o /dev/null -w '%{http_code} %{size_download}' -m 120 "$base/${key}")
remote_size=$(echo "$remote_check" | awk '{print $2}')
echo "==> 下载检查：${remote_check}（本地 ${local_size} 字节）"
if [ "$remote_size" != "$local_size" ]; then
  echo "上传不完整：远端 ${remote_size} 字节，本地 ${local_size} 字节；请重跑本脚本" >&2
  exit 1
fi
echo "下一步：git add deploy/update/manifest.json && git commit && git push"
