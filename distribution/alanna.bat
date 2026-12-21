@echo off
rem Windows launcher for a copy of Alanna CLI placed in a project repository (see distribution\vendor.sh).
rem Usage from the repository root:  alanna.bat check <ComposeFile.kt> <figma.json> [options]
rem Lookup order for Java: JAVA_HOME, Android Studio's bundled runtime (JBR), then java on PATH.
rem Each candidate is started once with -version, so an incomplete runtime is skipped.
setlocal
set "ALANNA_BIN=%~dp0tools\alanna\bin\alanna.bat"

if not exist "%ALANNA_BIN%" (
    echo alanna: tools\alanna\bin\alanna.bat is missing next to this launcher. 1>&2
    exit /b 2
)

call :usable "%JAVA_HOME%" && goto run

for %%D in ("%ProgramFiles%\Android\Android Studio\jbr" "%LOCALAPPDATA%\Programs\Android Studio\jbr") do (
    call :usable "%%~D" && (
        set "JAVA_HOME=%%~D"
        goto run
    )
)

rem The Gradle start script falls back to java on PATH when JAVA_HOME is unset.
set "JAVA_HOME="
java -version >nul 2>nul && goto run

echo alanna: could not find a working Java 17 or newer. 1>&2
echo   Checked JAVA_HOME, Android Studio's bundled runtime and java on PATH. 1>&2
exit /b 2

:run
call "%ALANNA_BIN%" %*
exit /b %ERRORLEVEL%

rem Succeeds when %1 is a Java home whose java.exe starts.
:usable
if "%~1"=="" exit /b 1
if not exist "%~1\bin\java.exe" exit /b 1
"%~1\bin\java.exe" -version >nul 2>nul
exit /b %ERRORLEVEL%
