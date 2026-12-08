@echo off
chcp 65001 >nul
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0run.ps1" %*
if errorlevel 1 (
    echo Startup failed. Read the error above; an existing Java process may still own the port.
    pause
    exit /b 1
)
