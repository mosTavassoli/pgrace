param(
    [Parameter(Mandatory = $true)][string]$ToolDownloads,
    [Parameter(Mandatory = $true)][string]$OutputIso
)
# Read-only UDF ISO for the sign-in milestone: pinned tools, Anthropic's signed manifest and key,
# and the reviewed helper scripts. Built-in IMAPI2 only; nothing is installed or started here.
$ErrorActionPreference = 'Stop'
$out = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($OutputIso)
if ((Test-Path -LiteralPath $out) -or [IO.Path]::GetExtension($out) -ne '.iso') {
    throw 'Supply a new .iso path. Nothing will be overwritten.'
}
$pins = @{
    'claude' = 'f390eaa0814e6a1bff74cbb47acb74cb9c89d30ced809fe0af5af00c7bfe8ebb'
    'opencode-linux-x64.tar.gz' = '563b5d663637226b6e3bb4bb6803281bc39b0d2cd88db06d674b6420aab009b0'
    # https://models.opencode.ai/experimental/v2.0/api.json?type=chat,decision,image,video fetched 2026-12-19 (OPENCODE_MODELS_PATH).
    'models.json' = '60d31496abdfd5129c17449388a15f16f740d05eadf528a014573bad5eb0065e'
    # Frozen study attachment: booking.harness.PromptAttachment over prompt/ (Amendment C5).
    'PROMPT.txt' = '74d5662179b0b98722ee3839562698f1a0a002c4cb7590ed0766407fd9aef503'
}
$scripts = @('install_tools.py', 'signin.py', 'practice.py', 'render_egress.py', 'update-signin.sh')
$assets = @('claude', 'opencode-linux-x64.tar.gz', 'manifest.json', 'manifest.json.sig', 'claude-code.asc', 'models.json', 'PROMPT.txt')
$downloads = (Resolve-Path -LiteralPath $ToolDownloads).Path
foreach ($name in $pins.Keys) {
    if ((Get-FileHash -LiteralPath (Join-Path $downloads $name) -Algorithm SHA256).Hash.ToLowerInvariant() -ne $pins[$name]) {
        throw "$name does not match the reviewed pin."
    }
}
foreach ($name in $scripts) {
    if ([IO.File]::ReadAllBytes((Join-Path $PSScriptRoot $name)) -contains 13) { throw "$name has CR line endings." }
}
# The updater pins the NEW hash of every file it installs; they must be the files on this disc.
$updater = [IO.File]::ReadAllText((Join-Path $PSScriptRoot 'update-signin.sh'))
if ($updater -match '@[A-Z]+@') { throw 'update-signin.sh still has hash placeholders.' }
foreach ($m in [regex]::Matches($updater, '(?m)^([a-z_]+\.py) (?:[0-9a-f]{64}|absent) ([0-9a-f]{64})$')) {
    $actual = (Get-FileHash -LiteralPath (Join-Path $PSScriptRoot $m.Groups[1].Value) -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($actual -ne $m.Groups[2].Value) { throw "update-signin.sh pins a different $($m.Groups[1].Value)." }
}
if ($updater -notmatch "(?m)^models\.json (?:[0-9a-f]{64}|absent) $($pins['models.json'])$") { throw 'update-signin.sh does not pin the catalog.' }
if ($updater -notmatch "(?m)^PROMPT\.txt (?:[0-9a-f]{64}|absent) $($pins['PROMPT.txt'])$") { throw 'update-signin.sh does not pin PROMPT.txt.' }
$image = New-Object -ComObject IMAPI2FS.MsftFileSystemImage
$image.FileSystemsToCreate = 4 # UDF
$image.VolumeName = 'ARMC_SIGNIN'
Add-Type -TypeDefinition @'
using System;
using System.IO;
using System.Runtime.InteropServices;
using System.Runtime.InteropServices.ComTypes;

public static class ArmCSigninIsoStream {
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
$parent = Split-Path -Parent $out
$stage = Join-Path $parent ('.armc-signin-iso-' + [Guid]::NewGuid().ToString('N'))
[void][IO.Directory]::CreateDirectory($stage)
foreach ($name in $scripts + $assets) {
    $from = if ($scripts -contains $name) { Join-Path $PSScriptRoot $name } else { Join-Path $downloads $name }
    $item = Get-Item -LiteralPath $from
    if ($item.PSIsContainer -or ($item.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
        throw "Expected regular source file: $name"
    }
    [IO.File]::Copy($item.FullName, (Join-Path $stage $name), $false)
}
$lines = foreach ($name in $scripts + $assets) {
    $hash = (Get-FileHash -LiteralPath (Join-Path $stage $name) -Algorithm SHA256).Hash.ToLowerInvariant()
    "$hash  $name"
}
$manifest = Join-Path $stage 'MANIFEST.sha256'
[IO.File]::WriteAllText($manifest, (($lines -join "`n") + "`n"), [Text.Encoding]::ASCII)
$image.Root.AddTree($stage, $false)
$result = $image.CreateResultImage()
[ArmCSigninIsoStream]::Save($result.ImageStream, $out)
[pscustomobject]@{
    Iso = $out
    IsoSha256 = (Get-FileHash -LiteralPath $out -Algorithm SHA256).Hash.ToLowerInvariant()
    ManifestSha256 = (Get-FileHash -LiteralPath $manifest -Algorithm SHA256).Hash.ToLowerInvariant()
    StagingFolder = $stage
}
