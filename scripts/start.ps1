param(
    [Parameter(Mandatory = $true)]
    [ValidateSet('api', 'web', 'agent', 'runtime')]
    [string]$Project,
    [string]$JavaHome,
    [ValidateSet('dev', 'local', 'test', 'staging', 'prod', 'local-dev', 'local-test')]
    [string]$Profile
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path $PSScriptRoot -Parent
$originalPath = $env:Path
$originalJavaHome = $env:JAVA_HOME
Push-Location $projectRoot
try {
    switch ($Project) {
        'api' {
            if ($Profile -eq 'staging') { throw 'staging is a node environment. Choose a configured API profile.' }
            if ($JavaHome) { $env:JAVA_HOME = $JavaHome }
            if ($env:JAVA_HOME) { $env:Path = "$env:JAVA_HOME\bin;$env:Path" }
            # A successful java -version writes to stderr; PowerShell 5.1 must not treat it as a startup failure.
            try {
                $ErrorActionPreference = 'Continue'
                $javaInfo = (& java -version 2>&1 | ForEach-Object { $_.ToString() }) -join [Environment]::NewLine
                $javaExit = $LASTEXITCODE
            } finally {
                $ErrorActionPreference = 'Stop'
            }
            if ($javaExit -ne 0 -or $javaInfo -notmatch 'version "21(?:\.|\")') { throw 'JDK 21 is required. Set JAVA_HOME or pass -JavaHome.' }
            Set-Location platform-api
            if ($Profile) {
                & .\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=$Profile"
            } else {
                & .\mvnw.cmd spring-boot:run
            }
        }
        'web' {
            Set-Location platform-web
            $localNode = Join-Path $projectRoot '.tools\node.exe'
            if (Test-Path $localNode) {
                $env:Path = "$(Split-Path $localNode);$env:Path"
                $corepackCommand = Get-Command corepack -ErrorAction Stop
                $pnpmEntry = Join-Path (Split-Path $corepackCommand.Source) 'node_modules\corepack\dist\pnpm.js'
                if (!(Test-Path $pnpmEntry)) { throw 'Install Node 24 and pnpm 10.34.5; see README.' }
                & $localNode $pnpmEntry dev
            } else {
                if ((& node --version) -notmatch '^v24\.') { throw 'Node.js 24 is required; see README.' }
                & pnpm dev
            }
        }
        { $_ -in 'agent', 'runtime' } {
            $directory = if ($Project -eq 'agent') { 'algorithm-node/node-agent' } else { 'algorithm-node/runtime' }
            Set-Location $directory
            $profileArgs = @()
            if ($Profile) { $profileArgs = @('--env', $Profile.ToLowerInvariant()) }
            & uv run --locked python -m app @profileArgs
        }
    }
    if ($LASTEXITCODE -ne 0) { throw "$Project exited with code $LASTEXITCODE" }
} finally {
    Pop-Location
    $env:Path = $originalPath
    $env:JAVA_HOME = $originalJavaHome
}
