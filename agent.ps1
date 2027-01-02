$c = 'D:\a\ciacola\ciacola\app\ciacola.exe'; $d = (Get-ChildItem "$env:LOCALAPPDATA\Ciacola\data\documents" -Recurse -Filter tc.deck.json)[0].FullName; $e = [char]233
$Host.UI.RawUI.WindowTitle = 'agent'
Write-Host '== wait'; $line = & $c review-wait "--deck=$d" --timeout=90s | Tee-Object -Variable seen; $code = $LASTEXITCODE; $line | Out-Host; Write-Host "-- exit $code"
$id = (($line | Where-Object { $_ -match '^rc-|\| slide=' } | Select-Object -First 1) -split ' ')[0]; Write-Host "id: $id"
$png = ("$line" -replace '.*capture=', '').Trim(); Write-Host "picture exists: $(Test-Path $png)"
Write-Host '== edit'; $t = [IO.File]::ReadAllText($d); [IO.File]::WriteAllText($d, $t.Replace('41 s', '42 s'))
Write-Host '== lint'; & $c lint "--deck=$d" | Out-Host
Write-Host '== resolve'; & $c review-resolve $id "--deck=$d" "--resolution=Changed it at the caf$e" | Out-Host; Write-Host "-- exit $LASTEXITCODE"
Write-Host '== export'; & $c review-export "--deck=$d" --include-taken --json | Out-Host
Write-Host '== wait again'; & $c review-wait "--deck=$d" --timeout=3s | Out-Host; Write-Host "-- exit $LASTEXITCODE"
