[CmdletBinding()]
param(
    [string]$LwjglJar,
    [string]$ForgeJar,
    [string]$AsmJar,
    [string]$LaunchWrapperJar,
    [string]$OutputJar,
    [string]$JdkBin = 'C:\root\SDK\android\jdk-17.0.21.1+2\bin'
)
$ErrorActionPreference = 'Stop'

if (-not $LwjglJar) { $LwjglJar = Join-Path $PSScriptRoot '..\.minecraft\libraries\org\lwjgl\lwjgl\lwjgl\2.9.1\lwjgl-2.9.1.jar' }
if (-not $ForgeJar) { $ForgeJar = Join-Path $PSScriptRoot '..\rgds-touch\forge-libraries\net\minecraftforge\forge\1.7.10-10.13.4.1614-1.7.10\forge-1.7.10-10.13.4.1614-1.7.10.jar' }
if (-not $AsmJar) { $AsmJar = Join-Path $PSScriptRoot '..\rgds-touch\forge-libraries\org\ow2\asm\asm-all\5.0.3\asm-all-5.0.3.jar' }
if (-not $LaunchWrapperJar) { $LaunchWrapperJar = Join-Path $PSScriptRoot '..\rgds-touch\forge-libraries\net\minecraft\launchwrapper\1.12\launchwrapper-1.12.jar' }
if (-not $OutputJar) { $OutputJar = Join-Path $PSScriptRoot '..\.minecraft\rgds-forge\mods\RGDS-render.jar' }

$javac = if ($JdkBin) { Join-Path $JdkBin 'javac.exe' } else { 'javac' }
$jar = if ($JdkBin) { Join-Path $JdkBin 'jar.exe' } else { 'jar' }

$output = [IO.Path]::GetFullPath($OutputJar)
$outDir = Split-Path -Path $output -Parent
[IO.Directory]::CreateDirectory($outDir) | Out-Null
$buildJar = Join-Path $PSScriptRoot 'build\RGDS-render.jar'
$classes = Join-Path $PSScriptRoot 'build\classes'
if (Test-Path -LiteralPath $classes) { Remove-Item -LiteralPath $classes -Recurse -Force }
[IO.Directory]::CreateDirectory($classes) | Out-Null

$srcRoot = Join-Path $PSScriptRoot 'src'
$sources = @(Get-ChildItem -LiteralPath (Join-Path $srcRoot 'rgds\render') -Filter '*.java' -File | Sort-Object Name | ForEach-Object FullName)
$classpath = @($ForgeJar, $AsmJar, $LaunchWrapperJar, $LwjglJar) -join [IO.Path]::PathSeparator

& $javac --release 8 -proc:none -Xlint:unchecked -cp $classpath -d $classes @sources
if ($LASTEXITCODE -ne 0) { throw 'javac failed.' }

Copy-Item -LiteralPath (Join-Path $srcRoot 'mcmod.info') -Destination $classes

$manifest = Join-Path $PSScriptRoot 'build\MANIFEST.MF'
$manifestText = @"
Manifest-Version: 1.0
FMLCorePlugin: rgds.render.RgdsRenderPlugin
FMLCorePluginContainsFMLMod: true

"@
[IO.File]::WriteAllText($manifest, $manifestText.Replace("`r`n", "`n"), (New-Object System.Text.UTF8Encoding($false)))

& $jar "-J-Djava.io.tmpdir=$PSScriptRoot\build" --create --file $output --manifest $manifest --date=2026-12-18T00:00:00Z -C $classes .
if ($LASTEXITCODE -ne 0) { throw 'jar failed.' }
[IO.Directory]::CreateDirectory((Split-Path -Path $buildJar -Parent)) | Out-Null
if ([IO.Path]::GetFullPath($buildJar) -ne $output) {
    Copy-Item -LiteralPath $output -Destination $buildJar -Force
}
Write-Output "Built $output ($((Get-Item $output).Length) bytes)"
