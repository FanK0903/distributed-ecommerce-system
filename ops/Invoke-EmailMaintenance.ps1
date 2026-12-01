[CmdletBinding()]
param(
    [Parameter(Mandatory)]
    [ValidateSet('harbor_email')]
    [string]$ConfirmDatabase,
    [Parameter(Mandatory)][ValidateSet('RETRY_NOTIFICATION','REPLAY_OUTBOX','REPLAY_FAILURE')][string]$Action,
    [Parameter(Mandatory)][guid]$RequestId,
    [Parameter(Mandatory)][guid]$ResourceId,
    [Parameter(Mandatory)][ValidateRange(0, [long]::MaxValue)][long]$ExpectedVersion,
    [Parameter(Mandatory)][ValidateLength(1,200)][string]$Reason,
    [string]$CredentialFile,
    [string]$DatabaseHost = '127.0.0.1',
    [ValidateRange(1, 65535)]
    [int]$DatabasePort = 5433
)

$ErrorActionPreference = 'Stop'
$projectRootPath = Split-Path -Parent $PSScriptRoot
if (-not $CredentialFile) {
    $CredentialFile = Join-Path $projectRootPath '.local/middleware-credentials.json'
}
$credentials = Get-Content -LiteralPath $CredentialFile -Raw | ConvertFrom-Json
$database = @($credentials.databases | Where-Object database -eq $ConfirmDatabase)
if ($database.Count -ne 1 -or -not $database[0].username -or -not $database[0].password) {
    throw 'Exactly one Email database credential is required.'
}
$values = @{
    'DB_URL' = "jdbc:postgresql://${DatabaseHost}:${DatabasePort}/$ConfirmDatabase"
    'DB_USERNAME' = $database[0].username
    'DB_PASSWORD' = $database[0].password
     'EMAIL_MAINTENANCE_CONFIRM' = $ConfirmDatabase
    'EMAIL_ACTION' = $Action
    'EMAIL_ACTION_REQUEST_ID' = $RequestId.ToString()
    'EMAIL_ACTION_RESOURCE_ID' = $ResourceId.ToString()
    'EMAIL_ACTION_EXPECTED_VERSION' = $ExpectedVersion.ToString()
    'EMAIL_ACTION_REASON' = $Reason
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
    & (Join-Path $projectRootPath 'gradlew.bat') -p $projectRootPath --no-daemon ':email-app:maintainEmail'
    if ($LASTEXITCODE -ne 0) { throw 'Schema initialization was refused or failed; existing data was not reset.' }
} finally {
    foreach ($key in $previous.Keys) {
        [Environment]::SetEnvironmentVariable($key, $previous[$key], 'Process')
    }
}
