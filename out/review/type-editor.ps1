param([string]$Text = " edited on PC 2026")
Add-Type -AssemblyName System.Windows.Forms
Add-Type -AssemblyName UIAutomationClient, UIAutomationTypes
Add-Type @'
using System;
using System.Runtime.InteropServices;
public class Mouse2 {
  [DllImport("user32.dll")] public static extern bool SetCursorPos(int x, int y);
  [DllImport("user32.dll")] public static extern void mouse_event(uint f, uint x, uint y, uint d, int extra);
  [DllImport("user32.dll")] public static extern bool SetForegroundWindow(IntPtr hWnd);
}
'@
$proc = Get-Process app -ErrorAction Stop | Where-Object { $_.MainWindowHandle -ne 0 } | Select-Object -First 1
$root = [System.Windows.Automation.AutomationElement]::FromHandle($proc.MainWindowHandle)
$cond = New-Object System.Windows.Automation.PropertyCondition([System.Windows.Automation.AutomationElement]::NameProperty, "Contents of readme.txt")
$el = $root.FindFirst([System.Windows.Automation.TreeScope]::Descendants, $cond)
if (-not $el) { Write-Error "textarea not found"; exit 1 }
try { $el.SetFocus() } catch { Write-Output "setfocus: $_" }
$r = $el.Current.BoundingRectangle
$x = [int]($r.X + 140); $y = [int]($r.Y + 40)
Write-Output "rect $($r.X),$($r.Y) $($r.Width)x$($r.Height) click $x,$y"
[Mouse2]::SetForegroundWindow($proc.MainWindowHandle) | Out-Null
Start-Sleep -Milliseconds 300
[Mouse2]::SetCursorPos($x, $y) | Out-Null
Start-Sleep -Milliseconds 150
[Mouse2]::mouse_event(0x0002, 0, 0, 0, 0); Start-Sleep -Milliseconds 80; [Mouse2]::mouse_event(0x0004, 0, 0, 0, 0)
Start-Sleep -Milliseconds 300
[System.Windows.Forms.SendKeys]::SendWait("{END}")
Start-Sleep -Milliseconds 200
[System.Windows.Forms.SendKeys]::SendWait($Text)
Start-Sleep -Milliseconds 600
# Value readback
try {
  $vp = $el.GetCurrentPattern([System.Windows.Automation.ValuePattern]::Pattern)
  Write-Output "VALUE: $($vp.Current.Value)"
} catch { Write-Output "no value pattern: $_" }
