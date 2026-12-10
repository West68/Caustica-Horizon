param([string]$Name = 'clean-runtime-1')
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$jar = Join-Path $root 'release/experimental/Caustica-Enhanced-26.2-fabric-V1.0-mfg-controlled-test.jar'
$javaHome = Join-Path $root 'test-runtime/jdk25-clean/bin'
& (Join-Path $PSScriptRoot 'run-integration.ps1') `
    -Jar $jar `
    -Name $Name `
    -Mode '1080p-performance' `
    -TimeoutSeconds 900 `
    -JavaHome $javaHome `
    -ExtraJvm '-Dce.testFg=false -Dce.performanceOnly=true -Dce.skipReadback=true -Dce.quickPerformance=true -Dcaustica.rt.gpuTimings=true' `
    *> (Join-Path $root ('reports/integration/' + $Name + '-driver.log'))
