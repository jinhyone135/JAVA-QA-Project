# Personal Q&A — v2 (최종 개선판)

v1 프로토타입의 오답 출력·가독성·수동 학습 불편을 개선한 **오프라인 개인 검증 지식 Q&A (v2)**입니다.  
Java 21 표준 라이브러리만 사용하며(`java.net.http`, `jdk.httpserver`, `java.desktop`), 외부 JAR 의존성이 0개입니다.

## 주요 기능
- **오답 차단 검색:** `PASS 0.65 / CAND 0.30` + **한글 의도 가드(`applyKoreanIntentGuard`)**로 영문 용어만 겹치는 다른 질문을 후보 구간(최대 55%)으로 차단
- **후보 신뢰도(%) 선택 & 별칭 학습:** 후보를 선택하면 표현이 `learned.txt`에 별칭으로 학습되어 다음부터 100% 바로 응답
- **오프라인 웹 UI (`WebServer.java` + `web/index.html`):** 클로드 팔레트 스타일, 3개 핵심 탭(`즉시 검색` · `미답변 · AI 검수` · `내 지식 사전` 3개 접기/펼치기)
- **미답변 검수 (Human-in-the-Loop):** 로컬/내장 AI 초안 생성(미근거 소형 모델 신뢰도 상한 45% + 경고 UI) 또는 직접 입력 후 사람이 확정 저장할 때만 `knowledge.txt`에 반영
- **독립 `.exe` 빌드 지원:** `build_exe.bat` (`jpackage`)

## 실행 방법 (JDK 21 이상)
- **웹 UI:** `run_web.bat` 더블클릭 (자동 컴파일 후 `http://127.0.0.1:8765` 실행)
- **콘솔:** `run.bat` 더블클릭
- **자동 테스트 (104건):**
  ```bat
  javac --release 21 -encoding UTF-8 -d bin src\module-info.java src\qa\*.java
  java --module-path bin -m QAProject/qa.SimilarityTest
  ```

## (선택) 내장 로컬 AI 모델 배치
GitHub 100MB 용량 제한 때문에 `llm/` 모델 파일은 제외되어 있습니다.  
로컬 AI 초안 기능을 쓰려면 `llm/` 폴더를 만들고 `llama-server.exe`(필수 DLL 포함)와 `*.gguf` 모델(예: `qwen2.5-1.5b-instruct-q4_k_m.gguf`)을 넣어두면 자동 인식됩니다.
