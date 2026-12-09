# Personal Q&A — v1 (초기 프로토타입)

2-gram + Dice 유사도 기반 오프라인 개념 Q&A 콘솔의 **초기 프로토타입(v1)**입니다.  
v2 개선판과의 Before / After 비교 기준선으로 사용할 수 있습니다.

## 특징
- Java 21 표준 라이브러리만 사용 (외부 JAR 0개)
- 초기 임계값 `PASS = 0.35`, `CAND = 0.20` (순수 2-gram Dice)
- 콘솔 메뉴 `0~9` (질문하기, 목록, 추가, 삭제, TOP 5, 모르는 질문 리포트, 다시 불러오기, 디버그 점수표, 임계값 조정)

## 실행 방법 (JDK 21 이상)
`run.bat`을 더블클릭하면 자동으로 컴파일 후 콘솔이 실행됩니다.

```bat
javac --release 21 -encoding UTF-8 -d bin src\prototype\*.java
java -cp bin prototype.PersonalQA
```

## 테스트 예시 입력
- 정상: `Transient는  뭐야?` → `[신뢰도 100%]`
- 미등록(v1 한계 확인): `HashMap 순회하는 법` → `HashMap 에서 값 꺼내는 법` (60% 오답 출력)
- 무관: `오늘 점심 뭐 먹지` → `모르는 질문입니다. (unknown.txt 에 기록했습니다)`
