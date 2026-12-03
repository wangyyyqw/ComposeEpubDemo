$ErrorActionPreference = 'Stop'
$destination = Join-Path $PSScriptRoot 'gradle-wrapper.jar'
$temporary = "$destination.$([Guid]::NewGuid()).tmp"
$release = '8.14'
$digest = '7d3a4ac4de1c32b59bc6a4eb8ecb8e612ccd0cf1ae1e99f66902da64df296172'
$gradleCache = if ($env:GRADLE_USER_HOME) { $env:GRADLE_USER_HOME } else { Join-Path $env:USERPROFILE '.gradle' }

try {
    $pattern = "wrapper/dists/gradle-$release-bin/*/gradle-$release/lib/plugins/gradle-wrapper-main-$release.jar"
    $cached = Get-ChildItem (Join-Path $gradleCache $pattern) -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($cached) {
        Add-Type -AssemblyName System.IO.Compression.FileSystem
        $archive = [IO.Compression.ZipFile]::OpenRead($cached.FullName)
        try {
            $entry = $archive.GetEntry('gradle-wrapper.jar')
            if ($entry) { [IO.Compression.ZipFileExtensions]::ExtractToFile($entry, $temporary) }
        } finally {
            $archive.Dispose()
        }
    }
    if (![IO.File]::Exists($temporary)) {
        $uri = "https://raw.githubusercontent.com/gradle/gradle/v$release.0/gradle/wrapper/gradle-wrapper.jar"
        Invoke-WebRequest -UseBasicParsing -TimeoutSec 30 -Uri $uri -OutFile $temporary
    }

    $sha = [Security.Cryptography.SHA256]::Create()
    try {
        $actual = [BitConverter]::ToString($sha.ComputeHash([IO.File]::ReadAllBytes($temporary))).Replace('-', '')
    } finally {
        $sha.Dispose()
    }
    if ($actual -ne $digest) { throw 'Gradle Wrapper SHA-256 校验失败。' }
    Move-Item -LiteralPath $temporary -Destination $destination -Force
} finally {
    [IO.File]::Delete($temporary)
}
