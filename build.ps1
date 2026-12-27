param([switch]$CheckOnly, [switch]$Portable, [switch]$Diagnostic)
$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot
$jdk = 'C:\Program Files (x86)\Android\openjdk\jdk-17.0.14\bin'
$sdk = 'C:\Program Files (x86)\Android\android-sdk'
$bt = "$sdk\build-tools\35.0.0"
$android = "$sdk\platforms\android-35\android.jar"
function Invoke-BuildTool($exe) { & $exe @args; if ($LASTEXITCODE) { throw "$exe failed $LASTEXITCODE" } }
New-Item -ItemType Directory -Force -Path out,private | Out-Null
if (!(Test-Path private\sign.pass)) {
  if (Test-Path private\sign.p12) {throw "Missing signing password"}
  [IO.File]::WriteAllText("$PSScriptRoot\private\sign.pass", [guid]::NewGuid().ToString("N"))
}
if (!(Test-Path private\sign.p12)) {
  Invoke-BuildTool "$jdk\keytool.exe" -genkeypair -alias suixing -keystore private\sign.p12 '-storepass:file' private\sign.pass -keyalg RSA -keysize 3072 -validity 9000 -dname 'CN=Suixing local'
}

# Preserve the dependency cache and recycle only this build's working directory.
Add-Type -AssemblyName Microsoft.VisualBasic
$out = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot 'out')).ProviderPath
if ((Get-Item -LiteralPath $out).Attributes -band [IO.FileAttributes]::ReparsePoint) {
  throw 'Build output must be a local directory, not a link'
}
$work = Join-Path $out ([guid]::NewGuid().ToString('N'))
$apk = if ($CheckOnly) { Join-Path $work 'check.apk' } elseif ($Diagnostic) {
  Join-Path $out $(if ($Portable) { 'Suixing121-esp-diag-portable.apk' } else { 'Suixing121-esp-diag.apk' })
} elseif ($Portable) { Join-Path $PSScriptRoot 'Suixing121-portable.apk' } else { Join-Path $PSScriptRoot 'Suixing121.apk' }
New-Item -ItemType Directory -Path $work | Out-Null
try {
  New-Item -ItemType Directory -Path "$work\classes" | Out-Null
  Invoke-BuildTool python -B -X utf8 tools\terminal_deps.py $work
  Invoke-BuildTool python -B -X utf8 tools\usb_deps.py $work
  if (!$Portable) { Invoke-BuildTool python -B -X utf8 tools\runtime_deps.py $work }
  Invoke-BuildTool "$bt\aapt.exe" package -f -M android\AndroidManifest.xml -S android\res -S "$work\res" -A "$work\assets" -I $android -J "$work\src" --extra-packages com.termux.view -F "$work\raw.apk"
  $src = @((Get-ChildItem android -Recurse -Filter *.java).FullName) + (Get-ChildItem "$work\src" -Recurse -Filter *.java).FullName
  Invoke-BuildTool "$jdk\javac.exe" -encoding UTF-8 --release 8 -classpath $android -d "$work\classes" @src
  Invoke-BuildTool "$jdk\javac.exe" -encoding UTF-8 --release 8 -classpath "$android;$work\classes" -d "$work\tests" tests\TerminalSmoke.java tests\ProjectCheckSmoke.java tests\WebSmoke.java tests\WorkSmoke.java tests\EspFlashSmoke.java tests\EspProbeSmoke.java
  Invoke-BuildTool "$jdk\java.exe" -classpath "$work\tests;$work\classes;$android" local.suixing.codex.ProjectCheckSmoke
  Invoke-BuildTool "$jdk\java.exe" -classpath "$work\tests;$work\classes;$android" local.suixing.codex.TerminalSmoke
  Invoke-BuildTool "$jdk\java.exe" -classpath "$work\tests;$work\classes;$android" local.suixing.codex.WebSmoke
  Invoke-BuildTool "$jdk\java.exe" -classpath "$work\tests;$work\classes;$android" local.suixing.codex.WorkSmoke
  Invoke-BuildTool "$jdk\java.exe" -classpath "$work\tests;$work\classes;$android" local.suixing.codex.EspFlashSmoke
  Invoke-BuildTool "$jdk\java.exe" -classpath "$work\tests;$work\classes;$android" local.suixing.codex.EspProbeSmoke
  Invoke-BuildTool "$jdk\javac.exe" -encoding UTF-8 --release 8 -classpath "$android;$work\classes" -d "$work\usbtests" tests\stubs\android\hardware\usb\UsbDeviceConnection.java tests\ControlLinesSmoke.java
  Invoke-BuildTool "$jdk\java.exe" -classpath "$work\usbtests;$work\classes;$android" local.suixing.codex.ControlLinesSmoke
  Invoke-BuildTool "$jdk\jar.exe" cf "$work\app.jar" -C "$work\classes" .
  Invoke-BuildTool "$jdk\java.exe" -cp "$bt\lib\d8.jar" com.android.tools.r8.D8 --min-api 26 --lib $android --output $work "$work\app.jar"
  Push-Location $work
  try {
    $libs = @()
    if (!$Portable) { $libs = @(Get-ChildItem lib\arm64-v8a\*.so | ForEach-Object { "lib/arm64-v8a/" + $_.Name }) }
    Invoke-BuildTool "$bt\aapt.exe" add raw.apk classes.dex @libs
  } finally { Pop-Location }
  Invoke-BuildTool "$bt\zipalign.exe" -f 4 "$work\raw.apk" "$work\aligned.apk"
  Invoke-BuildTool "$jdk\java.exe" -jar "$bt\lib\apksigner.jar" sign --ks private\sign.p12 --ks-pass file:private\sign.pass --out $apk "$work\aligned.apk"
  Invoke-BuildTool "$jdk\java.exe" -jar "$bt\lib\apksigner.jar" verify $apk
} finally {
  $target = (Resolve-Path -LiteralPath $work).ProviderPath
  if ($target -ne $work -or (Split-Path $target -Parent) -ne $out -or
      (Split-Path $target -Leaf) -notmatch '^[a-f0-9]{32}$' -or
      ((Get-Item -LiteralPath $target).Attributes -band [IO.FileAttributes]::ReparsePoint) -or
      (Get-ChildItem -LiteralPath $target -Force -Recurse -Attributes ReparsePoint)) {
    throw 'Unexpected build directory, skipping cleanup'
  }
  [Microsoft.VisualBasic.FileIO.FileSystem]::DeleteDirectory(
    $target, 'OnlyErrorDialogs', 'SendToRecycleBin', 'ThrowException')
}
