@echo off
setlocal enabledelayedexpansion
rem ============================================================
rem  智能体云盾防护系统 V1.0 - 一键启动脚本
rem  功能：检查(必要时编译)源码 -> 启动内嵌 Web 服务 -> 自动打开浏览器
rem  用法：run_gui.bat          仅本机访问（默认）
rem        run_gui.bat lan      局域网模式，同网其他设备可访问（需防火墙放行端口）
rem  改端口：修改下面一行 PORT 的数值，保存后重新运行即可
rem  依赖：Java 17+（java 在 PATH 中；out 目录缺失时自动编译，需 JDK 的 javac）
rem  编码：本文件必须保持 ANSI/GBK + CRLF（cmd 批处理要求）
rem ============================================================
set PORT=8787
cd /d "%~dp0"
set CP=lib\jpbc-api-2.0.0.jar;lib\jpbc-plaf-2.0.0.jar;lib\jpbc-crypto-2.0.0.jar;lib\bcprov-jdk16-1.46.jar
if exist "out\hpcc\web\WebServer.class" goto run
echo [1/2] 正在编译源码 ...
if not exist out mkdir out
set SRCS=
for /r src %%f in (*.java) do set SRCS=!SRCS! "%%f"
javac -nowarn -encoding UTF-8 -cp %CP% -d out !SRCS!
if errorlevel 1 (
    echo.
    echo 编译失败：请确认已安装 JDK 17 或更高版本，且 javac/java 在 PATH 中。
    pause
    exit /b 1
)
:run
echo [2/2] 正在启动服务 http://127.0.0.1:%PORT% ...
echo 浏览器将自动打开系统首页；关闭本窗口即停止服务。
java -Xmx4g -cp out;%CP% hpcc.web.WebServer . %PORT% %1
pause
