# Personal Q&A — 오프라인 개인 검증 지식 Q&A

사람이 직접 검증해 등록한 지식(`knowledge.txt`)만 **2-gram + Dice 유사도**로 검색해 응답하고, 확신이 부족하면 후보를 제시하거나 솔직하게 **"모른다"**고 답해 할루시네이션을 차단하는 Java 21 오프라인 Q&A 프로그램입니다. (외부 라이브러리 0개)

---

## 폴더 구성

- [`v1/`](./v1) — **초기 프로토타입 (Before)**  
  콘솔 메뉴(`0~9`), 낮은 초기 임계값(`PASS 0.35 / CAND 0.20`), 순수 2-gram Dice 검색
- [`v2/`](./v2) — **최종 개선판 (After)**  
  임계값 상향(`PASS 0.65 / CAND 0.30`) + **한글 의도 가드** 오답 차단, `knowledge.txt` 단일 원본(SSOT) + `learned.txt` 별칭 분리, JDK 내장 `HttpServer` 오프라인 웹 UI, 미답변 AI 초안 검수(신뢰도 상한 보정), Windows `.exe` 패키징(`build_exe.bat`), 자동 검증 테스트(`SimilarityTest` 104건)

---

## v1 vs v2 주요 개선 비교

| 항목 | v1 (초기 프로토타입) | v2 (최종 개선판) |
|---|---|---|
| **UI / 실행** | 검은 CMD 콘솔 (`v1/run.bat`) | 오프라인 웹 UI (`v2/run_web.bat`), 독립 `.exe` 빌드(`v2/build_exe.bat`) + 콘솔(`v2/run.bat`) |
| **오답 차단** | `PASS 0.35 / CAND 0.20` (같은 용어 다른 질문에 오답 출력) | `PASS 0.65 / CAND 0.30` + **한글 의도 가드** (최대 `0.55`로 낮춰 후보 구간으로 차단) |
| **예시: `HashMap 순회하는 법`** | `HashMap 에서 값 꺼내는 법` (60% 오답 바로 출력) | 후보 2개(`58%`, `32%`) 제시 → 선택(별칭 학습) 또는 `해당 없음`으로 차단 |
| **예시: `arraylist 쓰는법`** | `배열과 ArrayList 차이` (73% 오답 바로 출력) | 의도 가드로 `55%` 하향 → 후보 구간으로 차단 |
| **모르는 질문 처리** | `unknown.txt` 단순 기록만 가능 | `미답변 · AI 검수` 화면에서 로컬/내장 AI 초안 검수 또는 직접 입력 후 원클릭 저장 |
| **데이터 관리** | `.dat` + `.txt` 단순 병합 | `knowledge.txt` 단일 원본(수정·삭제 즉시 반영) + `learned.txt` 별칭 분리 |

---

## 빠른 실행 방법 (JDK 21 이상)

### 1. v1 실행 (콘솔)
```bat
cd v1
run.bat
```
*(또는 수동 컴파일: `javac --release 21 -encoding UTF-8 -d bin src\prototype\*.java` 후 `java -cp bin prototype.PersonalQA`)*

### 2. v2 실행 (웹 UI / 콘솔 / 테스트)
```bat
cd v2
run_web.bat     :: 오프라인 웹 UI 실행 (127.0.0.1:8765)
run.bat         :: 콘솔 버전 실행
```

자동 테스트 실행 (`v2/` 폴더 기준):
```bat
javac --release 21 -encoding UTF-8 -d bin src\module-info.java src\qa\*.java
java --module-path bin -m QAProject/qa.SimilarityTest
```

### 3. (선택) v2 내장 로컬 AI 모델 설정
GitHub 파일 크기 제한(100MB)으로 대용량 GGUF 모델과 추론 바이너리는 저장소에 포함하지 않았습니다.  
내장 AI 초안 기능을 쓰려면 `v2/llm/` 폴더에 아래 파일을 넣어두면 자동으로 감지해 동작합니다. (없어도 오프라인 수동 입력 모드로 정상 동작합니다.)
- `llama.cpp` Windows 바이너리 (`llama-server.exe` 및 필수 DLL)
- GGUF 모델 파일 (예: `qwen2.5-1.5b-instruct-q4_k_m.gguf`)
