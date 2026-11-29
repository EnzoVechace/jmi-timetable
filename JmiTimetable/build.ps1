# 构建 海事课表 APK（无需 Gradle / Android Studio）
# 用法： powershell -File build.ps1

$ErrorActionPreference = 'Stop'

$proj = Split-Path -Parent $MyInvocation.MyCommand.Path
$dl   = Join-Path $proj '_toolchain'
if (-not (Test-Path $dl)) { $dl = Join-Path (Split-Path -Parent $proj) '_toolchain' }
$sdk  = Join-Path $dl 'sdk'
$bt   = Join-Path $sdk 'build-tools\android-14'
$jar  = Join-Path $sdk 'plat35\android-35\android.jar'
$build = Join-Path $proj 'build'

$aapt2     = Join-Path $bt 'aapt2.exe'
$zipalign  = Join-Path $bt 'zipalign.exe'
$apksigner = Join-Path $bt 'apksigner.bat'
$d8        = Join-Path $bt 'd8.bat'

# d8 / apksigner 需要 Java 11+，用下载的 JDK 17
$jdkBin = (Get-ChildItem -Path (Join-Path $dl 'jdk17') -Recurse -Filter 'javac.exe' -ErrorAction SilentlyContinue |
           Select-Object -First 1)
if ($jdkBin -eq $null) { throw "找不到 JDK17，请检查 _toolchain/jdk17" }
$jdkHome = Split-Path (Split-Path $jdkBin.FullName -Parent) -Parent
$env:JAVA_HOME = $jdkHome
$env:PATH = (Join-Path $jdkHome 'bin') + ';' + $env:PATH
$javac = Join-Path $jdkHome 'bin\javac.exe'
$jarTool = Join-Path $jdkHome 'bin\jar.exe'
$keytool = Join-Path $jdkHome 'bin\keytool.exe'

New-Item -ItemType Directory -Force -Path $build | Out-Null
Remove-Item "$build\classes", "$build\dex", "$build\res.zip", "$build\base.apk" -Recurse -Force -ErrorAction SilentlyContinue

Write-Host "[1/6] aapt2 compile"
& $aapt2 compile --dir (Join-Path $proj 'res') -o (Join-Path $build 'res.zip')
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile failed" }

Write-Host "[2/6] aapt2 link"
& $aapt2 link -o (Join-Path $build 'base.apk') -I $jar `
    --manifest (Join-Path $proj 'AndroidManifest.xml') `
    -R (Join-Path $build 'res.zip') `
    -A (Join-Path $proj 'assets') `
    --auto-add-overlay
if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }

Write-Host "[3/6] javac"
$outDir = Join-Path $build 'classes'
New-Item -ItemType Directory -Force -Path $outDir | Out-Null
$srcs = Get-ChildItem -Path (Join-Path $proj 'java') -Recurse -Filter *.java | ForEach-Object { $_.FullName }
& $javac -encoding UTF-8 --release 8 -classpath $jar -d $outDir $srcs
if ($LASTEXITCODE -ne 0) { throw "javac failed" }

Write-Host "[4/6] d8 -> classes.dex"
$classesJar = Join-Path $build 'classes.jar'
Push-Location $outDir
& $jarTool cf $classesJar -C $outDir .
Pop-Location
$dexDir = Join-Path $build 'dex'
New-Item -ItemType Directory -Force -Path $dexDir | Out-Null
& $d8 --lib $jar --min-api 21 --output $dexDir $classesJar
if ($LASTEXITCODE -ne 0) { throw "d8 failed" }

Write-Host "[5/6] 把 classes.dex 打进 APK"
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem
$unsigned = Join-Path $build 'unsigned.apk'
Copy-Item (Join-Path $build 'base.apk') $unsigned -Force
$zip = [System.IO.Compression.ZipFile]::Open($unsigned, [System.IO.Compression.ZipArchiveMode]::Update)
$dexBytes = [System.IO.File]::ReadAllBytes((Join-Path $dexDir 'classes.dex'))
$entry = $zip.CreateEntry('classes.dex', [System.IO.Compression.CompressionLevel]::Optimal)
$es = $entry.Open(); $es.Write($dexBytes, 0, $dexBytes.Length); $es.Close()
$zip.Dispose()

Write-Host "[6/6] zipalign + 签名"
$aligned = Join-Path $build 'aligned.apk'
& $zipalign -f -p 4 $unsigned $aligned
if ($LASTEXITCODE -ne 0) { throw "zipalign failed" }

$ks = Join-Path $build 'jmi.keystore'
if (-not (Test-Path $ks)) {
    & $keytool -genkeypair -keystore $ks -alias jmi -keyalg RSA -keysize 2048 -validity 10000 `
        -storepass jmi123456 -keypass jmi123456 `
        -dname "CN=JMI Timetable, OU=Personal, O=Personal, L=Nanjing, ST=Jiangsu, C=CN"
}

$final = Join-Path (Split-Path -Parent $proj) '海事课表.apk'
& $apksigner sign --ks $ks --ks-pass pass:jmi123456 --key-pass pass:jmi123456 --out $final $aligned
if ($LASTEXITCODE -ne 0) { throw "apksigner failed" }

Write-Host "完成: $final"
& $apksigner verify -v $final
