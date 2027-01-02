param($path, $seconds)
$f = [System.IO.File]::Open($path, 'Open', 'Read', 'Read')
Start-Sleep -Seconds $seconds
$f.Close()
