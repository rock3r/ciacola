param([string]$when, [switch]$setup)
Add-Type @"
using System; using System.Runtime.InteropServices;
public class S {
  [DllImport("user32.dll", SetLastError=true)] public static extern bool SystemParametersInfo(uint a, uint b, IntPtr c, uint d);
  [DllImport("user32.dll", SetLastError=true)] public static extern bool SystemParametersInfo(uint a, uint b, ref int c, uint d);
}
"@
if ($setup) {
  Set-ItemProperty 'HKCU:\Control Panel\Desktop' 'SCRNSAVE.EXE' (Get-ChildItem C:\Windows\System32\*.scr | Select-Object -First 1).FullName
  Get-ChildItem C:\Windows\System32\*.scr | ForEach-Object { "#### saver file " + $_.FullName }
  "#### active " + [S]::SystemParametersInfo(17, 1, [IntPtr]::Zero, 3)
  "#### timeout " + [S]::SystemParametersInfo(15, 15, [IntPtr]::Zero, 3)
  exit
}
$running = 0; [void][S]::SystemParametersInfo(0x72, 0, [ref]$running, 0)
"#### $when screen saver running: $running"
powercfg /requests | ForEach-Object { "#### $when " + $_ }
