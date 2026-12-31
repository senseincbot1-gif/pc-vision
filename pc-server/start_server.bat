@echo off
title PC Vision Server
echo Installing / verifying Python dependencies...
python -m pip install -r "%~dp0requirements.txt" --quiet
if errorlevel 1 (
    echo Failed to install dependencies. Make sure Python is installed.
    pause
    exit /b 1
)
echo Starting PC Vision Server...
python "%~dp0server.py"
pause
