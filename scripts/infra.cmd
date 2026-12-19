@echo off
rem Starts PostgreSQL (54340), Kafka (19092) and Redis (16379). Leave this window open; Ctrl+C stops all three.
call "%~dp0env.cmd"
call .\mvnw.cmd -q -B -pl devinfra exec:java
