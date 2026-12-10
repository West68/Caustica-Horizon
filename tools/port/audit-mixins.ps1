# 全量 Mixin 审计：对每个版本同时审 caustica.mixins.json 与 caustica.dev.mixins.json，并严格校验注入器 handler 描述符。
# 用法：powershell -File tools/port/audit-mixins.ps1 [-Versions 26.2,26.3,26.4]
# 前置：已执行 :<ver>:compileJava 与 :<ver>:processResources。任一版本有问题或缺少配置则退出码为 1。
param([string[]]$Versions = @('26.2', '26.3', '26.4'))
$ErrorActionPreference = 'Stop'
$root = Resolve-Path (Join-Path $PSScriptRoot '..\..')
$gh = Join-Path $env:USERPROFILE '.gradle\caches'
$jdk = if ($env:JAVA_HOME) { $env:JAVA_HOME } else { 'C:\Program Files\Eclipse Adoptium\jdk-25.0.4.101-hotspot' }
$asm = (Get-ChildItem "$gh\modules-2" -Recurse -Filter 'asm-9*.jar' | ? Name -Match '^asm-9[\d.]*\.jar$' | Select -First 1).FullName
$asmTree = (Get-ChildItem "$gh\modules-2" -Recurse -Filter 'asm-tree-9*.jar' | ? Name -Match '^asm-tree-9[\d.]*\.jar$' | Select -First 1).FullName
$out = Join-Path $root 'build\mixin-audit'
New-Item -ItemType Directory -Force $out | Out-Null
& "$jdk\bin\javac.exe" -cp "$asm;$asmTree" -d $out "$root\tools\port\MixinAudit.java"
if ($LASTEXITCODE) { throw 'javac MixinAudit failed' }
$bad = 0
foreach ($v in $Versions) {
    $b = "$root\versions\$v\build"
    $cfgs = @('caustica.mixins.json', 'caustica.dev.mixins.json') | % { "$b\resources\main\$_" }
    $missing = $false
    foreach ($c in $cfgs) { if (!(Test-Path $c)) { Write-Host "[$v] 缺少配置 $c"; $missing = $true } }
    if ($missing) { $bad++; continue }
    $mc = "$gh\fabric-loom\minecraftMaven\net\minecraft\minecraft-merged-deobf\$v\minecraft-merged-deobf-$v.jar"
    $libs = Get-ChildItem "$gh\modules-2" -Recurse -Filter '*.jar' |
        ? { $_.Name -match "^fabric-api-.*\+$v\.jar$" -or $_.Name -match '^(lwjgl.*|sdl|mixinextras.*|sponge-mixin.*|fabric-loader.*)\.jar$' } |
        ? { $_.Name -notmatch 'natives|sources|javadoc' } | % FullName
    Write-Host "=== $v ==="
    & "$jdk\bin\java.exe" -cp "$out;$asm;$asmTree" MixinAudit "$b\classes\java\main" @cfgs '--' $mc @libs
    if ($LASTEXITCODE) { $bad++ }
}
if ($bad) { Write-Host "审计失败: $bad"; exit 1 }
Write-Host '全部版本 0 问题'
