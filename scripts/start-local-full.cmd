@echo off
rem Start KDrive locally with QR DEMO deposit and AI on. Ctrl+C stops what it started.
cd /d "%~dp0.."
python scripts\operations\start-local-full.py %*
echo.
pause
