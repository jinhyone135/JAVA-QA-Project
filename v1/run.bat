@echo off
chcp 65001 >nul
cd /d "%~dp0"
if not exist bin\prototype\PersonalQA.class (
    echo [안내] 첫 실행 컴파일 중...
    if not exist bin mkdir bin
    javac --release 21 -encoding UTF-8 -d bin src\prototype\*.java
    if errorlevel 1 (
        echo [오류] 컴파일 실패. JDK 21 이상 설치 여부를 확인해 주세요.
        pause
        exit /b 1
    )
)
java -cp bin prototype.PersonalQA
pause
