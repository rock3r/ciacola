$c = 'D:\a\ciacola\ciacola\app\ciacola.exe'
$Host.UI.RawUI.WindowTitle = 'cli'
Write-Host '== window'; & $c window | Out-Host
Write-Host '== both'; & $c both 2>&1 | Out-Host
Write-Host '== none'; & $c none; Start-Sleep 4
