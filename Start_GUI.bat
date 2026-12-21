@echo off
setlocal EnableExtensions

rem IMPORTANT:
rem Do not pass an absolute path ending in a backslash inside quotes to javac.
rem pushd handles paths with spaces; javac/java receive only relative arguments.

pushd "%~dp0"
if errorlevel 1 (
    echo ERROR: Cannot open the GUI directory:
    echo "%~dp0"
    echo.
    pause
    exit /b 1
)

title Commander Batch GUI Launcher
set "APP_DIR=%CD%"
set "LOG=%APP_DIR%\CommanderBatchGUI-startup.log"

> "%LOG%" echo Commander Batch GUI startup log
>> "%LOG%" echo Started: %DATE% %TIME%
>> "%LOG%" echo Directory: %APP_DIR%

echo ==================================================
echo Commander Batch GUI - Launcher
echo ==================================================
echo.
echo GUI directory:
echo "%APP_DIR%"
echo.
echo Startup log:
echo "%LOG%"
echo.

where javac.exe >nul 2>nul
if errorlevel 1 goto NO_JAVAC

where java.exe >nul 2>nul
if errorlevel 1 goto NO_JAVA

if not exist "CommanderBatch.java" goto NO_BATCH_SOURCE

echo [1/2] Compiling the GUI...
>> "%LOG%" echo.
>> "%LOG%" echo [1/2] GUI compilation

rem Relative source/output paths avoid quoting issues with spaces in APP_DIR.
javac.exe -encoding UTF-8 -d "." "CommanderBatchGUI.java" >> "%LOG%" 2>&1
set "COMPILE_EXIT=%ERRORLEVEL%"
if not "%COMPILE_EXIT%"=="0" goto COMPILE_FAILED

echo [2/2] Starting Commander Batch GUI...
echo The GUI window should appear now.
echo This terminal will remain open for diagnostics.
>> "%LOG%" echo.
>> "%LOG%" echo [2/2] GUI startup

java.exe -Dfile.encoding=UTF-8 -cp "." CommanderBatchGUI >> "%LOG%" 2>&1
set "GUI_EXIT=%ERRORLEVEL%"

>> "%LOG%" echo.
>> "%LOG%" echo GUI process exit code: %GUI_EXIT%

echo.
echo ==================================================
if "%GUI_EXIT%"=="0" (
    echo The GUI process has ended.
) else (
    echo ERROR: The GUI process ended with exit code %GUI_EXIT%.
)
echo ==================================================
echo.
echo Full startup log:
type "%LOG%"
echo.
echo Press any key to close this window.
pause >nul
popd
endlocal & exit /b %GUI_EXIT%

:NO_BATCH_SOURCE
>> "%LOG%" echo ERROR: CommanderBatch.java is missing from the GUI package.
echo ERROR: CommanderBatch.java is missing from this GUI folder.
echo Re-extract the complete CommanderBatchGUI package.
goto SHOW_LOG

:NO_JAVAC
>> "%LOG%" echo ERROR: javac.exe was not found on PATH.
echo ERROR: javac.exe was not found.
echo Install a JDK and add its bin directory to PATH.
goto SHOW_LOG

:NO_JAVA
>> "%LOG%" echo ERROR: java.exe was not found on PATH.
echo ERROR: java.exe was not found.
echo Install a JDK and add its bin directory to PATH.
goto SHOW_LOG

:COMPILE_FAILED
echo.
echo ERROR: CommanderBatchGUI.java could not be compiled.
goto SHOW_LOG

:SHOW_LOG
echo.
echo Startup log:
type "%LOG%"
echo.
echo Press any key to close this window.
pause >nul
popd
endlocal & exit /b 1
