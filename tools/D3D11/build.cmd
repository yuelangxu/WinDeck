@echo off
setlocal
cd /d "%~dp0" || exit /b 1
set "TMP=%CD%"
set "TEMP=%CD%"
if not defined VSDEVCMD (
  echo Set VSDEVCMD to your Visual Studio VsDevCmd.bat first.
  exit /b 1
)
call "%VSDEVCMD%" -arch=x64 -host_arch=x64 -winsdk=10.0.22621.0 >nul || exit /b 1
fxc /nologo /Ges /T vs_5_0 /E VS /O3 /Fh vs.inc /Vn kVs Probe.hlsl || exit /b 1
fxc /nologo /Ges /T ps_5_0 /E PS /O3 /Fh ps.inc /Vn kPs Probe.hlsl || exit /b 1
fxc /nologo /Ges /T ps_5_0 /E View /O3 /Fh view.inc /Vn kView Probe.hlsl || exit /b 1
cl /nologo /O2 /EHsc /MT /std:c++17 /W4 /utf-8 Probe.cpp /Fe:D3D11.exe /link /Brepro /subsystem:windows user32.lib gdi32.lib || exit /b 1
dumpbin /headers /dependents D3D11.exe > probe-pe.txt

