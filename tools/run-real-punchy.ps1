param([string]$Instance='compat-punchy-only',[string]$World='CE-benchmark',[int]$Seconds=75,[string]$ExtraJvm='-Dcaustica.enhanced.punchyProbe=true')
$ErrorActionPreference='Stop'
$root=Split-Path $PSScriptRoot -Parent
$jdk='C:/Program Files/Eclipse Adoptium/jdk-25.0.4.101-hotspot/bin'
$run=Join-Path $root "test-instances/$Instance"
$launch=Get-Content (Join-Path $root 'build/installed-client-launch.json') -Raw | ConvertFrom-Json
# Replace the mod under test with the freshly built jar (evidence stays in the instance dir).
$built=Get-ChildItem (Join-Path $root 'build/libs') -Filter '*.jar' | Where-Object { $_.Name -notmatch 'sources|javadoc' } | Sort-Object LastWriteTime -Descending | Select-Object -First 1
Copy-Item -LiteralPath $built.FullName -Destination (Join-Path $run 'mods/caustica-tested.jar') -Force
$loader='C:/MINECRAFT/Minecraft_Game/.minecraft/libraries/net/fabricmc/fabric-loader/0.19.5/fabric-loader-0.19.5.jar'
$cp=@($launch.classpath|Where-Object {$_ -notin $launch.mainOutputs -and $_ -notin $launch.testOutputs -and $_ -notmatch 'net.fabricmc.fabric-api|fabric-loader|dev-launch-injector|minecraft-merged'})+@($loader,$launch.minecraftClient)
$proof=Join-Path $run 'evidence-realclient'
New-Item -ItemType Directory -Force -Path $proof | Out-Null
$argsList=@($ExtraJvm -split '\s+')+@('--enable-native-access=ALL-UNNAMED','-Xss16m','-Xmx4G','-XX:+UseZGC','-Dfabric.development=false','-Dcaustica.rt.fg=false','-Dcaustica.rt.fg.mode=off','-Dcaustica.rt.hdr=false','-Dcaustica.rt.frameStats=false','-classpath',($cp -join ';'),'net.fabricmc.loader.impl.launch.knot.KnotClient','--username','RealProbe','--version','26.2','--accessToken','0','--gameDir',$run,'--assetsDir','C:/MINECRAFT/Minecraft_Game/.minecraft/assets','--assetIndex','32','--graphicsBackend','VULKAN','--width','1920','--height','1080','--quickPlaySingleplayer',$World)
$argfile=Join-Path $proof 'launch.args'
[IO.File]::WriteAllText($argfile,(($argsList|ForEach-Object {'"'+$_.Replace('\','/').Replace('"','\"')+'"'}) -join "`n"),(New-Object System.Text.UTF8Encoding($false)))
echo "launching real client: instance=$Instance world=$World jar=$($built.Name)"
$process=Start-Process "$jdk/java.exe" -ArgumentList "@`"$argfile`"" -WorkingDirectory $run -WindowStyle Hidden -PassThru -RedirectStandardOutput (Join-Path $proof 'stdout.log') -RedirectStandardError (Join-Path $proof 'stderr.log')
Start-Sleep -Seconds $Seconds
if(!$process.HasExited){ echo "still running after ${Seconds}s -> stopping"; $process.Kill() } else { echo "client exited on its own, code=$($process.ExitCode)" }
$log=Join-Path $run 'logs/latest.log'
if(Test-Path $log){ echo "=== punchyProbe lines (last 6) ==="; Get-Content $log | Select-String -Pattern 'punchyProbe' | Select-Object -Last 6 | ForEach-Object { $_.Line.Trim().Substring(0,[Math]::Min(200,$_.Line.Trim().Length)) }; echo "=== world/RT state ==="; Get-Content $log | Select-String -Pattern 'Stopping|DeviceLost|DEVICE_LOST|Joined|quickPlay|ERROR.*Caustica' | Select-Object -Last 5 | ForEach-Object { $_.Line.Trim().Substring(0,[Math]::Min(160,$_.Line.Trim().Length)) } } else { echo "no log at $log" }
