[CmdletBinding()]
param(
    [Parameter(Mandatory)]
    [ValidateSet('store', 'bank', 'delivery', 'email', 'warehouse-a', 'warehouse-b')]
    [string]$Service,
    [string]$CredentialFile,
    [ValidateRange(1, 65535)]
    [int]$DatabasePort = 5433,
    [string]$DatabaseHost = '127.0.0.1',
    [switch]$SeedDemo
)

$ErrorActionPreference = 'Stop'
$projectRootPath = Split-Path -Parent $PSScriptRoot
if (-not $CredentialFile) {
    $CredentialFile = Join-Path $projectRootPath '.local/middleware-credentials.json'
}
if (-not (Test-Path -LiteralPath $CredentialFile)) {
    throw 'Provide a local credential file; see ops/middleware-credentials.example.json.'
}
$credentials = Get-Content -LiteralPath $CredentialFile -Raw | ConvertFrom-Json
$instances = @{
    'store' = @{ Module = 'store-app'; Database = 'harbor_store'; Port = 8080 }
    'bank' = @{ Module = 'bank-app'; Database = 'harbor_bank'; Port = 8081 }
    'delivery' = @{ Module = 'delivery-app'; Database = 'harbor_delivery'; Port = 8082 }
    'email' = @{ Module = 'email-app'; Database = 'harbor_email'; Port = 8083 }
    'warehouse-a' = @{ Module = 'warehouse-app'; Database = 'harbor_warehouse_a'; Port = 8084; WarehouseId = '00000000-0000-4000-8000-00000000000a' }
    'warehouse-b' = @{ Module = 'warehouse-app'; Database = 'harbor_warehouse_b'; Port = 8085; WarehouseId = '00000000-0000-4000-8000-00000000000b' }
}
$instance = $instances[$Service]
$database = @($credentials.databases | Where-Object database -eq $instance.Database)
if ($database.Count -ne 1 -or -not $database[0].username -or -not $database[0].password) {
    throw ('Missing or duplicate database credentials for ' + $instance.Database)
}
if ($Service -in @('store', 'delivery', 'email') -and
        (-not $credentials.rabbitmqUser -or -not $credentials.rabbitmqPassword)) {
    throw 'RabbitMQ credentials are required for this service.'
}
$jarPath = Join-Path $projectRootPath ($instance.Module + '/build/libs/' + $instance.Module + '-0.1.0-SNAPSHOT.jar')
if (-not (Test-Path -LiteralPath $jarPath)) {
    throw 'Build the project first with ./gradlew.bat build.'
}
$localJdkPath = Join-Path $projectRootPath '.tools/jdk-17.0.20.1+1'
$javaExecutable = if (Test-Path -LiteralPath $localJdkPath) {
    Join-Path $localJdkPath 'bin/java.exe'
} elseif ($env:JAVA_HOME) {
    Join-Path $env:JAVA_HOME 'bin/java.exe'
} else {
    (Get-Command java -ErrorAction Stop).Source
}
if ($SeedDemo -and $Service -notin @('store', 'bank')) { throw '-SeedDemo applies only to Store and Bank.' }
$demoPassword = if ($env:DEMO_PASSWORD) { $env:DEMO_PASSWORD } else { $credentials.demoPassword }
if ($SeedDemo -and $Service -eq 'store' -and
        ([string]::IsNullOrWhiteSpace($demoPassword) -or $demoPassword.Length -lt 12 -or
         [System.Text.Encoding]::UTF8.GetByteCount($demoPassword) -gt 72 -or $demoPassword.StartsWith('<'))) {
    throw 'Set demoPassword in the private local configuration or DEMO_PASSWORD before seeding Store.'
}
$serviceEnvironment = @{
    'INTERNAL_SERVICE_TOKEN' = $credentials.internalServiceToken
    'DEMO_SEED_ENABLED' = if ($SeedDemo) { 'true' } else { 'false' }
    'DEMO_PASSWORD' = if ($Service -eq 'store' -and $SeedDemo) { $demoPassword } else { '' }
    'SERVER_PORT' = [string]$instance.Port
    'INSTANCE_ID' = $Service
    'WAREHOUSE_ID' = if ($instance.WarehouseId) { $instance.WarehouseId } else { '' }
    'DB_URL' = "jdbc:postgresql://${DatabaseHost}:${DatabasePort}/$($instance.Database)"
    'DB_USERNAME' = $database[0].username
    'DB_PASSWORD' = $database[0].password
    'RABBITMQ_HOST' = '127.0.0.1'
    'RABBITMQ_PORT' = '5672'
    'RABBITMQ_USERNAME' = $credentials.rabbitmqUser
    'RABBITMQ_PASSWORD' = $credentials.rabbitmqPassword
    'RABBITMQ_VIRTUAL_HOST' = $credentials.rabbitmqVhost
}
$previousEnvironment = @{}
try {
    foreach ($key in $serviceEnvironment.Keys) {
        $previousEnvironment[$key] = [Environment]::GetEnvironmentVariable($key, 'Process')
        [Environment]::SetEnvironmentVariable($key, $serviceEnvironment[$key], 'Process')
    }
    & $javaExecutable '-Xms64m' '-Xmx256m' '-jar' $jarPath
    if ($LASTEXITCODE -ne 0) {
        throw ('Service exited with code ' + $LASTEXITCODE)
    }
} finally {
    foreach ($key in $previousEnvironment.Keys) {
        [Environment]::SetEnvironmentVariable($key, $previousEnvironment[$key], 'Process')
    }
}
