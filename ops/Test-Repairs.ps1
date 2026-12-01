[CmdletBinding()]
param([string]$CredentialFile,[switch]$FullOnly,[switch]$ComponentsOnly,[switch]$RegressionOnly)
$ErrorActionPreference='Stop'
if((@($FullOnly,$ComponentsOnly,$RegressionOnly) | Where-Object {$_}).Count -gt 1){throw 'Select at most one scope.'}
$projectRootPath=Split-Path -Parent $PSScriptRoot
if(-not $CredentialFile){$CredentialFile=Join-Path $projectRootPath '.local/middleware-credentials.json'}
$credentials=Get-Content -LiteralPath $CredentialFile -Raw | ConvertFrom-Json
$values=@{'FULL_RABBIT_USERNAME'=$credentials.rabbitmqUser;'FULL_RABBIT_PASSWORD'=$credentials.rabbitmqPassword}
if(Test-Path -LiteralPath (Join-Path $projectRootPath '.tools/jdk-17.0.20.1+1')){$values['JAVA_HOME']=Join-Path $projectRootPath '.tools/jdk-17.0.20.1+1'}
if(Test-Path -LiteralPath (Join-Path $projectRootPath '.tools/gradle-cache')){$values['GRADLE_USER_HOME']=Join-Path $projectRootPath '.tools/gradle-cache'}
foreach($name in @('store','bank','warehouse_a','warehouse_b','delivery','email')){
    $owner=@($credentials.databases | Where-Object database -eq "harbor_$name")
    if($owner.Count -ne 1){throw 'Expected application account missing.'}
    $prefix='FULL_'+$name.ToUpper()
    $values[$prefix+'_DB_URL']="jdbc:postgresql://127.0.0.1:5433/harbor_${name}_full_test"
    $values[$prefix+'_DB_USERNAME']=$owner[0].username;$values[$prefix+'_DB_PASSWORD']=$owner[0].password
}
foreach($name in @('bank','warehouse')){
    $source=if($name -eq 'bank'){'harbor_bank'}else{'harbor_warehouse_a'}
    $owner=@($credentials.databases | Where-Object database -eq $source)[0]
    $prefix=$name.ToUpper()+'_REPAIR_DB'
    $values[$prefix+'_URL']="jdbc:postgresql://127.0.0.1:5433/harbor_${name}_repair_test"
    $values[$prefix+'_USERNAME']=$owner.username;$values[$prefix+'_PASSWORD']=$owner.password
}
$deliveryVhost='harbor-delivery-test-repair-'+[Guid]::NewGuid().ToString()
$owner=@($credentials.databases | Where-Object database -eq 'harbor_delivery')[0]
$values['DELIVERY_TEST_DB_URL']='jdbc:postgresql://127.0.0.1:5433/harbor_delivery_test'
$values['DELIVERY_RUNTIME_DB_URL']='jdbc:postgresql://127.0.0.1:5433/harbor_delivery_runtime_test'
foreach($prefix in @('DELIVERY_TEST_DB','DELIVERY_RUNTIME_DB')){$values[$prefix+'_USERNAME']=$owner.username;$values[$prefix+'_PASSWORD']=$owner.password}
$values['DELIVERY_TEST_RABBIT_USERNAME']=$credentials.rabbitmqUser
$values['DELIVERY_TEST_RABBIT_PASSWORD']=$credentials.rabbitmqPassword
$values['DELIVERY_TEST_RABBIT_VHOST']=$deliveryVhost
$previous=@{};$deliveryVhostCreated=$false
try{
    foreach($key in $values.Keys){$previous[$key]=[Environment]::GetEnvironmentVariable($key,'Process');[Environment]::SetEnvironmentVariable($key,$values[$key],'Process')}
    if(-not $FullOnly -and -not $ComponentsOnly){
        & (Join-Path $PSScriptRoot 'Test-EmailDelivery.ps1') -CredentialFile $CredentialFile
        docker exec harbor-rabbitmq rabbitmqctl add_vhost $deliveryVhost | Out-Null
        if($LASTEXITCODE -ne 0){throw 'Delivery test vhost setup failed.'};$deliveryVhostCreated=$true
        docker exec harbor-rabbitmq rabbitmqctl set_permissions -p $deliveryVhost $credentials.rabbitmqUser '.*' '.*' '.*' | Out-Null
        if($LASTEXITCODE -ne 0){throw 'Delivery test permissions failed.'}
        & (Join-Path $projectRootPath 'gradlew.bat') -p $projectRootPath ':bank-app:postgresTest' ':warehouse-app:postgresTest' ':delivery-app:postgresTest' ':delivery-app:rabbitTest' ':delivery-app:runtimeTest'
        if($LASTEXITCODE -ne 0){throw 'Provider regression failed.'}
    }
    if(-not $RegressionOnly){
        [string[]]$tasks=if($ComponentsOnly){@(':bank-app:test',':bank-app:postgresTest',':warehouse-app:test',':warehouse-app:postgresTest')}else{@(':integration-tests:fullSystemTest')}
        & (Join-Path $projectRootPath 'gradlew.bat') -p $projectRootPath @tasks
        if($LASTEXITCODE -ne 0){throw 'Repair verification failed.'}
    }
}finally{
    if($deliveryVhostCreated){docker exec harbor-rabbitmq rabbitmqctl delete_vhost $deliveryVhost | Out-Null}
    foreach($key in $previous.Keys){[Environment]::SetEnvironmentVariable($key,$previous[$key],'Process')}
}
