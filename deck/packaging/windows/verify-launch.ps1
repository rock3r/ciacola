# Unpacks a Windows Ciacola zip and launches the app through its real Roast launcher, to check that
# it starts with the bundled AOT cache.
#
# Usage: pwsh -File verify-launch.ps1 <Ciacola-windows.zip> <unpack-dir>
#
# The JVM gets -XX:AOTMode=on through JAVA_TOOL_OPTIONS (the JNI launcher reads it), so the run
# fails if the cache is missing or does not match the runtime and jar. The app opens a deck in
# Present mode, steps through it quickly and quits. All files it writes go to a scratch folder.
#
# Environment:
#   CIACOLA_VERIFY_DECK      deck id to open (default: foundation)
#   CIACOLA_VERIFY_TIMEOUT_S hard limit for the run, in seconds (default: 180)
param(
    [Parameter(Mandatory = $true)][string] $Archive,
    [Parameter(Mandatory = $true)][string] $App
)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

$deck = if ($env:CIACOLA_VERIFY_DECK) { $env:CIACOLA_VERIFY_DECK } else { 'foundation' }
$timeoutS = if ($env:CIACOLA_VERIFY_TIMEOUT_S) { [int] $env:CIACOLA_VERIFY_TIMEOUT_S } else { 180 }

# Unpack with the tar.exe that ships with Windows (libarchive). It also restores the modification
# times that the zip records in its extended timestamp fields.
Remove-Item -Recurse -Force -ErrorAction SilentlyContinue $App
New-Item -ItemType Directory -Force -Path $App | Out-Null
$tar = Join-Path $env:SystemRoot 'System32\tar.exe'
& $tar -x -f $Archive -C $App
if ($LASTEXITCODE -ne 0) { throw "tar failed with exit code $LASTEXITCODE" }

$launcher = Join-Path $App 'ciacola.exe'
if (-not (Test-Path $launcher -PathType Leaf)) { throw "Launcher is missing: $launcher" }
# The AOT cache records each jar's size and modification time; print them to compare with training.
Get-ChildItem $App -Filter '*.jar' | ForEach-Object {
    Write-Host "Unpacked jar $($_.Name): $($_.Length) bytes, modified $($_.LastWriteTimeUtc.ToString('o'))"
}
$aot = Join-Path $App 'ciacola.aot'
if (-not (Test-Path $aot -PathType Leaf) -or (Get-Item $aot).Length -eq 0) { throw "AOT cache is missing from $App" }

$work = Join-Path ([System.IO.Path]::GetTempPath()) ("ciacola-verify-" + [System.Guid]::NewGuid())
$home_ = Join-Path $work 'home'
New-Item -ItemType Directory -Force -Path $home_ | Out-Null
try {
    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = $launcher
    $psi.WorkingDirectory = $work
    $psi.UseShellExecute = $false
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true
    $psi.Environment['JAVA_TOOL_OPTIONS'] = "-XX:AOTMode=on -Dciacola.home.dir=`"$home_`" -Dciacola.deck=$deck " +
        '-Dciacola.debug.autoAdvanceMs=50 -Dciacola.debug.exitAfterAutoAdvance=true'

    $stopwatch = [System.Diagnostics.Stopwatch]::StartNew()
    $process = [System.Diagnostics.Process]::Start($psi)
    $stdout = $process.StandardOutput.ReadToEndAsync()
    $stderr = $process.StandardError.ReadToEndAsync()
    if (-not $process.WaitForExit($timeoutS * 1000)) {
        $process.Kill($true)
        Write-Host $stdout.Result
        Write-Host $stderr.Result
        throw "Ciacola did not quit within $timeoutS s"
    }
    $process.WaitForExit()
    if ($process.ExitCode -ne 0) {
        Write-Host $stdout.Result
        Write-Host $stderr.Result
        throw "Ciacola exited with code $($process.ExitCode) (an AOT cache mismatch also fails here)"
    }
    Write-Host "Ciacola started with the AOT cache, stepped through '$deck' and quit in $([int] $stopwatch.Elapsed.TotalSeconds) s"
}
finally {
    Remove-Item -Recurse -Force -ErrorAction SilentlyContinue $work
}
