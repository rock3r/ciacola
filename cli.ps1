$c = 'D:\a\ciacola\ciacola\app\ciacola.exe'
$Host.UI.RawUI.WindowTitle = 'cli'
$e = [char]233
function Run($name, [scriptblock]$b) { Write-Host "== $name" -ForegroundColor Yellow; & $b; Write-Host "-- exit $LASTEXITCODE" -ForegroundColor Cyan }
Run 'lint' { & $c lint --deck='C:\talks\plain\tc.deck.json' | Out-Host }
Run 'lint missing' { & $c lint "--deck=C:\talks\caf$e.deck.json" | Out-Host }
Run 'render-slides' { & $c render-slides --deck='C:\talks\plain\tc.deck.json' "--out=C:\talks\stills caf$e" | Out-Host }
Run 'pack' { & $c pack --deck='C:\talks\plain\tc.deck.json' "--out=C:\talks\caf$e.ciacola" | Out-Host }
Run 'unpack' { & $c unpack "--deck=C:\talks\caf$e.ciacola" '--out=C:\talks\unpacked' | Out-Host }
Run 'unpack again' { & $c unpack "--deck=C:\talks\caf$e.ciacola" '--out=C:\talks\unpacked' | Out-Host }
Run 'json' { $j = & $c lint --deck='C:\talks\plain\tc.deck.json' --json | ConvertFrom-Json; Write-Host ("json ok: " + ($j -ne $null)) }
Run 'no pipe' { & $c lint '--deck=C:\talks\none.deck.json'; Start-Sleep 4 }
Run 'no pipe, good deck' { & $c lint '--deck=C:\talks\plain\tc.deck.json'; Start-Sleep 4 }
Run 'utf8' { [Console]::OutputEncoding = [Text.Encoding]::UTF8; & $c lint "--deck=C:\talks\caf$e.deck.json" | Out-Host }
