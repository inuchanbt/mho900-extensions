param([string] $NdkRoot = $env:ANDROID_NDK_HOME)

$ErrorActionPreference = 'Stop'
if (-not $NdkRoot) { throw 'Pass -NdkRoot with the Android NDK directory.' }
$bin = Join-Path $NdkRoot 'toolchains/llvm/prebuilt/windows-x86_64/bin'
$clang = Join-Path $bin 'aarch64-linux-android25-clang++.cmd'
$ar = Join-Path $bin 'llvm-ar.exe'
$out = Join-Path $PSScriptRoot 'build/arm64-v8a'
$null = New-Item -ItemType Directory -Force -Path $out
$obj = Join-Path $out 'usb_pd_input.o'
$library = Join-Path $out 'libmho984_pd_input.a'
& $clang -std=c++11 -O2 -fPIC -fno-rtti -fno-exceptions -Wall -Wextra -Werror -c (Join-Path $PSScriptRoot 'native/usb_pd_input.cpp') -o $obj
if ($LASTEXITCODE -ne 0) { throw 'arm64-v8a compilation failed' }
& $ar rcs $library $obj
if ($LASTEXITCODE -ne 0) { throw 'arm64-v8a archive creation failed' }
Write-Output $library
