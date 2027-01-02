[Console]::OutputEncoding = [Text.Encoding]::UTF8
$p = Get-Clipboard -Raw; Write-Output "== prompt"; Write-Output $p
foreach ($m in [regex]::Matches($p, "& '[^``\r\n]*\| Out-Host")) {
  $l = $m.Value; if ($l -match '<' ) { Write-Output "-- skip (placeholder): $l"; continue }
  $l = $l -replace '--timeout=30m', '--timeout=5s'; Write-Output "== run $l"; Invoke-Expression $l; Write-Output "-- exit $LASTEXITCODE"
}
$c = 'D:\a\ciacola\ciacola\app\ciacola.exe'
Write-Output '== export-video'; & $c export-video --deck=C:\talks\plain\tc.deck.json --out=C:\talks\v.mp4 --size=640x360 | Out-Host; Write-Output "-- exit $LASTEXITCODE"
