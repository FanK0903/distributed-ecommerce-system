[CmdletBinding()]
param(
    [Parameter(Mandatory)]
    [ValidateSet('warehouse-a', 'warehouse-b')]
    [string]$Instance,
    [Parameter(Mandatory)]
    [ValidateSet('harbor_warehouse_a', 'harbor_warehouse_b')]
    [string]$ConfirmDatabase,
    [Parameter(Mandatory)]
    [ValidatePattern('^[0-9a-fA-F-]{36}$')]
    [string]$WarehouseId,
    [Parameter(Mandatory)]
    [ValidatePattern('^[0-9a-fA-F-]{36}$')]
    [string]$MugProductId,
    [ValidateRange(0, 2147483647)]
    [int]$MugOnHand = 0,
    [ValidatePattern('^[0-9a-fA-F-]{36}$')]
    [string]$NotebookProductId,
    [ValidateRange(0, 2147483647)]
    [int]$NotebookOnHand = 0,
    [string]$CredentialFile,
    [string]$DatabaseHost = '127.0.0.1',
    [ValidateRange(1, 65535)]
    [int]$DatabasePort = 5433
)

$ErrorActionPreference = 'Stop'
$expected = @{
    'warehouse-a' = @{ Database = 'harbor_warehouse_a'; Id = '00000000-0000-4000-8000-00000000000a' }
    'warehouse-b' = @{ Database = 'harbor_warehouse_b'; Id = '00000000-0000-4000-8000-00000000000b' }
}[$Instance]
if ($ConfirmDatabase -ne $expected.Database -or $WarehouseId.ToLowerInvariant() -ne $expected.Id) {
    throw 'Instance, database confirmation and Warehouse ID do not match the fixed A/B configuration.'
}
if ($NotebookProductId -and $MugProductId -eq $NotebookProductId) {
    throw 'Each SKU must use a different Store product UUID.'
}
if (-not $NotebookProductId -and $NotebookOnHand -ne 0) {
    throw 'NotebookOnHand requires NotebookProductId.'
}

$projectRootPath = Split-Path -Parent $PSScriptRoot
if (-not $CredentialFile) {
    $CredentialFile = Join-Path $projectRootPath '.local/middleware-credentials.json'
}
$credentials = Get-Content -LiteralPath $CredentialFile -Raw | ConvertFrom-Json
$database = @($credentials.databases | Where-Object database -eq $ConfirmDatabase)
if ($database.Count -ne 1 -or -not $database[0].username -or -not $database[0].password) {
    throw 'Exactly one matching Warehouse database credential is required.'
}
if (-not $credentials.internalServiceToken) { throw 'The internal service token is required.' }

$values = @{
    'DB_URL' = "jdbc:postgresql://${DatabaseHost}:${DatabasePort}/$ConfirmDatabase"
    'DB_USERNAME' = $database[0].username
    'DB_PASSWORD' = $database[0].password
    'INSTANCE_ID' = $Instance
    'WAREHOUSE_ID' = $WarehouseId
    'INTERNAL_SERVICE_TOKEN' = $credentials.internalServiceToken
    'WAREHOUSE_SCHEMA_INIT_CONFIRM' = $ConfirmDatabase
    'MUG_SKU' = 'HARBOR-MUG'
    'MUG_PRODUCT_ID' = $MugProductId
    'MUG_ON_HAND' = [string]$MugOnHand
}
if ($NotebookProductId) {
    $values['NOTEBOOK_SKU'] = 'HARBOR-NOTEBOOK'
    $values['NOTEBOOK_PRODUCT_ID'] = $NotebookProductId
    $values['NOTEBOOK_ON_HAND'] = [string]$NotebookOnHand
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
    & (Join-Path $projectRootPath 'gradlew.bat') -p $projectRootPath --no-daemon ':warehouse-app:initializeWarehouseSchema'
    if ($LASTEXITCODE -ne 0) { throw 'Warehouse initialization was refused or failed; existing data was not reset.' }
} finally {
    foreach ($key in $previous.Keys) {
        [Environment]::SetEnvironmentVariable($key, $previous[$key], 'Process')
    }
}
