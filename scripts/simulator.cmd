@echo off
rem Plays the city: meters, people and crews. With two servers: scripts\simulator.cmd "--apps=http://localhost:8080,http://localhost:8081"
rem Load tests: scripts\simulator.cmd stampede   and   scripts\simulator.cmd storm
call "%~dp0env.cmd"
"%JAVA_HOME%\bin\java" -jar simulator\target\simulator-0.1.0-SNAPSHOT.jar %*
