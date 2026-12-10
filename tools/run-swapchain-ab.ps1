param([int[]]$Images = @(3, 4, 5))
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$jar = Join-Path $root 'release/experimental/Caustica-Enhanced-26.2-fabric-V1.0-swapchain-ab.jar'
foreach ($n in $Images) {
    $name = "sc-$n"
    $log = Join-Path $root ('reports/integration/' + $name + '-driver.log')
    & (Join-Path $PSScriptRoot 'run-integration.ps1') `
        -Jar $jar `
        -Name $name `
        -Mode '1080p-performance' `
        -TimeoutSeconds 900 `
        -ExtraJvm "-Dce.testFg=true -Dce.performanceOnly=true -Dce.skipReadback=true -Dce.quickPerformance=true -Dcaustica.rt.gpuTimings=true -Dcaustica.rt.fg.streamline=true -Dcaustica.rt.fg.swapchainImages=$n" `
        *> $log
}
