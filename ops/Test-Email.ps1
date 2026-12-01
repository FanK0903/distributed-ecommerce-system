[CmdletBinding()]
param([string]$CredentialFile)

$ErrorActionPreference = 'Stop'
$projectRootPath = Split-Path -Parent $PSScriptRoot
if (-not $CredentialFile) { $CredentialFile = Join-Path $projectRootPath '.local/middleware-credentials.json' }
$credentials = Get-Content -LiteralPath $CredentialFile -Raw | ConvertFrom-Json
$database = @($credentials.databases | Where-Object database -eq 'harbor_email')
if ($database.Count -ne 1) { throw 'Exactly one Email account credential is required.' }
$storeReceipt=@($credentials.databases | Where-Object database -eq 'harbor_store')
if($storeReceipt.Count -ne 1){throw 'Exactly one Store test owner credential required.'}
$values = @{
    'EMAIL_RECEIPT_STORE_DB_URL' = 'jdbc:postgresql://127.0.0.1:5433/harbor_store_email_test'
    'EMAIL_RECEIPT_STORE_DB_USERNAME' = $storeReceipt[0].username
    'EMAIL_RECEIPT_STORE_DB_PASSWORD' = $storeReceipt[0].password
    'EMAIL_TEST_DB_URL' = 'jdbc:postgresql://127.0.0.1:5433/harbor_email_test'
    'EMAIL_BROKER_TEST_DB_URL' = 'jdbc:postgresql://127.0.0.1:5433/harbor_email_broker_test'
    'EMAIL_TEST_DB_USERNAME' = $database[0].username
    'EMAIL_TEST_DB_PASSWORD' = $database[0].password
    'EMAIL_TEST_RABBIT_USERNAME' = $credentials.rabbitmqUser
    'EMAIL_TEST_RABBIT_PASSWORD' = $credentials.rabbitmqPassword
    'EMAIL_TEST_RABBIT_VHOST' = $credentials.rabbitmqVhost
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
    & (Join-Path $projectRootPath 'gradlew.bat') -p $projectRootPath build ':email-app:postgresTest' ':email-app:rabbitTest'
    if ($LASTEXITCODE -ne 0) { throw 'Email verification failed.' }
} finally {
    foreach ($key in $previous.Keys) { [Environment]::SetEnvironmentVariable($key, $previous[$key], 'Process') }
}
