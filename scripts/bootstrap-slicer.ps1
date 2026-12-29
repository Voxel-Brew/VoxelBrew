$ErrorActionPreference = 'Stop'
$repoRoot = Split-Path $PSScriptRoot -Parent
$slicerRoot = Join-Path $repoRoot '.tools\PrusaSlicer-2.9.8'
$executable = Join-Path $slicerRoot 'PrusaSlicer-2.9.8\prusa-slicer-console.exe'
function Test-Slicer {
    $probe = & $executable --help
    if ($LASTEXITCODE -ne 0 -or $probe[0] -notlike 'PrusaSlicer-2.9.8 *') { throw 'Slicer version probe failed' }
    $probe | Select-Object -First 1
}
if (Test-Path -LiteralPath $executable) {
    Test-Slicer
    exit 0
}
$downloadRoot = Join-Path $repoRoot '.tools\prusa-download'
New-Item -ItemType Directory -Force -Path $downloadRoot | Out-Null
$archive = Join-Path $downloadRoot 'PrusaSlicer-2.9.8.zip'
if (-not (Test-Path -LiteralPath $archive)) {
    Invoke-WebRequest 'https://github.com/prusa3d/PrusaSlicer/releases/download/version_2.9.8/PrusaSlicer-2.9.8.zip' -OutFile $archive
}
$expected = '225b91c988d06b0d6a41baf3bbe213dd6c0b6d4d3513f2f693d564207d080246'
if ((Get-FileHash -LiteralPath $archive -Algorithm SHA256).Hash -ne $expected) { throw 'PrusaSlicer archive checksum mismatch' }
Expand-Archive -LiteralPath $archive -DestinationPath $slicerRoot -Force
Test-Slicer
