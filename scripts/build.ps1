param([ValidateSet('previewNext','preview','debug')][string]$Variant='debug', [switch]$Offline)
$ErrorActionPreference='Stop'
$projectRoot=Split-Path -Parent $PSScriptRoot
if (-not $env:JAVA_HOME -or -not (Test-Path -LiteralPath (Join-Path $env:JAVA_HOME 'bin/java.exe'))) { $env:JAVA_HOME=Join-Path $env:ProgramFiles 'Android/Android Studio/jbr' }
if (-not $env:ANDROID_HOME) { $env:ANDROID_HOME=Join-Path $env:LOCALAPPDATA 'Android/Sdk' }
$env:GRADLE_USER_HOME=Join-Path $projectRoot '.tools/gradle'
$env:JAVA_TOOL_OPTIONS='-Djava.net.preferIPv4Stack=true'
$gradle=Join-Path $projectRoot '.tools/gradle-9.6.0/bin/gradle.bat'
if (-not (Test-Path -LiteralPath $gradle)) { $gradle='gradle.bat' }
$buildVariant=$Variant.Substring(0,1).ToUpperInvariant()+$Variant.Substring(1)
Push-Location $projectRoot
try {
    $arguments=@('--no-daemon','--console=plain',":app:assemble$buildVariant",":app:test${buildVariant}UnitTest",":app:lint$buildVariant")
    if ($Offline) { $arguments += '--offline' }
    & $gradle @arguments
    if ($LASTEXITCODE -ne 0) { throw 'Android build, tests or lint failed' }
    $configuration=Get-Content -LiteralPath app/build.gradle.kts -Raw
    if ($configuration -notmatch 'versionName\s*=\s*"([^"]+)"') { throw 'Android version not found' }; $version=$Matches[1]
    $prefix=if ($Variant -eq 'previewNext') { 'Unity-Preview-Next' } elseif ($Variant -eq 'preview') { 'Unity-Preview' } else { 'Unity' }
    $package='org.unityconnect.companion'+$(if ($Variant -eq 'previewNext') { '.preview.next' } elseif ($Variant -eq 'preview') { '.preview' } else { '' })
    New-Item -ItemType Directory -Force -Path dist | Out-Null
    $artifacts=@()
    foreach ($name in @("$prefix-debug.apk","$prefix-$version-debug.apk")) {
        Copy-Item -LiteralPath "app/build/outputs/apk/$Variant/app-$Variant.apk" -Destination "dist/$name" -Force
        $artifacts+=@{ file=$name; bytes=(Get-Item -LiteralPath "dist/$name").Length; sha256=(Get-FileHash -LiteralPath "dist/$name" -Algorithm SHA256).Hash.ToLowerInvariant() }
    }
    @{ version=$version; variant=$Variant; package=$package; signing_certificate_sha256=(Get-Content -LiteralPath "signing/$($Variant.ToLowerInvariant()).sha256" -Raw).Trim(); artifacts=$artifacts } |
        ConvertTo-Json -Depth 5 | Set-Content -LiteralPath "dist/$prefix-manifest.json" -Encoding utf8NoBOM
    $artifacts | ForEach-Object { "$($_.sha256)  $($_.file)" } | Set-Content -LiteralPath "dist/$prefix-SHA256SUMS" -Encoding ascii
    Write-Output "Built $package $version in $projectRoot/dist"
} finally { Pop-Location }
