@echo off
chcp 65001 >nul
cd /d "%~dp0"

set "JDK_BIN="
if defined JAVA_HOME if exist "%JAVA_HOME%\bin\jpackage.exe" set "JDK_BIN=%JAVA_HOME%\bin"
if not defined JDK_BIN (
    for /d %%D in ("C:\Program Files\Java\jdk-*") do (
        if exist "%%D\bin\jpackage.exe" set "JDK_BIN=%%D\bin"
    )
)
if not defined JDK_BIN (
    echo [오류] jpackage.exe 를 찾지 못했습니다. JDK 경로를 확인해 주세요.
    pause
    exit /b 1
)

echo [1/4] Java 21 컴파일 중...
if exist bin\qa rmdir /s /q bin\qa
"%JDK_BIN%\javac.exe" --release 21 -encoding UTF-8 -d bin src\module-info.java src\qa\*.java
if errorlevel 1 (
    echo [오류] 컴파일 실패
    pause
    exit /b 1
)

echo [2/4] PersonalQA.jar 생성 중...
if exist build_tmp rmdir /s /q build_tmp
mkdir build_tmp
"%JDK_BIN%\jar.exe" --create --file build_tmp\PersonalQA.jar --main-class qa.WebServer -C bin .
if errorlevel 1 (
    echo [오류] JAR 생성 실패
    pause
    exit /b 1
)

echo [3/4] PersonalQA.exe 패키징 중 (jpackage)...
set "DIST_APP=dist\PersonalQA"
set "KEEP_TMP=build_keep_tmp"
if exist "%KEEP_TMP%" rmdir /s /q "%KEEP_TMP%"
if exist "%DIST_APP%" (
    mkdir "%KEEP_TMP%"
    for %%F in (knowledge.txt learned.txt unknown.txt knowledge.dat knowledge_backup.dat) do (
        if exist "%DIST_APP%\%%F" move /y "%DIST_APP%\%%F" "%KEEP_TMP%\" >nul
    )
    if exist "%DIST_APP%\llm" move /y "%DIST_APP%\llm" "%KEEP_TMP%\llm" >nul
    rmdir /s /q "%DIST_APP%"
)

"%JDK_BIN%\jpackage.exe" --type app-image --name PersonalQA --app-version 1.0.0 --module-path build_tmp --module QAProject/qa.WebServer --icon assets\qa_icon.ico --java-options "-Dfile.encoding=UTF-8" --dest dist
if errorlevel 1 (
    echo [오류] jpackage 실패
    pause
    exit /b 1
)

echo [4/4] 웹 UI 및 데이터 폴더 동기화 중...
xcopy /e /i /y /q web "%DIST_APP%\web" >nul
if exist "%KEEP_TMP%" (
    for %%F in (knowledge.txt learned.txt unknown.txt knowledge.dat knowledge_backup.dat) do (
        if exist "%KEEP_TMP%\%%F" move /y "%KEEP_TMP%\%%F" "%DIST_APP%\" >nul
    )
    if exist "%KEEP_TMP%\llm" move /y "%KEEP_TMP%\llm" "%DIST_APP%\llm" >nul
    rmdir /s /q "%KEEP_TMP%"
)

if not exist "%DIST_APP%\knowledge.txt" if exist knowledge.txt copy /y knowledge.txt "%DIST_APP%\" >nul
if not exist "%DIST_APP%\llm" if exist llm (
    echo     내장 AI 모델(llm/) 복사 중...
    xcopy /e /i /y /q llm "%DIST_APP%\llm" >nul
)

rmdir /s /q build_tmp
echo.
echo ==========================================
echo   빌드 완료: %~dp0dist\PersonalQA\PersonalQA.exe
echo ==========================================
pause