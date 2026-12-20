param(
    [Parameter(Mandatory = $true)][ValidatePattern('^[0-9a-f]{40}$')][string]$Commit,
    [Parameter(Mandatory = $true)][string]$OutputIso
)
# Read-only UDF ISO for Stage 2: the case study at one committed revision (git archive, tracked files only),
# stage2.sh, verify-fixture.py, sudo-check.sh and SHA256SUMS. Windows only (built-in IMAPI2); nothing is started here.
$ErrorActionPreference = 'Stop'
$out = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($OutputIso)
if ((Test-Path -LiteralPath $out) -or [IO.Path]::GetExtension($out) -ne '.iso') { throw 'Supply a new .iso path.' }
$repo = (git -C $PSScriptRoot rev-parse --show-toplevel).Trim()
if ((git -C $repo cat-file -t $Commit).Trim() -ne 'commit') { throw "Unknown commit $Commit" }
$stage = Join-Path (Split-Path -Parent $out) ('.armc-stage2-iso-' + [Guid]::NewGuid().ToString('N'))
[void][IO.Directory]::CreateDirectory($stage)
$fixture = Join-Path $stage 'fixture2.tar.gz'
git -C $repo archive --format=tar.gz -o $fixture $Commit -- case-studies/ai-code-race-c
if ($LASTEXITCODE -ne 0) { throw 'git archive failed' }
$utf8 = [Text.UTF8Encoding]::new($false)
foreach ($name in 'stage2.sh', 'verify-fixture.py', 'sudo-check.sh') {
    # The committed version, with LF line endings, so the disc matches the reviewed revision.
    $text = (git -C $repo show "${Commit}:case-studies/ai-code-race-c/vm/trusted-runner/$name") -join "`n"
    if ($LASTEXITCODE -ne 0) { throw "$name is not committed in $Commit" }
    [IO.File]::WriteAllText((Join-Path $stage $name), $text + "`n", $utf8)
}
$fixtureSha = (Get-FileHash -LiteralPath $fixture -Algorithm SHA256).Hash.ToLowerInvariant()
[IO.File]::WriteAllText((Join-Path $stage 'fixture2.sha256'), "$fixtureSha`n", $utf8)
$names = 'fixture2.tar.gz', 'fixture2.sha256', 'stage2.sh', 'verify-fixture.py', 'sudo-check.sh'
$sums = ($names | ForEach-Object {
    "$((Get-FileHash -LiteralPath (Join-Path $stage $_) -Algorithm SHA256).Hash.ToLowerInvariant())  $_`n"
}) -join ''
[IO.File]::WriteAllText((Join-Path $stage 'SHA256SUMS'), $sums, $utf8)
Add-Type -TypeDefinition @'
using System;
using System.IO;
using System.Runtime.InteropServices;
using System.Runtime.InteropServices.ComTypes;
public static class ArmCStage2IsoStream {
    public static void Save(object value, string path) {
        var source = (IStream)value;
        var buf = new byte[1024 * 1024];
        IntPtr count = Marshal.AllocCoTaskMem(sizeof(int));
        try {
            using (var file = new FileStream(path, FileMode.CreateNew, FileAccess.Write, FileShare.None)) {
                for (;;) {
                    Marshal.WriteInt32(count, 0);
                    source.Read(buf, buf.Length, count);
                    int got = Marshal.ReadInt32(count);
                    if (got < 0 || got > buf.Length) throw new IOException("Invalid IMAPI2 read length.");
                    if (got == 0) break;
                    file.Write(buf, 0, got);
                }
                file.Flush(true);
            }
        } finally { Marshal.FreeCoTaskMem(count); }
    }
}
'@
$image = New-Object -ComObject IMAPI2FS.MsftFileSystemImage
$image.FileSystemsToCreate = 4 # UDF
$image.VolumeName = 'ARMC_STAGE2'
$image.Root.AddTree($stage, $false)
[ArmCStage2IsoStream]::Save($image.CreateResultImage().ImageStream, $out)
[pscustomobject]@{
    Iso = $out
    IsoSha256 = (Get-FileHash -LiteralPath $out -Algorithm SHA256).Hash.ToLowerInvariant()
    Commit = $Commit
    FixtureSha256 = $fixtureSha
    StagingFolder = $stage
}
