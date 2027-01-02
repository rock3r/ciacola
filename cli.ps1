$c = 'D:\a\ciacola\ciacola\app\ciacola.exe'
$Host.UI.RawUI.WindowTitle = 'cli'
function Try-Console($page, $name) {
  [Console]::OutputEncoding = [Text.Encoding]::GetEncoding($page)
  Write-Host "== $page" -ForegroundColor Yellow
  $d = "C:\talks\$name"; New-Item -ItemType Directory -Force $d | Out-Null; Copy-Item C:\talks\plain\tc.deck.json "$d\tc.deck.json"
  $t = & $c lint "--deck=$d\tc.deck.json" | Out-String; $t | Out-Host
  $ok = $t.Contains($name); Add-Content C:\cp.txt "$page output right: $ok" 
  & $c lint "--deck=$d\none.deck.json" | Out-Host
}
Try-Console 932 ([string][char]0x65E5 + [char]0x672C)
Try-Console 949 ([string][char]0xD55C + [char]0xAE00)
Try-Console 936 ([string][char]0x4E2D + [char]0x6587)
Try-Console 950 ([string][char]0x4E2D + [char]0x6587)
Try-Console 874 ([string][char]0x0E44 + [char]0x0E17 + [char]0x0E22)
Try-Console 850 ('caf' + [char]0xE9)
Try-Console 65001 ([string][char]0x65E5 + [char]0xD55C + [char]0xE9)
