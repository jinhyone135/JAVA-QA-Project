package qa;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/**
 * 지시서 5~8장 검증 + review.md 전 항목 회귀 검증 테스트.
 * 모든 테스트는 임시 폴더에서 격리 실행되므로 실제 knowledge.txt 내용에 영향을 받지 않는다.
 */
public class SimilarityTest {
    private static int passed = 0;
    private static int failed = 0;

    private static final String SEED_TXT =
            "\uFEFF# 테스트용 UTF-8(BOM 포함) 시드\n"
            + "형식이 틀린 줄입니다\n\n"
            + "직렬화가 뭔가요@@@객체를 바이트열로 바꿔 파일이나 네트워크로 옮길 수 있게 하는 것.@@@직렬화 뭐야|직렬화 원리|serialize\n"
            + "transient는 뭐야@@@직렬화에서 제외되는 필드.@@@transient 뭐임|트랜지언트\n"
            + "Iterator 왜 쓰나요@@@반복 중 삭제는 Iterator.remove()를 사용해야 한다.@@@Iterator 왜 써야 하나요|이터레이터 왜 쓰지\n";

    public static void main(String[] args) throws IOException {
        System.out.println("══════════════════════════════════════════════════");
        System.out.println("  오프라인 개념 Q&A 콘솔 — 자동 검증 (SimilarityTest)");
        System.out.println("══════════════════════════════════════════════════");

        Path tempRoot = Files.createTempDirectory("qa_isolated_test_");
        try {
            testBasicAlgorithmAndSpec6(tempRoot.resolve("basic"));
            testSameTermHardNegatives(tempRoot.resolve("hardneg"));
            testSsotEditDeleteAndLearnedTxt(tempRoot.resolve("ssot"));
            testSessionBackupAndCorruptDat(tempRoot.resolve("backup"));
            testDuplicateAliasBlocking(tempRoot.resolve("dup"));
            testTop5AndUnknownReport(tempRoot.resolve("stats"));
            testLocalLlmDrafterAndUnknownCleanup(tempRoot.resolve("llm_test"));
            testWebServerApi(tempRoot.resolve("web_test"));
            testSweep22Pairs(tempRoot.resolve("sweep"));
        } finally {
            deleteQuietly(tempRoot);
        }

        System.out.println("\n══════════════════════════════════════════════════");
        System.out.printf("  검증 결과: 통과 %d건 / 실패 %d건%n", passed, failed);
        System.out.println("══════════════════════════════════════════════════");
        if (failed > 0) {
            System.exit(1);
        }
    }

    private static void testBasicAlgorithmAndSpec6(Path dir) throws IOException {
        System.out.println("\n[1] UTF-8(BOM) 로딩 · 정규화 · 2-gram · Dice · 6장 원본 테스트");
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("knowledge.txt"), SEED_TXT, StandardCharsets.UTF_8);

        KnowledgeBase kb = new KnowledgeBase(dir);
        int added = kb.load();
        assertEquals("UTF-8(BOM) 정상 3건 로드 (형식 오류 줄 무시)", 3, added);
        assertEquals("기본 임계값 PASS = 0.65", 0.65, kb.getPassThreshold(), 1e-9);
        assertEquals("기본 임계값 CAND = 0.30", 0.30, kb.getCandThreshold(), 1e-9);

        // 정규화 + 2-gram + 괄호 잡음 제거 (#13)
        String norm = kb.normalize("직렬화가 뭔가요?");
        Set<String> g = kb.grams(norm);
        assertEquals("정규화 결과 일치", "직렬화가뭔가요", norm);
        assertEquals("2-gram 6개", 6, g.size());
        assertEquals("괄호·따옴표 잡음 제거", "nextint뒤에nextline", kb.normalize("nextInt() 뒤에 nextLine()"));
        assertEquals("== 연산자는 보존", "equals와==의차이", kb.normalize("equals 와 == 의 차이"));
        assertEquals("역슬래시 보존", "c:\\temp\\a", kb.normalize("C:\\temp\\a"));

        // 4단계 기대 점수 0.40
        assertEquals("직렬화가 뭔가요 vs 직렬화 뭔데 = 0.40",
                0.40, kb.scoreOfPair("직렬화가 뭔가요", "직렬화 뭔데"), 1e-9);

        // 6장 정상 (대문자·소문자·혼합 대소문자 완전 일치 확인)
        SearchResult normal = kb.search("Transient는  뭐야?");
        assertEquals("정상 입력 1.00", 1.00, normal.score, 1e-9);
        assertTrue("정상 입력 PASS 통과", normal.score >= kb.getPassThreshold()
                && normal.best != null && normal.best.question.equals("transient는 뭐야"));
        assertEquals("전체 대문자 TRANSIENT는 뭐야 1.00", 1.00, kb.search("TRANSIENT는 뭐야").score, 1e-9);
        assertEquals("혼합 대소문자 iTeRaToR 왜 쓰나요 1.00", 1.00, kb.search("iTeRaToR 왜 쓰나요").score, 1e-9);
        assertEquals("영문 별칭 대문자 SERIALIZE 1.00", 1.00, kb.search("SERIALIZE").score, 1e-9);

        // 6장 원본 경계 사례("직렬화 뭔데" -> 후보 구간 -> 별칭 학습 -> 재질문 1.00) (#7)
        // 대표 질문("직렬화가 뭔가요")과는 0.40, 시드 별칭("직렬화 뭐야")과는 0.50 -> 최고 0.50으로 후보 구간 [0.30, 0.65)
        SearchResult boundary = kb.search("직렬화 뭔데");
        assertEquals("6장 경계 점수 0.50 (별칭 포함 최고값)", 0.50, boundary.score, 1e-9);
        assertTrue("후보 구간(0.30 <= s < 0.65) 진입",
                boundary.score >= kb.getCandThreshold() && boundary.score < kb.getPassThreshold());
        assertTrue("후보 목록에 직렬화가 뭔가요 포함",
                !boundary.candidates.isEmpty() && boundary.candidates.get(0).question.equals("직렬화가 뭔가요"));
        assertTrue("별칭 학습 성공", kb.addAlias(boundary.candidates.get(0), "직렬화 뭔데"));
        assertEquals("학습 후 재질문 1.00", 1.00, kb.search("직렬화 뭔데").score, 1e-9);

        // 별칭 없는 순수 대표 질문만으로 검색 시 정확히 0.40으로 후보 구간 진입 확인
        KnowledgeBase noAliasKb = new KnowledgeBase(dir.resolve("noalias"));
        noAliasKb.add("직렬화가 뭔가요", "테스트 답변");
        SearchResult exact040 = noAliasKb.search("직렬화 뭔데");
        assertEquals("별칭 없는 대표 질문 검색 시 정확히 0.40", 0.40, exact040.score, 1e-9);
        assertTrue("0.40도 후보 구간(0.30 <= s < 0.65) 진입",
                exact040.score >= noAliasKb.getCandThreshold() && exact040.score < noAliasKb.getPassThreshold());

        // 6장 비정상 + 추가 비정상 입력 전체 + scoreOf 일관성 (#10)
        for (String bad : new String[]{"오늘 점심 뭐 먹지", "", "   ", "ㅇ", "뭐야", "???", "C:\\temp\\a"}) {
            SearchResult r = kb.search(bad);
            assertEquals("비정상 입력 \"" + bad + "\" 점수 0.00", 0.00, r.score, 1e-9);
            assertTrue("비정상 입력 \"" + bad + "\" 오답 없음", r.best == null);
        }
        assertEquals("scoreOf 직접 호출도 짧은 입력 \"뭐야\" 차단",
                0.00, kb.scoreOf(kb.getList().get(0), kb.grams(kb.normalize("뭐야"))), 1e-9);

        // knowledge.txt 없음 / 지식 0개
        KnowledgeBase emptyKb = new KnowledgeBase(dir.resolve("nonexistent"));
        assertEquals("knowledge.txt 없을 때 0건 로드", 0, emptyKb.load());
        assertTrue("지식 0개 검색 NPE 없음", emptyKb.search("직렬화가 뭔가요").best == null);
    }

    private static void testSameTermHardNegatives(Path dir) throws IOException {
        System.out.println("\n[2] #1 회귀 검증: 30개 지식 + 같은 용어 다른 질문 6종 오답 차단");
        Files.createDirectories(dir);
        String[] topics = {
            "배열과 ArrayList 차이", "students[0] 이 왜 안 되지", "HashSet 에는 왜 get() 이 없지",
            "HashMap 에서 값 꺼내는 법", "PriorityQueue 기본이 왜 작은 수부터 나오지",
            "Comparator.reverseOrder() 는 뭘 뒤집나", "Collections.sort 와 PriorityQueue 의 차이",
            "Iterator 를 굳이 왜 쓰지", "Iterator.remove() 는 왜 인자가 없지",
            "nextInt() 뒤에 nextLine() 을 왜 또 하지", "readLine() 은 뭘 반환하고 언제 끝나나",
            "new FileWriter(f, true) 의 true 는 뭐지", "String.replace 한 건데 왜 안 바뀌지",
            "contains 로 부분 문자열도 잡히나", "found 가 false 면 파일을 왜 안 고치지",
            "Serializable 을 왜 구현하지", "serialVersionUID 는 뭐에 쓰는 건가", "transient 는 언제 쓰나",
            "try-with-resources 가 뭐를 대신 해주나", "read(buffer) 반환값을 write 에 왜 다시 넘기나",
            "바이트 스트림과 문자 스트림 차이", "한글 한 글자가 왜 4바이트 / char 2개인가",
            "NoSuchMethodError 는 왜 나지", "Duplicate local variable 오류", "IndexOutOfBoundsException",
            "equals 와 == 의 차이", "StringBuilder 를 파일에 쓸 때 주의점", "상대 경로는 어디를 기준으로 하나",
            "빈 .dat 파일이 생기면 무슨 일이 나나", "unchecked cast 경고는 지워도 되나"
        };
        StringBuilder sb = new StringBuilder();
        for (String t : topics) sb.append(t).append("@@@테스트 답변\n");
        Files.writeString(dir.resolve("knowledge.txt"), sb.toString(), StandardCharsets.UTF_8);

        KnowledgeBase kb = new KnowledgeBase(dir);
        kb.load();

        String[] hardNegatives = {
            "HashMap 순회하는 법",
            "ArrayList 정렬하는 법",
            "arraylist 쓰는법",
            "Iterator 직접 구현하는 법",
            "PriorityQueue 큰 수부터 꺼내는 법",
            "FileWriter 인코딩 지정",
            "HashSet 정렬 되나",
            "NullPointerException 해결법"
        };
        int wrongDirectAnswers = 0;
        for (String q : hardNegatives) {
            SearchResult r = kb.search(q);
            boolean directPass = (r.best != null && r.score >= kb.getPassThreshold());
            if (directPass) wrongDirectAnswers++;
            System.out.printf("  [다른 뜻] %-26s -> %.2f (%s)%n",
                    q, r.score, directPass ? "오답 통과!" : "직접 답변 차단");
        }
        assertEquals("같은 용어 다른 질문 8종 직접 오답 0건", 0, wrongDirectAnswers);
        // 한글 의도 가드 단독 검증 (순수 영문 별칭/긴 영문명에도 오답 차단)
        assertTrue("arraylist 쓰는법 vs arraylist랑 배열 <= 0.55",
                kb.scoreOfPair("arraylist랑 배열", "arraylist 쓰는법") <= 0.55);
        assertTrue("NullPointerException 해결법 vs NullPointerException 은 뭐야 <= 0.55",
                kb.scoreOfPair("NullPointerException 은 뭐야", "NullPointerException 해결법") <= 0.55);
        assertTrue("FileWriter 인코딩 지정 vs filewriter true <= 0.55",
                kb.scoreOfPair("filewriter true", "FileWriter 인코딩 지정") <= 0.55);
    }

    private static void testSsotEditDeleteAndLearnedTxt(Path dir) throws IOException {
        System.out.println("\n[3] #2·#3·#5·#16 회귀 검증: 삭제 비부활 · txt 답변 수정 반영 · learned.txt · 별칭 삭제");
        Files.createDirectories(dir);
        Path txt = dir.resolve("knowledge.txt");
        Files.writeString(txt,
                "# 주석 유지 확인\n"
                + "직렬화가 뭔가요@@@원래 답변@@@직렬화 뭐야\n"
                + "transient는 뭐야@@@트랜지언트 답변@@@트랜지언트\n",
                StandardCharsets.UTF_8);

        KnowledgeBase kb = new KnowledgeBase(dir);
        kb.load();
        kb.recordHit(kb.getList().get(0));
        kb.addAlias(kb.getList().get(0), "직렬화 개념 설명");
        kb.save();

        // #2 + #16: 별칭으로 remove() 호출 -> txt 에서도 삭제 -> 재실행해도 부활 안 함
        assertTrue("별칭으로 remove() 삭제 성공", kb.remove("트랜지언트"));
        kb.save();
        KnowledgeBase afterDelete = new KnowledgeBase(dir);
        afterDelete.load();
        assertEquals("삭제 후 재실행해도 부활 없음 (1건 유지)", 1, afterDelete.size());
        assertTrue("knowledge.txt 주석 보존됨",
                Files.readString(txt, StandardCharsets.UTF_8).contains("# 주석 유지 확인"));

        // #3: knowledge.txt 에서 답변 수정 -> 재실행 즉시 반영 + hitCount / learned.txt 유지
        Files.writeString(txt,
                "# 주석 유지 확인\n"
                + "직렬화가 뭔가요@@@수정한 새 답변@@@직렬화 뭐야\n",
                StandardCharsets.UTF_8);
        KnowledgeBase afterEdit = new KnowledgeBase(dir);
        afterEdit.load();
        assertEquals("txt 답변 수정 즉시 반영", "수정한 새 답변", afterEdit.getList().get(0).answer);
        assertEquals("답변 수정 후에도 hitCount 유지", 1, afterEdit.getList().get(0).hitCount);
        assertEquals("답변 수정 후에도 learned.txt 별칭 유지", 1.00, afterEdit.search("직렬화 개념 설명").score, 1e-9);

        // #5: .dat 삭제 후에도 learned.txt 에서 별칭 복원 + learned.txt 에서 줄 삭제 시 오학습 제거
        Files.deleteIfExists(afterEdit.getDatPath());
        Files.deleteIfExists(afterEdit.getBackupPath());
        KnowledgeBase withoutDat = new KnowledgeBase(dir);
        withoutDat.load();
        assertEquals(".dat 삭제해도 learned.txt 별칭 유지", 1.00, withoutDat.search("직렬화 개념 설명").score, 1e-9);

        Files.writeString(withoutDat.getLearnedPath(), "# 비움\n", StandardCharsets.UTF_8);
        withoutDat.reloadTxt();
        assertTrue("learned.txt 에서 잘못 학습된 별칭 줄 삭제 시 즉시 해제",
                withoutDat.search("직렬화 개념 설명").score < 1.00);
    }

    private static void testSessionBackupAndCorruptDat(Path dir) throws IOException {
        System.out.println("\n[4] #4·7단계 회귀 검증: 세션 시작 백업(실수 복구) · transient · 0바이트 .dat 복구");
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("knowledge.txt"),
                "질문A@@@답변A\n질문B@@@답변B\n", StandardCharsets.UTF_8);

        // 세션 1: 2건 로드 & hitCount 기록 후 종료
        KnowledgeBase s1 = new KnowledgeBase(dir);
        s1.load();
        s1.recordHit(s1.getList().get(0));
        s1.recordHit(s1.getList().get(0));
        s1.save();

        // 세션 2: 시작 시 직전 유효 .dat(2건, hitCount=2)를 backup 으로 보존 -> 실수로 1건 삭제 후 저장
        KnowledgeBase s2 = new KnowledgeBase(dir);
        s2.load();
        s2.remove("질문B");
        s2.save();
        assertEquals("세션 2 현재 목록 1건", 1, s2.size());

        // backup 에서 직접 복원하면 삭제 전 상태(2건, hitCount=2)가 살아있어야 함 (#4)
        Files.delete(s2.getDatPath());
        KnowledgeBase undo = new KnowledgeBase(dir);
        undo.loadDat();
        assertEquals("세션 시작 백업에 삭제 전 2건 보존됨", 2, undo.size());
        assertEquals("백업 내 hitCount 2 보존됨", 2, undo.getList().get(0).hitCount);
        assertTrue("transient gramCache 는 역직렬화 직후 null", undo.getList().get(0).gramCache == null);
        undo.search("질문A");
        assertTrue("검색 후 gramCache 자동 재계산", undo.getList().get(0).gramCache != null);

        // 0바이트 깨진 .dat 발생 시 백업에서 자동 복구 + 경고 메시지 기록
        Files.write(s2.getDatPath(), new byte[0]);
        KnowledgeBase recovered = new KnowledgeBase(dir);
        recovered.load();
        assertTrue("0바이트 .dat 경고 기록됨", !recovered.getLastWarnings().isEmpty());
        assertEquals("0바이트 .dat 여도 백업으로 hitCount=2 복구", 2, recovered.getList().get(0).hitCount);
    }

    private static void testDuplicateAliasBlocking(Path dir) throws IOException {
        System.out.println("\n[5] #8 회귀 검증: 지식 간 중복 별칭 차단/경고");
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("knowledge.txt"),
                "Iterator 왜 쓰나요@@@A답변@@@공통별칭\n"
                + "Iterator.remove() 인자가 없는 이유@@@B답변@@@공통별칭\n",
                StandardCharsets.UTF_8);

        KnowledgeBase kb = new KnowledgeBase(dir);
        kb.load();
        assertTrue("txt 로딩 시 중복 별칭 경고 기록됨", !kb.getLastWarnings().isEmpty());
        assertEquals("두 번째 지식에는 중복 별칭 미등록", 0, kb.getList().get(1).aliases.size());

        boolean dupAdd = kb.addAlias(kb.getList().get(1), "공통별칭");
        assertTrue("addAlias 에서도 다른 지식 소유 별칭 차단", !dupAdd);
        assertTrue("addAlias 중복 경고 기록됨", !kb.getLastWarnings().isEmpty());
    }

    private static void testTop5AndUnknownReport(Path dir) throws IOException {
        System.out.println("\n[6] 8단계 회귀 검증: TOP 5 PriorityQueue · unknown.txt HashMap 빈도 집계");
        Files.createDirectories(dir);
        KnowledgeBase kb = new KnowledgeBase(dir);
        kb.add("질문1", "답변1");
        kb.add("질문2", "답변2");
        kb.add("질문3", "답변3");
        kb.recordHit(kb.getList().get(0)); // 1
        for (int i = 0; i < 4; i++) kb.recordHit(kb.getList().get(2)); // 4
        for (int i = 0; i < 2; i++) kb.recordHit(kb.getList().get(1)); // 2

        List<Knowledge> top = kb.getTopFrequent(5);
        assertEquals("TOP 1 = 질문3 (4회)", "질문3", top.get(0).question);
        assertEquals("TOP 2 = 질문2 (2회)", "질문2", top.get(1).question);
        assertEquals("TOP 3 = 질문1 (1회)", "질문1", top.get(2).question);

        kb.logUnknown("오늘 점심 뭐 먹지");
        kb.logUnknown("자바 버전 확인법");
        kb.logUnknown("오늘 점심 뭐 먹지");
        kb.logUnknown("ArrayList 쓰는법");
        kb.logUnknown("arraylist 쓰는법");
        Map<String, Integer> counts = kb.getUnknownCounts();
        assertEquals("unknown.txt 중복 집계 2회", 2, counts.get("오늘 점심 뭐 먹지"));
        assertEquals("unknown.txt 단건 집계 1회", 1, counts.get("자바 버전 확인법"));
        assertEquals("unknown.txt 대소문자 무시 묶음 집계 2회", 2, counts.get("ArrayList 쓰는법"));
    }

    private static void testLocalLlmDrafterAndUnknownCleanup(Path dir) throws IOException {
        System.out.println("\n[7] 로컬 AI 초안 파서 · 신뢰도 상한 · 오프라인 fallback · unknown.txt 정리 검증");
        Files.createDirectories(dir);

        // Strata / OpenAI 호환 JSON 파싱 (reasoning_content 건너뛰고 content 만 정확히 추출)
        String sampleOpenAiModels = "{\"object\":\"list\",\"data\":[{\"id\":\"Qwen3.8-Flash-Next\",\"object\":\"model\"}]}";
        List<String> openAiModels = LocalLlmDrafter.extractJsonStringFields(sampleOpenAiModels, "id");
        assertEquals("OpenAI /v1/models 에서 모델 추출", 1, openAiModels.size());
        assertEquals("Strata 모델명 일치", "Qwen3.8-Flash-Next", openAiModels.get(0));

        String sampleOpenAiChat = "{\"choices\":[{\"message\":{\"role\":\"assistant\","
                + "\"reasoning_content\":\"내부 추론 과정\","
                + "\"content\":\"<think>생각 중...</think>\\n**답변:** entrySet()으로 키와 값을 함께 순회한다.@@@|금지\\n별칭: 해시맵 순회 | hashmap 반복 | 맵 for문\\n신뢰도: 92%\"}}]}";
        String extracted = LocalLlmDrafter.extractJsonStringField(sampleOpenAiChat, "content");
        assertTrue("reasoning_content 무시하고 content 만 추출",
                extracted != null && extracted.contains("entrySet()") && !extracted.contains("내부 추론 과정"));

        // Ollama /api/tags 호환 파싱도 함께 검증
        String sampleTags = "{\"models\":[{\"name\":\"nomic-embed-text:latest\"},{\"name\":\"qwen2.5:7b\"}]}";
        List<String> ollamaModels = LocalLlmDrafter.extractJsonStringFields(sampleTags, "name");
        assertEquals("Ollama tags JSON 에서 모델 2개 추출", 2, ollamaModels.size());
        assertEquals("두 번째 모델명 일치", "qwen2.5:7b", ollamaModels.get(1));

        LocalLlmDrafter.DraftResult draft = LocalLlmDrafter.parseDraftResponse(extracted, "Qwen3.8-Flash-Next", "Strata");
        assertEquals("외부 AI 초안 신뢰도 상한 75% 적용", 75, draft.confidence);
        assertEquals("신뢰도 등급 보통", "보통", draft.confidenceLabel());

        LocalLlmDrafter.DraftResult uncertain = LocalLlmDrafter.parseDraftResponse(
                "답변: 확실하지 않아 직접 확인이 필요합니다.\n신뢰도: 90%", "Qwen3.8-Flash-Next", "Strata");
        assertTrue("불확실 답변은 신뢰도 35% 이하로 하향 보정", uncertain.confidence <= 35);

        LocalLlmDrafter.DraftResult bundled = LocalLlmDrafter.parseDraftResponse(
                "답변: 임의의 초안입니다.\n신뢰도: 100%", "qwen2.5-1.5b-instruct-q4_k_m (내장 · CPU)", "내장 AI");
        assertEquals("내장 소형 AI는 신뢰도 상한 45%", 45, bundled.confidence);
        assertEquals("내장 소형 AI 등급은 낮음", "낮음 — 직접 확인 권장", bundled.confidenceLabel());

        assertTrue("<think> 블록 제거됨", !draft.answer.contains("생각 중"));
        assertTrue("답변에서 @@@ 제거됨", !draft.answer.contains("@@@"));
        assertTrue("답변에서 | 제거됨", !draft.answer.contains("|"));
        assertTrue("답변 본문 추출", draft.answer.contains("entrySet()"));
        assertEquals("추천 별칭 3개 파싱", 3, draft.aliases.size());
        assertEquals("첫 번째 별칭 일치", "해시맵 순회", draft.aliases.get(0));

        String prompt = LocalLlmDrafter.buildPrompt("HashMap 순회법");
        assertTrue("프롬프트에 질문 포함", prompt.contains("HashMap 순회법"));

        // 꺼져 있는 포트 접속 시 예외 없이 null 반환 (오프라인 fallback)
        LocalLlmDrafter offline = new LocalLlmDrafter("http://127.0.0.1:19999", "qwen2.5:7b");
        assertTrue("Ollama 미실행 시 detectModel() == null", offline.detectModel() == null);

        // BundledLlmManager 설치 감지 단위 검증
        Path emptyBundleDir = dir.resolve("no_bundle");
        Files.createDirectories(emptyBundleDir);
        BundledLlmManager emptyMgr = new BundledLlmManager(emptyBundleDir);
        assertTrue("llm 폴더 없으면 isInstalled() == false", !emptyMgr.isInstalled());

        Path fakeBundleDir = dir.resolve("has_bundle");
        Files.createDirectories(fakeBundleDir.resolve("llm"));
        Files.writeString(fakeBundleDir.resolve("llm").resolve("llama-server.exe"), "stub", StandardCharsets.UTF_8);
        Files.writeString(fakeBundleDir.resolve("llm").resolve("qwen2.5-1.5b-instruct-q4_k_m.gguf"), "stub", StandardCharsets.UTF_8);
        BundledLlmManager fakeMgr = new BundledLlmManager(fakeBundleDir);
        assertTrue("llama-server.exe + gguf 존재 시 isInstalled() == true", fakeMgr.isInstalled());
        assertEquals("내장 모델명 라벨 추출", "qwen2.5-1.5b-instruct-q4_k_m", fakeMgr.getInstalledModelLabel());

        // unknown.txt 단건 삭제 + 이미 등록된 항목 일괄 정리 검증
        KnowledgeBase kb = new KnowledgeBase(dir);
        kb.logUnknown("HashMap 순회하는 법");
        kb.logUnknown("HashMap 순회하는 법");
        kb.logUnknown("오늘 점심 뭐 먹지");
        kb.logUnknown("ArrayList 정렬하는 법");

        assertTrue("unknown.txt 에서 버린 질문 삭제 성공", kb.removeUnknown("오늘 점심 뭐 먹지"));
        assertEquals("삭제 후 unknown 고유 질문 2개", 2, kb.getUnknownCounts().size());

        kb.add("HashMap 순회하는 법", "entrySet()으로 순회한다.");
        int pruned = kb.pruneRegisteredUnknowns();
        assertEquals("등록 완료된 기록 2줄 정리", 2, pruned);
        assertEquals("미등록 질문 1건만 남음", 1, kb.getUnknownCounts().size());
        assertTrue("남은 질문은 ArrayList 정렬하는 법", kb.getUnknownCounts().containsKey("ArrayList 정렬하는 법"));
    }

    private static void testWebServerApi(Path dir) throws IOException {
        System.out.println("\n[8] WebServer 로컬 HTTP API 통합 검증 (127.0.0.1 임시 포트)");
        Files.createDirectories(dir.resolve("web"));
        Files.writeString(dir.resolve("knowledge.txt"), SEED_TXT, StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("web").resolve("index.html"), "<!doctype html><title>QA</title>", StandardCharsets.UTF_8);

        WebServer ws = new WebServer(dir);
        int port = ws.start(0);
        String base = "http://127.0.0.1:" + port;
        java.net.http.HttpClient client = java.net.http.HttpClient.newHttpClient();
        try {
            var htmlRes = client.send(
                    java.net.http.HttpRequest.newBuilder(java.net.URI.create(base + "/")).GET().build(),
                    java.net.http.HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            assertEquals("GET / -> 200 OK", 200, htmlRes.statusCode());
            assertTrue("GET / HTML 반환", htmlRes.body().contains("<title>QA</title>"));

            var statusRes = client.send(
                    java.net.http.HttpRequest.newBuilder(java.net.URI.create(base + "/api/status")).GET().build(),
                    java.net.http.HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            assertTrue("GET /api/status 지식 3건 반환", statusRes.body().contains("\"kbCount\":3"));

            var passRes = postJson(client, base + "/api/ask", "{\"q\":\"Transient는  뭐야?\"}");
            assertTrue("POST /api/ask 정상 PASS", passRes.contains("\"type\":\"PASS\"") && passRes.contains("\"confidence\":100"));

            var candRes = postJson(client, base + "/api/ask", "{\"q\":\"직렬화 뭔데\"}");
            assertTrue("POST /api/ask 후보 CAND", candRes.contains("\"type\":\"CAND\""));

            var learnRes = postJson(client, base + "/api/learn-alias", "{\"question\":\"직렬화가 뭔가요\",\"alias\":\"직렬화 뭔데\"}");
            assertTrue("POST /api/learn-alias 학습 성공", learnRes.contains("\"learned\":true"));
            var afterLearn = postJson(client, base + "/api/ask", "{\"q\":\"직렬화 뭔데\"}");
            assertTrue("웹 별칭 학습 후 재질문 PASS 100%", afterLearn.contains("\"type\":\"PASS\"") && afterLearn.contains("\"confidence\":100"));

            var missRes = postJson(client, base + "/api/ask", "{\"q\":\"오늘 점심 뭐 먹지\"}");
            assertTrue("POST /api/ask 비정상 MISS", missRes.contains("\"type\":\"MISS\""));

            var addRes = postJson(client, base + "/api/knowledge/add", "{\"q\":\"웹 추가 질문\",\"a\":\"웹 추가 답변\",\"aliases\":\"웹별칭\"}");
            assertTrue("POST /api/knowledge/add 추가 성공", addRes.contains("\"added\":true") && addRes.contains("\"kbCount\":4"));

            var delRes = postJson(client, base + "/api/knowledge/delete", "{\"q\":\"웹별칭\"}");
            assertTrue("POST /api/knowledge/delete 별칭 삭제 성공", delRes.contains("\"removed\":true") && delRes.contains("\"kbCount\":3"));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(e);
        } finally {
            ws.stop();
        }
    }

    private static String postJson(java.net.http.HttpClient client, String url, String json)
            throws IOException, InterruptedException {
        var req = java.net.http.HttpRequest.newBuilder(java.net.URI.create(url))
                .header("Content-Type", "application/json; charset=UTF-8")
                .POST(java.net.http.HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                .build();
        return client.send(req, java.net.http.HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)).body();
    }

    private static void testSweep22Pairs(Path dir) throws IOException {
        System.out.println("\n[9] 8장 임계값 실측 스위프 (기존 16쌍 + 같은 용어 다른 질문 6쌍 = 22쌍)");
        Files.createDirectories(dir);
        KnowledgeBase kb = new KnowledgeBase(dir);

        String[][] pairs = {
            // S: 같은 뜻 (8쌍)
            {"직렬화가 뭔가요",             "직렬화가 뭔가요?",          "S"},
            {"직렬화가 뭔가요",             "직렬화 뭔데",               "S"},
            {"임계값이 뭐야",               "임계값이 무엇인가요",       "S"},
            {"Iterator 왜 쓰나요",          "Iterator 왜 써야 하나요",   "S"},
            {"readLine 종료 조건이 뭔가요", "readLine 언제 끝나나요",    "S"},
            {"transient는 뭐야",            "Transient는 뭐야?",         "S"},
            {"HashMap 값 꺼내는 법",        "HashMap에서 get 어떻게",    "S"},
            {"제네릭이 뭔가요",             "제네릭 왜 쓰지",            "S"},

            // D: 무관한 다른 뜻 (8쌍)
            {"직렬화가 뭔가요",             "Iterator 왜 쓰나요",        "D"},
            {"임계값이 뭐야",               "오늘 점심 뭐 먹지",         "D"},
            {"transient는 뭐야",            "직렬화가 뭔가요",           "D"},
            {"readLine 종료 조건",          "write 버퍼 크기",           "D"},
            {"HashMap 값 꺼내는 법",        "ArrayList 와 배열 차이",    "D"},
            {"제네릭이 뭔가요",             "try-with-resources 란",     "D"},
            {"Iterator 왜 쓰나요",          "serialVersionUID 는 뭐야",  "D"},
            {"임계값이 뭐야",               "run.bat 만드는 법",         "D"},

            // H: 같은 용어, 다른 뜻 (6쌍 — 영문 용어 오답 방지용 핵심 경계)
            {"HashMap 에서 값 꺼내는 법",               "HashMap 순회하는 법",               "H"},
            {"배열과 ArrayList 차이",                   "ArrayList 정렬하는 법",             "H"},
            {"Iterator 를 굳이 왜 쓰지",                "Iterator 직접 구현하는 법",         "H"},
            {"PriorityQueue 기본이 왜 작은 수부터 나오지", "PriorityQueue 큰 수부터 꺼내는 법", "H"},
            {"new FileWriter(f, true) 의 true 는 뭐지", "FileWriter 인코딩 지정",            "H"},
            {"HashSet 에는 왜 get() 이 없지",           "HashSet 정렬 되나",                 "H"},
        };

        sweep(kb, pairs);
    }

    static void sweep(KnowledgeBase kb, String[][] pairs) {
        List<Double> same = new ArrayList<>();
        List<Double> diff = new ArrayList<>();
        List<Double> hardDiff = new ArrayList<>();

        for (String[] p : pairs) {
            double s = kb.scoreOfPair(p[0], p[1]);
            System.out.printf("  [%s] %.2f  \"%s\"  <->  \"%s\"%n", p[2], s, p[0], p[1]);
            if (p[2].equals("S")) same.add(s);
            else if (p[2].equals("D")) diff.add(s);
            else hardDiff.add(s);
        }
        Collections.sort(same);
        Collections.sort(diff);
        Collections.sort(hardDiff);

        double sameMin = Collections.min(same), sameMax = Collections.max(same);
        double diffMax = Collections.max(diff);
        double hardMax = Collections.max(hardDiff);

        System.out.printf("  [S] 같은 뜻:          최소 %.2f / 최대 %.2f%n", sameMin, sameMax);
        System.out.printf("  [D] 무관한 다른 뜻:   최대 %.2f%n", diffMax);
        System.out.printf("  [H] 같은 용어 다른 뜻: 최대 %.2f (오답 상한)%n", hardMax);
        System.out.printf("  -> 기본 PASS %.2f 는 같은 용어 오답 상한(%.2f)보다 안전하게 높음%n",
                kb.getPassThreshold(), hardMax);

        assertTrue("기본 PASS(0.65)가 같은 용어 다른 질문 최고 점수보다 높음",
                kb.getPassThreshold() > hardMax);
    }

    private static void assertTrue(String label, boolean cond) {
        if (cond) {
            passed++;
            System.out.println("  [PASS] " + label);
        } else {
            failed++;
            System.out.println("  [FAIL] " + label);
        }
    }

    private static void assertEquals(String label, Object expected, Object actual) {
        if (Objects.equals(expected, actual)) {
            passed++;
            System.out.println("  [PASS] " + label);
        } else {
            failed++;
            System.out.println("  [FAIL] " + label + " (기대: " + expected + ", 실제: " + actual + ")");
        }
    }

    private static void assertEquals(String label, double expected, double actual, double eps) {
        if (Math.abs(expected - actual) <= eps) {
            passed++;
            System.out.println("  [PASS] " + label);
        } else {
            failed++;
            System.out.printf("  [FAIL] %s (기대: %.4f, 실제: %.4f)%n", label, expected, actual);
        }
    }

    private static void deleteQuietly(Path dir) {
        try (var stream = Files.walk(dir)) {
            stream.sorted(Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (IOException ignored) {}
            });
        } catch (IOException ignored) {
        }
    }
}
