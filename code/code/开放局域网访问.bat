@echo off
rem ============================================================
rem  开放局域网访问（一次性设置）
rem  作用：解除 Java 程序的入站阻止规则，并放行 TCP 8787 端口
rem  用法：右键本文件 -> 以管理员身份运行；随后用 run_gui.bat lan 启动
rem ============================================================
net session >nul 2>&1
if errorlevel 1 (
    echo.
    echo  权限不足：请右键本文件，选择“以管理员身份运行”。
    echo.
    pause
    exit /b 1
)
echo [1/2] 解除 Java 入站阻止规则 ...
powershell -NoProfile -Command "Get-NetFirewallRule -Direction Inbound -Action Block -Enabled True | Where-Object { ($_ | Get-NetFirewallApplicationFilter).Program -like '*java*' } | Disable-NetFirewallRule"
echo [2/2] 放行 TCP 8787 端口 ...
netsh advfirewall firewall add rule name="智能体云盾防护系统 8787" dir=in action=allow protocol=TCP localport=8787
echo.
echo  设置完成。同一局域网内的其他设备可通过 http://本机IP:8787 访问。
echo  （本机 IP 见 run_gui.bat lan 启动窗口中“局域网访问”一行）
echo.
pause
