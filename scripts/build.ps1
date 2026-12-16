$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
Set-Location -LiteralPath $projectRoot
if (-not $env:JAVA_HOME) {
    # JDK가 업데이트되면 폴더 이름의 버전이 바뀌므로 가장 최근 것을 고른다.
    $bundledJdk = Get-ChildItem -Path 'C:\Program Files\Android\openjdk' -Directory -Filter 'jdk-*' -ErrorAction SilentlyContinue | Sort-Object LastWriteTime | Select-Object -Last 1
    if ($bundledJdk) { $env:JAVA_HOME = $bundledJdk.FullName }
}
if (-not (Test-Path -LiteralPath 'local.properties')) {
    $sdkPath = Join-Path $projectRoot '.tools/android-sdk'
    if (Test-Path -LiteralPath $sdkPath) { ('sdk.dir=' + $sdkPath.Replace('\','/')) | Set-Content -Encoding ascii local.properties }
}
# 폰에 넣는 APK는 release 빌드다. 디버그 빌드는 USB 디버깅으로 앱 데이터를 꺼낼 수 있어 배포하지 않는다.
# release 빌드는 공유 서명 키가 있어야 설치할 수 있으므로, 키 설정이 없으면 디버그 빌드만 만든다.
$signed = (Test-Path -LiteralPath 'local.properties') -and [bool](Select-String -LiteralPath 'local.properties' -Pattern '^\s*stockdiary\.keystore\s*=' -Quiet)
$version = [regex]::Match((Get-Content -Raw -LiteralPath 'app/build.gradle'), "versionName '([^']+)'").Groups[1].Value
New-Item -ItemType Directory -Force release | Out-Null
if ($signed) {
    & ./gradlew.bat testDebugUnitTest lintDebug assembleRelease
    if ($LASTEXITCODE -ne 0) { throw '빌드 또는 검증 실패' }
    Copy-Item -LiteralPath app/build/outputs/apk/release/app-release.apk -Destination release/stock-diary.apk -Force
    Copy-Item -LiteralPath app/build/outputs/apk/release/app-release.apk -Destination "release/stock-diary-$version.apk" -Force
    Write-Output "완료: release/stock-diary.apk (v$version)"
} else {
    Write-Warning 'stockdiary.keystore 미설정: 배포용 release APK를 만들 수 없어 디버그 APK만 만듭니다. 폰에 설치된 앱은 업데이트할 수 없습니다.'
    & ./gradlew.bat testDebugUnitTest lintDebug assembleDebug
    if ($LASTEXITCODE -ne 0) { throw '빌드 또는 검증 실패' }
    Copy-Item -LiteralPath app/build/outputs/apk/debug/app-debug.apk -Destination release/stock-diary-debug.apk -Force
    Write-Output '완료: release/stock-diary-debug.apk (개발용, 배포 금지)'
}
