# 一键构建两端，产物放进 dist。用法：.\build.ps1            两端都构建
#                                     .\build.ps1 -Only server / android
param([ValidateSet('all', 'server', 'android')][string]$Only = 'all')
$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
# 本机的工具路径写在 build.local.ps1（不提交），例如 $env:JAVA_HOME = 'D:\jdk-21'
if (Test-Path "$root\build.local.ps1") { . "$root\build.local.ps1" }
New-Item -ItemType Directory -Force "$root\dist\windows", "$root\dist\android" | Out-Null

function Invoke-Checked([scriptblock]$cmd, [string]$what) {
    & $cmd
    if ($LASTEXITCODE -ne 0) { throw "$what 失败" }
}

if ($Only -ne 'android') {
    Push-Location "$root\server"
    try {
        Invoke-Checked { go test ./... } '电脑端测试'
        Invoke-Checked { go build -trimpath -ldflags '-s -w -H windowsgui' -o "$root\dist\windows\ModuSync.exe" . } '电脑端编译'
    } finally { Pop-Location }
    Copy-Item "$root\server\scripts\firewall.ps1" "$root\dist\windows\firewall.ps1"
    Copy-Item "$root\server\scripts\allow-firewall.bat" "$root\dist\windows\allow-firewall.bat"
}

if ($Only -ne 'server') {
    Push-Location "$root\android"
    try { Invoke-Checked { .\gradlew.bat :app:testDebugUnitTest :app:assembleRelease } '平板端构建' } finally { Pop-Location }
    Copy-Item "$root\android\app\build\outputs\apk\release\app-release.apk" "$root\dist\android\ModuSync.apk"
}
Write-Host '完成，产物在 dist 文件夹。' -ForegroundColor Green
