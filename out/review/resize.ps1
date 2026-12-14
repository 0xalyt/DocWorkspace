param([string]$In, [string]$Out, [int]$Width = 360)
Add-Type -AssemblyName System.Drawing
$i = [System.Drawing.Image]::FromFile($In)
$h = [int]($i.Height * $Width / $i.Width)
$b = New-Object System.Drawing.Bitmap $Width, $h
$g = [System.Drawing.Graphics]::FromImage($b)
$g.InterpolationMode = 'HighQualityBicubic'
$g.DrawImage($i, 0, 0, $Width, $h)
$b.Save($Out, [System.Drawing.Imaging.ImageFormat]::Png)
$i.Dispose()
$b.Dispose()
"$Out $Width x $h"
