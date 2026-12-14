param([string]$Name = "")
Add-Type -AssemblyName UIAutomationClient, UIAutomationTypes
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
try {
  $inv = $found.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern)
  $inv.Invoke()
  Write-Output "invoked $Name"
} catch {
  Write-Output "invoke failed: $_"
  $r = $found.Current.BoundingRectangle
  Write-Output "rect $($r.X),$($r.Y) $($r.Width)x$($r.Height) enabled=$($found.Current.IsEnabled) offscreen=$($found.Current.IsOffscreen)"
}
