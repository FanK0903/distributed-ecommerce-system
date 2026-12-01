[CmdletBinding()]
param(
    [Parameter(Mandatory)][switch]$ConfirmTestDatabases,
    [string]$CredentialFile,
    [ValidatePattern('^[A-Za-z0-9_.-]+$')][string]$ContainerName='harbor-postgres'
)
$ErrorActionPreference='Stop'
if(-not $ConfirmTestDatabases){throw 'Explicit confirmation is required.'}
$projectRootPath=Split-Path -Parent $PSScriptRoot
if(-not $CredentialFile){$CredentialFile=Join-Path $projectRootPath '.local/middleware-credentials.json'}
$credentials=Get-Content -LiteralPath $CredentialFile -Raw | ConvertFrom-Json
$store=@($credentials.databases | Where-Object database -eq 'harbor_email')
if($store.Count -ne 1 -or $store[0].username -notmatch '^[A-Za-z_][A-Za-z0-9_]*$'){throw 'A valid Email owner account is required.'}
if($credentials.postgresAdminUser -notmatch '^[A-Za-z_][A-Za-z0-9_]*$'){throw 'A valid local maintenance account is required.'}
$testDatabaseNames=@('harbor_email_test','harbor_email_broker_test')
foreach($databaseName in $testDatabaseNames){
    $ownerName=$store[0].username
    $actualOwner="SELECT pg_get_userbyid(datdba) FROM pg_database WHERE datname='$databaseName';" | docker exec -i $ContainerName psql -U $credentials.postgresAdminUser -d postgres -At -v ON_ERROR_STOP=1
    if($LASTEXITCODE -ne 0){throw 'Database ownership check failed.'}
    if($actualOwner -and $actualOwner.Trim() -ne $ownerName){throw "Existing test database has another owner: $databaseName. No ownership was changed."}
    if(-not $actualOwner){
        "CREATE DATABASE $databaseName OWNER $ownerName;" | docker exec -i $ContainerName psql -U $credentials.postgresAdminUser -d postgres -v ON_ERROR_STOP=1
        if($LASTEXITCODE -ne 0){throw "Could not create $databaseName."}
    }
    "REVOKE CONNECT ON DATABASE $databaseName FROM PUBLIC;" | docker exec -i $ContainerName psql -U $credentials.postgresAdminUser -d postgres -v ON_ERROR_STOP=1
    if($LASTEXITCODE -ne 0){throw 'Test database access configuration failed.'}
    Write-Output "$databaseName ready; existing contents preserved."
}

# E02 receipt compatibility uses a distinct Store-owned database, never the development DB.
$storeReceipt=@($credentials.databases | Where-Object database -eq 'harbor_store')
if($storeReceipt.Count -ne 1 -or $storeReceipt[0].username -notmatch '^[A-Za-z_][A-Za-z0-9_]*$'){throw 'Store test owner required.'}
$databaseName='harbor_store_email_test'
$ownerName=$storeReceipt[0].username
$actualOwner="SELECT pg_get_userbyid(datdba) FROM pg_database WHERE datname='$databaseName';" | docker exec -i $ContainerName psql -U $credentials.postgresAdminUser -d postgres -At -v ON_ERROR_STOP=1
if($LASTEXITCODE -ne 0){throw 'Receipt test database owner check failed.'}
if($actualOwner -and $actualOwner.Trim() -ne $ownerName){throw 'Receipt test database has a different owner; no ownership changed.'}
if(-not $actualOwner){
    "CREATE DATABASE $databaseName OWNER $ownerName;" | docker exec -i $ContainerName psql -U $credentials.postgresAdminUser -d postgres -v ON_ERROR_STOP=1
    if($LASTEXITCODE -ne 0){throw 'Receipt test database creation failed.'}
}
"REVOKE CONNECT ON DATABASE $databaseName FROM PUBLIC;" | docker exec -i $ContainerName psql -U $credentials.postgresAdminUser -d postgres -v ON_ERROR_STOP=1
if($LASTEXITCODE -ne 0){throw 'Receipt test access configuration failed.'}
Write-Output "$databaseName ready; existing contents preserved."
