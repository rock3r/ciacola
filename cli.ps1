$c = 'D:\a\ciacola\ciacola\app\ciacola.exe'
$Host.UI.RawUI.WindowTitle = 'cli'
function Run($name, [scriptblock]$b) { Write-Host "== $name" -ForegroundColor Yellow; & $b; Write-Host "-- exit $LASTEXITCODE" -ForegroundColor Cyan }
Run 'lint missing' { & $c lint --deck='C:\talks\none.deck.json' | Out-Host }
Run 'lint missing 2>&1' { & $c lint --deck='C:\talks\none.deck.json' 2>&1 | Out-Host }
$j = 'C:\hostedtoolcache\windows\Java_Temurin-Hotspot_jdk\25.0.5-100000002.0\x64\bin\javaw.exe'
Run 'probe pipe' { & $j --enable-native-access=ALL-UNNAMED -cp C:\probe Probe pipe | Out-Host }
Run 'probe file' { & $j --enable-native-access=ALL-UNNAMED -cp C:\probe Probe file > C:\probe-out.txt; Start-Sleep 3 }
Run 'probe both' { & $j --enable-native-access=ALL-UNNAMED -cp C:\probe Probe both 2>&1 | Out-Host }
Run 'utf8 console' { [Console]::OutputEncoding = [Text.Encoding]::UTF8; & $j --enable-native-access=ALL-UNNAMED -cp C:\probe Probe utf8 | Out-Host }
