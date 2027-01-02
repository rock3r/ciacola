$c = 'D:\a\ciacola\ciacola\app\ciacola.exe'
$Host.UI.RawUI.WindowTitle = 'cli'
function Run($name, [scriptblock]$b) { Write-Host "== $name" -ForegroundColor Yellow; $t = Get-Date; & $b; Write-Host ("-- exit {0}, {1:n1} s" -f $LASTEXITCODE, ((Get-Date) - $t).TotalSeconds) -ForegroundColor Cyan }
Start-Transcript C:\cli-transcript.txt | Out-Null
Run 'help' { & $c help | Select-Object -First 6 | Out-Host }
Run 'lint' { & $c lint --deck='C:\talks\plain\tc.deck.json' | Out-Host }
Run 'lint missing' { & $c lint --deck='C:\talks\none.deck.json' | Out-Host }
Run 'render-slides' { & $c render-slides --deck='C:\talks\plain\tc.deck.json' --out='C:\talks\stills é' | Out-Host }
Run 'pack' { & $c pack 'C:\talks\plain' | Out-Host }
Run 'unpack' { & $c unpack 'C:\talks\sample.ciacola' | Out-Host }
Run 'lint without Out-Host' { & $c lint --deck='C:\talks\plain\tc.deck.json' }
Stop-Transcript | Out-Null
Get-ChildItem C:\talks -Recurse | Select-Object -ExpandProperty FullName | Out-File C:\cli-files.txt
