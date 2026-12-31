@echo off
title PC Vision Server v2
echo Installing / verifying Python dependencies...
python -m pip install -r "%~dp0requirements.txt" --quiet
if errorlevel 1 (
    echo Failed to install dependencies. Make sure Python is installed.
    pause
    exit /b 1
)

echo Checking Windows Firewall rules (needed for phone hotspot Public networks)...
net session >nul 2>&1
if %errorlevel%==0 (
    netsh advfirewall firewall show rule name="PC Vision Server TCP 8765" >nul 2>&1
    if errorlevel 1 (
        netsh advfirewall firewall add rule name="PC Vision Server TCP 8765" dir=in action=allow protocol=TCP localport=8765 profile=any >nul
        echo [OK] Added Firewall rule for TCP 8765 ^(hotspot/Wi-Fi^).
    )
    netsh advfirewall firewall show rule name="PC Vision Discovery UDP 8766" >nul 2>&1
    if errorlevel 1 (
        netsh advfirewall firewall add rule name="PC Vision Discovery UDP 8766" dir=in action=allow protocol=UDP localport=8766 profile=any >nul
        echo [OK] Added Firewall rule for UDP 8766 ^(auto-discovery^).
    )
) else (
    echo [NOTE] Not running as Administrator.
    echo        If phone hotspot cannot connect, right-click start_server.bat and select "Run as administrator" ONCE.
)

echo.
echo Starting PC Vision Server v2...
python "%~dp0server.py"
pause
