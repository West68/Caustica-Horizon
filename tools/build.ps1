param([string[]]$Tasks=@('build','exportInstalledClientTest'))
$ErrorActionPreference='Stop'
$root=Split-Path $PSScriptRoot -Parent
$env:JAVA_HOME='C:/Program Files/Eclipse Adoptium/jdk-25.0.4.101-hotspot'
$env:GRADLE_USER_HOME='C:/Users/West68/.gradle'
$env:VULKAN_SDK='C:/VulkanSDK/1.4.357.0'
$env:DLSS_SDK=Join-Path $root 'third_party/original-sdk'
$env:PATH="$env:JAVA_HOME/bin;$env:VULKAN_SDK/Bin;$env:PATH"
Push-Location $root
try { & ./gradlew.bat @('--no-daemon','--offline') @Tasks *> reports/build.log; $code=$LASTEXITCODE; Get-Content reports/build.log -Tail 25; exit $code } finally {Pop-Location}
