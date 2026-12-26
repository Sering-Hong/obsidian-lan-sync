@echo off
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0firewall.ps1" -Exe "%~dp0ModuSync.exe"
