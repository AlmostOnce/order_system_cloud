@echo off
rem =============================================================================
rem order-system-cloud 部署入口的批处理包装
rem
rem 作用：免去手动敲 PowerShell，双击或在 cmd 中即可调用同目录的 order-system.ps1，
rem       并以 Bypass 执行策略绕过默认的脚本执行限制，参数原样透传。
rem 用法：order-system.cmd install        安装
rem       order-system.cmd update         更新
rem       order-system.cmd status         查看状态
rem 注意：安装/更新/卸载需要管理员权限；双击若提示权限不足，请右键“以管理员身份运行”。
rem =============================================================================
setlocal

powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0order-system.ps1" %*
set "exitcode=%ERRORLEVEL%"

rem 双击运行时窗口执行完会立即关闭，暂停一次以便查看结果；从已有控制台调用可忽略。
pause
exit /b %exitcode%
