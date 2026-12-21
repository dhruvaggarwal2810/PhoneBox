# Opens Windows Firewall on Private/Domain networks for PhoneBox Lite:
# - HTTP server & fallback API: TCP 8780
# - Native TCP delta stream & UDP auto-discovery beacon: TCP/UDP 8781
$ErrorActionPreference = 'Stop'

$isAdmin = ([Security.Principal.WindowsPrincipal] [Security.Principal.WindowsIdentity]::GetCurrent()).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
if (-not $isAdmin) {
    Start-Process powershell -Verb RunAs -ArgumentList "-ExecutionPolicy Bypass -File `"$PSCommandPath`""
    exit 0
}

$rules = @(
    @{ Name = 'PhoneBox Lite HTTP (TCP 8780)'; Proto = 'TCP'; Port = '8780' },
    @{ Name = 'PhoneBox Lite Native TCP (8781)'; Proto = 'TCP'; Port = '8781' },
    @{ Name = 'PhoneBox Lite Discovery UDP (8781)'; Proto = 'UDP'; Port = '8781' }
)

foreach ($r in $rules) {
    Get-NetFirewallRule -DisplayName $r.Name -ErrorAction SilentlyContinue | Remove-NetFirewallRule -ErrorAction SilentlyContinue
    New-NetFirewallRule -DisplayName $r.Name `
        -Direction Inbound `
        -Action Allow `
        -Protocol $r.Proto `
        -LocalPort $r.Port `
        -Profile Private,Domain,Public `
        -Enabled True | Out-Null
    Write-Host "Allowed $($r.Proto) port $($r.Port) ($($r.Name))"
}

Write-Host "Done! HP tablet can now discover & connect over Wi-Fi."
