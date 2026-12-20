param([Parameter(Mandatory = $true)][string]$OutputIso)
# Read-only UDF ISO with only export.py and its SHA-256 (Amendment C3 items 8-9). Windows only
# (built-in IMAPI2), like build-signin-iso.ps1; nothing is installed or started here.
$ErrorActionPreference = 'Stop'
$out = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($OutputIso)
if ((Test-Path -LiteralPath $out) -or [IO.Path]::GetExtension($out) -ne '.iso') { throw 'Supply a new .iso path.' }
$src = Join-Path $PSScriptRoot 'export.py'
if ([IO.File]::ReadAllBytes($src) -contains 13) { throw 'export.py has CR line endings.' }
$stage = Join-Path (Split-Path -Parent $out) ('.armc-export-iso-' + [Guid]::NewGuid().ToString('N'))
[void][IO.Directory]::CreateDirectory($stage)
[IO.File]::Copy($src, (Join-Path $stage 'export.py'), $false)
$hash = (Get-FileHash -LiteralPath (Join-Path $stage 'export.py') -Algorithm SHA256).Hash.ToLowerInvariant()
[IO.File]::WriteAllText((Join-Path $stage 'MANIFEST.sha256'), "$hash  export.py`n", [Text.Encoding]::ASCII)
Add-Type -TypeDefinition @'
using System;
using System.IO;
using System.Runtime.InteropServices;
using System.Runtime.InteropServices.ComTypes;
public static class ArmCExportIsoStream {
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
$image.VolumeName = 'ARMC_EXPORT'
$image.Root.AddTree($stage, $false)
[ArmCExportIsoStream]::Save($image.CreateResultImage().ImageStream, $out)
[pscustomobject]@{
    Iso = $out
    IsoSha256 = (Get-FileHash -LiteralPath $out -Algorithm SHA256).Hash.ToLowerInvariant()
    ExportPySha256 = $hash
    StagingFolder = $stage
}
