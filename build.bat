@echo off
setlocal
chcp 65001 >nul

set "ROOT=%~dp0"
cd /d "%ROOT%"

echo ============================================
echo   Local LLM Guard 打包脚本
echo ============================================
echo.

rem ---------- 检查 Maven ----------
where mvn >nul 2>&1
if errorlevel 1 (
    echo [错误] 未找到 mvn，请先安装 Maven 并加入 PATH。
    exit /b 1
)

echo [1/3] 构建前端...
if exist "%ROOT%frontend" (
    pushd "%ROOT%frontend"
    if not exist node_modules (
        echo   首次构建，安装前端依赖...
        call npm install || goto :fail
    )
    call npm run build || goto :fail
    popd
) else (
    echo   未找到 frontend 目录，跳过前端构建。
)

echo.
echo [2/3] Maven 打包（跳过测试）...
rem 先停止正在运行的服务：运行中的 java 进程会锁定 target\vllm-gateway.jar，
rem 导致 mvn clean 无法删除。若 start.bat 存在则调用其 stop。
if exist "%ROOT%start.bat" (
    echo   停止可能正在运行的服务，释放 jar 文件锁...
    call "%ROOT%start.bat" stop >nul 2>&1
    rem 兜底：直接结束命令行含 vllm-gateway.jar 的 java 进程
    powershell -NoProfile -Command "Get-CimInstance Win32_Process -Filter \"name='java.exe'\" | Where-Object { $_.CommandLine -match 'vllm-gateway' } | ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }" >nul 2>&1
    ping -n 3 127.0.0.1 >nul 2>&1
)
call mvn clean package -DskipTests || goto :fail

echo.
echo [3/3] 检查构建产物...
if not exist "%ROOT%target\vllm-gateway.jar" (
    echo [错误] 未生成 target\vllm-gateway.jar。
    goto :fail
)

echo.
echo [完成] 打包成功: %ROOT%target\vllm-gateway.jar
exit /b 0

:fail
popd 2>nul
echo.
echo [错误] 构建失败，请检查上方输出。
exit /b 1
