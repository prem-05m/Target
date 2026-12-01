@echo off
title Target PC Launcher
cd /d "%~dp0"
if exist "bin\Release\net8.0-windows\TargetPC.exe" (
    start "" "bin\Release\net8.0-windows\TargetPC.exe"
) else (
    dotnet run -c Release
)

