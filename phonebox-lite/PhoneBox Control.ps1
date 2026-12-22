Add-Type -AssemblyName System.Windows.Forms
Add-Type -AssemblyName System.Drawing
[System.Windows.Forms.Application]::EnableVisualStyles()

$createdNew = $false
$script:SingleMutex = New-Object System.Threading.Mutex($true, 'Local\PhoneBoxLiteControlSingleton', [ref]$createdNew)
if (-not $createdNew) {
    try { $script:SingleMutex.Dispose() } catch {}
    exit 0
}

$AppDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$env:PLAYWRIGHT_BROWSERS_PATH = Join-Path $env:LOCALAPPDATA 'ms-playwright'

$script:ServerProc = $null
$script:PairingCode = ''
$script:TabletUrl = ''
$script:CachedLanIp = ''
$script:FwAllowed = $false
$script:RecheckFwAt = [DateTime]::MinValue
$script:PendingOp = ''
$script:PendingDeadline = [DateTime]::MinValue
$script:LastOutFile = Join-Path $AppDir '.local\controller-stdout.log'
$script:LastErrFile = Join-Path $AppDir '.local\controller-stderr.log'
$script:PidFile = Join-Path $AppDir '.local\server_8780.pid'

function Find-Python {
    foreach ($cmd in @('python', 'py')) {
        $found = Get-Command $cmd -ErrorAction SilentlyContinue
        if ($found) { return $cmd }
    }
    return $null
}

function Test-ServerAlive {
    $tcp = $null
    try {
        # Fast loopback probe (<2ms when closed) so stopped state never stalls the WinForms thread
        $tcp = New-Object System.Net.Sockets.TcpClient
        $ar = $tcp.BeginConnect('127.0.0.1', 8780, $null, $null)
        if (-not $ar.AsyncWaitHandle.WaitOne(80, $false)) { return $false }
        $tcp.EndConnect($ar)
    } catch {
        return $false
    } finally {
        if ($tcp) { try { $tcp.Close() } catch {} }
    }
    try {
        $req = [System.Net.WebRequest]::Create('http://127.0.0.1:8780/health')
        $req.Method = 'GET'
        $req.Timeout = 450
        $req.Proxy = $null
        $resp = $req.GetResponse()
        try {
            $sr = New-Object System.IO.StreamReader($resp.GetResponseStream())
            $body = $sr.ReadToEnd()
            $sr.Dispose()
            return ($body -like '*phonebox-lite*')
        } finally {
            $resp.Close()
        }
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

function Get-FastLanIp {
    if ($script:CachedLanIp) { return $script:CachedLanIp }
    try {
        foreach ($ni in [System.Net.NetworkInformation.NetworkInterface]::GetAllNetworkInterfaces()) {
            if ($ni.OperationalStatus -ne [System.Net.NetworkInformation.OperationalStatus]::Up) { continue }
            if ($ni.NetworkInterfaceType -eq [System.Net.NetworkInformation.NetworkInterfaceType]::Loopback) { continue }
            if ($ni.Name -match 'vEthernet|WSL|Loopback|Virtual|VMware|TAP' -or $ni.Description -match 'Virtual|Hyper-V|VMware|TAP') { continue }
            foreach ($ua in $ni.GetIPProperties().UnicastAddresses) {
                if ($ua.Address.AddressFamily -eq [System.Net.Sockets.AddressFamily]::InterNetwork) {
                    $ip = $ua.Address.ToString()
                    if ($ip -match '^(192\.168\.|10\.|172\.(1[6-9]|2[0-9]|3[01])\.)') {
                        $script:CachedLanIp = $ip
                        return $ip
                    }
                }
            }
        }
    } catch {}
    return ''
}

function Test-FirewallAllowed {
    try {
        $props = Get-ItemProperty 'HKLM:\SYSTEM\CurrentControlSet\Services\SharedAccess\Parameters\FirewallPolicy\FirewallRules' -ErrorAction SilentlyContinue
        if ($props) {
            $hasHttp = $false; $hasTcp = $false; $hasUdp = $false
            foreach ($p in $props.PSObject.Properties) {
                $val = $p.Value
                if (-not ($val -is [string]) -or ($val -notlike '*|Active=TRUE|*')) { continue }
                if ($val -like '*|Name=PhoneBox Lite HTTP (TCP 8780)|*') { $hasHttp = $true }
                elseif ($val -like '*|Name=PhoneBox Lite Native TCP (8781)|*') { $hasTcp = $true }
                elseif ($val -like '*|Name=PhoneBox Lite Discovery UDP (8781)|*') { $hasUdp = $true }
            }
            return ($hasHttp -and $hasTcp -and $hasUdp)
        }
    } catch {}
    return $false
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
    $script:CachedLanIp = ''
    Set-Content -LiteralPath $script:LastOutFile -Value '' -Encoding UTF8
    Set-Content -LiteralPath $script:LastErrFile -Value '' -Encoding UTF8
    $env:PYTHONUNBUFFERED = '1'
    $argList = if ($py -eq 'py') { @('-3', '-u', 'server.py') } else { @('-u', 'server.py') }
    $script:ServerProc = Start-Process -FilePath $py -ArgumentList $argList -WorkingDirectory $AppDir -WindowStyle Hidden -RedirectStandardOutput $script:LastOutFile -RedirectStandardError $script:LastErrFile -PassThru
}

function Stop-PhoneBox {
    try {
        $req = [System.Net.WebRequest]::Create('http://127.0.0.1:8780/api/local/stop')
        $req.Method = 'POST'
        $req.ContentType = 'application/json'
        $req.Timeout = 800
        $req.Proxy = $null
        $bytes = [System.Text.Encoding]::UTF8.GetBytes('{}')
        $req.ContentLength = $bytes.Length
        $st = $req.GetRequestStream()
        $st.Write($bytes, 0, $bytes.Length)
        $st.Dispose()
        $resp = $req.GetResponse()
        $resp.Close()
    } catch {}
}

function Force-CleanupServerPid {
    if ($script:ServerProc -and -not $script:ServerProc.HasExited) {
        try { Start-Process -FilePath 'taskkill.exe' -ArgumentList @('/PID', [string]$script:ServerProc.Id, '/T', '/F') -WindowStyle Hidden -Wait | Out-Null } catch {}
        try { if (-not $script:ServerProc.HasExited) { $script:ServerProc.Kill() } } catch {}
    }
    $script:ServerProc = $null
    if (Test-Path $script:PidFile) {
        try {
            $rawPid = (Get-Content -LiteralPath $script:PidFile -ErrorAction SilentlyContinue | Select-Object -First 1)
            $pidNum = 0
            if ([int]::TryParse(($rawPid -as [string]).Trim(), [ref]$pidNum) -and $pidNum -gt 0) {
                $proc = Get-Process -Id $pidNum -ErrorAction SilentlyContinue
                if ($proc -and $proc.ProcessName -match 'python') {
                    Start-Process -FilePath 'taskkill.exe' -ArgumentList @('/PID', [string]$pidNum, '/T', '/F') -WindowStyle Hidden -Wait | Out-Null
                }
            }
            Remove-Item -LiteralPath $script:PidFile -Force -ErrorAction SilentlyContinue
        } catch {}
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

function Apply-FirewallStyle([bool]$ok) {
    if ($ok) {
        $fwBtn.Text = 'Wi-Fi Firewall: OK'
        $fwBtn.BackColor = [System.Drawing.Color]::FromArgb(34, 39, 49)
        $fwBtn.ForeColor = [System.Drawing.Color]::FromArgb(48, 209, 88)
    } else {
        $fwBtn.Text = 'Allow Wi-Fi (Firewall)'
        $fwBtn.BackColor = [System.Drawing.Color]::FromArgb(255, 159, 10)
        $fwBtn.ForeColor = [System.Drawing.Color]::FromArgb(16, 18, 23)
    }
}

function Refresh-Ui([bool]$recheckFw = $false) {
    if ($recheckFw -or ($script:RecheckFwAt -ne [DateTime]::MinValue -and [DateTime]::UtcNow -ge $script:RecheckFwAt)) {
        $script:RecheckFwAt = [DateTime]::MinValue
        $script:FwAllowed = Test-FirewallAllowed
    }
    Apply-FirewallStyle $script:FwAllowed

    $alive = Test-ServerAlive
    if ($script:PendingOp -eq 'starting') {
        if ($alive -or [DateTime]::UtcNow -ge $script:PendingDeadline) {
            $script:PendingOp = ''
            $toggleBtn.Enabled = $true
            $timer.Interval = 3000
            if (-not $alive -and (Test-Path $script:LastErrFile)) {
                $errTxt = (Get-Content -LiteralPath $script:LastErrFile -Tail 6 -ErrorAction SilentlyContinue) -join ' '
                if ($errTxt) {
                    $infoLbl.Text = ('Start error: ' + $errTxt.Substring(0, [Math]::Min(140, $errTxt.Length)))
                }
            }
        } else {
            return
        }
    } elseif ($script:PendingOp -eq 'stopping') {
        if (-not $alive) {
            $script:PendingOp = ''
            $toggleBtn.Enabled = $true
            $timer.Interval = 3000
        } elseif ([DateTime]::UtcNow -ge $script:PendingDeadline) {
            Force-CleanupServerPid
            $alive = Test-ServerAlive
            $script:PendingOp = ''
            $toggleBtn.Enabled = $true
            $timer.Interval = 3000
        } else {
            return
        }
    }

    if ($alive) {
        Read-LogDetails
        $statusLbl.Text = ([char]0x25CF) + ' Running'
        $statusLbl.ForeColor = [System.Drawing.Color]::FromArgb(48, 209, 88)
        $toggleBtn.Text = 'Stop PhoneBox'
        $toggleBtn.BackColor = [System.Drawing.Color]::FromArgb(255, 69, 58)
        $toggleBtn.ForeColor = [System.Drawing.Color]::White
        $ip = if ($script:TabletUrl) { '' } else { Get-FastLanIp }
        $urlText = if ($script:TabletUrl) { $script:TabletUrl } elseif ($ip) { "http://$($ip):8780/" } else { 'http://127.0.0.1:8780/' }
        $pinPart = if ($script:PairingCode) { "PIN: $($script:PairingCode)" } else { "Open Setup for PIN" }
        $fwPart = if ($script:FwAllowed) { "Firewall: Open" } else { "Click Allow Wi-Fi below!" }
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
        $script:PendingOp = 'stopping'
        $script:PendingDeadline = [DateTime]::UtcNow.AddSeconds(7.5)
        Stop-PhoneBox
        $timer.Interval = 250
    } else {
        $statusLbl.Text = 'Starting...'
        $script:PendingOp = 'starting'
        $script:PendingDeadline = [DateTime]::UtcNow.AddSeconds(6)
        Start-PhoneBox
        $timer.Interval = 250
    }
})

$setupBtn.Add_Click({ Start-Process 'http://127.0.0.1:8780/setup' })
$previewBtn.Add_Click({ Start-Process 'http://127.0.0.1:8780/' })
$fwBtn.Add_Click({
    $fwScript = Join-Path $AppDir 'allow-firewall.ps1'
    if (Test-Path $fwScript) {
        try {
            $p = Start-Process powershell -Verb RunAs -ArgumentList "-ExecutionPolicy Bypass -File `"$fwScript`"" -PassThru
            if ($p) {
                $script:RecheckFwAt = [DateTime]::UtcNow.AddSeconds(4)
            }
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
$timer.Interval = 3000
$timer.Add_Tick({ Refresh-Ui $false })
$form.Add_Shown({
    Refresh-Ui $true
    $timer.Start()
})
$form.Add_FormClosing({
    $timer.Stop()
    $timer.Dispose()
    try { $script:SingleMutex.ReleaseMutex() } catch {}
    try { $script:SingleMutex.Dispose() } catch {}
})

[void]$form.ShowDialog()
