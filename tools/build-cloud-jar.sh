#!/usr/bin/env bash
# 构建云端专用 jar：soartv-cloud-1.0.0.jar
# 与桌面 jar 的区别：cloud profile 固化为默认，启动时不需要 --spring.profiles.active=cloud。
# 实现方式：在打包产物内叠加 BOOT-INF/classes/config/application.yml（Spring Boot 对
# classpath:/config/ 下的同名配置赋予更高优先级），只写 spring.profiles.default: cloud。
# 桌面构建（tools/desktop-build.sh）不受影响，仍然用普通打包产物。
set -euo pipefail

cd "$(dirname "$0")/../backend"

MVN_OFFLINE=${MVN_OFFLINE:-0}
if [ "$MVN_OFFLINE" = "1" ]; then
  mvn -q -o package -DskipTests
else
  mvn -q package -DskipTests
fi

SRC_JAR=target/soartv-backend-1.0.0.jar
OUT_JAR=target/soartv-cloud-1.0.0.jar
cp "$SRC_JAR" "$OUT_JAR"

WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
mkdir -p "$WORK/BOOT-INF/classes/config"
cat > "$WORK/BOOT-INF/classes/config/application.yml" <<'EOF'
# 云端 jar 专用：cloud profile 固化为默认身份。
# 服务器启动：java -jar soartv-cloud-1.0.0.jar（无需任何 profile 参数）。
spring:
  profiles:
    default: cloud
EOF
# 更新方式对 Spring Boot 可执行 jar 安全：只新增 classpath 资源，不动结构
jar uf "$OUT_JAR" -C "$WORK" BOOT-INF/classes/config/application.yml

# 验证：解包确认叠加成功
UNZIPPED=$(unzip -p "$OUT_JAR" BOOT-INF/classes/config/application.yml)
case "$UNZIPPED" in
  *"default: cloud"*) echo "✅ cloud 身份已固化：$OUT_JAR" ;;
  *) echo "❌ 叠加失败"; exit 1 ;;
esac
ls -la "$OUT_JAR"
