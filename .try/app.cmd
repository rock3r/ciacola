@echo off
cd /d %~dp0..
call gradlew.bat :deck:run --console=plain
