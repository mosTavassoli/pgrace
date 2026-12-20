#Requires -RunAsAdministrator
param(
    [Parameter(Mandatory = $true)][string]$VMName,
    [switch]$Prepare,
    [ValidateSet('armc-c-evidence', 'armc-c-stage2')][string]$Name = 'armc-c-evidence',
    [string]$Root = 'F:\armc-evidence-private'
)
# Arm C evidence transfer from the VM (Amendment C3 item 9). Windows only (Hyper-V), admin PowerShell.
#   -Prepare : create the owner-only folder, then a new empty 256 MiB disk in it, and hot-add it to the VM.
#   (default): detach that disk, mount it read-only, copy the archive into the owner-only folder, check the
#              hash, dismount, and delete the disk. The archive is never opened here.
# The archive holds no credentials (removed and screened in the guest); it is private, not secret.
$ErrorActionPreference = 'Stop'
$vhd = Join-Path $Root 'export.vhdx'
$me = [Security.Principal.WindowsIdentity]::GetCurrent().User.Value
$allowed = @($me, 'S-1-5-18', 'S-1-5-32-544',  # owner, SYSTEM, Administrators
    # Added by Hyper-V itself when the disk is attached (observed 20 Dec): CREATOR OWNER and the
    # Hyper-V compute capability. Per-VM and "Virtual Machines" accounts (S-1-5-83-*) are allowed below.
    'S-1-3-0', 'S-1-15-3-1024-2268835264-3721307629-241982045-173645152-1490879176-104643441-2915960892-1612460704')

function Assert-Private([string]$Path, [switch]$Top) {
    # The top folder must not inherit; files inside inherit from it. Hyper-V adds its own per-VM
    # account (S-1-5-83-...) to an attached disk file; that is allowed.
    $acl = Get-Acl -LiteralPath $Path
    if ($Top -and -not $acl.AreAccessRulesProtected) { throw "$Path inherits permissions." }
    foreach ($r in $acl.Access) {
        $sid = $r.IdentityReference.Translate([Security.Principal.SecurityIdentifier]).Value
        if ($allowed -notcontains $sid -and $sid -notlike 'S-1-5-83-*') { throw "$Path grants access to $($r.IdentityReference)." }
    }
}

$vm = Get-VM -Name $VMName
if (@($vm).Count -ne 1) { throw "Expected one VM named $VMName." }
if ($Prepare) {
    if (-not (Test-Path -LiteralPath $Root)) {
        New-Item -ItemType Directory -Path $Root | Out-Null
        & icacls $Root /inheritance:r /grant:r "*${me}:(OI)(CI)F" '*S-1-5-18:(OI)(CI)F' '*S-1-5-32-544:(OI)(CI)F' | Out-Null
        if ($LASTEXITCODE -ne 0) { throw 'icacls failed.' }
    }
    Assert-Private $Root -Top
    'PASS owner-only folder ' + $Root
    if (Test-Path -LiteralPath $vhd) { throw "$vhd already exists." }
    New-VHD -Path $vhd -SizeBytes 256MB -Dynamic | Out-Null
    Assert-Private $vhd
    if ($vm.State -ne 'Running') { throw "Start (resume) the VM first; it is $($vm.State)." }
    Add-VMHardDiskDrive -VM $vm -ControllerType SCSI -Path $vhd
    "PASS new empty 256 MiB disk attached to VM '$VMName'. Now run write-disk in the VM."
    return
}
Assert-Private $Root -Top
$attached = @(Get-VM | Get-VMHardDiskDrive | Where-Object Path -eq $vhd)
if ($attached.Count -ne 1 -or $attached[0].VMName -ne $VMName) { throw "The export disk is not attached to $VMName only." }
Remove-VMHardDiskDrive -VMHardDiskDrive $attached[0]
"PASS detached the export disk from VM '$VMName'"
$disk = Mount-VHD -Path $vhd -ReadOnly -Passthru | Get-Disk
$ok = $false
try {
    $vol = @($disk | Get-Partition | Get-Volume | Where-Object DriveLetter)
    if ($vol.Count -ne 1) { throw 'Expected one volume with a drive letter on the export disk.' }
    $src = "$($vol[0].DriveLetter):\"
    $names = @(Get-ChildItem -LiteralPath $src -Force -File | ForEach-Object Name | Sort-Object)
    if (($names -join ',') -ne "$Name.tar,$Name.tar.sha256") { throw "Unexpected files: $($names -join ', ')" }
    $line = [IO.File]::ReadAllText((Join-Path $src "$Name.tar.sha256")).Trim()
    if ($line -notmatch "^([0-9a-f]{64})  $([regex]::Escape($Name)).tar`$") { throw 'Malformed hash file.' }
    $recorded = $Matches[1]
    $target = Join-Path $Root ($Name + '-' + (Get-Date -Format 'yyyyMMdd-HHmmss'))
    New-Item -ItemType Directory -Path $target | Out-Null
    foreach ($n in $names) { Copy-Item -LiteralPath (Join-Path $src $n) -Destination $target }
    $got = (Get-FileHash -LiteralPath (Join-Path $target "$Name.tar") -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($got -ne $recorded) { throw "Copy does not match the disk's hash file. Kept for inspection: $target" }
    Assert-Private $target
    $ok = $true
    "PASS copied to $target"
    "HOST SHA-256 $got"
}
finally {
    Dismount-VHD -Path $vhd
    'PASS export disk dismounted'
}
if ($ok) {
    Remove-Item -LiteralPath $vhd
    'PASS export disk deleted. Send a screenshot; compare with the ARCHIVE line on the VM screen.'
}
