param([string]$Key = "{END}", [int]$Times = 1)
# Bring the DocWorkspace window forward and send one key, so the page can be
# scrolled to a section that UI Automation cannot invoke directly.
Add-Type -AssemblyName System.Windows.Forms
Add-Type -AssemblyName Microsoft.VisualBasic
$p = Get-Process app -ErrorAction Stop | Where-Object { $_.MainWindowHandle -ne 0 } | Select-Object -First 1
if (-not $p) { Write-Error 'no window'; exit 1 }
[Microsoft.VisualBasic.Interaction]::AppActivate($p.Id) | Out-Null
Start-Sleep -Milliseconds 400
for ($i = 0; $i -lt $Times; $i++) {
  [System.Windows.Forms.SendKeys]::SendWait($Key)
  Start-Sleep -Milliseconds 250
}
Write-Output "sent $Key x$Times"
