param([string] $TraceDirectory, [string] $NativeTestLibrary)

$ErrorActionPreference = 'Stop'
$jdkBin = Split-Path (Get-Command java.exe).Source
$srcDir = Join-Path $PSScriptRoot 'src/mho984/pd'
$testDir = Join-Path $PSScriptRoot 'test'
$buildDir = Join-Path $PSScriptRoot 'build'
$classes = Join-Path $buildDir 'classes'
$tests = Join-Path $buildDir 'test-classes'
$null = New-Item -ItemType Directory -Force -Path $classes, $tests

$sources = (Get-ChildItem -LiteralPath $srcDir -Filter '*.java').FullName
$testSources = (Get-ChildItem -LiteralPath $testDir -Filter '*.java').FullName
& (Join-Path $jdkBin 'javac.exe') --release 8 -encoding UTF-8 -d $classes $sources
if ($LASTEXITCODE -ne 0) { throw 'Decoder compilation failed' }
& (Join-Path $jdkBin 'javac.exe') --release 8 -encoding UTF-8 -cp $classes -d $tests $testSources
if ($LASTEXITCODE -ne 0) { throw 'Test compilation failed' }
& (Join-Path $jdkBin 'java.exe') -cp "$classes;$tests" DecoderTest
if ($LASTEXITCODE -ne 0) { throw 'Decoder test failed' }
$nativeArgs = @()
if ($NativeTestLibrary) { $nativeArgs = @((Resolve-Path -LiteralPath $NativeTestLibrary).Path) }
& (Join-Path $jdkBin 'java.exe') -Xcheck:jni -cp "$classes;$tests" DecodeMenuTest @nativeArgs
if ($LASTEXITCODE -ne 0) { throw 'Decode menu test failed' }
& (Join-Path $jdkBin 'java.exe') -cp "$classes;$tests" RecordGateTest
if ($LASTEXITCODE -ne 0) { throw 'Live record gate test failed' }
& (Join-Path $jdkBin 'java.exe') -cp "$classes;$tests" WaveformTimelineTest
if ($LASTEXITCODE -ne 0) { throw 'Waveform annotation projection failed' }
& (Join-Path $jdkBin 'java.exe') -cp "$classes;$tests" PacketNavigationTest
if ($LASTEXITCODE -ne 0) { throw 'Packet navigation checks failed' }
& (Join-Path $jdkBin 'java.exe') -cp "$classes;$tests" PacketCsvTest
if ($LASTEXITCODE -ne 0) { throw 'CSV serialization checks failed' }
& (Join-Path $jdkBin 'java.exe') -cp "$classes;$tests" PacketHistoryTest
if ($LASTEXITCODE -ne 0) { throw 'History concurrency and capacity checks failed' }
if ($TraceDirectory) {
    & (Join-Path $jdkBin 'java.exe') -Xcheck:jni -cp "$classes;$tests" RecordedTraceTest $TraceDirectory @nativeArgs
    if ($LASTEXITCODE -ne 0) { throw 'Recorded trace test failed' }
}
$jar = Join-Path $buildDir 'mho984-usb-pd.jar'
& (Join-Path $jdkBin 'jar.exe') cf $jar -C $classes mho984/pd -C (Join-Path $PSScriptRoot 'resources') META-INF/proguard
if ($LASTEXITCODE -ne 0) { throw 'JAR creation failed' }
Write-Output $jar
