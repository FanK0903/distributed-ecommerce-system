[CmdletBinding()]
param([Parameter(Mandatory)][switch]$ConfirmTestDatabases,[string]$CredentialFile)
$ErrorActionPreference='Stop'
if(-not $ConfirmTestDatabases){throw 'Explicit test-database confirmation required.'}
$projectRootPath=Split-Path -Parent $PSScriptRoot
if(-not $CredentialFile){$CredentialFile=Join-Path $projectRootPath '.local/middleware-credentials.json'}
$credentials=Get-Content -LiteralPath $CredentialFile -Raw | ConvertFrom-Json
if($credentials.postgresAdminUser -notmatch '^[A-Za-z_][A-Za-z0-9_]*$'){throw 'Valid local maintenance account required.'}
foreach($spec in @(@{Name='harbor_store_email_e03_test';Source='harbor_store'},@{Name='harbor_email_e03_test';Source='harbor_email'})){
    $owner=@($credentials.databases | Where-Object database -eq $spec.Source)
    if($owner.Count -ne 1 -or $owner[0].username -notmatch '^[A-Za-z_][A-Za-z0-9_]*$'){throw 'Expected test database owner missing.'}
    $name=$spec.Name;$ownerName=$owner[0].username
    $actual="SELECT pg_get_userbyid(datdba) FROM pg_database WHERE datname='$name';" | docker exec -i harbor-postgres psql -U $credentials.postgresAdminUser -d postgres -At -v ON_ERROR_STOP=1
    if($LASTEXITCODE -ne 0){throw 'Database owner check failed.'}
    if($actual -and $actual.Trim() -ne $ownerName){throw "Unexpected owner for $name; no ownership changed."}
    if(-not $actual){
        "CREATE DATABASE $name OWNER $ownerName;" | docker exec -i harbor-postgres psql -U $credentials.postgresAdminUser -d postgres -v ON_ERROR_STOP=1
        if($LASTEXITCODE -ne 0){throw 'Test database creation failed.'}
    }
    "REVOKE CONNECT ON DATABASE $name FROM PUBLIC;" | docker exec -i harbor-postgres psql -U $credentials.postgresAdminUser -d postgres -v ON_ERROR_STOP=1
    if($LASTEXITCODE -ne 0){throw 'Test database access setup failed.'}
    "$name ready; existing contents preserved."
}
