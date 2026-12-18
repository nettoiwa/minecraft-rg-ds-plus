[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$LwjglJar,
    [Parameter(Mandatory)][string]$OutputJar,
    [string]$JdkBin,
    [string]$ForgeJar
)
$ErrorActionPreference = 'Stop'
if (-not $ForgeJar) {
    $ForgeJar = Join-Path $PSScriptRoot 'forge-libraries/net/minecraftforge/forge/1.7.10-10.13.4.1614-1.7.10/forge-1.7.10-10.13.4.1614-1.7.10.jar'
}
$javac = 'javac'
$jar = 'jar'
if ($JdkBin) {
    $javac = Join-Path $JdkBin 'javac.exe'
    $jar = Join-Path $JdkBin 'jar.exe'
}
$output = [IO.Path]::GetFullPath($OutputJar)
$classes = Join-Path (Split-Path -Path $output -Parent) ('build-rgds-' + [Guid]::NewGuid().ToString('N'))
[IO.Directory]::CreateDirectory($classes) | Out-Null
$src = Join-Path $PSScriptRoot 'mod-src'
$sources = @(Get-ChildItem -LiteralPath (Join-Path $src 'rgds/controls') -Filter '*.java' -File | Sort-Object Name | ForEach-Object FullName)
$classpath = @($ForgeJar, $LwjglJar) -join [IO.Path]::PathSeparator
& $javac --release 8 -proc:none -cp $classpath -d $classes @sources
if ($LASTEXITCODE) { throw 'javac failed.' }
Copy-Item -LiteralPath (Join-Path $src 'mcmod.info') -Destination $classes
if (Test-Path -LiteralPath (Join-Path $src 'assets')) {
    Copy-Item -LiteralPath (Join-Path $src 'assets') -Destination $classes -Recurse
}
& $jar "-J-Djava.io.tmpdir=$(Split-Path -Path $output -Parent)" --create --file $output --date=2026-12-18T00:00:00Z -C $classes .
if ($LASTEXITCODE) { throw 'jar failed.' }
Remove-Item -LiteralPath $classes -Recurse -Force -ErrorAction SilentlyContinue
Write-Output "Built $output"
