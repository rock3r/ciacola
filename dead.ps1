Add-Type 'using System; using System.Runtime.InteropServices; public class K {
 [DllImport("user32.dll", CharSet=CharSet.Unicode)] public static extern IntPtr LoadKeyboardLayout(string id, uint f);
 [DllImport("user32.dll")] public static extern IntPtr GetForegroundWindow();
 [DllImport("user32.dll")] public static extern bool PostMessage(IntPtr h, uint m, IntPtr w, IntPtr l);
 [DllImport("user32.dll")] public static extern void keybd_event(byte vk, byte scan, uint flags, UIntPtr e);
 [DllImport("user32.dll")] public static extern uint GetWindowThreadProcessId(IntPtr h, out uint p);
 [DllImport("user32.dll")] public static extern IntPtr GetKeyboardLayout(uint t);
 [DllImport("user32.dll")] public static extern uint MapVirtualKeyEx(uint c, uint t, IntPtr l); }'
$h = [K]::GetForegroundWindow(); $l = [K]::LoadKeyboardLayout("00000407", 1)
[void][K]::PostMessage($h, 0x50, [IntPtr]::Zero, $l); Start-Sleep 1
$p = 0; Write-Host "  layout of the window: $([K]::GetKeyboardLayout([K]::GetWindowThreadProcessId($h, [ref]$p)).ToString('x'))"
function Down($vk, $x) { [K]::keybd_event($vk, [byte][K]::MapVirtualKeyEx($vk, 0, $l), $x, [UIntPtr]::Zero); Start-Sleep -Milliseconds 60 }
# acute + E, grave + A, circumflex + O, umlaut key, then acute + space
function Key($vk) { Down $vk 0; Down $vk 2 }
Key 0xDD; Key 0x45
Down 0xA0 0; Key 0xDD; Down 0xA0 2; Key 0x41
Key 0xDC; Key 0x4F
Key 0xDE
Key 0xDD; Key 0x20
