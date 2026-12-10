param([string]$Name='native2x-ab', [Parameter(Mandatory=$true)][string]$Jar, [switch]$Extended, [switch]$Motion, [switch]$Scene2)
$ErrorActionPreference='Stop'
$root=Split-Path $PSScriptRoot -Parent
$extra='-Dce.nativeFgRegression=true -Dce.backgroundRegression=true -Dce.startFullscreen=true -Dce.measureSeconds=30 -Dcaustica.rt.gpuTimings=true -Dcaustica.rt.fg.streamline=true'
if($Extended){$extra+=' -Dce.extendedFg=true -Dce.soakSeconds=600'}
if($Motion){$extra+=' -Dce.motion=true'}
if($Scene2){$extra+=' -Dce.scene2=true'}
$collector=Join-Path $root 'build/tools/presentmon/PresentMon-2.6.0-x64.exe'
if(!(Test-Path -LiteralPath $collector)){$collector=''}
& (Join-Path $PSScriptRoot 'run-integration.ps1') -Jar $Jar -Name $Name -Mode '1080p-performance' -TimeoutSeconds $(if($Extended){3000}else{900}) -JavaHome (Join-Path $root 'test-runtime/jdk25-clean') -Visible -PresentMon $collector -ExtraJvm $extra
