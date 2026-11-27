param([string] $VendorClasspath, [string] $TraceDirectory, [string] $NativeTestLibrary)

$ErrorActionPreference = 'Stop'
$project = Split-Path (Split-Path $PSScriptRoot)
$rootBuild = Join-Path $project 'build'
$out = Join-Path $rootBuild 'sparrow26'
$api = Join-Path $out 'host-widget-doubles'
$classes = Join-Path $out 'classes'
$tests = Join-Path $out 'tests'
$sourceTests = Join-Path $PSScriptRoot 'test'
$null = New-Item -ItemType Directory -Force -Path $api,$classes,$tests
$jdk = Split-Path (Get-Command java.exe).Source
$javac = Join-Path $jdk 'javac.exe'
& (Join-Path $project 'build.ps1')
$core = Join-Path $rootBuild 'mho984-usb-pd.jar'
$coreTests = Join-Path $rootBuild 'test-classes'
& $javac --release 8 -d $api (Join-Path $sourceTests 'DecodeInfoView.java') (Join-Path $sourceTests 'TableAdapter.java')
if ($LASTEXITCODE -ne 0) { throw 'Could not compile host widget doubles' }
$compileClasspath = $api
if ($VendorClasspath) { $compileClasspath = $VendorClasspath }
& $javac --release 8 -cp "$core;$compileClasspath" -d $classes (Join-Path $PSScriptRoot 'SparrowDisplay.java')
if ($LASTEXITCODE -ne 0) { throw 'Could not compile Sparrow display integration' }
$jar = Join-Path $out 'mho984-sparrow26-display.jar'
& (Join-Path $jdk 'jar.exe') cf $jar -C $classes mho984/pd/sparrow
if ($LASTEXITCODE -ne 0) { throw 'Display JAR creation failed' }
& $javac --release 8 -cp "$jar;$core;$coreTests;$api" -d $tests (Join-Path $sourceTests 'SparrowDisplayTest.java')
if ($LASTEXITCODE -ne 0) { throw 'Could not compile display tests' }
$replay = @()
if ($TraceDirectory) {
    $replay += (Resolve-Path -LiteralPath $TraceDirectory).Path
    if ($NativeTestLibrary) { $replay += (Resolve-Path -LiteralPath $NativeTestLibrary).Path }
} elseif ($NativeTestLibrary) {
    throw 'TraceDirectory is required to replay captures through NativeTestLibrary'
}
& (Join-Path $jdk 'java.exe') -Xcheck:jni -cp "$jar;$core;$coreTests;$api;$tests" SparrowDisplayTest @replay
if ($LASTEXITCODE -ne 0) { throw 'Sparrow display contract checks failed' }
Write-Output $jar
