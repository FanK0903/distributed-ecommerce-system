[CmdletBinding()]
param([ValidateRange(1,10)][int]$TimeoutSeconds=2)
$ErrorActionPreference='Stop'
$projectRootPath=Split-Path -Parent $PSScriptRoot
$providers=@(
    @{Name='bank';Module='bank-app';Port=8081},
    @{Name='delivery';Module='delivery-app';Port=8082},
    @{Name='email';Module='email-app';Port=8083},
    @{Name='warehouse-a';Module='warehouse-app';Port=8084},
    @{Name='warehouse-b';Module='warehouse-app';Port=8085}
)
$results=@()
foreach($provider in $providers){
    $sourcePath=Join-Path $projectRootPath ($provider.Module+'/src/main/java')
    $businessFiles=@(Get-ChildItem -LiteralPath $sourcePath -Recurse -Filter '*.java' | Where-Object {(Get-Content -LiteralPath $_.FullName -Raw) -match '@(RestController|Entity|RabbitListener)\b'})
    $healthy=$false
    try{$healthy=(Invoke-RestMethod -Uri ('http://127.0.0.1:'+$provider.Port+'/actuator/health/readiness') -TimeoutSec $TimeoutSeconds).status -eq 'UP'}catch{}
    $results+=[pscustomobject]@{provider=$provider.Name;businessSourceFiles=$businessFiles.Count;readinessUp=$healthy;state=if($businessFiles.Count -eq 0){'IMPLEMENTATION_MISSING'}elseif(-not $healthy){'NOT_READY'}else{'REQUIRES_BUSINESS_ACCEPTANCE'}}
}
$blocked=@($results | Where-Object {$_.state -ne 'REQUIRES_BUSINESS_ACCEPTANCE'}).Count -gt 0
$report=[pscustomobject]@{checkedAt=[DateTimeOffset]::UtcNow.ToString('o');overall=if($blocked){'BLOCKED_PROVIDER_IMPLEMENTATION_OR_READINESS'}else{'READY_FOR_BUSINESS_ACCEPTANCE'};realBusinessAcceptancePassed=$false;providers=$results}
$reportPath=Join-Path $projectRootPath '.local/provider-preflight.json'
$report | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath $reportPath
$results | Format-Table -AutoSize
Write-Output 'This is a source/readiness preflight, not business or failure-scenario acceptance.'
if($blocked){exit 2}
