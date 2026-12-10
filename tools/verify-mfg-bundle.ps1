param([Parameter(Mandatory=$true)][string]$Directory)
$ErrorActionPreference='Stop'
$pins=@{
 'RTX40MFG.asi'='FB03C9E287C3ADC052F4202AB3218EEDA05B1E572CC4BDF1A4D3E0ED32B48B1C'
 'RTX40MFGCore.dll'='9AE8702ACE7BEDC13DC050B8FC6ACBB09EE81FCA8B04F35B1C68F6910C852808'
}
foreach($name in $pins.Keys){
 $path=Join-Path $Directory $name
 if((Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash -ne $pins[$name]){throw "Pinned community component mismatch: $name"}
}
'Pinned ASI/Core verified. Actual generation still requires runtime and presentation checks.'
