[CmdletBinding()]
param(
    [ValidateSet('unit', 'providers', 'system')][string]$Scope = 'unit',
    [string]$CredentialFile,
    [switch]$RerunTests,
    [switch]$Offline
)

$ErrorActionPreference = 'Stop'
$projectRootPath = Split-Path -Parent $PSScriptRoot
$values = @{}
if (Test-Path -LiteralPath (Join-Path $projectRootPath '.tools/jdk-17.0.20.1+1')) {
    $values['JAVA_HOME'] = Join-Path $projectRootPath '.tools/jdk-17.0.20.1+1'
}
if (Test-Path -LiteralPath (Join-Path $projectRootPath '.tools/gradle-cache')) {
    $values['GRADLE_USER_HOME'] = Join-Path $projectRootPath '.tools/gradle-cache'
}
if ($Scope -ne 'unit') {
    if (-not $CredentialFile) { $CredentialFile = Join-Path $projectRootPath '.local/middleware-credentials.json' }
    $credentials = Get-Content -LiteralPath $CredentialFile -Raw | ConvertFrom-Json
    $owners = @{}
    foreach ($name in @('store', 'bank', 'warehouse_a', 'warehouse_b', 'delivery', 'email')) {
        $owner = @($credentials.databases | Where-Object database -eq "harbor_$name")
        if ($owner.Count -ne 1 -or -not $owner[0].username -or -not $owner[0].password) { throw 'Expected local application account missing.' }
        $owners[$name] = $owner[0]
    }
    if ($Scope -eq 'providers') {
        foreach ($name in @('bank', 'warehouse')) {
            $owner = if ($name -eq 'bank') { $owners.bank } else { $owners.warehouse_a }
            $prefix = $name.ToUpperInvariant() + '_REPAIR_DB'
            $values[$prefix + '_URL'] = "jdbc:postgresql://127.0.0.1:5433/harbor_${name}_repair_test"
            $values[$prefix + '_USERNAME'] = $owner.username
            $values[$prefix + '_PASSWORD'] = $owner.password
        }
        $values['DELIVERY_TEST_DB_URL'] = 'jdbc:postgresql://127.0.0.1:5433/harbor_delivery_test'
        $values['DELIVERY_TEST_DB_USERNAME'] = $owners.delivery.username
        $values['DELIVERY_TEST_DB_PASSWORD'] = $owners.delivery.password
    } else {
        foreach ($name in $owners.Keys) {
            $prefix = 'FULL_' + $name.ToUpperInvariant()
            $values[$prefix + '_DB_URL'] = "jdbc:postgresql://127.0.0.1:5433/harbor_${name}_full_test"
            $values[$prefix + '_DB_USERNAME'] = $owners[$name].username
            $values[$prefix + '_DB_PASSWORD'] = $owners[$name].password
        }
        if (-not $credentials.rabbitmqUser -or -not $credentials.rabbitmqPassword) { throw 'Private RabbitMQ credentials required.' }
        $values['FULL_RABBIT_USERNAME'] = $credentials.rabbitmqUser
        $values['FULL_RABBIT_PASSWORD'] = $credentials.rabbitmqPassword
    }
}
$task = switch ($Scope) {
    'unit' { 'challengeTest' }
    'providers' { 'challengePostgresTest' }
    'system' { ':integration-tests:challengeSystemTest' }
}
$previous = @{}
try {
    foreach ($key in $values.Keys) {
        $previous[$key] = [Environment]::GetEnvironmentVariable($key, 'Process')
        [Environment]::SetEnvironmentVariable($key, $values[$key], 'Process')
    }
    # Explicit test invocation only. Provisioning and middleware startup are separate operations.
    [string[]]$arguments = @('-p', $projectRootPath, $task, '--continue', '--console=plain')
    if ($RerunTests) { $arguments += '--rerun-tasks' }
    if ($Offline) { $arguments += '--offline' }
    & (Join-Path $projectRootPath 'gradlew.bat') @arguments
    if ($LASTEXITCODE -ne 0) { throw "Challenge suite failed: $Scope. Inspect generated reports before changing assertions." }
} finally {
    foreach ($key in $previous.Keys) { [Environment]::SetEnvironmentVariable($key, $previous[$key], 'Process') }
}
