# 打包 Windows 桌面端：SoarTV_1.0.0_x64-setup.exe（NSIS 安装包）
#
#   .\tools\desktop-build.ps1
#   .\tools\desktop-build.ps1 -SkipBackend      # 后端 jar 没改时跳过 mvn
#
# 前置：
#   - JDK 21（jlink 要用它，必须是 Windows 版；JAVA_HOME 指过去，或者让脚本自己找）
#   - Node 20+ 与 Rust 工具链（rustup，MSVC target）
#   - Visual Studio Build Tools（Rust 在 Windows 上的链接器）与 WebView2（Win11 自带）
#
# 产物：frontend\src-tauri\target\release\bundle\nsis\SoarTV_1.0.0_x64-setup.exe
# 同一份代码在 macOS 上用 tools/desktop-build.sh，两者只差 jlink 的产物与安装包格式。
param(
    [switch]$SkipBackend
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$backend = Join-Path $root 'backend'
$frontend = Join-Path $root 'frontend'
$tauriDir = Join-Path $frontend 'src-tauri'
$appDir = Join-Path $tauriDir 'app'
$runtimeDir = Join-Path $tauriDir 'runtime'
$webuiDir = Join-Path $tauriDir 'webui'
$modules = @(
    'java.base', 'java.compiler', 'java.desktop', 'java.instrument', 'java.management',
    'java.naming', 'java.net.http', 'java.prefs', 'java.rmi', 'java.scripting',
    'java.security.jgss', 'java.security.sasl', 'java.sql', 'java.sql.rowset',
    'java.transaction.xa', 'java.xml', 'java.xml.crypto', 'jdk.crypto.cryptoki',
    'jdk.crypto.ec', 'jdk.unsupported', 'jdk.zipfs', 'jdk.management', 'jdk.naming.dns'
)

function Resolve-Jdk {
    if ($env:JAVA_HOME) {
        $jlink = Join-Path $env:JAVA_HOME 'bin\jlink.exe'
        if (Test-Path $jlink) { return $env:JAVA_HOME }
    }
    $roots = @(
        'C:\Program Files\Java',
        'C:\Program Files\Microsoft',
        'C:\Program Files\Eclipse Adoptium',
        'C:\Program Files\Amazon Corretto',
        'C:\Program Files\Zulu'
    ) | Where-Object { Test-Path $_ }
    foreach ($base in $roots) {
        # 目录名里带 21 的优先（jdk-21.0.x、jdk-21.0.5.11-hotspot、jdk21.0.x 都能匹配到）
        $candidates = Get-ChildItem $base -Directory -ErrorAction SilentlyContinue |
            Where-Object { $_.Name -match '21' } |
            Sort-Object Name -Descending
        foreach ($candidate in $candidates) {
            if (Test-Path (Join-Path $candidate.FullName 'bin\jlink.exe')) { return $candidate.FullName }
        }
    }
    throw '找不到 JDK 21：请安装 JDK 21 并把 JAVA_HOME 指过去（jlink 与打包都用它）'
}

$jdk = Resolve-Jdk
Write-Host "JDK: $jdk"

if (-not $SkipBackend) {
    Write-Host '==> 1/4 打包后端 jar'
    Push-Location $backend
    try {
        # 必须 clean：迁移脚本改名/删除后 target/classes 会残留旧文件，
        # 打进 jar 后 Flyway 报 "Found more than one migration with version X"，
        # 后端直接启动失败（2.2.121 事故根因）。
        if ($env:MVN_OFFLINE) { $mvnArgs = @('-o', '-q', 'clean', 'package', '-DskipTests') }
        else { $mvnArgs = @('-q', 'clean', 'package', '-DskipTests') }
        & mvn @mvnArgs
        if ($LASTEXITCODE -ne 0) { throw "mvn 打包失败（退出码 $LASTEXITCODE）" }
    } finally {
        Pop-Location
    }
    New-Item -ItemType Directory -Force -Path $appDir | Out-Null
    $jar = Get-ChildItem (Join-Path $backend 'target') -Filter 'soartv-backend-*.jar' |
        Where-Object { $_.Name -notmatch 'sources|javadoc' } |
        Select-Object -First 1
    if (-not $jar) { throw '没有找到 target\soartv-backend-*.jar' }
    Copy-Item $jar.FullName (Join-Path $appDir 'soartv-backend.jar') -Force
    Write-Host "    后端 jar: $([math]::Round($jar.Length / 1MB, 1)) MB"
}

$runtimeJava = Join-Path $runtimeDir 'bin\java.exe'
if (-not (Test-Path $runtimeJava)) {
    Write-Host '==> 2/4 裁剪 Java 运行时（jlink，约 55MB）'
    if (Test-Path $runtimeDir) { Remove-Item $runtimeDir -Recurse -Force }
    & (Join-Path $jdk 'bin\jlink.exe') `
        --module-path (Join-Path $jdk 'jmods') `
        --add-modules ($modules -join ',') `
        --strip-debug --no-header-files --no-man-pages --compress zip-6 `
        --output $runtimeDir
    if ($LASTEXITCODE -ne 0) { throw "jlink 失败（退出码 $LASTEXITCODE）" }
} else {
    Write-Host "==> 2/4 复用已有运行时 $runtimeDir"
}

Write-Host '==> 3/4 构建前端产物（同时复制一份给后端，供局域网里的浏览器访问）'
Push-Location $frontend
try {
    & npm run build
    if ($LASTEXITCODE -ne 0) { throw "前端构建失败（退出码 $LASTEXITCODE）" }
} finally {
    Pop-Location
}
# 写入构建版本信息：桌面端启动时用它和热更目录比 builtAt，
# 缺了这份文件会被判成「内置页面更旧」，于是永远加载 ui-update 里的旧包
$manifestPath = Join-Path $root 'deploy\update\manifest.json'
$uiVersion = '1.0.0'
if (Test-Path $manifestPath) {
    try {
        $uiVersion = (Get-Content $manifestPath -Raw | ConvertFrom-Json).version
        if (-not $uiVersion) { $uiVersion = '1.0.0' }
    } catch { $uiVersion = '1.0.0' }
}
$builtAt = (Get-Date).ToUniversalTime().ToString('yyyy-MM-ddTHH:mm:ssZ')
$versionJson = @{ version = $uiVersion; builtAt = $builtAt } | ConvertTo-Json -Compress
Set-Content -Path (Join-Path $frontend 'dist\version.json') -Value $versionJson -Encoding UTF8 -NoNewline

if (Test-Path $webuiDir) { Remove-Item $webuiDir -Recurse -Force }
Copy-Item (Join-Path $frontend 'dist') $webuiDir -Recurse

Write-Host '==> 4/4 tauri build（首次会编译 Rust 依赖，慢几分钟）'
Push-Location $frontend
try {
    & npx tauri build --bundles nsis
    if ($LASTEXITCODE -ne 0) { throw "tauri build 失败（退出码 $LASTEXITCODE）" }
} finally {
    Pop-Location
}

Write-Host ''
Write-Host '完成：'
$bundleDir = Join-Path $tauriDir 'target\release\bundle'
Get-ChildItem (Join-Path $bundleDir 'nsis') -Filter '*.exe' -ErrorAction SilentlyContinue |
    ForEach-Object { Write-Host ("  " + $_.FullName + "  (" + [math]::Round($_.Length / 1MB, 1) + " MB)") }
$exe = Join-Path $bundleDir 'release\SoarTV.exe'
if (Test-Path $exe) { Write-Host ("  免安装可执行：" + $exe) }
