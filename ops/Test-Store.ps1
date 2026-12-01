[CmdletBinding()]
param([string]$CredentialFile)

$ErrorActionPreference = 'Stop'
$projectRootPath = Split-Path -Parent $PSScriptRoot
if (-not $CredentialFile) { $CredentialFile = Join-Path $projectRootPath '.local/middleware-credentials.json' }
$credentials = Get-Content -LiteralPath $CredentialFile -Raw | ConvertFrom-Json
$database = @($credentials.databases | Where-Object database -eq 'harbor_store')
if ($database.Count -ne 1) { throw 'Exactly one Store account credential is required.' }
$values = @{
    'STORE_P06_TEST_DB_URL' = 'jdbc:postgresql://127.0.0.1:5433/harbor_store_p06_test'
    'STORE_P05_WEB_TEST_DB_URL' = 'jdbc:postgresql://127.0.0.1:5433/harbor_store_p05_web_test'
    'STORE_P05_TEST_DB_URL' = 'jdbc:postgresql://127.0.0.1:5433/harbor_store_p05_test'
    'STORE_P04_WEB_TEST_DB_URL' = 'jdbc:postgresql://127.0.0.1:5433/harbor_store_p04_web_test'
    'STORE_P04_TEST_DB_URL' = 'jdbc:postgresql://127.0.0.1:5433/harbor_store_p04_test'
    'STORE_TEST_DB_URL' = 'jdbc:postgresql://127.0.0.1:5433/harbor_store_p01_test'
    'STORE_P03_TEST_DB_URL' = 'jdbc:postgresql://127.0.0.1:5433/harbor_store_p03_test'
    'STORE_P02_TEST_DB_URL' = 'jdbc:postgresql://127.0.0.1:5433/harbor_store_p02_test'
    'STORE_TEST_RABBIT_USERNAME' = $credentials.rabbitmqUser
    'STORE_TEST_RABBIT_PASSWORD' = $credentials.rabbitmqPassword
    'STORE_TEST_RABBIT_VHOST' = $credentials.rabbitmqVhost
    'STORE_TEST_DB_USERNAME' = $database[0].username
    'STORE_TEST_DB_PASSWORD' = $database[0].password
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
    & (Join-Path $projectRootPath 'gradlew.bat') -p $projectRootPath build ':store-app:postgresTest' ':store-app:rabbitTest'
    if ($LASTEXITCODE -ne 0) { throw 'Store verification failed.' }
} finally {
    foreach ($key in $previous.Keys) { [Environment]::SetEnvironmentVariable($key, $previous[$key], 'Process') }
}
