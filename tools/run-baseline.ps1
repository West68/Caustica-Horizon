param([Parameter(Mandatory=$true)][string]$Jar,[string]$Name='original-clean',[switch]$Compatibility,[string]$CompatMods='both',[string]$ExtraJvm='',[ValidateSet('1080p-performance','1440p-ultra','1080p-native')][string]$Mode='1080p-performance',[int]$Bounces=0)
$ErrorActionPreference='Stop'
$root=Split-Path $PSScriptRoot -Parent
$source='C:/MINECRAFT/Minecraft_Game/.minecraft/versions/26.2 vulkan 光追'
$run=Join-Path $root "test-instances/$Name"
if((Test-Path -LiteralPath (Join-Path $run 'logs/latest.log')) -or (Test-Path -LiteralPath (Join-Path $run 'evidence/test-status.json'))){throw 'Use a new run name; preserve previous evidence'}
$launch=Get-Content (Join-Path $root 'build/installed-client-launch.json') -Raw | ConvertFrom-Json
function Write-Utf8([string]$p,[string]$text){[IO.File]::WriteAllText($p,$text,(New-Object System.Text.UTF8Encoding($false)))}
foreach($part in @('mods','resourcepacks','saves','evidence')){New-Item -ItemType Directory -Force (Join-Path $run $part)|Out-Null}
Copy-Item -LiteralPath $Jar -Destination (Join-Path $run 'mods/caustica-tested.jar')
Copy-Item -LiteralPath (Join-Path $source 'mods/fabric-api-0.160.0+26.2.jar') -Destination (Join-Path $run 'mods')
foreach($testApi in @($launch.classpath | Where-Object {$_ -match 'fabric-client-gametest-api-v1.*jar$'})){Copy-Item -LiteralPath $testApi -Destination (Join-Path $run 'mods')}
$pack=Get-ChildItem -LiteralPath (Join-Path $source 'resourcepacks') -File | Where-Object {$_.Name -like '*v5003*'} | Select-Object -First 1
if(!$pack){throw 'Verified LabPBR pack missing'}
if(!(Test-Path -LiteralPath (Join-Path $run ('resourcepacks/'+$pack.Name)))){Copy-Item -LiteralPath $pack.FullName -Destination (Join-Path $run 'resourcepacks')}
$packs=@('vanilla',('file/'+$pack.Name))
if($Compatibility){
 $compatList=if($CompatMods -eq 'continuity'){@('continuity-3.0.1+26.2.jar')}elseif($CompatMods -eq 'punchy'){@('punchy-2.8e-fabric-26.2.jar')}else{@('punchy-2.8e-fabric-26.2.jar','continuity-3.0.1+26.2.jar')}
 foreach($mod in $compatList){Copy-Item -LiteralPath (Join-Path $source "mods/$mod") -Destination (Join-Path $run 'mods')}
 $packs=@('vanilla')
 if($CompatMods -in @('both','punchy')){$packs+='punchy:punchy'}
 if($CompatMods -in @('both','continuity')){$packs+=@('continuity:default','continuity:glass_pane_culling_fix')}
 $packs+=('file/'+$pack.Name)
}
if(!(Test-Path -LiteralPath (Join-Path $run 'saves/CE-benchmark'))){Copy-Item -LiteralPath (Join-Path $source 'saves/新的世界') -Destination (Join-Path $run 'saves/CE-benchmark') -Recurse}
$overrides=[ordered]@{'resourcePacks'=($packs|ConvertTo-Json -Compress);'enableVsync'='false';'framerateLimit'='260';'maxFps'='260';'renderDistance'='8';'simulationDistance'='5';'mipmapLevels'='4';'fov'='0.0';'inactivityFpsLimit'='"minimized"';'overrideWidth'='0';'overrideHeight'='0'}
$template=Join-Path $root 'tools/options-compat-template.txt'
if($Compatibility -and (Test-Path -LiteralPath $template)){
 # Mods such as Punchy register keybinds; Fabric's restoreDefaultGameOptions NPEs when the seeded
 # options.txt lacks those entries, so seed the full game-written template and only override the
 # settings this harness controls.
 $lines=New-Object System.Collections.Generic.List[string]; $seen=@{}
 foreach($l in (Get-Content -LiteralPath $template -Encoding UTF8)){
  $k=($l -split ':',2)[0]
  if($overrides.Contains($k)){ if(-not $seen[$k]){ $lines.Add($k+':'+$overrides[$k]);$seen[$k]=$true } } else { $lines.Add($l) }
 }
 foreach($k in $overrides.Keys){ if(-not $seen[$k]){ $lines.Add($k+':'+$overrides[$k]) } }
 Write-Utf8 (Join-Path $run 'options.txt') ($lines -join "`n")
} else {
 Write-Utf8 (Join-Path $run 'options.txt') ((@(('resourcePacks:'+($packs|ConvertTo-Json -Compress)), 'enableVsync:false','framerateLimit:260','renderDistance:8','simulationDistance:5','mipmapLevels:4','fov:0.0','inactivityFpsLimit:"minimized"')) -join "`n")
}
$jdk='C:/Program Files/Eclipse Adoptium/jdk-25.0.4.101-hotspot/bin'
& "$jdk/jar.exe" --create --file (Join-Path $run 'mods/ce-test-harness.jar') -C $launch.testOutputs[0] . -C $launch.testOutputs[1] .
if($LASTEXITCODE){throw 'Cannot package independent test harness'}
$loader='C:/MINECRAFT/Minecraft_Game/.minecraft/libraries/net/fabricmc/fabric-loader/0.19.5/fabric-loader-0.19.5.jar'
$cp=@($launch.classpath|Where-Object {$_ -notin $launch.mainOutputs -and $_ -notin $launch.testOutputs -and $_ -notmatch 'net.fabricmc.fabric-api|fabric-loader|dev-launch-injector|minecraft-merged'})+@($loader,$launch.minecraftClient)
$sha=(Get-FileHash -LiteralPath $Jar -Algorithm SHA256).Hash
$proof=Join-Path $run 'evidence'
$width=if($Mode -eq '1440p-ultra'){2560}else{1920};$height=if($Mode -eq '1440p-ultra'){1440}else{1080}
$argsList=@("-Dce.mode=$Mode",'--enable-native-access=ALL-UNNAMED','-Xss16m','-Xmx4G','-XX:+UseZGC','-Dfabric.development=false','-Dfabric.client.gametest=true','-Dfabric.client.gametest.modid=caustica-enhanced-tests',"-Dce.evidence=$proof","-Dce.expectedSha=$sha",'-Dcaustica.rt.fg=false','-Dcaustica.rt.fg.mode=off','-Dcaustica.rt.hdr=false','-Dcaustica.rt.frameStats=false','-classpath',($cp -join ';'),'net.fabricmc.loader.impl.launch.knot.KnotClient','--username','EnhancedTest','--version','26.2','--accessToken','0','--gameDir',$run,'--assetsDir','C:/MINECRAFT/Minecraft_Game/.minecraft/assets','--assetIndex','32','--graphicsBackend','VULKAN','--width',"$width",'--height',"$height")
if($Bounces -gt 0){$argsList=@("-Dcaustica.rt.maxBounces=$Bounces")+$argsList}
if($ExtraJvm){$argsList=@($ExtraJvm -split '\s+')+$argsList}
$argfile=Join-Path $run 'launch.args';Write-Utf8 $argfile (($argsList|ForEach-Object {'"'+$_.Replace('\','/').Replace('"','\"')+'"'}) -join "`n")
$process=Start-Process "$jdk/java.exe" -ArgumentList "@`"$argfile`"" -WorkingDirectory $run -WindowStyle Hidden -PassThru -RedirectStandardOutput (Join-Path $proof 'stdout.log') -RedirectStandardError (Join-Path $proof 'stderr.log')
$timer=[Diagnostics.Stopwatch]::StartNew();$samples=@('timestamp,name,memory.used MiB,memory.free MiB,utilization.gpu %,power.draw W,temperature.gpu C,clocks.gr MHz')
while(!$process.HasExited -and $timer.Elapsed.TotalSeconds -lt 600){
 $sample=& nvidia-smi --query-gpu=timestamp,name,memory.used,memory.free,utilization.gpu,power.draw,temperature.gpu,clocks.gr --format=csv,noheader,nounits 2>$null
 if($LASTEXITCODE -eq 0){$samples+=$sample};Start-Sleep -Milliseconds 1000;$process.Refresh()
}
$timedOut=!$process.HasExited
if($timedOut){Stop-Process -Id $process.Id;$process.WaitForExit()}
$process.Refresh();Write-Utf8 (Join-Path $proof 'gpu-samples.csv') ($samples -join "`n")
$status=@{Jar=(Resolve-Path -LiteralPath $Jar).Path;SHA256=$sha;ExitCode=$process.ExitCode;TimedOut=$timedOut;Seconds=$timer.Elapsed.TotalSeconds;Compatibility=[bool]$Compatibility;GameDir=$run;FG=$false;Java="$jdk/java.exe";CompletedUTC=[DateTime]::UtcNow.ToString('o')}
Write-Utf8 (Join-Path $proof 'test-status.json') ($status|ConvertTo-Json)
$status|ConvertTo-Json
exit $process.ExitCode
