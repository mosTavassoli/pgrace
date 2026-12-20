param([string]$Slot,[string]$Name,[string]$Model,[string]$Msg,[string]$File)
. "$PSScriptRoot\slot-env.ps1" -Slot $Slot
$e="$Slot\evidence"
$env:OPENCODE_PASSWORD=((Select-String -Path "$e\serve.stdout.log" -Pattern '^server password (\S+)').Matches[0].Groups[1].Value)
$S="http://127.0.0.1:47311"
$a=@('run','--server',$S,'--model',$Model,'--agent','arm-c-text','--format','json')
if($File){ $a+=@('--file',$File) }
$a+=$Msg
$t0=[DateTime]::UtcNow.ToString('o')
& opencode @a > "$e\$Name.stdout.json" 2> "$e\$Name.stderr.txt"
$code=$LASTEXITCODE
$t1=[DateTime]::UtcNow.ToString('o')
$cmd="opencode " + (($a | % { if($_ -match '\s'){ '"'+$_+'"' } else { $_ } }) -join ' ')
@{name=$Name;command=$cmd;cwd=(Get-Location).Path;exit=$code;sentUtc=$t0;finishedUtc=$t1} | ConvertTo-Json | Set-Content "$e\$Name.meta.json"
"exit=$code"
Get-Content "$e\$Name.stdout.json" -Raw
"--stderr--"; Get-Content "$e\$Name.stderr.txt" -Raw