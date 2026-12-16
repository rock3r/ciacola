# Trains the JDK AOT cache (JEP 483/514) that the packaged Ciacola app loads at startup, on Windows.
# It does the same steps as ../train-aot-cache.sh, which macOS and Linux use.
#
# Usage: pwsh -File train-aot-cache.ps1 <roast-dir> <target-jdk-dir> <output.aot> <decks-dir>
#
# <roast-dir> is the Roast payload (ciacola.exe, app\ciacola.json, the app jar and the jlinked
# runtime\). <target-jdk-dir> is the extracted target JDK; only its java.exe is used, because
# Construo strips launchers from the runtime image. The cache must be created by the exact runtime
# that ships, so the script copies the payload to a scratch folder, adds java.exe there, and runs
# the app with the same class path and VM options as the launcher. <decks-dir> holds the training
# deck, normally the AOT coverage deck that Gradle stages from docs/decks. The run opens a scratch
# copy of it, so the folder is never written.
#
# The run opens the deck in Present mode, steps through every beat and quits. It fails loudly:
# a non-zero exit, a timeout, a missing cache file or a run that did not load the deck stops the
# build.
#
# Environment:
#   CIACOLA_AOT_DECK      deck id to step through (default: aot-coverage)
#   CIACOLA_AOT_DWELL_MS  rest time on each beat, in milliseconds (default: 150)
#   CIACOLA_AOT_TIMEOUT_S hard limit for the training run, in seconds (default: 600)
param(
    [Parameter(Mandatory = $true)][string] $RoastDir,
    [Parameter(Mandatory = $true)][string] $JdkDir,
    [Parameter(Mandatory = $true)][string] $Output,
    [Parameter(Mandatory = $true)][string] $DecksDir
)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

$deck = if ($env:CIACOLA_AOT_DECK) { $env:CIACOLA_AOT_DECK } else { 'aot-coverage' }
$dwellMs = if ($env:CIACOLA_AOT_DWELL_MS) { $env:CIACOLA_AOT_DWELL_MS } else { '150' }
$timeoutS = if ($env:CIACOLA_AOT_TIMEOUT_S) { [int] $env:CIACOLA_AOT_TIMEOUT_S } else { 600 }

$configPath = Join-Path $RoastDir 'app\ciacola.json'
if (-not (Test-Path $configPath -PathType Leaf)) { throw "Roast config not found: $configPath" }
if (-not (Test-Path $DecksDir -PathType Container)) { throw "Decks folder not found: $DecksDir" }
$javaLauncher = Get-ChildItem -Path $JdkDir -Recurse -Filter 'java.exe' |
    Where-Object { $_.Directory.Name -eq 'bin' } |
    Select-Object -First 1
if (-not $javaLauncher) { throw "No java.exe found under $JdkDir" }

# Read the class path, main class and VM options from the Roast config so the training run
# matches what the launcher passes to the JVM. Drop the -XX:AOTCache option: this run creates it.
$config = Get-Content -Raw $configPath | ConvertFrom-Json
$classPath = ($config.classPath -join ';')
$vmArgs = @($config.vmArgs | Where-Object { -not $_.StartsWith('-XX:AOTCache=') })

$work = Join-Path ([System.IO.Path]::GetTempPath()) ("ciacola-aot-" + [System.Guid]::NewGuid())
$stage = Join-Path $work 'stage'
$home_ = Join-Path $work 'home'
$logs = Join-Path $home_ 'logs'
$decks = Join-Path $work 'decks'
New-Item -ItemType Directory -Force -Path $home_ | Out-Null
try {
    Copy-Item -Recurse -Path $DecksDir -Destination $decks
    # Windows keeps the modification time when it copies a file, so the jar the cache records
    # matches the jar that ships.
    Copy-Item -Recurse -Path $RoastDir -Destination $stage
    $runtimeBin = Join-Path $stage 'runtime\bin'
    Copy-Item -Path $javaLauncher.FullName -Destination (Join-Path $runtimeBin 'java.exe')
    # java.exe loads jli.dll from its own folder. jlink keeps it, but copy it if it is missing.
    $jli = Join-Path $javaLauncher.DirectoryName 'jli.dll'
    if (-not (Test-Path (Join-Path $runtimeBin 'jli.dll')) -and (Test-Path $jli)) {
        Copy-Item -Path $jli -Destination $runtimeBin
    }

    $outputDir = Split-Path -Parent $Output
    New-Item -ItemType Directory -Force -Path $outputDir | Out-Null
    $outputAbs = Join-Path (Resolve-Path $outputDir).Path (Split-Path -Leaf $Output)
    Remove-Item -Force -ErrorAction SilentlyContinue $outputAbs

    Write-Host "Training AOT cache with deck '$deck' ($dwellMs ms per beat)"
    # The working folder is the scratch copy, and ciacola.home.dir points at a scratch folder, so
    # the run never reads or writes the workspace or the settings of the machine that builds it.
    # Adapter and stub code caching stay off, as in train-aot-cache.sh.
    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = Join-Path $runtimeBin 'java.exe'
    $psi.WorkingDirectory = $stage
    $psi.UseShellExecute = $false
    $arguments = @(
        "-XX:AOTCacheOutput=$outputAbs",
        '-XX:+UnlockDiagnosticVMOptions',
        '-XX:-AOTAdapterCaching',
        '-XX:-AOTStubCaching',
        '-Xlog:aot=warning',
        '-Xlog:aot=info:file=aot-info-%p.log',
        '-cp', $classPath
    ) + $vmArgs + @(
        "-Dciacola.home.dir=$home_",
        "-Dciacola.log.dir=$logs",
        '-Dciacola.log.level=INFO',
        "-Dciacola.decks.dir=$decks",
        "-Dciacola.deck=$deck",
        "-Dciacola.debug.autoAdvanceMs=$dwellMs",
        '-Dciacola.debug.exitAfterAutoAdvance=true',
        $config.mainClass
    )
    foreach ($argument in $arguments) { $psi.ArgumentList.Add($argument) }

    $stopwatch = [System.Diagnostics.Stopwatch]::StartNew()
    $process = [System.Diagnostics.Process]::Start($psi)
    if (-not $process.WaitForExit($timeoutS * 1000)) {
        $process.Kill($true)
        throw "AOT training run did not finish within $timeoutS s"
    }
    $process.WaitForExit()
    if ($process.ExitCode -ne 0) {
        if (Test-Path $logs) {
            Get-ChildItem $logs -Filter '*.log' | ForEach-Object { Get-Content -Tail 50 $_.FullName }
        }
        throw "AOT training run failed with exit code $($process.ExitCode)"
    }
    # The app opens another deck when it cannot find the requested one, so check that it loaded
    # the training deck. Only the app's own "Loaded deck <id> (...)" line is read.
    $loaded = Get-ChildItem $logs -Filter '*.log' -ErrorAction SilentlyContinue |
        Select-String -SimpleMatch "Loaded deck $deck (" |
        Select-Object -First 1
    if (-not $loaded) {
        Remove-Item -Force -ErrorAction SilentlyContinue $outputAbs
        throw "AOT training run did not load deck '$deck'"
    }
    Write-Host $loaded.Line.Substring($loaded.Line.IndexOf('Loaded deck'))
    if (-not (Test-Path $outputAbs) -or (Get-Item $outputAbs).Length -eq 0) {
        throw "AOT training run finished but did not write $outputAbs"
    }
    # Classes and methods in the cache, from the JVM's own summary, as in train-aot-cache.sh.
    Get-ChildItem $stage -Filter 'aot-info-*.log' -ErrorAction SilentlyContinue |
        Select-String -Pattern '(classes|methods)' |
        ForEach-Object { $_.Line -replace '^(\[[^\]]*\])+', '' } |
        Select-Object -Unique |
        Select-Object -First 40 |
        ForEach-Object { Write-Host $_ }
    $sizeMb = [math]::Round((Get-Item $outputAbs).Length / 1MB)
    Write-Host "AOT cache written in $([int] $stopwatch.Elapsed.TotalSeconds) s: $outputAbs ($sizeMb MB)"
}
finally {
    Remove-Item -Recurse -Force -ErrorAction SilentlyContinue $work
}
