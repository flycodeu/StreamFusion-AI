param(
    [switch]$Fix,
    [switch]$SkipTests,
    [switch]$SkipWeb,
    [switch]$SkipWebBuild
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path $PSScriptRoot -Parent
$nodeAgentDir = Join-Path $projectRoot 'algorithm-node/node-agent'
$runtimeDir = Join-Path $projectRoot 'algorithm-node/runtime'
$nodeWebDir = Join-Path $projectRoot 'algorithm-node/node-web'
$agentPyproject = 'algorithm-node/node-agent/pyproject.toml'

$script:results = @()
$script:failures = 0

function Invoke-Step {
    param(
        [Parameter(Mandatory = $true)][string]$Name,
        [Parameter(Mandatory = $true)][string]$WorkDir,
        [Parameter(Mandatory = $true)][scriptblock]$Action
    )

    Write-Output "`n==> [$Name]"
    Push-Location $WorkDir
    $previousErrorAction = $ErrorActionPreference
    $ok = $false
    $code = 1
    try {
        $ErrorActionPreference = 'Continue'
        $global:LASTEXITCODE = 0
        & $Action
        $code = if ($null -eq $LASTEXITCODE) { 0 } else { [int]$LASTEXITCODE }
        $ok = ($code -eq 0)
    } catch {
        Write-Output "ERROR [$Name]: $($_.Exception.Message)"
        $ok = $false
        $code = 1
    } finally {
        $ErrorActionPreference = $previousErrorAction
        Pop-Location
    }

    $status = if ($ok) { 'PASS' } else { 'FAIL' }
    Write-Output "$status [$Name] (exit=$code)"
    $script:results += [pscustomobject]@{
        Step   = $Name
        Status = $status
        Exit   = $code
    }
    if (-not $ok) {
        $script:failures++
    }
}

function Test-EmbeddedWebuiBundle {
    $webuiDir = Join-Path $projectRoot 'algorithm-node/node-agent/app/console/static/webui'
    $indexHtml = Join-Path $webuiDir 'index.html'
    $assetsDir = Join-Path $webuiDir 'assets'
    if (-not (Test-Path -LiteralPath $indexHtml -PathType Leaf)) {
        throw "Missing built index.html: $indexHtml"
    }
    if (-not (Test-Path -LiteralPath $assetsDir -PathType Container)) {
        throw "Missing built assets directory: $assetsDir"
    }
    $html = Get-Content -LiteralPath $indexHtml -Raw -Encoding UTF8
    $assetMatches = [regex]::Matches($html, '(?:src|href)="/node/static/webui/([^"]+)"')
    if ($assetMatches.Count -eq 0) {
        throw 'index.html contains no /node/static/webui/ asset references'
    }
    $missing = @()
    foreach ($match in $assetMatches) {
        $rel = $match.Groups[1].Value -replace '/', [IO.Path]::DirectorySeparatorChar
        $target = Join-Path $webuiDir $rel
        if (-not (Test-Path -LiteralPath $target -PathType Leaf)) {
            $missing += $match.Groups[1].Value
        }
    }
    if ($missing.Count -gt 0) {
        throw ('Missing built asset(s): ' + ($missing -join ', '))
    }
    Write-Output "Verified $($assetMatches.Count) /node/static/webui/ asset reference(s) in index.html."
}

# 1. algorithm-node/node-agent
if ($Fix) {
    Invoke-Step -Name 'node-agent: ruff format' -WorkDir $nodeAgentDir -Action {
        uv run --locked ruff format app tests ../tests
    }
}
Invoke-Step -Name 'node-agent: ruff check' -WorkDir $nodeAgentDir -Action {
    uv run --locked ruff check app tests ../tests
}
Invoke-Step -Name 'node-agent: ruff format --check' -WorkDir $nodeAgentDir -Action {
    uv run --locked ruff format --check app tests ../tests
}
Invoke-Step -Name 'node-agent: mypy' -WorkDir $nodeAgentDir -Action {
    uv run --locked mypy
}
if (-not $SkipTests) {
    Invoke-Step -Name 'node-agent: pytest' -WorkDir $nodeAgentDir -Action {
        uv run --locked python -m pytest -q
    }
}

# 2. algorithm-node/runtime
if ($Fix) {
    Invoke-Step -Name 'runtime: ruff format' -WorkDir $runtimeDir -Action {
        uv run --locked ruff format app tests ../tests
    }
}
Invoke-Step -Name 'runtime: ruff check' -WorkDir $runtimeDir -Action {
    uv run --locked ruff check app tests ../tests
}
Invoke-Step -Name 'runtime: ruff format --check' -WorkDir $runtimeDir -Action {
    uv run --locked ruff format --check app tests ../tests
}
Invoke-Step -Name 'runtime: mypy' -WorkDir $runtimeDir -Action {
    uv run --locked mypy
}
if (-not $SkipTests) {
    Invoke-Step -Name 'runtime: pytest' -WorkDir $runtimeDir -Action {
        uv run --locked python -m pytest -q
    }
}

# 3. contracts
if ($Fix) {
    Invoke-Step -Name 'contracts: ruff format' -WorkDir $projectRoot -Action {
        uv run --project algorithm-node/node-agent --locked ruff format --config $agentPyproject contracts/tests
    }
}
Invoke-Step -Name 'contracts: ruff check' -WorkDir $projectRoot -Action {
    uv run --project algorithm-node/node-agent --locked ruff check --config $agentPyproject contracts/tests
}
Invoke-Step -Name 'contracts: ruff format --check' -WorkDir $projectRoot -Action {
    uv run --project algorithm-node/node-agent --locked ruff format --check --config $agentPyproject contracts/tests
}
if (-not $SkipTests) {
    Invoke-Step -Name 'contracts: pytest' -WorkDir $projectRoot -Action {
        uv run --project algorithm-node/node-agent --locked python -m pytest contracts/tests -q
    }
}

# 4. algorithm-node/node-web
if (-not $SkipWeb) {
    Invoke-Step -Name 'node-web: pnpm lint' -WorkDir $nodeWebDir -Action {
        pnpm lint
    }
    if ($SkipWebBuild) {
        Invoke-Step -Name 'node-web: pnpm typecheck' -WorkDir $nodeWebDir -Action {
            pnpm typecheck
        }
    } else {
        Invoke-Step -Name 'node-web: pnpm build' -WorkDir $nodeWebDir -Action {
            pnpm build
        }
        Invoke-Step -Name 'node-web: embedded bundle check' -WorkDir $projectRoot -Action {
            Test-EmbeddedWebuiBundle
        }
    }
}

Write-Output "`n================ Algorithm Node Preflight Summary ================"
$script:results | Format-Table -AutoSize
if ($script:failures -gt 0) {
    Write-Output "Preflight failed: $($script:failures) step(s) failed."
    exit 1
}
Write-Output 'Preflight succeeded: all enabled checks passed.'
exit 0
