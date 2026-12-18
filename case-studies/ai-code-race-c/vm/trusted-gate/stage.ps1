<#
Builds a trusted-gate-only archive. This does not start a server or change the VM.
Run on the Windows Hyper-V host with Git and tar on PATH.
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory)]
    [string]$OutputDir,
    [Parameter(Mandatory)]
    [string]$FixtureCommit
)

$ErrorActionPreference = 'Stop'
$case = 'case-studies/ai-code-race-c'
$recipe = Join-Path $PSScriptRoot 'run.sh'
$repo = (git -C $PSScriptRoot rev-parse --show-toplevel)
if ($LASTEXITCODE -ne 0) { throw 'Cannot find the pgrace checkout.' }
$revision = (git -C $repo rev-parse --verify --end-of-options "$FixtureCommit^{commit}")
if ($LASTEXITCODE -ne 0 -or $revision -cnotmatch '^[0-9a-f]{40,64}$') { throw 'Invalid fixture commit.' }
if ($revision -cne 'f902924bc8f531c86f883b046d2c54847f0113e5') {
    throw 'Only the reviewed trusted-gate fixture f902924 is allowed.'
}

# The gate needs the skeleton source, but not the request or the model attachment.
$paths = @("$case/pom.xml", "$case/prompt/pom.xml", "$case/prompt/src", "$case/src/test/java", "$case/controls")
$tree = @(git -C $repo ls-tree -r --full-tree $revision -- @paths)
if ($LASTEXITCODE -ne 0 -or $tree.Count -eq 0) { throw 'Cannot inspect the fixture tree.' }
foreach ($line in $tree) {
    if ($line -cnotmatch "^100(644|755) blob [0-9a-f]+`t(.+)$") { throw 'Fixture must contain only regular tracked files.' }
    $file = $Matches[2]
    if ($file -match '(?i)(^|/)(samples?|answers?|collected|evidence|target|REQUEST\.txt|PROMPT\.txt)(/|$)') {
        throw "Unexpected fixture file: $file"
    }
}

$out = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($OutputDir)
if (Test-Path -LiteralPath $out) { throw "Use a new output directory: $out already exists." }
[void](New-Item -ItemType Directory -Path $out)
$work = Join-Path $out 'build'
$serve = Join-Path $out 'serve'
[void](New-Item -ItemType Directory -Path $work, $serve)

$fixture = Join-Path $work 'fixture.tar.gz'
git -C $repo archive --format=tar.gz -o $fixture $revision -- @paths
if ($LASTEXITCODE -ne 0) { throw 'git archive failed.' }
$entries = @(tar -tzf $fixture)
if ($LASTEXITCODE -ne 0) { throw 'Cannot list fixture archive.' }
foreach ($required in @("$case/pom.xml", "$case/controls/BookingService.java",
    "$case/prompt/src/main/resources/schema.sql", "$case/src/test/java/booking/harness/BookingGateTest.java")) {
    if ($entries -cnotcontains $required) { throw "Fixture lacks $required" }
}
if ($entries -match '(?i)(^|/)(samples?|answers?|collected|evidence|target|vm|REQUEST\.txt|PROMPT\.txt)(/|$)') {
    throw 'Unexpected content in fixture archive.'
}

$utf8 = [Text.UTF8Encoding]::new($false)
[IO.File]::WriteAllText((Join-Path $work 'run.sh'), [IO.File]::ReadAllText($recipe).Replace("`r`n", "`n"), $utf8)
[IO.File]::WriteAllText((Join-Path $work 'fixture.commit'), "$revision`n", $utf8)
$contents = @('run.sh', 'fixture.commit', 'fixture.tar.gz')
$manifest = ($contents | ForEach-Object {
    $sha = (Get-FileHash -LiteralPath (Join-Path $work $_) -Algorithm SHA256).Hash.ToLowerInvariant()
    "$sha  $_`n"
}) -join ''
[IO.File]::WriteAllText((Join-Path $work 'SHA256SUMS'), $manifest, $utf8)

$bundle = Join-Path $serve 'armc-trusted-gate.tar.gz'
tar -czf $bundle -C $work run.sh fixture.commit fixture.tar.gz SHA256SUMS
if ($LASTEXITCODE -ne 0) { throw 'Cannot build gate bundle.' }
$sha = (Get-FileHash -LiteralPath $bundle -Algorithm SHA256).Hash.ToLowerInvariant()
"Fixture commit: $revision"
"Bundle SHA-256: $sha"
"Serve folder (only the bundle): $serve"
