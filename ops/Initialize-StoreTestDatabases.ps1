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
$store=@($credentials.databases | Where-Object database -eq 'harbor_store')
if($store.Count -ne 1 -or $store[0].username -notmatch '^[A-Za-z_][A-Za-z0-9_]*$'){throw 'A valid Store owner account is required.'}
if($credentials.postgresAdminUser -notmatch '^[A-Za-z_][A-Za-z0-9_]*$'){throw 'A valid local maintenance account is required.'}
$testDatabaseNames=@('harbor_store_p01_test','harbor_store_p02_test','harbor_store_p03_test','harbor_store_p04_test','harbor_store_p04_web_test','harbor_store_p05_test','harbor_store_p05_web_test','harbor_store_p06_test')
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
