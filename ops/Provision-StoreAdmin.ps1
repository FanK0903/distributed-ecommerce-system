[CmdletBinding()]
param(
    [Parameter(Mandatory)][ValidateSet('harbor_store')][string]$ConfirmDatabase,
    [ValidatePattern('^[A-Za-z0-9._-]{3,100}$')][string]$Username='store-admin',
    [string]$Email='store-admin@example.test',
    [string]$CredentialFile
)
$ErrorActionPreference='Stop'
$projectRootPath=Split-Path -Parent $PSScriptRoot
if(-not $CredentialFile){$CredentialFile=Join-Path $projectRootPath '.local/middleware-credentials.json'}
$credentials=Get-Content -LiteralPath $CredentialFile -Raw | ConvertFrom-Json
$database=@($credentials.databases | Where-Object database -eq $ConfirmDatabase)
if($database.Count -ne 1){throw 'Exactly one Store database credential is required.'}
$adminPath=Join-Path $projectRootPath '.local/store-admin-credentials.json'
if(Test-Path -LiteralPath $adminPath){
    $admin=Get-Content -LiteralPath $adminPath -Raw | ConvertFrom-Json
    if($admin.username -ne $Username -or $admin.email -ne $Email){throw 'Existing local administrator file differs; it was not overwritten.'}
}else{
    $random=[byte[]]::new(24);$generator=[System.Security.Cryptography.RandomNumberGenerator]::Create()
    try{$generator.GetBytes($random)}finally{$generator.Dispose()}
    $admin=[pscustomobject]@{username=$Username;email=$Email;password=[Convert]::ToBase64String($random)}
}
$values=@{
    'DB_URL'="jdbc:postgresql://127.0.0.1:5433/$ConfirmDatabase";'DB_USERNAME'=$database[0].username;'DB_PASSWORD'=$database[0].password
    'STORE_ADMIN_CONFIRM'=$ConfirmDatabase;'STORE_ADMIN_USERNAME'=$admin.username;'STORE_ADMIN_EMAIL'=$admin.email;'STORE_ADMIN_PASSWORD'=$admin.password
    'JAVA_HOME'=(Join-Path $projectRootPath '.tools/jdk-17.0.20.1+1');'GRADLE_USER_HOME'=(Join-Path $projectRootPath '.tools/gradle-cache')
}
$previous=@{}
try{
    foreach($key in $values.Keys){$previous[$key]=[Environment]::GetEnvironmentVariable($key,'Process');[Environment]::SetEnvironmentVariable($key,$values[$key],'Process')}
    & (Join-Path $projectRootPath 'gradlew.bat') -p $projectRootPath ':store-app:provisionStoreAdmin'
    if($LASTEXITCODE -ne 0){throw 'Administrator provisioning was refused or failed; no local credential file was overwritten.'}
    if(-not(Test-Path -LiteralPath $adminPath)){$admin | ConvertTo-Json | Set-Content -LiteralPath $adminPath}
    Write-Output 'Administrator ready. Credentials are in ignored .local/store-admin-credentials.json; do not commit or share this file.'
}finally{
    foreach($key in $previous.Keys){[Environment]::SetEnvironmentVariable($key,$previous[$key],'Process')}
}
