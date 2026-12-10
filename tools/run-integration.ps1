param([Parameter(Mandatory=$true)][string]$Jar,[Parameter(Mandatory=$true)][string]$Name,[ValidateSet('1080p-performance','1440p-ultra')][string]$Mode='1080p-performance',[string]$ReplicaName='user-replica',[switch]$Validation,[switch]$SyncValidation,[switch]$GpuAssisted,[switch]$NoImplicitLayers,[int]$Bounces=4,[string]$ExtraJvm='',[int]$TimeoutSeconds=600,[string]$JavaHome='C:/Program Files/Eclipse Adoptium/jdk-25.0.4.101-hotspot/bin',[switch]$Visible,[string]$PresentMon='')
$ErrorActionPreference='Stop'
if($SyncValidation -or $GpuAssisted){$Validation=$true}
$root=Split-Path $PSScriptRoot -Parent
$run=Join-Path $root ('test-instances/'+$ReplicaName)
$busy=Get-CimInstance Win32_Process | Where-Object {$_.Name -match '^javaw?\.exe$' -and ($_.CommandLine -replace '\\','/') -like '*test-instances/*'}
if($busy){throw 'Replica is already running'}
# Stop only orphaned sessions created by this test suite; never touch live collectors or other traces.
$collectors=@(Get-CimInstance Win32_Process | Where-Object {$_.Name -like 'PresentMon*.exe'})
$orphanTraceCleanup=@()
foreach($line in @(& logman query -ets 2>$null)) {
 if($line -match '^\s*(CE-\S+)\s+Trace\s+Running') {
  $traceName=$Matches[1]
  if(!($collectors | Where-Object {$_.CommandLine -like "*$traceName*"})) {
   & logman stop $traceName -ets | Out-Null
   $orphanTraceCleanup+=@{Session=$traceName;ExitCode=$LASTEXITCODE}
  }
 }
}
$launch=Get-Content (Join-Path $root 'build/installed-client-launch.json') -Raw | ConvertFrom-Json
if($ExtraJvm -match 'ce.nativeFgRegression=true') {
 $harnessClass=Join-Path $launch.testOutputs[0] 'dev/comfyfluffy/caustica/enhanced/test/NativeFgRegression.class'
 $harnessSource=Join-Path $root 'src/gametest/java/dev/comfyfluffy/caustica/enhanced/test/NativeFgRegression.java'
 if(!(Test-Path -LiteralPath $harnessClass) -or (Get-Item $harnessClass).LastWriteTimeUtc -lt (Get-Item $harnessSource).LastWriteTimeUtc){throw 'Regression harness is missing or stale; run compileGametestJava before launching'}
}

function Write-Utf8([string]$p,[string]$text){[IO.File]::WriteAllText($p,$text,(New-Object System.Text.UTF8Encoding($false)))}
$backup=Join-Path $root ('backups/integration/'+$Name)
if(Test-Path -LiteralPath $backup){throw 'Backup name already used'}
New-Item -ItemType Directory -Force $backup | Out-Null
foreach($rel in @('mods/caustica-tested.jar','options.txt','config/caustica.toml')){if(Test-Path -LiteralPath (Join-Path $run $rel)){Copy-Item -LiteralPath (Join-Path $run $rel) -Destination $backup}}
Copy-Item -LiteralPath $Jar -Destination (Join-Path $run 'mods/caustica-tested.jar')
$normalClient=$ExtraJvm -match 'ce.normalClient=true|ce.deviceLostSmoke=true|ce.compatSmoke=true|ce.nativeFgRegression=true'
if($normalClient){
 foreach($oldApi in @(Get-ChildItem -LiteralPath (Join-Path $run 'mods') -Filter 'fabric-client-gametest-api-v1*.jar')){Move-Item -LiteralPath $oldApi.FullName -Destination (Join-Path $backup $oldApi.Name)}
}else{foreach($testApi in @($launch.classpath | Where-Object {$_ -match 'fabric-client-gametest-api-v1.*jar$'})){Copy-Item -LiteralPath $testApi -Destination (Join-Path $run 'mods')}}
if(!(Test-Path -LiteralPath (Join-Path $run 'saves/CE-work-fixture'))){Copy-Item -LiteralPath (Join-Path $run 'saves/CE-benchmark') -Destination (Join-Path $run 'saves/CE-work-fixture') -Recurse}
$jdk=(Resolve-Path -LiteralPath $JavaHome).Path
if(Test-Path -LiteralPath (Join-Path $jdk 'bin/javaw.exe')){$jdk=Join-Path $jdk 'bin'}
if(!(Test-Path -LiteralPath (Join-Path $jdk 'javaw.exe'))){throw "Java runtime lacks javaw.exe: $jdk"}
$harnessResources=$launch.testOutputs[1]
if($normalClient){
 $harnessResources=Join-Path $backup 'normal-harness-resources';New-Item -ItemType Directory -Force $harnessResources | Out-Null
 Get-ChildItem -LiteralPath $launch.testOutputs[1] | Copy-Item -Destination $harnessResources -Recurse
 $descriptor=Get-Content (Join-Path $harnessResources 'fabric.mod.json') -Raw | ConvertFrom-Json
 $descriptor.entrypoints.PSObject.Properties.Remove('fabric-client-gametest')
 Write-Utf8 (Join-Path $harnessResources 'fabric.mod.json') ($descriptor|ConvertTo-Json -Depth 8)
}
& "$jdk/jar.exe" --create --file (Join-Path $run 'mods/ce-test-harness.jar') -C $launch.testOutputs[0] . -C $harnessResources .
if($LASTEXITCODE){throw 'Cannot package independent test harness'}
$loader='C:/MINECRAFT/Minecraft_Game/.minecraft/libraries/net/fabricmc/fabric-loader/0.19.5/fabric-loader-0.19.5.jar'
$cp=@($launch.classpath|Where-Object {$_ -notin $launch.mainOutputs -and $_ -notin $launch.testOutputs -and $_ -notmatch 'net.fabricmc.fabric-api|fabric-loader|dev-launch-injector|minecraft-merged'})+@($loader,$launch.minecraftClient)
$sha=(Get-FileHash -LiteralPath $Jar -Algorithm SHA256).Hash
$proof=Join-Path $root ('reports/integration/'+$Name); New-Item -ItemType Directory -Force $proof | Out-Null
if(Test-Path -LiteralPath (Join-Path $proof 'test-status.json')){throw 'Evidence name already used'}
Write-Utf8 (Join-Path $proof 'orphan-trace-cleanup.json') (ConvertTo-Json -InputObject @($orphanTraceCleanup))
$width=if($Mode -eq '1440p-ultra'){2560}else{1920};$height=if($Mode -eq '1440p-ultra'){1440}else{1080}
$argsList=@("-Dce.mode=$Mode",'-Dce.integration=true','-Dcaustica.enhanced.profile=true','--enable-native-access=ALL-UNNAMED','-Xss16m','-Xmx4G','-XX:+UseZGC','-Dfabric.development=false','-Dfabric.client.gametest=true','-Dfabric.client.gametest.modid=caustica-enhanced-tests',"-Dce.evidence=$proof","-Dce.expectedSha=$sha",'-Dcaustica.rt.fg=false','-Dcaustica.rt.fg.mode=off','-Dcaustica.rt.hdr=false','-Dcaustica.rt.frameStats=false','-classpath',($cp -join ';'),'net.fabricmc.loader.impl.launch.knot.KnotClient','--username','EnhancedTest','--version','26.2','--accessToken','0','--gameDir',$run,'--assetsDir','C:/MINECRAFT/Minecraft_Game/.minecraft/assets','--assetIndex','32','--graphicsBackend','VULKAN','--width',"$width",'--height',"$height")
if($Bounces -gt 0){$argsList=@("-Dcaustica.rt.maxBounces=$Bounces")+$argsList}
if($ExtraJvm){
 # Explicit experiment properties must come AFTER defaults (the JVM keeps the final -D value).
 $mainArgs=[Array]::IndexOf($argsList,'-classpath')
 $argsList=@($argsList[0..($mainArgs-1)])+@($ExtraJvm -split '\s+')+@($argsList[$mainArgs..($argsList.Count-1)])
}
$seedOptions=$ExtraJvm -match 'ce.seedOptions=true'
if($seedOptions -or $ExtraJvm -match 'ce.normalClient=true|ce.deviceLostSmoke=true|ce.compatSmoke=true|ce.nativeFgRegression=true'){$argsList=@($argsList | Where-Object {$_ -notlike '-Dfabric.client.gametest*'})}
$argfile=Join-Path $run 'launch.args';Write-Utf8 $argfile (($argsList|ForEach-Object {'"'+$_.Replace('\','/').Replace('"','\"')+'"'}) -join "`n")
Copy-Item -LiteralPath $argfile -Destination (Join-Path $proof 'launch.args')
Get-ChildItem -LiteralPath (Join-Path $run 'mods') -File | Select-Object Name,Length | ConvertTo-Json | ForEach-Object { Write-Utf8 (Join-Path $proof 'mod-inventory.json') $_ }
$childOptions=@{}
if($Validation){$childOptions.Environment=@{VK_INSTANCE_LAYERS='VK_LAYER_KHRONOS_validation';VK_LAYER_PATH='C:/VulkanSDK/1.4.357.0/Bin';VK_LAYER_GPUAV_ENABLE='1';VK_LAYER_DUPLICATE_MESSAGE_LIMIT='3'}}
if($SyncValidation){
 Write-Utf8 (Join-Path $proof 'vk_layer_settings.txt') "khronos_validation.validate_sync = true`nkhronos_validation.syncval_submit_time_validation = true`nkhronos_validation.gpuav_enable = false`n"
 $childOptions.Environment.VK_LAYER_SETTINGS_PATH=$proof
 $childOptions.Environment.VK_LAYER_GPUAV_ENABLE='0'
 $childOptions.Environment.VK_LAYER_VALIDATE_SYNC='1'
}

if($GpuAssisted){
 # This run is diagnostic instrumentation, never an ordinary FPS comparison.
 $settings="khronos_validation.validate_sync = $($SyncValidation.IsPresent.ToString().ToLowerInvariant())`nkhronos_validation.syncval_submit_time_validation = true`nkhronos_validation.gpuav_enable = true`nkhronos_validation.gpuav_buffer_address_oob = true`nkhronos_validation.gpuav_shader_instrumentation = true`n"
 Write-Utf8 (Join-Path $proof 'vk_layer_settings.txt') $settings
 $childOptions.Environment.VK_LAYER_SETTINGS_PATH=$proof
 $childOptions.Environment.VK_LAYER_GPUAV_ENABLE='1'
 $childOptions.Environment.VK_LAYER_GPUAV_MAX_INDICES_COUNT='65536'
}
if($NoImplicitLayers){if(!$childOptions.Environment){$childOptions.Environment=@{}};$childOptions.Environment.VK_LOADER_LAYERS_DISABLE='~implicit~'}
$windowStyle=if($Visible){'Normal'}else{'Hidden'}
# Direct OS file handles avoid render-thread stalls on PowerShell's redirected-output pipe.
$gameSpec=@{executable="$jdk/javaw.exe";arguments=@("@$argfile");cwd=$run;stdout=(Join-Path $proof 'stdout.log');stderr=(Join-Path $proof 'stderr.log');environment=@{}}
if($childOptions.Environment){$gameSpec.environment=$childOptions.Environment}
Write-Utf8 (Join-Path $proof 'game-process-spec.json') ($gameSpec|ConvertTo-Json -Depth 5)
$gameProcessId=& python (Join-Path $PSScriptRoot 'start-captured-process.py') (Join-Path $proof 'game-process-spec.json')
if($LASTEXITCODE -ne 0){throw 'Cannot start isolated client'}
$process=Get-Process -Id ([int]$gameProcessId)
[void]$process.Handle

Write-Utf8 (Join-Path $proof 'process.json') (@{ProcessId=$process.Id;GameDir=$run;StartedUTC=[DateTime]::UtcNow.ToString('o')}|ConvertTo-Json)
if(!('CEForegroundProbe' -as [type])){Add-Type -TypeDefinition 'using System; using System.Runtime.InteropServices; public static class CEForegroundProbe { [DllImport("user32.dll")] public static extern IntPtr GetForegroundWindow(); [DllImport("user32.dll")] public static extern uint GetWindowThreadProcessId(IntPtr h, out uint pid); }'}
$presentProcess=$null
if($PresentMon){
 $presentSpec=@{executable=(Resolve-Path -LiteralPath $PresentMon).Path;arguments=@('--process_id',"$($process.Id)",'--session_name',"CE-$Name",'--timed',"$TimeoutSeconds",'--terminate_after_timed','--no_console_stats','--v1_metrics','--qpc_time_ms','--output_file',(Join-Path $proof 'presentmon.csv'));cwd=$run;stdout=(Join-Path $proof 'presentmon-stdout.log');stderr=(Join-Path $proof 'presentmon-stderr.log')}
 Write-Utf8 (Join-Path $proof 'presentmon-process-spec.json') ($presentSpec|ConvertTo-Json -Depth 5)
 $collectorId=& python (Join-Path $PSScriptRoot 'start-captured-process.py') (Join-Path $proof 'presentmon-process-spec.json')
 if($LASTEXITCODE -ne 0){throw 'Cannot start PresentMon'}
 $presentProcess=Get-Process -Id ([int]$collectorId)
 [void]$presentProcess.Handle

}
$focusSamples=[Collections.Generic.List[string]]::new();$focusSamples.Add('timestampUtc,foregroundPid,targetForeground')
$nextModules=0.0;$moduleHashes=@{};$forcedAfterCompletion=$false
$processMemory=[Collections.Generic.List[string]]::new();$processMemory.Add('timestampUtc,pid,dedicatedBytes,sharedBytes')
$systemMemory=[Collections.Generic.List[string]]::new();$systemMemory.Add('timestampUtc,availableMBytes,pagesInputPersec,pageReadsPersec,pageFaultsPersec,processWorkingSetBytes,processPrivateBytes')
$timer=[Diagnostics.Stopwatch]::StartNew();$samples=@('timestamp,name,memory.used MiB,memory.free MiB,utilization.gpu %,power.draw W,temperature.gpu C,clocks.gr MHz,clocks.mem MHz,utilization.memory %,pstate,pcie.gen,pcie.width')
while(!$process.HasExited -and $timer.Elapsed.TotalSeconds -lt $TimeoutSeconds){
 # The client can hang in mod shutdown after its evidence is written; stop as soon as the last artifact
 # of the requested stage exists instead of burning the whole timeout.
 if((Test-Path (Join-Path $proof 'run-completed.json')) -or (Test-Path (Join-Path $proof 'completed.json'))){if(!$process.WaitForExit(15000)){$forcedAfterCompletion=$true;Stop-Process -Id $process.Id -Force;$process.WaitForExit()};break}
 if($timer.Elapsed.TotalSeconds -ge $nextModules){
  $nextModules=$timer.Elapsed.TotalSeconds+10
  try {
   $memory=Get-CimInstance Win32_PerfFormattedData_GPUPerformanceCounters_GPUProcessMemory -Filter "Name LIKE 'pid_$($process.Id)_%'" -ErrorAction Stop
   if($memory){$dedicated=($memory|Measure-Object DedicatedUsage -Sum).Sum;$shared=($memory|Measure-Object SharedUsage -Sum).Sum;$processMemory.Add("$([DateTime]::UtcNow.ToString('o')),$($process.Id),$dedicated,$shared")}
  }catch{Write-Utf8 (Join-Path $proof 'process-memory-unavailable.txt') $_.ToString()}
  try {
   $modules=@(Get-Process -Id $process.Id -Module -ErrorAction Stop | ForEach-Object {
    $entry=@{Name=$_.ModuleName;Path=$_.FileName;Version=$_.FileVersionInfo.FileVersion;BaseAddress=$_.BaseAddress.ToInt64();ModuleMemorySize=$_.ModuleMemorySize}
    if($_.ModuleName -match '^(sl\.|nvngx_|streamlinebridge|RTX.*MFG|MFGUnlocker|dinput8)'){
     if(!$moduleHashes.ContainsKey($_.FileName)){$moduleHashes[$_.FileName]=(Get-FileHash -LiteralPath $_.FileName -Algorithm SHA256).Hash}
     $entry.SHA256=$moduleHashes[$_.FileName]
    };$entry
   })
   Write-Utf8 (Join-Path $proof 'loaded-modules.json') ($modules|ConvertTo-Json -Depth 4)
  }catch{Write-Utf8 (Join-Path $proof 'module-enumeration-error.txt') $_.ToString()}
 }
 [uint32]$foregroundPid=0;[void][CEForegroundProbe]::GetWindowThreadProcessId([CEForegroundProbe]::GetForegroundWindow(),[ref]$foregroundPid)
 $focusSamples.Add("$([DateTime]::UtcNow.ToString('o')),$foregroundPid,$($foregroundPid -eq $process.Id)")
 try {
  $osMemory=Get-CimInstance Win32_PerfFormattedData_PerfOS_Memory -ErrorAction Stop
  $liveProcess=Get-Process -Id $process.Id -ErrorAction Stop
  $systemMemory.Add("$([DateTime]::UtcNow.ToString('o')),$($osMemory.AvailableMBytes),$($osMemory.PagesInputPersec),$($osMemory.PageReadsPersec),$($osMemory.PageFaultsPersec),$($liveProcess.WorkingSet64),$($liveProcess.PrivateMemorySize64)")
 }catch{Write-Utf8 (Join-Path $proof 'system-memory-unavailable.txt') $_.ToString()}
 $sample=& nvidia-smi --query-gpu=timestamp,name,memory.used,memory.free,utilization.gpu,power.draw,temperature.gpu,clocks.gr,clocks.mem,utilization.memory,pstate,pcie.link.gen.current,pcie.link.width.current --format=csv,noheader,nounits 2>$null
 if($LASTEXITCODE -eq 0){$samples+=$sample};Start-Sleep -Milliseconds 1000;$process.Refresh()
}
Write-Utf8 (Join-Path $proof 'process-gpu-memory.csv') ($processMemory -join "`n")
Write-Utf8 (Join-Path $proof 'system-memory.csv') ($systemMemory -join "`n")
Write-Utf8 (Join-Path $proof 'foreground-samples.csv') ($focusSamples -join "`n")
$timedOut=!$process.HasExited
if($timedOut){Stop-Process -Id $process.Id;$process.WaitForExit()}
if(Test-Path -LiteralPath (Join-Path $run 'logs/latest.log')){Copy-Item -LiteralPath (Join-Path $run 'logs/latest.log') -Destination (Join-Path $proof 'game.log')}
if($presentProcess -and !$presentProcess.HasExited){
 # ETW may not see process exit without admin process-query access. Stop our named session
 # through PresentMon itself so its buffered CSV is flushed; TerminateProcess loses the evidence.
 & $PresentMon --session_name "CE-$Name" --terminate_existing_session *> (Join-Path $proof 'presentmon-stop.log')
 if(!$presentProcess.WaitForExit(15000)){Write-Utf8 (Join-Path $proof 'presentmon-incomplete.txt') 'Collector did not shut down gracefully; presented FPS unavailable';Stop-Process -Id $presentProcess.Id;$presentProcess.WaitForExit()}
}
if($presentProcess){Write-Utf8 (Join-Path $proof 'presentmon-status.json') (@{ExitCode=$presentProcess.ExitCode;CsvExists=(Test-Path (Join-Path $proof 'presentmon.csv'))}|ConvertTo-Json)}
$process.Refresh();Write-Utf8 (Join-Path $proof 'gpu-samples.csv') ($samples -join "`n")
if(Test-Path -LiteralPath (Join-Path $run 'caustica-streamline/sl.log')){Copy-Item -LiteralPath (Join-Path $run 'caustica-streamline/sl.log') -Destination (Join-Path $proof 'streamline.log')}
$stageFailed=(Test-Path (Join-Path $proof 'regression-failure.txt')) -or (Test-Path (Join-Path $proof 'regression-exception.txt'))
$failureLog=if(Test-Path -LiteralPath (Join-Path $proof 'game.log')){[bool](Select-String -LiteralPath (Join-Path $proof 'game.log') -Pattern 'Client gametests failed|Vulkan device lost|Minecraft has crashed!|5s timeout reached|Caught exception in client loop|Encountered an unexpected exception' -Quiet)}else{$true}
$failureLog=$failureLog -or $stageFailed
$completed=Test-Path -LiteralPath (Join-Path $proof $(if($seedOptions){'options-seeded.json'}else{'run-completed.json'}))
$validationMessages=if(Test-Path -LiteralPath (Join-Path $proof 'game.log')){@(Select-String -LiteralPath (Join-Path $proof 'game.log') -Pattern 'VUID-|Validation Error:|SYNC-HAZARD-|hazard detected').Count}else{0}
$coreFgVerified=$ExtraJvm -notmatch 'ce.nativeFgRegression=true';$transitionsPassed=$completed
if($completed -and $ExtraJvm -match 'ce.nativeFgRegression=true'){$result=Get-Content (Join-Path $proof 'run-completed.json') -Raw|ConvertFrom-Json;$coreFgVerified=[bool]$result.fgRegressionPassed;$transitionsPassed=[bool]$result.transitionChecksPassed}
$status=@{CoreFgVerified=$coreFgVerified;TransitionChecksPassed=$transitionsPassed;Validation=[bool]$Validation;ValidationMessageCount=$validationMessages;SynchronizationValidation=[bool]$SyncValidation;GpuAssisted=[bool]$GpuAssisted;ForcedAfterCompletion=$forcedAfterCompletion;Success=($completed -and $coreFgVerified -and !$failureLog -and !$timedOut -and !$forcedAfterCompletion -and $process.ExitCode -eq 0 -and $validationMessages -eq 0);LogFailure=$failureLog;TestCompleted=$completed;Jar=(Resolve-Path -LiteralPath $Jar).Path;SHA256=$sha;ExitCode=$process.ExitCode;TimedOut=$timedOut;Seconds=$timer.Elapsed.TotalSeconds;Replica=$ReplicaName;InstalledModJars=@(Get-ChildItem -LiteralPath (Join-Path $run 'mods') -Filter '*.jar').Count;GameDir=$run;BaseBenchFg=$false;FgStageRequested=($ExtraJvm -match 'ce.testFg=true|ce.nativeFgRegression=true');Java="$jdk/javaw.exe";CompletedUTC=[DateTime]::UtcNow.ToString('o')}
Write-Utf8 (Join-Path $proof 'test-status.json') ($status|ConvertTo-Json)
$status|ConvertTo-Json
if($failureLog -or !$completed -or !$coreFgVerified -or $validationMessages -ne 0){exit 1}
exit $process.ExitCode
