param(
    [Alias('Env')][ValidateSet('local','dev','test','staging','prod')][string]$EnvName = 'local',
    [switch]$Check
)
$ErrorActionPreference = 'Stop'
$lock = $null
$held = $false
try {
    if (-not $Check) {
        $lock = [Threading.Mutex]::new($false, 'Global\StreamFusionNodeInit')
        try { $held = $lock.WaitOne(0) } catch [Threading.AbandonedMutexException] { $held = $true }
        if (-not $held) { throw 'Another node installation is running on this host.' }
        foreach ($project in 'node-agent','runtime') {
            & uv sync --project (Join-Path $PSScriptRoot $project) --python 3.12 --locked --inexact
            if ($LASTEXITCODE) { exit $LASTEXITCODE }
        }
    }
    $options = @('--env', $EnvName)
    if ($Check) { $options += '--check' }
    & (Join-Path $PSScriptRoot 'node-agent/.venv/Scripts/python.exe') (Join-Path $PSScriptRoot 'deploy/bootstrap/install.py') @options
    exit $LASTEXITCODE
} finally {
    if ($held) { $lock.ReleaseMutex() }
    if ($lock) { $lock.Dispose() }
}
