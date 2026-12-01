[CmdletBinding()]
param(
    [Parameter(Mandatory)]
    [ValidateSet('harbor_delivery')]
    [string]$ConfirmDatabase,
    [string]$CredentialFile,
    [string]$DatabaseHost = '127.0.0.1',
    [ValidateRange(1, 65535)]
    [int]$DatabasePort = 5433,
    [ValidateRange(1, 3600000)]
    [long]$StageDelayMs = 5000,
    [ValidateRange(0.0, 1.0)]
    [double]$LossProbability = 0.05
)

$ErrorActionPreference = 'Stop'
$projectRootPath = Split-Path -Parent $PSScriptRoot
if (-not $CredentialFile) { $CredentialFile = Join-Path $projectRootPath '.local/middleware-credentials.json' }
$credentials = Get-Content -LiteralPath $CredentialFile -Raw | ConvertFrom-Json
$database = @($credentials.databases | Where-Object database -eq $ConfirmDatabase)
if ($database.Count -ne 1 -or -not $database[0].username -or -not $database[0].password) {
    throw 'Exactly one matching Delivery database credential is required.'
}
$values = @{
    'DB_URL' = "jdbc:postgresql://${DatabaseHost}:${DatabasePort}/$ConfirmDatabase"
    'DB_USERNAME' = $database[0].username
    'DB_PASSWORD' = $database[0].password
    'DELIVERY_SCHEMA_INIT_CONFIRM' = $ConfirmDatabase
    'DELIVERY_STAGE_DELAY_MS' = [string]$StageDelayMs
    'DELIVERY_LOSS_PROBABILITY' = $LossProbability.ToString([Globalization.CultureInfo]::InvariantCulture)
}
$localJdkPath = Join-Path $projectRootPath '.tools/jdk-17.0.20.1+1'
if (Test-Path -LiteralPath $localJdkPath) { $values['JAVA_HOME'] = $localJdkPath }
$localCachePath = Join-Path $projectRootPath '.tools/gradle-cache'
if (Test-Path -LiteralPath $localCachePath) { $values['GRADLE_USER_HOME'] = $localCachePath }
$previous = @{}
try {
    foreach ($key in $values.Keys) {
        $previous[$key] = [Environment]::GetEnvironmentVariable($key, 'Process')
        [Environment]::SetEnvironmentVariable($key, $values[$key], 'Process')
    }
    $javaExecutable = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin/java.exe' } else { (Get-Command java -ErrorAction Stop).Source }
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
    & $gradleExecutable -p $projectRootPath --no-daemon "-Dorg.gradle.jvmargs=-Xmx1g -Dfile.encoding=$encoding" ':delivery-app:initializeDeliverySchema'
    if ($LASTEXITCODE -ne 0) { throw 'Delivery initialization failed; no reset was attempted.' }
} finally {
    foreach ($key in $previous.Keys) { [Environment]::SetEnvironmentVariable($key, $previous[$key], 'Process') }
}
