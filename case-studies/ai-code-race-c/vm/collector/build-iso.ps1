param(
    [Parameter(Mandatory = $true)][string]$MozillaDownloads,
    [Parameter(Mandatory = $true)][string]$OutputIso
)
$ErrorActionPreference = 'Stop'
$out = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($OutputIso)
if ((Test-Path -LiteralPath $out) -or [IO.Path]::GetExtension($out) -ne '.iso') {
    throw 'Supply a new .iso path. Nothing will be overwritten.'
}
$archive = 'firefox-153.9.0esr.tar.xz'
$pin = '2d135691dd43cad2fb8a901bd1f2ecfdc4bf549aa18c5993a25df91bbe9d601daf0cf5de540a83ca4e6c5459c68d179cc2fe39b4183dde4994f2c244f6031207'
$scripts = @('boundary_checks.py', 'firefox_pin.py', 'guest_guard.py', 'guest-launch.py', 'render_egress.py', 'owner-step.sh')
$assets = @($archive, 'KEY', 'SHA512SUMS', 'SHA512SUMS.asc')
$downloads = (Resolve-Path -LiteralPath $MozillaDownloads).Path
if ((Get-FileHash -LiteralPath (Join-Path $downloads $archive) -Algorithm SHA512).Hash.ToLowerInvariant() -ne $pin) {
    throw 'Firefox archive does not match the reviewed pin.'
}

# Built-in IMAPI2 and .NET only. Do not mount the ISO or start the VM here.
$image = New-Object -ComObject IMAPI2FS.MsftFileSystemImage
$image.FileSystemsToCreate = 4 # UDF; preserve exact case/long filenames.
$image.VolumeName = 'ARMC_COLLECTOR'
Add-Type -TypeDefinition @'
using System;
using System.IO;
using System.Runtime.InteropServices;
using System.Runtime.InteropServices.ComTypes;

public static class ArmCIsoStream {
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
$stage = Join-Path $parent ('.armc-iso-' + [Guid]::NewGuid().ToString('N'))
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
[ArmCIsoStream]::Save($result.ImageStream, $out)
[pscustomobject]@{
    Iso = $out
    IsoSha256 = (Get-FileHash -LiteralPath $out -Algorithm SHA256).Hash.ToLowerInvariant()
    ManifestSha256 = (Get-FileHash -LiteralPath $manifest -Algorithm SHA256).Hash.ToLowerInvariant()
    StagingFolder = $stage
}
