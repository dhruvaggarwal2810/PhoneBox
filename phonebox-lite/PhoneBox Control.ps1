Add-Type -AssemblyName System.Windows.Forms
Add-Type -AssemblyName System.Drawing
[System.Windows.Forms.Application]::EnableVisualStyles()

$AppDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$ServerScript = Join-Path $AppDir 'server.py'
$env:PLAYWRIGHT_BROWSERS_PATH = Join-Path $env:LOCALAPPDATA 'ms-playwright'

$script:ServerProc = $null
$script:PairingCode = ''
$script:TabletUrl = ''
$script:LastOutFile = Join-Path $AppDir '.local\controller-stdout.log'
$script:LastErrFile = Join-Path $AppDir '.local\controller-stderr.log'

function Find-Python {
    foreach ($cmd in @('python', 'py')) {
        $found = Get-Command $cmd -ErrorAction SilentlyContinue
        if ($found) { return $cmd }
    }
    return $null
}

function Test-ServerAlive {
    try {
        $r = Invoke-RestMethod -Uri 'http://127.0.0.1:8780/health' -TimeoutSec 1 -ErrorAction Stop
        return ($r -and $r.app -eq 'phonebox-lite')
    } catch {
        return $false
    }
}

function Read-LogDetails {
    if (Test-Path $script:LastOutFile) {
        $fs = $null
        $sr = $null
        try {
            $fs = [System.IO.File]::Open($script:LastOutFile, [System.IO.FileMode]::Open, [System.IO.FileAccess]::Read, [System.IO.FileShare]::ReadWrite)
            $sr = New-Object System.IO.StreamReader($fs)
            $txt = $sr.ReadToEnd()
            if ($txt -match 'Pairing code:\s*(\d{6})') { $script:PairingCode = $Matches[1] }
            if ($txt -match 'Open on tablet:\s*(http://[^\s]+)') { $script:TabletUrl = $Matches[1] }
        } catch {}
        finally {
            if ($sr) { $sr.Dispose() }
            if ($fs) { $fs.Dispose() }
        }
    }
}

function Start-PhoneBox {
    if (Test-ServerAlive) { return }
    $py = Find-Python
    if (-not $py) {
        [System.Windows.Forms.MessageBox]::Show('Python 3 was not found on this PC.', 'PhoneBox Lite')
        return
    }
    New-Item -ItemType Directory -Force -Path (Join-Path $AppDir '.local') | Out-Null
    $script:PairingCode = ''
    $script:TabletUrl = ''
    Set-Content -LiteralPath $script:LastOutFile -Value '' -Encoding UTF8
    Set-Content -LiteralPath $script:LastErrFile -Value '' -Encoding UTF8
    $env:PYTHONUNBUFFERED = '1'
    $argList = if ($py -eq 'py') { @('-3', '-u', 'server.py') } else { @('-u', 'server.py') }
    $script:ServerProc = Start-Process -FilePath $py -ArgumentList $argList -WorkingDirectory $AppDir -WindowStyle Hidden -RedirectStandardOutput $script:LastOutFile -RedirectStandardError $script:LastErrFile -PassThru
}

function Stop-PhoneBox {
    try {
        Invoke-RestMethod -Uri 'http://127.0.0.1:8780/api/local/stop' -Method Post -ContentType 'application/json' -Body '{}' -TimeoutSec 2 -ErrorAction SilentlyContinue | Out-Null
    } catch {}
    Start-Sleep -Milliseconds 600
    if ($script:ServerProc -and -not $script:ServerProc.HasExited) {
        try { $script:ServerProc.Kill() } catch {}
    }
    $script:ServerProc = $null
    $leftover = Get-CimInstance Win32_Process -ErrorAction SilentlyContinue | Where-Object {
        ($_.Name -match 'python|node|chrome-headless|powershell' -and $_.CommandLine -match 'server\.py|render-worker\.js|music\.ps1') -or ($_.Name -eq 'music_agent.exe')
    }
    foreach ($p in $leftover) {
        Stop-Process -Id $p.ProcessId -Force -ErrorAction SilentlyContinue
    }
}

function Test-FirewallAllowed {
    try {
        $r = Get-NetFirewallRule -DisplayName 'PhoneBox Lite HTTP (TCP 8780)' -ErrorAction SilentlyContinue
        return ($r -and $r.Enabled -eq 'True')
    } catch {
        return $false
    }
}

# Build clean dark Apple-inspired control window
$form = New-Object System.Windows.Forms.Form
$form.Text = 'PhoneBox Lite'
$form.ClientSize = New-Object System.Drawing.Size(366, 268)
$form.FormBorderStyle = [System.Windows.Forms.FormBorderStyle]::FixedSingle
$form.MaximizeBox = $false
$form.StartPosition = [System.Windows.Forms.FormStartPosition]::CenterScreen
$form.BackColor = [System.Drawing.Color]::FromArgb(16, 18, 23)
$form.ForeColor = [System.Drawing.Color]::FromArgb(245, 245, 247)
$form.Font = New-Object System.Drawing.Font('Segoe UI', 10)

$titleLbl = New-Object System.Windows.Forms.Label
$titleLbl.Text = 'PhoneBox · © Dhruv Aggarwal'
$titleLbl.Location = New-Object System.Drawing.Point(22, 16)
$titleLbl.Size = New-Object System.Drawing.Size(226, 28)
$titleLbl.Font = New-Object System.Drawing.Font('Segoe UI Semibold', 14)
$form.Controls.Add($titleLbl)

$statusLbl = New-Object System.Windows.Forms.Label
$statusLbl.Text = 'Checking...'
$statusLbl.Location = New-Object System.Drawing.Point(228, 20)
$statusLbl.Size = New-Object System.Drawing.Size(116, 22)
$statusLbl.TextAlign = [System.Drawing.ContentAlignment]::MiddleRight
$statusLbl.Font = New-Object System.Drawing.Font('Segoe UI Semibold', 9.5)
$form.Controls.Add($statusLbl)

$infoLbl = New-Object System.Windows.Forms.Label
$infoLbl.Text = 'Click below to start your tablet companion.'
$infoLbl.Location = New-Object System.Drawing.Point(22, 48)
$infoLbl.Size = New-Object System.Drawing.Size(322, 54)
$infoLbl.ForeColor = [System.Drawing.Color]::FromArgb(184, 190, 200)
$infoLbl.Font = New-Object System.Drawing.Font('Segoe UI', 9.5)
$form.Controls.Add($infoLbl)

$toggleBtn = New-Object System.Windows.Forms.Button
$toggleBtn.Text = 'Start PhoneBox'
$toggleBtn.Location = New-Object System.Drawing.Point(22, 110)
$toggleBtn.Size = New-Object System.Drawing.Size(322, 48)
$toggleBtn.FlatStyle = [System.Windows.Forms.FlatStyle]::Flat
$toggleBtn.FlatAppearance.BorderSize = 0
$toggleBtn.Font = New-Object System.Drawing.Font('Segoe UI Semibold', 12)
$toggleBtn.Cursor = [System.Windows.Forms.Cursors]::Hand
$form.Controls.Add($toggleBtn)

$setupBtn = New-Object System.Windows.Forms.Button
$setupBtn.Text = 'Open Setup Page'
$setupBtn.Location = New-Object System.Drawing.Point(22, 168)
$setupBtn.Size = New-Object System.Drawing.Size(156, 36)
$setupBtn.FlatStyle = [System.Windows.Forms.FlatStyle]::Flat
$setupBtn.FlatAppearance.BorderSize = 0
$setupBtn.BackColor = [System.Drawing.Color]::FromArgb(34, 39, 49)
$setupBtn.ForeColor = [System.Drawing.Color]::FromArgb(245, 245, 247)
$setupBtn.Font = New-Object System.Drawing.Font('Segoe UI', 9.5)
$setupBtn.Cursor = [System.Windows.Forms.Cursors]::Hand
$form.Controls.Add($setupBtn)

$previewBtn = New-Object System.Windows.Forms.Button
$previewBtn.Text = 'Preview Display'
$previewBtn.Location = New-Object System.Drawing.Point(188, 168)
$previewBtn.Size = New-Object System.Drawing.Size(156, 36)
$previewBtn.FlatStyle = [System.Windows.Forms.FlatStyle]::Flat
$previewBtn.FlatAppearance.BorderSize = 0
$previewBtn.BackColor = [System.Drawing.Color]::FromArgb(34, 39, 49)
$previewBtn.ForeColor = [System.Drawing.Color]::FromArgb(245, 245, 247)
$previewBtn.Font = New-Object System.Drawing.Font('Segoe UI', 9.5)
$previewBtn.Cursor = [System.Windows.Forms.Cursors]::Hand
$form.Controls.Add($previewBtn)

$fwBtn = New-Object System.Windows.Forms.Button
$fwBtn.Text = 'Allow Wi-Fi (Firewall)'
$fwBtn.Location = New-Object System.Drawing.Point(22, 214)
$fwBtn.Size = New-Object System.Drawing.Size(156, 36)
$fwBtn.FlatStyle = [System.Windows.Forms.FlatStyle]::Flat
$fwBtn.FlatAppearance.BorderSize = 0
$fwBtn.BackColor = [System.Drawing.Color]::FromArgb(255, 159, 10)
$fwBtn.ForeColor = [System.Drawing.Color]::FromArgb(16, 18, 23)
$fwBtn.Font = New-Object System.Drawing.Font('Segoe UI Semibold', 9.5)
$fwBtn.Cursor = [System.Windows.Forms.Cursors]::Hand
$form.Controls.Add($fwBtn)

$usbBtn = New-Object System.Windows.Forms.Button
$usbBtn.Text = 'Connect USB ADB'
$usbBtn.Location = New-Object System.Drawing.Point(188, 214)
$usbBtn.Size = New-Object System.Drawing.Size(156, 36)
$usbBtn.FlatStyle = [System.Windows.Forms.FlatStyle]::Flat
$usbBtn.FlatAppearance.BorderSize = 0
$usbBtn.BackColor = [System.Drawing.Color]::FromArgb(34, 39, 49)
$usbBtn.ForeColor = [System.Drawing.Color]::FromArgb(245, 245, 247)
$usbBtn.Font = New-Object System.Drawing.Font('Segoe UI', 9.5)
$usbBtn.Cursor = [System.Windows.Forms.Cursors]::Hand
$form.Controls.Add($usbBtn)

function Refresh-Ui {
    $alive = Test-ServerAlive
    $fwOk = Test-FirewallAllowed
    if ($fwOk) {
        $fwBtn.Text = 'Wi-Fi Firewall: OK'
        $fwBtn.BackColor = [System.Drawing.Color]::FromArgb(34, 39, 49)
        $fwBtn.ForeColor = [System.Drawing.Color]::FromArgb(48, 209, 88)
    } else {
        $fwBtn.Text = 'Allow Wi-Fi (Firewall)'
        $fwBtn.BackColor = [System.Drawing.Color]::FromArgb(255, 159, 10)
        $fwBtn.ForeColor = [System.Drawing.Color]::FromArgb(16, 18, 23)
    }
    Read-LogDetails
    if ($alive) {
        $statusLbl.Text = ([char]0x25CF) + ' Running'
        $statusLbl.ForeColor = [System.Drawing.Color]::FromArgb(48, 209, 88)
        $toggleBtn.Text = 'Stop PhoneBox'
        $toggleBtn.BackColor = [System.Drawing.Color]::FromArgb(255, 69, 58)
        $toggleBtn.ForeColor = [System.Drawing.Color]::White
        $ip = try {
            (Get-NetIPAddress -AddressFamily IPv4 -ErrorAction SilentlyContinue | Where-Object { $_.IPAddress -match '^(192\.168\.|10\.|172\.(1[6-9]|2[0-9]|3[01])\.)' -and $_.InterfaceAlias -notmatch 'vEthernet|WSL|Loopback' } | Select-Object -First 1 -ExpandProperty IPAddress)
        } catch { '' }
        $urlText = if ($script:TabletUrl) { $script:TabletUrl } elseif ($ip) { "http://$($ip):8780/" } else { 'http://127.0.0.1:8780/' }
        $pinPart = if ($script:PairingCode) { "PIN: $($script:PairingCode)" } else { "Open Setup for PIN" }
        $fwPart = if ($fwOk) { "Firewall: Open" } else { "Click Allow Wi-Fi below!" }
        $infoLbl.Text = "Tablet: $urlText`r`n$pinPart · $fwPart`r`nAPK: $($urlText)download/PhoneBox.apk"
        $setupBtn.Enabled = $true
        $previewBtn.Enabled = $true
        $usbBtn.Enabled = $true
    } else {
        $statusLbl.Text = ([char]0x25CB) + ' Stopped'
        $statusLbl.ForeColor = [System.Drawing.Color]::FromArgb(152, 152, 157)
        $toggleBtn.Text = 'Start PhoneBox'
        $toggleBtn.BackColor = [System.Drawing.Color]::FromArgb(48, 209, 88)
        $toggleBtn.ForeColor = [System.Drawing.Color]::FromArgb(5, 34, 22)
        $infoLbl.Text = 'Stopped. Click Start PhoneBox to connect your HP tablet.'
        $setupBtn.Enabled = $false
        $previewBtn.Enabled = $false
        $usbBtn.Enabled = $false
    }
}

$toggleBtn.Add_Click({
    $toggleBtn.Enabled = $false
    if (Test-ServerAlive) {
        $statusLbl.Text = 'Stopping...'
        $form.Refresh()
        Stop-PhoneBox
    } else {
        $statusLbl.Text = 'Starting...'
        $form.Refresh()
        Start-PhoneBox
        for ($i = 0; $i -lt 15; $i++) {
            if (Test-ServerAlive) { break }
            Start-Sleep -Milliseconds 250
        }
    }
    $toggleBtn.Enabled = $true
    Refresh-Ui
})

$setupBtn.Add_Click({ Start-Process 'http://127.0.0.1:8780/setup' })
$previewBtn.Add_Click({ Start-Process 'http://127.0.0.1:8780/' })
$fwBtn.Add_Click({
    $fwScript = Join-Path $AppDir 'allow-firewall.ps1'
    if (Test-Path $fwScript) {
        try {
            Start-Process powershell -Verb RunAs -ArgumentList "-ExecutionPolicy Bypass -File `"$fwScript`""
        } catch {}
    }
})
$usbBtn.Add_Click({
    $usbScript = Join-Path (Split-Path -Parent $AppDir) 'phonebox-android\connect-usb.ps1'
    if (Test-Path $usbScript) {
        Start-Process powershell -ArgumentList "-NoExit -ExecutionPolicy Bypass -File `"$usbScript`""
    }
})

$timer = New-Object System.Windows.Forms.Timer
$timer.Interval = 2500
$timer.Add_Tick({ Refresh-Ui })
$timer.Start()

Refresh-Ui
[void]$form.ShowDialog()
$timer.Stop()
