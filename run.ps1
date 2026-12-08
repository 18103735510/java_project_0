param(
    [ValidateRange(1, 65535)]
    [int]$Port = 8080
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $MyInvocation.MyCommand.Path

# An existing process keeps its old routes even when web/*.html has changed.
# Refuse to start rather than silently leaving the browser on an old backend.
$listeners = [System.Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners()
if (@($listeners | Where-Object { $_.Port -eq $Port }).Count -gt 0) {
    $ownerProcessIds = @(
        & netstat.exe -ano -p tcp | ForEach-Object {
            if ($_ -match ('^\s*TCP\s+\S+:' + $Port + '\s+\S+\s+LISTENING\s+(\d+)\s*$')) {
                $Matches[1]
            }
        } | Sort-Object -Unique
    )
    $ownerText = if ($ownerProcessIds.Count -gt 0) { $ownerProcessIds -join ', ' } else { 'unknown' }
    throw "Port $Port is already in use (PID: $ownerText). Stop the previous survey server in its terminal (Ctrl+C), then run run.cmd again. Refreshing HTML does not reload Java routes. Restarting clears in-memory questionnaire data and sessions. Alternatively: run.cmd 8081"
}

Push-Location $root
try {
    # Always build the current source. The mere existence of out/ proves nothing
    # about whether it contains the admin routes from the current source tree.
    & (Join-Path $root 'build.ps1')
    Write-Host "Client: http://127.0.0.1:$Port/"
    Write-Host "Admin:  http://127.0.0.1:$Port/admin.html"
    & java -jar (Join-Path $root 'survey.jar') --port $Port --web (Join-Path $root 'web')
    if ($LASTEXITCODE -ne 0) {
        throw "Survey server exited with code $LASTEXITCODE."
    }
}
finally {
    Pop-Location
}
