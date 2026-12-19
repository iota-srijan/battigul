@echo off
rem Shared by the other scripts: finds Java 21 and moves to the project folder.
if not defined JAVA_HOME if exist "%USERPROFILE%\.jdks\ms-21.0.11" set "JAVA_HOME=%USERPROFILE%\.jdks\ms-21.0.11"
cd /d "%~dp0.."
