# Regenerates the application icons from code, so the repository has no opaque binary source.
# Windows only (uses System.Drawing). The outputs are checked in, so other OSes never need this.
Add-Type -AssemblyName System.Drawing

function New-IconBitmap([int]$size) {
    $bmp = New-Object System.Drawing.Bitmap $size, $size
    $g = [System.Drawing.Graphics]::FromImage($bmp)
    $g.SmoothingMode = 'AntiAlias'
    $g.Clear([System.Drawing.Color]::Transparent)
    $s = $size / 256.0

    # Rounded square background.
    $radius = 56 * $s
    $path = New-Object System.Drawing.Drawing2D.GraphicsPath
    $d = $radius * 2
    $max = $size - 1
    $path.AddArc(0, 0, $d, $d, 180, 90)
    $path.AddArc($max - $d, 0, $d, $d, 270, 90)
    $path.AddArc($max - $d, $max - $d, $d, $d, 0, 90)
    $path.AddArc(0, $max - $d, $d, $d, 90, 90)
    $path.CloseFigure()
    # Flat and two-toned: a light mint tile with one deep green shape on it.
    $paperColor = [System.Drawing.Color]::FromArgb(255, 182, 240, 217)
    $inkColor = [System.Drawing.Color]::FromArgb(255, 10, 61, 47)
    $paper = New-Object System.Drawing.SolidBrush $paperColor
    $ink = New-Object System.Drawing.SolidBrush $inkColor
    $g.FillPath($paper, $path)

    # A gear: where the devices are kept and worked on. Eight tapered teeth around a solid ring.
    $cx = 128.0; $cy = 130.0
    for ($i = 0; $i -lt 8; $i++) {
        $a = ($i * 45.0 + 22.5) * [Math]::PI / 180.0
        $cos = [Math]::Cos($a); $sin = [Math]::Sin($a)
        $tooth = @(@(62.0, -16.0), @(95.0, -11.0), @(95.0, 11.0), @(62.0, 16.0)) | ForEach-Object {
            $x = $cx + $_[0] * $cos - $_[1] * $sin
            $y = $cy + $_[0] * $sin + $_[1] * $cos
            New-Object System.Drawing.PointF ([float]($x * $s)), ([float]($y * $s))
        }
        $g.FillPolygon($ink, [System.Drawing.PointF[]]$tooth)
    }
    $g.FillEllipse($ink, [float](($cx - 76) * $s), [float](($cy - 76) * $s), [float](152 * $s), [float](152 * $s))
    $g.FillEllipse($paper, [float](($cx - 50) * $s), [float](($cy - 50) * $s), [float](100 * $s), [float](100 * $s))

    # In its middle, the droid: a dome with two antennae and two eyes, standing on a bar.
    $g.FillPie($ink, [float](($cx - 32) * $s), [float](($cy - 22) * $s), [float](64 * $s), [float](64 * $s), 180, 180)
    $pen = New-Object System.Drawing.Pen ($ink, [float](7 * $s))
    $pen.StartCap = 'Round'; $pen.EndCap = 'Round'
    $g.DrawLine($pen, [float](($cx - 13) * $s), [float](($cy - 16) * $s), [float](($cx - 22) * $s), [float](($cy - 32) * $s))
    $g.DrawLine($pen, [float](($cx + 13) * $s), [float](($cy - 16) * $s), [float](($cx + 22) * $s), [float](($cy - 32) * $s))
    $g.FillEllipse($paper, [float](($cx - 18) * $s), [float](($cy - 6) * $s), [float](10 * $s), [float](10 * $s))
    $g.FillEllipse($paper, [float](($cx + 8) * $s), [float](($cy - 6) * $s), [float](10 * $s), [float](10 * $s))
    $g.FillRectangle($ink, [float](($cx - 32) * $s), [float](($cy + 16) * $s), [float](64 * $s), [float](11 * $s))
    $g.Dispose()
    return $bmp
}

function Get-PngBytes($bmp) {
    $ms = New-Object System.IO.MemoryStream
    $bmp.Save($ms, [System.Drawing.Imaging.ImageFormat]::Png)
    return ,$ms.ToArray()
}

$here = $PSScriptRoot

# PNG (Linux)
$big = New-IconBitmap 512
[System.IO.File]::WriteAllBytes("$here\icon.png", (Get-PngBytes $big))

# ICO with embedded PNG frames (Windows)
$sizes = 16, 24, 32, 48, 64, 128, 256
$frames = $sizes | ForEach-Object { , (Get-PngBytes (New-IconBitmap $_)) }
$ms = New-Object System.IO.MemoryStream
$w = New-Object System.IO.BinaryWriter $ms
$w.Write([uint16]0); $w.Write([uint16]1); $w.Write([uint16]$sizes.Count)
$offset = 6 + 16 * $sizes.Count
for ($i = 0; $i -lt $sizes.Count; $i++) {
    $sz = $sizes[$i]; $f = $frames[$i]
    $dim = if ($sz -ge 256) { 0 } else { $sz }
    $w.Write([byte]$dim); $w.Write([byte]$dim); $w.Write([byte]0); $w.Write([byte]0)
    $w.Write([uint16]1); $w.Write([uint16]32); $w.Write([uint32]$f.Length); $w.Write([uint32]$offset)
    $offset += $f.Length
}
foreach ($f in $frames) { $w.Write($f) }
$w.Flush()
[System.IO.File]::WriteAllBytes("$here\icon.ico", $ms.ToArray())

# ICNS with PNG payloads (macOS): 'ic07' = 128px, 'ic08' = 256px, 'ic09' = 512px, big-endian lengths.
function Write-BE([System.IO.BinaryWriter]$writer, [uint32]$value) {
    $b = [BitConverter]::GetBytes($value); [Array]::Reverse($b); $writer.Write($b)
}
$entries = @(@('ic07', 128), @('ic08', 256), @('ic09', 512))
$body = New-Object System.IO.MemoryStream
$bw = New-Object System.IO.BinaryWriter $body
foreach ($e in $entries) {
    $png = Get-PngBytes (New-IconBitmap $e[1])
    $bw.Write([Text.Encoding]::ASCII.GetBytes($e[0]))
    Write-BE $bw ([uint32]($png.Length + 8))
    $bw.Write($png)
}
$bw.Flush()
$out = New-Object System.IO.MemoryStream
$ow = New-Object System.IO.BinaryWriter $out
$ow.Write([Text.Encoding]::ASCII.GetBytes('icns'))
Write-BE $ow ([uint32]($body.Length + 8))
$ow.Write($body.ToArray())
$ow.Flush()
[System.IO.File]::WriteAllBytes("$here\icon.icns", $out.ToArray())
Get-ChildItem $here -Filter icon.* | Select-Object Name, Length
