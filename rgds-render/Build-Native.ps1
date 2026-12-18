[CmdletBinding()]
param(
    [string]$ZigExe = 'C:\root\dev\sh0ds\.local\pylibs\ziglang\zig.exe',
    [string]$JniInclude = 'C:\root\SDK\android\jdk-17.0.21.1+2\include',
    [string]$OutputSo
)
$ErrorActionPreference = 'Stop'

if (-not $OutputSo) {
    $OutputSo = Join-Path $PSScriptRoot '..\libs\librgds_render.so'
}
$output = [IO.Path]::GetFullPath($OutputSo)
[IO.Directory]::CreateDirectory((Split-Path -Path $output -Parent)) | Out-Null

$src = Join-Path $PSScriptRoot 'native\rgds_render.c'
$incNative = Join-Path $PSScriptRoot 'native'

$zigArgs = @(
    'cc',
    '-target', 'aarch64-linux-gnu.2.31',
    '-mcpu=cortex_a55',
    '-O3', '-ffp-contract=off', '-fno-fast-math',
    '-flto',
    '-fvisibility=hidden',
    '-shared',
    '-fPIC',
    '-Wall', '-Wextra', '-Wno-unused-parameter',
    "-I$JniInclude",
    "-I$incNative",
    $src,
    '-ldl', '-lm',
    '-o', $output
)

& $ZigExe @zigArgs
if ($LASTEXITCODE -ne 0) { throw 'zig cc failed.' }
Write-Output "Built $output ($((Get-Item $output).Length) bytes)"
