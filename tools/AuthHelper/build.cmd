@echo off
setlocal enabledelayedexpansion

set "SCRIPT_DIR=%~dp0"
set "OUT_DIR=%SCRIPT_DIR%..\..\src\main\resources\assets\customdiscs\bin\win-x64"
if not exist "%OUT_DIR%" mkdir "%OUT_DIR%"
set "OUT_EXE=%OUT_DIR%\AuthHelper.exe"

set "VCVARS="
if exist "C:\Program Files\Microsoft Visual Studio\2022\Community\VC\Auxiliary\Build\vcvars64.bat" (
    set "VCVARS=C:\Program Files\Microsoft Visual Studio\2022\Community\VC\Auxiliary\Build\vcvars64.bat"
) else if exist "C:\Program Files\Microsoft Visual Studio\2022\Professional\VC\Auxiliary\Build\vcvars64.bat" (
    set "VCVARS=C:\Program Files\Microsoft Visual Studio\2022\Professional\VC\Auxiliary\Build\vcvars64.bat"
) else if exist "C:\Program Files\Microsoft Visual Studio\2022\Enterprise\VC\Auxiliary\Build\vcvars64.bat" (
    set "VCVARS=C:\Program Files\Microsoft Visual Studio\2022\Enterprise\VC\Auxiliary\Build\vcvars64.bat"
) else if exist "C:\Program Files\Microsoft Visual Studio\2022\BuildTools\VC\Auxiliary\Build\vcvars64.bat" (
    set "VCVARS=C:\Program Files\Microsoft Visual Studio\2022\BuildTools\VC\Auxiliary\Build\vcvars64.bat"
) else if exist "C:\Program Files (x86)\Microsoft Visual Studio\2019\BuildTools\VC\Auxiliary\Build\vcvars64.bat" (
    set "VCVARS=C:\Program Files (x86)\Microsoft Visual Studio\2019\BuildTools\VC\Auxiliary\Build\vcvars64.bat"
) else if exist "C:\Program Files (x86)\Microsoft Visual Studio\2019\Community\VC\Auxiliary\Build\vcvars64.bat" (
    set "VCVARS=C:\Program Files (x86)\Microsoft Visual Studio\2019\Community\VC\Auxiliary\Build\vcvars64.bat"
)

if not defined VCVARS (
    echo [ERROR] vcvars64.bat not found! Install VS 2019/2022 C++ Build Tools.
    exit /b 1
)

set "WV2_ROOT="
if exist "%USERPROFILE%\.nuget\packages\microsoft.web.webview2\1.0.2903.40\build\native\include\WebView2.h" (
    set "WV2_ROOT=%USERPROFILE%\.nuget\packages\microsoft.web.webview2\1.0.2903.40\build\native"
) else (
    for /d %%D in ("%USERPROFILE%\.nuget\packages\microsoft.web.webview2\*") do (
        if exist "%%D\build\native\include\WebView2.h" set "WV2_ROOT=%%D\build\native"
    )
)

if not defined WV2_ROOT (
    echo [ERROR] Microsoft.Web.WebView2 native headers not found under %USERPROFILE%\.nuget\packages\microsoft.web.webview2\
    exit /b 1
)

set "WV2_INC=%WV2_ROOT%\include"
set "WV2_LIB=%WV2_ROOT%\x64"

echo [AuthHelper] Using VCVARS: %VCVARS%
echo [AuthHelper] Using WebView2: %WV2_ROOT%
call "%VCVARS%" >nul
if errorlevel 1 exit /b 1

set "OBJ_FILE=%TEMP%\customdiscs_authhelper_main.obj"
cl /nologo /utf-8 /O2 /MT /EHsc /std:c++17 /W3 /DUNICODE /D_UNICODE /DNOMINMAX /DWIN32_LEAN_AND_MEAN ^
    /I"%WV2_INC%" "%SCRIPT_DIR%main.cpp" /Fo:"%OBJ_FILE%" /Fe:"%OUT_EXE%" ^
    /link /SUBSYSTEM:WINDOWS "%WV2_LIB%\WebView2LoaderStatic.lib" ^
    user32.lib gdi32.lib ole32.lib shell32.lib shlwapi.lib advapi32.lib version.lib uuid.lib

set "BUILD_RC=%ERRORLEVEL%"
if exist "%OBJ_FILE%" del /q "%OBJ_FILE%" >nul 2>nul
if not "%BUILD_RC%"=="0" (
    echo [ERROR] Build failed with code %BUILD_RC%
    exit /b %BUILD_RC%
)

echo [AuthHelper] Built: %OUT_EXE%
exit /b 0
