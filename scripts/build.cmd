@echo off
rem Compiles everything. Add "test" to run all tests as well (about 3 minutes).
call "%~dp0env.cmd"
if "%1"=="test" (call .\mvnw.cmd -B install) else (call .\mvnw.cmd -q -B install -DskipTests)
