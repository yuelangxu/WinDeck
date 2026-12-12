@echo off
setlocal
title WinDeck Android windows
echo Leave this window open while using Android apps in WinDeck.
echo Close the Android windows in WinDeck, then press Ctrl+C here to disconnect.
powershell.exe -NoLogo -NoProfile -File "%~dp0tools\Start-AndroidWindows.ps1"
if errorlevel 1 pause
endlocal
