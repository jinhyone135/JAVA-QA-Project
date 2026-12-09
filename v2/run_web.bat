@echo off
chcp 65001 >nul
cd /d "%~dp0"
if not exist bin\qa\WebServer.class (
    if not exist bin mkdir bin
    javac --release 21 -encoding UTF-8 -d bin src\module-info.java src\qa\*.java
    if errorlevel 1 (
        echo [오류] 컴파일 실패. JDK 21 이상 설치 여부를 확인해 주세요.
        pause
        exit /b 1
    )
)
start "" javaw -Dfile.encoding=UTF-8 --module-path bin -m QAProject/qa.WebServer
