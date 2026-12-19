@echo off
rem Starts one server. For a second one, in another window: scripts\app.cmd 8081 app-2
rem The "fast" profile shortens waiting times so a whole power cut fits into a minute.
call "%~dp0env.cmd"
if not "%1"=="" set "PORT=%1"
if not "%2"=="" set "INSTANCE_ID=%2"
"%JAVA_HOME%\bin\java" -jar app\target\app-0.1.0-SNAPSHOT.jar --spring.profiles.active=fast %3 %4 %5 %6
