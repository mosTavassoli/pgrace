<#
Stages only the reviewed trusted-runner rehearsal scripts. No server is started.
The SHA-256 argument must come from the trusted gate's original, verified bundle.
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory)]
    [ValidatePattern('^[0-9a-f]{64}$', Options = 'None')]
    [string]$ApprovedFixtureSha,
    [Parameter(Mandatory)]
    [string]$OutputDir
)

$ErrorActionPreference = 'Stop'
$out = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($OutputDir)
if (Test-Path -LiteralPath $out) { throw "Use a new output directory: $out already exists." }
[void](New-Item -ItemType Directory -Path $out)
$work = Join-Path $out 'build'
$serve = Join-Path $out 'serve'
[void](New-Item -ItemType Directory -Path $work, $serve)

$utf8 = [Text.UTF8Encoding]::new($false)
foreach ($file in @('start.sh', 'run.sh', 'verify-fixture.py')) {
    $src = Join-Path $PSScriptRoot $file
    [IO.File]::WriteAllText((Join-Path $work $file), [IO.File]::ReadAllText($src).Replace("`r`n", "`n"), $utf8)
}
[IO.File]::WriteAllText((Join-Path $work 'fixture.sha256'), "$ApprovedFixtureSha`n", $utf8)
$contents = @('start.sh', 'run.sh', 'verify-fixture.py', 'fixture.sha256')
$manifest = ($contents | ForEach-Object {
    $sha = (Get-FileHash -LiteralPath (Join-Path $work $_) -Algorithm SHA256).Hash.ToLowerInvariant()
    "$sha  $_`n"
}) -join ''
[IO.File]::WriteAllText((Join-Path $work 'SHA256SUMS'), $manifest, $utf8)

$bundle = Join-Path $serve 'r.tgz'
tar -czf $bundle -C $work start.sh run.sh verify-fixture.py fixture.sha256 SHA256SUMS
if ($LASTEXITCODE -ne 0) { throw 'Cannot build trusted runner bundle.' }
$sha = (Get-FileHash -LiteralPath $bundle -Algorithm SHA256).Hash.ToLowerInvariant()
"Bundle SHA-256: $sha"
"Serve folder (only the bundle): $serve"
