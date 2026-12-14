param([int]$Width = 1000, [int]$Height = 800)
Add-Type @'
using System;
using System.Runtime.InteropServices;
public class Win2 {
  [DllImport("user32.dll")] public static extern bool SetWindowPos(IntPtr hWnd, IntPtr hAfter, int x, int y, int cx, int cy, uint flags);
  [DllImport("user32.dll")] public static extern bool GetWindowRect(IntPtr hWnd, out RECT rect);
  [StructLayout(LayoutKind.Sequential)] public struct RECT { public int Left, Top, Right, Bottom; }
}
'@
$p = Get-Process app -ErrorAction Stop | Where-Object { $_.MainWindowHandle -ne 0 } | Select-Object -First 1
$r = New-Object Win2+RECT
[void][Win2]::GetWindowRect($p.MainWindowHandle, [ref]$r)
$x = [Math]::Max(0, $r.Left)
$y = [Math]::Max(0, $r.Top)
[void][Win2]::SetWindowPos($p.MainWindowHandle, [IntPtr]::Zero, $x, $y, $Width, $Height, 0x0040)
Start-Sleep -Milliseconds 800
Write-Output "resized to ${Width}x${Height}"
