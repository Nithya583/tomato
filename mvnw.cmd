@echo off
setlocal enabledelayedexpansion

set "MAVEN_PROJECTBASEDIR=%~dp0"
if "%MAVEN_PROJECTBASEDIR:~-1%"=="\" set "MAVEN_PROJECTBASEDIR=%MAVEN_PROJECTBASEDIR:~0,-1%"

set "PROPS_FILE=%MAVEN_PROJECTBASEDIR%\.mvn\wrapper\maven-wrapper.properties"
if not exist "%PROPS_FILE%" (
    echo Missing %PROPS_FILE%
    exit /b 1
)

for /f "usebackq tokens=1,* delims==" %%A in ("%PROPS_FILE%") do (
    if "%%A"=="distributionUrl" set "DIST_URL=%%B"
)

for %%F in ("%DIST_URL%") do set "ZIP_NAME=%%~nxF"
set "MAVEN_DIR_NAME=%ZIP_NAME:-bin.zip=%"
set "CACHE_ROOT=%USERPROFILE%\.m2\wrapper\dists"
set "MVN_EXE=%CACHE_ROOT%\%MAVEN_DIR_NAME%\bin\mvn.cmd"

if not exist "%MVN_EXE%" (
    echo Downloading Apache Maven from %DIST_URL% ...
    powershell -NoProfile -ExecutionPolicy Bypass -Command "[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12; New-Item -ItemType Directory -Force -Path '%CACHE_ROOT%' | Out-Null; Invoke-WebRequest -Uri '%DIST_URL%' -OutFile '%CACHE_ROOT%\%ZIP_NAME%' -UseBasicParsing; Expand-Archive -Path '%CACHE_ROOT%\%ZIP_NAME%' -DestinationPath '%CACHE_ROOT%' -Force; Remove-Item '%CACHE_ROOT%\%ZIP_NAME%' -Force -ErrorAction SilentlyContinue"
    if errorlevel 1 exit /b 1
)

call "%MVN_EXE%" %*
exit /b %ERRORLEVEL%
