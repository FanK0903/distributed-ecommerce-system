[CmdletBinding()]
param([Parameter(Mandatory)][switch]$ConfirmTestDatabases, [string]$CredentialFile)
$ErrorActionPreference='Stop'
if(-not $ConfirmTestDatabases){throw 'Test database confirmation required.'}
$projectRootPath=Split-Path -Parent $PSScriptRoot
if(-not $CredentialFile){$CredentialFile=Join-Path $projectRootPath '.local/middleware-credentials.json'}
$credentials=Get-Content -LiteralPath $CredentialFile -Raw | ConvertFrom-Json
$specs=@(
    @{Name='harbor_bank_repair_test';Owner='harbor_bank'},
    @{Name='harbor_warehouse_repair_test';Owner='harbor_warehouse_a'},
    @{Name='harbor_delivery_test';Owner='harbor_delivery'},
    @{Name='harbor_delivery_runtime_test';Owner='harbor_delivery'}
)
foreach($name in @('store','bank','warehouse_a','warehouse_b','delivery','email')){
    $specs+=@{Name="harbor_${name}_full_test";Owner="harbor_$name"}
}
foreach($spec in $specs){
    $owner=@($credentials.databases | Where-Object database -eq $spec.Owner)
    if($owner.Count -ne 1 -or $owner[0].username -notmatch '^[A-Za-z_][A-Za-z0-9_]*$'){throw 'Invalid database owner.'}
    $testName=$spec.Name;$ownerName=$owner[0].username
    $actual="SELECT pg_get_userbyid(datdba) FROM pg_database WHERE datname='$testName';" | docker exec -i harbor-postgres psql -U $credentials.postgresAdminUser -d postgres -At -v ON_ERROR_STOP=1
    if($LASTEXITCODE -ne 0){throw 'Owner inspection failed.'}
    if($actual -and $actual.Trim() -ne $ownerName){throw "Unexpected owner: $testName"}
    if(-not $actual){
        "CREATE DATABASE $testName OWNER $ownerName;" | docker exec -i harbor-postgres psql -U $credentials.postgresAdminUser -d postgres -v ON_ERROR_STOP=1
        if($LASTEXITCODE -ne 0){throw 'Test database creation failed.'}
    }
    "REVOKE CONNECT ON DATABASE $testName FROM PUBLIC;" | docker exec -i harbor-postgres psql -U $credentials.postgresAdminUser -d postgres -v ON_ERROR_STOP=1
    if($LASTEXITCODE -ne 0){throw 'Access setup failed.'}
    Write-Output "$testName ready; existing contents preserved."
}
