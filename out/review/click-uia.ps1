param([string]$Name = "")
# Click a named control by its on-screen rectangle. Chromium does not expose
# InvokePattern for every button, so the review scripts use a real click.
Add-Type -AssemblyName UIAutomationClient, UIAutomationTypes
Add-Type @'
using System;
using System.Runtime.InteropServices;
public class Mouse {
  [DllImport("user32.dll")] public static extern bool SetCursorPos(int x, int y);
  [DllImport("user32.dll")] public static extern void mouse_event(uint f, uint x, uint y, uint d, int extra);
  [DllImport("user32.dll")] public static extern bool SetForegroundWindow(IntPtr hWnd);
}
'@
$proc = Get-Process app -ErrorAction Stop | Where-Object { $_.MainWindowHandle -ne 0 } | Select-Object -First 1
$root = [System.Windows.Automation.AutomationElement]::FromHandle($proc.MainWindowHandle)
$walker = [System.Windows.Automation.TreeWalker]::RawViewWalker
$found = $null
function Walk($el, $depth) {
  if ($depth -gt 30 -or $script:found) { return }
  $child = $walker.GetFirstChild($el)
  while ($child -ne $null) {
    $n = $child.Current.Name
    if ($n -and $n.StartsWith($Name)) { $script:found = $child; return }
    Walk $child ($depth + 1)
    if ($script:found) { return }
    $child = $walker.GetNextSibling($child)
  }
}
Walk $root 0
if (-not $found) { Write-Error "not found: $Name"; exit 1 }
$r = $found.Current.BoundingRectangle
$x = [int]($r.X + $r.Width / 2)
$y = [int]($r.Y + $r.Height / 2)
[Mouse]::SetForegroundWindow($proc.MainWindowHandle) | Out-Null
Start-Sleep -Milliseconds 300
[Mouse]::SetCursorPos($x, $y) | Out-Null
Start-Sleep -Milliseconds 150
[Mouse]::mouse_event(0x0002, 0, 0, 0, 0)
Start-Sleep -Milliseconds 60
[Mouse]::mouse_event(0x0004, 0, 0, 0, 0)
Write-Output "clicked $Name at $x,$y"
