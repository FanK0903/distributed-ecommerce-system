[CmdletBinding()]
param(
    [string]$CredentialFile,
    [ValidateRange(30, 600)]
    [int]$StartupTimeoutSeconds = 180
)

$ErrorActionPreference = 'Stop'
$projectRootPath = Split-Path -Parent $PSScriptRoot
if (-not $CredentialFile) {
    $CredentialFile = Join-Path $projectRootPath '.local/middleware-credentials.json'
}
if (-not (Test-Path -LiteralPath $CredentialFile)) {
    throw 'A local credential file is required.'
}
$instances = @(
    @{ Name = 'store'; Port = 8080; Messaging = $true },
    @{ Name = 'bank'; Port = 8081; Messaging = $false },
    @{ Name = 'delivery'; Port = 8082; Messaging = $true },
    @{ Name = 'email'; Port = 8083; Messaging = $true },
    @{ Name = 'warehouse-a'; Port = 8084; Messaging = $false },
    @{ Name = 'warehouse-b'; Port = 8085; Messaging = $false }
)
foreach ($instance in $instances) {
    if (Get-NetTCPConnection -LocalPort $instance.Port -State Listen -ErrorAction SilentlyContinue) {
        throw ('Port is already occupied: ' + $instance.Port + '. Stop that instance before the smoke check.')
    }
}
$logDirectoryPath = Join-Path $projectRootPath ('.local/framework-check-' + (Get-Date -Format 'yyyyMMdd-HHmmss'))
New-Item -ItemType Directory -Path $logDirectoryPath | Out-Null
$launcherPath = Join-Path $PSScriptRoot 'Start-HarborService.ps1'
$shellExecutable = (Get-Command pwsh -ErrorAction Stop).Source
$startedProcesses = @()
$results = @()
try {
    foreach ($instance in $instances) {
        $arguments = @('-NoProfile', '-File', ('"' + $launcherPath + '"'),
                '-Service', $instance.Name, '-CredentialFile', ('"' + $CredentialFile + '"'))
        $process = Start-Process -FilePath $shellExecutable -ArgumentList $arguments `
                -WorkingDirectory $projectRootPath -WindowStyle Hidden -PassThru `
                -RedirectStandardOutput (Join-Path $logDirectoryPath ($instance.Name + '.out.log')) `
                -RedirectStandardError (Join-Path $logDirectoryPath ($instance.Name + '.err.log'))
        $startedProcesses += $process
    }
    $deadline = (Get-Date).AddSeconds($StartupTimeoutSeconds)
    foreach ($instance in $instances) {
        $health = $null
        do {
            try {
                $health = Invoke-RestMethod -Uri ('http://127.0.0.1:' + $instance.Port + '/actuator/health') -TimeoutSec 5
            } catch {
                $health = $null
                Start-Sleep -Milliseconds 500
            }
        } while (($null -eq $health -or $health.status -ne 'UP') -and (Get-Date) -lt $deadline)
        if ($null -eq $health -or $health.status -ne 'UP' -or $health.components.db.status -ne 'UP') {
            throw ('Database/application readiness failed for ' + $instance.Name + '; inspect ' + $logDirectoryPath)
        }
        if ($instance.Messaging -and $health.components.rabbit.status -ne 'UP') {
            throw ('RabbitMQ readiness failed for ' + $instance.Name)
        }
        foreach ($probe in @('liveness', 'readiness')) {
            $probeHealth = Invoke-RestMethod -Uri ('http://127.0.0.1:' + $instance.Port + '/actuator/health/' + $probe) -TimeoutSec 5
            if ($probeHealth.status -ne 'UP') {
                throw ($probe + ' failed for ' + $instance.Name)
            }
        }
        $results += [pscustomobject]@{
            instance = $instance.Name
            port = $instance.Port
            health = 'UP'
            database = $health.components.db.status
            rabbitmq = if ($instance.Messaging) { $health.components.rabbit.status } else { 'not-required' }
        }
        Write-Host ($instance.Name + ': application, database and required middleware UP')
    }
    $blockedStatus = $null
    try {
        $response = Invoke-WebRequest -Uri 'http://127.0.0.1:8080/api/v1/orders' -TimeoutSec 5 -SkipHttpErrorCheck
        $blockedStatus = [int]$response.StatusCode
    } catch {
        throw 'Unable to verify the Store framework security boundary.'
    }
    if ($blockedStatus -ne 401) {
        throw ('Expected HTTP 401 for an unauthenticated Store API; received HTTP ' + $blockedStatus)
    }
    $results | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath (Join-Path $logDirectoryPath 'health-results.json') -Encoding utf8
    Write-Host 'PASS: six instances, dependency health, probes and Store unauthenticated API boundary.'
} finally {
    foreach ($process in $startedProcesses) {
        $childProcesses = Get-CimInstance Win32_Process -Filter ('ParentProcessId = ' + $process.Id) -ErrorAction SilentlyContinue
        foreach ($child in $childProcesses) {
            if ($child.Name -eq 'java.exe') {
                Stop-Process -Id $child.ProcessId -Force -ErrorAction SilentlyContinue
            }
        }
        Stop-Process -Id $process.Id -Force -ErrorAction SilentlyContinue
    }
    Write-Host 'Stopped only the application processes started by this check; middleware remains running.'
}
