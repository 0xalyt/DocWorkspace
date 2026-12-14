param([string]$Action = "dump", [string]$Name = "")
Add-Type -AssemblyName UIAutomationClient, UIAutomationTypes
$proc = Get-Process app -ErrorAction Stop | Where-Object { $_.MainWindowHandle -ne 0 } | Select-Object -First 1
$root = [System.Windows.Automation.AutomationElement]::FromHandle($proc.MainWindowHandle)
$walker = [System.Windows.Automation.TreeWalker]::RawViewWalker

function Walk($el, $depth) {
  if ($depth -gt 30) { return }
  $child = $walker.GetFirstChild($el)
  while ($child -ne $null) {
    $n = $child.Current.Name
    if ($n -and $n.Trim().Length -gt 0) {
      if ($Action -eq "dump") { Write-Output ("{0}{1} | {2}" -f ("  " * $depth), $child.Current.ControlType.ProgrammaticName, $n) }
      elseif ($n -eq $Name) {
        $p = $child.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern)
        $p.Invoke()
        Write-Output "INVOKED $Name"
        return
      }
    }
    Walk $child ($depth + 1)
    $child = $walker.GetNextSibling($child)
  }
}

Walk $root 0
