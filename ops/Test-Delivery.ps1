[CmdletBinding()]
param(
    [switch]$Postgres,
    [switch]$Rabbit,
    [switch]$Runtime
)

$ErrorActionPreference = 'Stop'
$projectRootPath = Split-Path -Parent $PSScriptRoot
$tasks = @(':delivery-app:test', ':delivery-app:bootJar')
$requiredVariables = @()
if ($Postgres) {
    $tasks += ':delivery-app:postgresTest'
    $requiredVariables += @('DELIVERY_TEST_DB_URL', 'DELIVERY_TEST_DB_USERNAME', 'DELIVERY_TEST_DB_PASSWORD')
}
if ($Rabbit -or $Runtime) {
    $requiredVariables += @('DELIVERY_TEST_RABBIT_USERNAME', 'DELIVERY_TEST_RABBIT_PASSWORD', 'DELIVERY_TEST_RABBIT_VHOST')
}
if ($Rabbit) { $tasks += ':delivery-app:rabbitTest' }
if ($Runtime) {
    $tasks += ':delivery-app:runtimeTest'
    $requiredVariables += @('DELIVERY_RUNTIME_DB_URL', 'DELIVERY_RUNTIME_DB_USERNAME', 'DELIVERY_RUNTIME_DB_PASSWORD')
}
foreach ($key in $requiredVariables) {
    if (-not [Environment]::GetEnvironmentVariable($key, 'Process')) { throw "Set $key locally before running this verification." }
}

$previousJava = $env:JAVA_HOME
$previousCache = $env:GRADLE_USER_HOME
try {
    $localJdkPath = Join-Path $projectRootPath '.tools/jdk-17.0.20.1+1'
    if (Test-Path -LiteralPath $localJdkPath) { $env:JAVA_HOME = $localJdkPath }
    $localCachePath = Join-Path $projectRootPath '.tools/gradle-cache'
    if (Test-Path -LiteralPath $localCachePath) { $env:GRADLE_USER_HOME = $localCachePath }
    $javaExecutable = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin/java.exe' } else { (Get-Command java -ErrorAction Stop).Source }
    # Java 17 reads Windows argument files using its native encoding, including Chinese paths.
    $savedErrorAction = $ErrorActionPreference
    try {
        # Windows PowerShell 5.1 wraps native stderr as ErrorRecord even on success.
        $ErrorActionPreference = 'Continue'
        $javaSettings = & $javaExecutable -XshowSettings:properties -version 2>&1
        $javaSettingsExitCode = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $savedErrorAction
    }
    if ($javaSettingsExitCode -ne 0) { throw 'Java could not report its runtime settings.' }
    $encodingMatch = [regex]::Match(($javaSettings -join "`n"), 'native.encoding\s*=\s*(\S+)')
    $encoding = if ($encodingMatch.Success) { $encodingMatch.Groups[1].Value } else { 'UTF-8' }
    $localGradlePath = Join-Path $projectRootPath '.tools/gradle-8.14.3/bin/gradle.bat'
    $gradleExecutable = if (Test-Path -LiteralPath $localGradlePath) { $localGradlePath } else { Join-Path $projectRootPath 'gradlew.bat' }
    & $gradleExecutable -p $projectRootPath --no-daemon --console=plain "-Dorg.gradle.jvmargs=-Xmx1g -Dfile.encoding=$encoding" @tasks
    if ($LASTEXITCODE -ne 0) { throw 'Delivery verification failed; inspect delivery-app/build/reports/tests.' }
} finally {
    $env:JAVA_HOME = $previousJava
    $env:GRADLE_USER_HOME = $previousCache
}
