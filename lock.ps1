$f = [System.IO.File]::Open('C:\talks\sample.ciacola', 'Open', 'Read', 'None')
Start-Sleep -Seconds 25
$f.Close()
