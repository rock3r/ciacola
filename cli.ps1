$c = 'D:\a\ciacola\ciacola\app\ciacola.exe'
$Host.UI.RawUI.WindowTitle = 'cli'
function Run($name, [scriptblock]$b) { Write-Host "== $name" -ForegroundColor Yellow; & $b; Write-Host "-- exit $LASTEXITCODE" -ForegroundColor Cyan }
Run 'lint' { & $c lint --deck='C:\talks\plain\tc.deck.json' | Out-Host }
Run 'lint missing' { & $c lint --deck='C:\talks\none.deck.json' | Out-Host }
Run 'lint missing 2>&1' { & $c lint --deck='C:\talks\none.deck.json' 2>&1 | Out-Host }
Run 'render-slides' { & $c render-slides --deck='C:\talks\plain\tc.deck.json' --out="C:\talks\stills caf$([char]233)" | Out-Host }
$j = (Get-Command javaw).Source
Run 'probe pipe' { & $j --enable-native-access=ALL-UNNAMED -cp C:\probe Probe pipe | Out-Host }
Run 'probe file' { & $j --enable-native-access=ALL-UNNAMED -cp C:\probe Probe file > C:\probe-out.txt; Start-Sleep 3 }
Run 'probe both' { & $j --enable-native-access=ALL-UNNAMED -cp C:\probe Probe both 2>&1 | Out-Host }
