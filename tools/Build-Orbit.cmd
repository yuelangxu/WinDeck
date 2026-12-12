@echo off
setlocal
cd /d "%~dp0"
set "TMP=%CD%"
set "TEMP=%CD%"
if not defined VCVARS64 (
  echo Set VCVARS64 to your Visual Studio vcvars64.bat first.
  exit /b 1
)
call "%VCVARS64%" > nul || exit /b 1
cl /nologo /std:c++17 /EHsc /W4 /O2 /MT /utf-8 /Fe:Orbit.exe Orbit.cpp /link /subsystem:windows /Brepro user32.lib gdi32.lib d3d9.lib || exit /b 1
dumpbin /headers /dependents Orbit.exe > orbit-pe-inspection.txt
