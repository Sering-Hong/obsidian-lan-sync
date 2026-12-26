# 放行墨渡用到的两个端口，只允许同一局域网段的设备访问。
# 双击 scripts\allow-firewall.bat 运行；面板里的“放行防火墙”按钮执行的也是这个脚本。
param([int]$Port = 27125, [int]$DiscoveryPort = 27126, [string]$Exe = '', [switch]$Remove)
$ErrorActionPreference = 'Stop'

$me = [Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()
if (-not $me.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
    $a = "-NoProfile -ExecutionPolicy Bypass -File `"$PSCommandPath`" -Port $Port -DiscoveryPort $DiscoveryPort"
    if ($Exe) { $a += " -Exe `"$Exe`"" }
    if ($Remove) { $a += ' -Remove' }
    Start-Process powershell.exe -Verb RunAs -ArgumentList $a
    exit
}

try {
    Get-NetFirewallRule -Name 'ModuLanSync-*' -ErrorAction SilentlyContinue | Remove-NetFirewallRule
    if ($Remove) {
        Write-Host '已删除墨渡的防火墙规则。'
    } else {
        # 公用、专用网络都放行（校园网常被识别为公用网络），但来源限定为本地子网
        $common = @{ Direction = 'Inbound'; Action = 'Allow'; Profile = 'Any'; RemoteAddress = 'LocalSubnet' }
        New-NetFirewallRule @common -Name 'ModuLanSync-TCP' -DisplayName 'ModuLanSync-TCP' -Protocol TCP -LocalPort $Port | Out-Null
        New-NetFirewallRule @common -Name 'ModuLanSync-UDP' -DisplayName 'ModuLanSync-UDP' -Protocol UDP -LocalPort $DiscoveryPort | Out-Null
        # 首次运行时若在系统弹窗里点了“取消”，系统会给本程序加一条阻止规则，优先级高于放行，需要去掉
        if ($Exe) {
            Get-NetFirewallApplicationFilter -Program $Exe -ErrorAction SilentlyContinue |
                Get-NetFirewallRule | Where-Object { $_.Action -eq 'Block' } | Remove-NetFirewallRule
        }
        Write-Host "已放行 TCP $Port 和 UDP $DiscoveryPort（仅限局域网）。" -ForegroundColor Green
    }
} catch {
    Write-Host "失败：$($_.Exception.Message)" -ForegroundColor Red
}
Start-Sleep -Seconds 3
