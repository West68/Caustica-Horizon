param([switch]$Run)
$ErrorActionPreference='Stop'
$root=Split-Path $PSScriptRoot -Parent
$env:JAVA_HOME='C:/Program Files/Eclipse Adoptium/jdk-25.0.4.101-hotspot'
$env:GRADLE_USER_HOME='C:/Users/West68/.gradle'
$env:ITERATION_REFERENCE_GAME_DIR=Join-Path $root 'test-instances/itrp-reference'
$env:ITERATION_REFERENCE_EVIDENCE=Join-Path $root 'reports/integration/original-reference'
New-Item -ItemType Directory -Force $env:ITERATION_REFERENCE_GAME_DIR,$env:ITERATION_REFERENCE_EVIDENCE | Out-Null
$gradle='C:/Users/West68/.gradle/wrapper/dists/gradle-9.5.0-bin/bvnork1r7n8i6kp5cnkibsc9q/gradle-9.5.0/bin/gradle.bat'
$tasks=if($Run){@('runClientGameTest','-x','downloadAssets')}else{@('compileGametestJava','processGametestResources','configureLaunch','exportReferenceLaunch')}
Push-Location (Join-Path $root 'reference/itrp')
try { & $gradle --offline --no-daemon @tasks *> (Join-Path $env:ITERATION_REFERENCE_EVIDENCE 'build-run.log');$code=$LASTEXITCODE } finally {Pop-Location}
Get-Content (Join-Path $env:ITERATION_REFERENCE_EVIDENCE 'build-run.log') -Tail 16
exit $code
