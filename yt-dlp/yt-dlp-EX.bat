
@echo off
setlocal enabledelayedexpansion
title yt-dlp Execution Assistant

rem =======
rem Create:2025/08/28
rem Administrator X
rem MIT License
rem =======

rem ConfigFile Location
set "CONFIG_FILE=%~dp0config.ini"
set "HOMEDIR=%HOMEDRIVE%%HOMEPATH%"

for /f "usebackq tokens=1* delims==" %%A in ("%CONFIG_FILE%") do (
    set "key=%%A"
    set "val=%%B"
    set "key=!key: =!"
    if /i "!key!"=="BinaryDir" call set "BinaryDir=!val!"
)


rem If BinaryDir is not set, use HOMEDIR
if "%BinaryDir%"=="" set "BinaryDir=%HOMEDIR%"


rem File path definitions that depend on BinaryDir
set "FILE=%BinaryDir%\yt-dlp.exe"

cd /d "%BinaryDir%"
cls
color 0
echo =============================================================================
echo yt-dlp Execution Assistant v2.35
echo Copyright (C) 2025 Administrator X. All Rights Reserved.
echo =============================================================================

echo --- Checking for yt-dlp update ---
"%FILE%" --ignore-config -U
echo.


if "%~1"=="" (
    echo Please enter the URL of the video:
    set /p url=URL: 
) else (
    set "url=%~1"
)

call "%FILE%" "%url%"

echo === Process END ===
pause