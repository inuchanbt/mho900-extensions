param([string] $R8Jar, [string] $AndroidJar)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$out = Join-Path $root 'build/menu-probe'
if (-not $R8Jar) { $R8Jar = Join-Path $out 'r8-8.7.18.jar' }
if (-not $AndroidJar) { $AndroidJar = Join-Path $root 'build/unload-fix/android-25.jar' }
if (-not (Test-Path -LiteralPath $R8Jar)) { throw 'Pass -R8Jar pointing to the official Android R8 JAR.' }
if (-not (Test-Path -LiteralPath $AndroidJar)) { throw 'Pass -AndroidJar pointing to the Android API 25 SDK android.jar.' }
$jdk = Split-Path (Get-Command java.exe).Source
& (Join-Path $root 'build.ps1')
$stubs = Join-Path $out 'compile-v2-stubs'
$stubClasses = Join-Path $out 'compile-v2-stub-classes'
$classes = Join-Path $out 'runtime-v2-classes'
$dex = Join-Path $out 'runtime-dex'
$null = New-Item -ItemType Directory -Force -Path $stubs, $stubClasses, $classes, $dex
# Compile-only signatures verified against the device. They are excluded from the DEX.
@'
package androidx.recyclerview.widget;
public class RecyclerView { public abstract static class ViewHolder {} }
'@ | Set-Content (Join-Path $stubs 'RecyclerView.java') -Encoding ascii
@'
package com.rigol.scope.adapters;
public interface OnItemClickListener {
    void onItemClick(android.view.View view, androidx.recyclerview.widget.RecyclerView.ViewHolder holder, int position);
}
'@ | Set-Content (Join-Path $stubs 'OnItemClickListener.java') -Encoding ascii
& (Join-Path $jdk 'javac.exe') --release 8 -cp $AndroidJar -d $stubClasses (Get-ChildItem $stubs -Filter '*.java').FullName
if ($LASTEXITCODE -ne 0) { throw 'Compile-only signatures failed' }
& (Join-Path $jdk 'javac.exe') --release 8 -encoding UTF-8 -cp "$(Join-Path $root 'build/classes');$stubClasses;$AndroidJar" -d $classes `
    (Join-Path $PSScriptRoot 'RuntimeExtension.java') (Join-Path $PSScriptRoot 'RuntimeMenu.java') (Join-Path $PSScriptRoot 'RuntimeCapture.java') (Join-Path $PSScriptRoot 'RuntimeDecode.java') (Join-Path $PSScriptRoot 'RuntimeAnnotations.java') (Join-Path $PSScriptRoot 'RuntimeExport.java')
if ($LASTEXITCODE -ne 0) { throw 'Runtime classes failed' }
$jar = Join-Path $out 'runtime-extension.jar'
& (Join-Path $jdk 'jar.exe') cf $jar -C $classes mho984/pd
if ($LASTEXITCODE -ne 0) { throw 'Runtime JAR failed' }
& (Join-Path $jdk 'java.exe') -cp $R8Jar com.android.tools.r8.D8 --min-api 25 --output $dex `
    --lib $AndroidJar --classpath $stubClasses (Join-Path $root 'build/mho984-usb-pd.jar') $jar
if ($LASTEXITCODE -ne 0) { throw 'Runtime DEX failed' }
Get-FileHash (Join-Path $dex 'classes.dex') -Algorithm SHA256
