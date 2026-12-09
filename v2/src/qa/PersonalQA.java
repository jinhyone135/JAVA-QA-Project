package qa;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * 오프라인 개념 Q&A 콘솔 메인 진입점.
 * 메뉴 루프, Scanner 입력, 출력 및 파일 예외 안내만 담당한다.
 */
public class PersonalQA {
    public static void main(String[] args) {
        KnowledgeBase kb = new KnowledgeBase();
        LocalLlmDrafter drafter = new LocalLlmDrafter();
        int added = 0;
        try {
            added = kb.load();
        } catch (UncheckedIOException e) {
            System.out.println("[경고] 초기 로딩 중 파일 오류: " + e.getMessage());
        }

        System.out.println("==========================================");
        System.out.println("  오프라인 개념 Q&A 콘솔");
        System.out.println("==========================================");
        if (added > 0) {
            System.out.println("[안내] knowledge.txt 에서 " + added + "건을 새로 불러왔습니다.");
        }
        printWarnings(kb);
        System.out.println("[경로] " + kb.getTxtPath().toAbsolutePath().normalize());

        try (Scanner sc = new Scanner(System.in, resolveInputCharset())) {
            boolean running = true;
            while (running) {
                printMenu(kb);
                if (!sc.hasNextLine()) break;

                switch (sc.nextLine().trim()) {
                    case "1": handleAsk(kb, sc); break;
                    case "2": handleList(kb); break;
                    case "3": handleAdd(kb, sc); break;
                    case "4": handleRemove(kb, sc); break;
                    case "5": handleTopFrequent(kb); break;
                    case "6": handleUnknownReport(kb, drafter, sc); break;
                    case "7": handleReloadTxt(kb); break;
                    case "0":
                        drafter.stopBundled();
                        safeSave(kb);
                        System.out.println("지식을 저장했습니다. 프로그램을 종료합니다.");
                        running = false;
                        break;
                    default:
                        System.out.println("메뉴 번호(0~7)를 입력해 주세요.");
                        break;
                }
            }
        }
    }

    private static Charset resolveInputCharset() {
        String stdinEnc = System.getProperty("stdin.encoding");
        if (stdinEnc != null && !stdinEnc.isBlank()) {
            try {
                return Charset.forName(stdinEnc);
            } catch (Exception ignored) {
            }
        }
        return StandardCharsets.UTF_8;
    }

    private static void printWarnings(KnowledgeBase kb) {
        for (String w : kb.getLastWarnings()) {
            System.out.println("[경고] " + w);
        }
    }

    private static void safeSave(KnowledgeBase kb) {
        try {
            kb.save();
        } catch (UncheckedIOException e) {
            System.out.println("[경고] 저장 실패 (파일이 다른 프로그램에서 열려 있는지 확인하세요): " + e.getMessage());
        }
    }

    private static boolean safeLogUnknown(KnowledgeBase kb, String input) {
        try {
            kb.logUnknown(input);
            return true;
        } catch (UncheckedIOException e) {
            System.out.println("[경고] unknown.txt 기록 실패: " + e.getMessage());
            return false;
        }
    }

    private static void printMenu(KnowledgeBase kb) {
        System.out.println();
        System.out.println("──────────────────────────────────────────");
        System.out.printf("  메뉴  (보유 지식: %d건)%n", kb.size());
        System.out.println("──────────────────────────────────────────");
        System.out.println("  1. 질문하기");
        System.out.println("  2. 지식 목록 보기");
        System.out.println("  3. 지식 직접 추가");
        System.out.println("  4. 지식 삭제");
        System.out.println("  5. 자주 묻는 질문 TOP 5");
        System.out.println("  6. 모르는 질문 리포트 / 학습 (AI 초안 검수)");
        System.out.println("  7. knowledge.txt 다시 불러오기 (수정/삭제 반영)");
        System.out.println("  0. 종료 (저장)");
        System.out.println("──────────────────────────────────────────");
        System.out.print("선택> ");
    }

    private static void handleAsk(KnowledgeBase kb, Scanner sc) {
        System.out.print("질문> ");
        if (!sc.hasNextLine()) return;

        String input = sc.nextLine();
        SearchResult result = kb.search(input);

        if (input.isBlank() || kb.normalize(input).isEmpty()) {
            System.out.println("질문 내용을 입력해 주세요.");
            return;
        }

        // 1단계: PASS 이상 -> 바로 답변 + 조회수 증가
        if (result.best != null && result.score > 0.0 && result.score >= kb.getPassThreshold()) {
            System.out.println();
            System.out.println("[Q] " + result.best.question);
            System.out.println();
            System.out.println("[A] " + result.best.answer);
            System.out.println();
            System.out.println("[신뢰도 " + Math.round(result.score * 100) + "%]");
            kb.recordHit(result.best);
            safeSave(kb);
            return;
        }

        // 2단계: 후보 구간(CAND <= score < PASS) -> 상위 3개 제시, 선택 시 별칭 학습
        if (result.score >= kb.getCandThreshold() && !result.candidates.isEmpty()) {
            System.out.println();
            System.out.println("정확히 일치하는 질문은 없지만, 비슷한 후보가 있습니다:");
            for (int i = 0; i < result.candidates.size(); i++) {
                Knowledge c = result.candidates.get(i);
                long pct = Math.round(result.candidateScores.get(i) * 100);
                System.out.printf("  %d. %s (유사도 %d%%)%n", i + 1, c.question, pct);
            }
            System.out.println("  0. 해당하는 질문 없음");
            System.out.print("번호 선택> ");
            if (!sc.hasNextLine()) return;

            int sel = parseIntOrDefault(sc.nextLine().trim(), 0);
            if (sel >= 1 && sel <= result.candidates.size()) {
                Knowledge chosen = result.candidates.get(sel - 1);
                System.out.println();
                System.out.println("[Q] " + chosen.question);
                System.out.println();
                System.out.println("[A] " + chosen.answer);
                System.out.println();
                try {
                    boolean learned = kb.addAlias(chosen, input);
                    printWarnings(kb);
                    if (learned) {
                        System.out.println("[학습 완료] \"" + input.trim() + "\" 표현을 별칭으로 등록했습니다. (learned.txt 저장)");
                    }
                } catch (UncheckedIOException e) {
                    System.out.println("[경고] learned.txt 저장 실패: " + e.getMessage());
                }
                kb.recordHit(chosen);
                safeSave(kb);
            } else {
                handleMiss(kb, input);
            }
            return;
        }

        // 3단계: 임계값 미만 -> 모른다고 응답 + unknown.txt 기록
        handleMiss(kb, input);
    }

    private static void handleMiss(KnowledgeBase kb, String input) {
        boolean logged = safeLogUnknown(kb, input);
        if (logged) {
            System.out.println("모르는 질문입니다. (unknown.txt 에 기록했습니다 — 메뉴 6에서 학습/AI 초안 검수 가능)");
        } else {
            System.out.println("모르는 질문입니다.");
        }
    }

    static String collapse(String s) {
        if (s == null) return "";
        return s.replace("@@@", " ")
                .replace("|", " ")
                .replaceAll("\\s+", " ")
                .trim();
    }

    private static void handleList(KnowledgeBase kb) {
        List<Knowledge> items = kb.getList();
        if (items.isEmpty()) {
            System.out.println("등록된 지식이 없습니다. knowledge.txt 에 추가하거나 메뉴 3을 이용하세요.");
            return;
        }
        System.out.println();
        System.out.println("=== 지식 목록 (" + items.size() + "건) ===");
        for (int i = 0; i < items.size(); i++) {
            Knowledge k = items.get(i);
            System.out.println();
            System.out.printf("  %d. %s  [조회 %d회]%n", i + 1, k.question, k.hitCount);
            System.out.println("     답변: " + k.answer);
            if (k.aliases != null && !k.aliases.isEmpty()) {
                System.out.println("     별칭: " + String.join(" | ", k.aliases));
            }
        }
    }

    private static void handleAdd(KnowledgeBase kb, Scanner sc) {
        System.out.println("(참고: 여러 건은 knowledge.txt 를 메모장으로 편집하는 편이 빠릅니다)");
        System.out.print("대표 질문> ");
        if (!sc.hasNextLine()) return;
        String q = sc.nextLine().trim();
        if (q.isEmpty()) {
            System.out.println("질문이 비어 있어 취소했습니다.");
            return;
        }
        if (kb.exists(kb.normalize(q))) {
            System.out.println("이미 등록된 질문(또는 별칭)입니다.");
            return;
        }

        System.out.print("답변 (2~3문장 권장)> ");
        if (!sc.hasNextLine()) return;
        String a = sc.nextLine().trim();
        if (a.isEmpty()) {
            System.out.println("답변이 비어 있어 취소했습니다.");
            return;
        }

        System.out.print("별칭 (선택, | 로 구분, 없으면 엔터)> ");
        if (!sc.hasNextLine()) return;
        String aliasLine = sc.nextLine().trim();
        List<String> aliases = new ArrayList<>();
        if (!aliasLine.isEmpty()) {
            for (String alias : aliasLine.split("\\|")) {
                if (!alias.isBlank()) aliases.add(alias.trim());
            }
        }

        try {
            if (kb.add(q, a, aliases)) {
                printWarnings(kb);
                safeSave(kb);
                System.out.println("지식을 추가하고 knowledge.txt 와 .dat 에 저장했습니다.");
            } else {
                System.out.println("지식 추가에 실패했습니다.");
            }
        } catch (UncheckedIOException e) {
            System.out.println("[경고] knowledge.txt 기록 실패: " + e.getMessage());
        }
    }

    private static void handleRemove(KnowledgeBase kb, Scanner sc) {
        List<Knowledge> items = kb.getList();
        if (items.isEmpty()) {
            System.out.println("삭제할 지식이 없습니다.");
            return;
        }
        System.out.println("=== 삭제 대상 선택 ===");
        for (int i = 0; i < items.size(); i++) {
            System.out.printf("  %d. %s%n", i + 1, items.get(i).question);
        }
        System.out.print("삭제할 번호, 대표 질문, 또는 별칭 (취소: 엔터)> ");
        if (!sc.hasNextLine()) return;

        String input = sc.nextLine().trim();
        if (input.isEmpty()) {
            System.out.println("삭제를 취소했습니다.");
            return;
        }

        String target = input;
        int idx = parseIntOrDefault(input, -1);
        if (idx >= 1 && idx <= items.size()) {
            target = items.get(idx - 1).question;
        }

        try {
            if (kb.remove(target)) {
                safeSave(kb);
                System.out.println("\"" + target + "\" 지식을 삭제했습니다. (knowledge.txt 반영)");
            } else {
                System.out.println("일치하는 질문이나 별칭을 찾지 못했습니다.");
            }
        } catch (UncheckedIOException e) {
            System.out.println("[경고] knowledge.txt 삭제 반영 실패: " + e.getMessage());
        }
    }

    private static void handleTopFrequent(KnowledgeBase kb) {
        List<Knowledge> top = kb.getTopFrequent(5);
        System.out.println();
        System.out.println("=== 자주 묻는 질문 TOP 5 ===");
        if (top.isEmpty()) {
            System.out.println("아직 조회된 질문이 없습니다.");
            return;
        }
        for (int i = 0; i < top.size(); i++) {
            Knowledge k = top.get(i);
            System.out.printf("  %d위. %s (%d회)%n", i + 1, k.question, k.hitCount);
        }
    }

    private static void handleUnknownReport(KnowledgeBase kb, LocalLlmDrafter drafter, Scanner sc) {
        Map<String, Integer> counts;
        try {
            counts = kb.getUnknownCounts();
        } catch (UncheckedIOException e) {
            System.out.println("[경고] unknown.txt 읽기 실패: " + e.getMessage());
            return;
        }

        System.out.println();
        System.out.println("=== 모르는 질문 리포트 / 학습 (unknown.txt) ===");
        List<Map.Entry<String, Integer>> entries = new ArrayList<>(counts.entrySet());
        entries.sort((e1, e2) -> {
            int cmp = Integer.compare(e2.getValue(), e1.getValue());
            return cmp != 0 ? cmp : e1.getKey().compareTo(e2.getKey());
        });

        List<String> pending = new ArrayList<>();
        int registeredCount = 0;
        for (Map.Entry<String, Integer> entry : entries) {
            boolean registered = kb.exists(kb.normalize(entry.getKey()));
            if (!registered) {
                pending.add(entry.getKey());
                System.out.printf("  %d. %s (%d회)%n", pending.size(), entry.getKey(), entry.getValue());
            } else {
                registeredCount++;
            }
        }
        if (pending.isEmpty()) {
            System.out.println("  (미등록 질문 없음)");
        }
        if (registeredCount > 0) {
            System.out.printf("  ※ 이미 등록된 항목 %d건이 unknown.txt 에 남아 있습니다.%n", registeredCount);
        }

        LocalLlmDrafter.EndpointInfo ep = drafter.detectEndpoint();
        boolean bundledReady = (ep == null && drafter.isBundledAvailable());
        if (ep != null) {
            System.out.println("  [로컬 AI] " + ep.engineName + " 연결됨 (모델: " + ep.displayName + ", 토큰 0원)");
        } else if (bundledReady) {
            System.out.println("  [로컬 AI] 내장 소형 AI 대기 중 (" + drafter.getBundledModelLabel() + " · 초안 생성 시 자동 기동, 토큰 0원)");
        } else {
            System.out.println("  [로컬 AI] 미실행 — 수동 입력 모드로 동작");
        }

        System.out.println();
        System.out.println("  [번호] 해당 질문 학습  |  [A] 미등록 전체 일괄 검수"
                + (registeredCount > 0 ? "  |  [C] 등록 완료 항목 정리" : "")
                + "  |  [엔터] 돌아가기");
        System.out.print("선택> ");
        if (!sc.hasNextLine()) return;
        String action = sc.nextLine().trim();
        if (action.isEmpty()) return;

        if ("C".equalsIgnoreCase(action) && registeredCount > 0) {
            try {
                int pruned = kb.pruneRegisteredUnknowns();
                System.out.println("이미 등록된 기록 " + pruned + "줄을 unknown.txt 에서 정리했습니다.");
            } catch (UncheckedIOException e) {
                System.out.println("[경고] unknown.txt 정리 실패: " + e.getMessage());
            }
            return;
        }

        if ("A".equalsIgnoreCase(action)) {
            if (pending.isEmpty()) {
                System.out.println("처리할 미등록 질문이 없습니다.");
                return;
            }
            for (int i = 0; i < pending.size(); i++) {
                System.out.printf("%n[%d/%d] %s%n", i + 1, pending.size(), pending.get(i));
                boolean keepGoing = reviewUnknownItem(kb, drafter, sc, pending.get(i), ep, true);
                if (!keepGoing) break;
            }
            return;
        }

        int idx = parseIntOrDefault(action, -1);
        if (idx >= 1 && idx <= pending.size()) {
            reviewUnknownItem(kb, drafter, sc, pending.get(idx - 1), ep, false);
        } else {
            System.out.println("올바른 번호나 메뉴 키를 입력해 주세요.");
        }
    }

    /**
     * 모르는 질문 1건을 Human-in-the-Loop 방식으로 처리한다.
     * AI 초안은 절대 자동 저장하지 않고 사용자 승인 후에만 knowledge.txt에 확정 반영한다.
     * @return 일괄 검수 계속 여부 (false면 중단)
     */
    private static boolean reviewUnknownItem(KnowledgeBase kb, LocalLlmDrafter drafter, Scanner sc,
                                             String question, LocalLlmDrafter.EndpointInfo ep, boolean batchMode) {
        boolean canUseAi = (ep != null || drafter.isBundledAvailable());
        if (canUseAi) {
            String aiLabel = ep != null
                    ? (ep.engineName + " / " + ep.displayName)
                    : ("내장 AI / " + drafter.getBundledModelLabel());
            if (!batchMode) {
                System.out.println("  1. 로컬 AI 초안 생성 후 검수 (" + aiLabel + ")");
                System.out.println("  2. 직접 답변 입력해 등록");
                System.out.println("  3. 보류 (unknown.txt 유지)");
                System.out.println("  4. 버리기 (unknown.txt 에서 삭제)");
                System.out.print("선택> ");
                if (!sc.hasNextLine()) return false;
                String mode = sc.nextLine().trim();
                if ("2".equals(mode)) {
                    manualLearnUnknown(kb, sc, question);
                    return true;
                } else if ("3".equals(mode) || mode.isEmpty()) {
                    return true;
                } else if ("4".equals(mode)) {
                    safeRemoveUnknown(kb, question);
                    return true;
                } else if (!"1".equals(mode)) {
                    System.out.println("취소했습니다.");
                    return true;
                }
            }

            System.out.println("  로컬 AI(" + aiLabel + ") 초안 생성 중... (토큰 0원)");
            try {
                LocalLlmDrafter.DraftResult draft = drafter.generateDraft(question, ep);
                return confirmDraft(kb, sc, question, draft, batchMode);
            } catch (IOException e) {
                System.out.println("  [경고] 로컬 AI 초안 생성 실패: " + e.getMessage());
                System.out.println("  -> 수동 입력 모드로 전환합니다.");
            }
        }

        // 오프라인 / 로컬 AI 미실행 fallback: 콘솔 안에서 바로 수동 입력·보류·버리기
        System.out.println("  1. 지금 바로 답변 직접 입력해 등록");
        System.out.println("  2. 보류 (unknown.txt 유지)");
        System.out.println("  3. 버리기 (unknown.txt 에서 삭제)" + (batchMode ? "  |  Q. 일괄 중단" : ""));
        System.out.print("선택> ");
        if (!sc.hasNextLine()) return false;
        String sel = sc.nextLine().trim();
        if ("Q".equalsIgnoreCase(sel)) return false;
        if ("1".equals(sel)) manualLearnUnknown(kb, sc, question);
        else if ("3".equals(sel)) safeRemoveUnknown(kb, question);
        return true;
    }

    private static boolean confirmDraft(KnowledgeBase kb, Scanner sc, String question,
                                        LocalLlmDrafter.DraftResult draft, boolean batchMode) {
        System.out.println("  ──────────────────────────────────────────");
        System.out.println("  [AI 초안 — 미검증] " + draft.engineName + " / " + draft.modelName + " (할루시네이션 주의)");
        System.out.printf("  AI 자체 추정: %d%% (%s · 팩트체크 아님)%n",
                draft.confidence, draft.confidenceLabel());
        System.out.println();
        System.out.println("  질문: " + question);
        System.out.println();
        System.out.println("  답변: " + draft.answer);
        if (!draft.aliases.isEmpty()) {
            System.out.println();
            System.out.println("  별칭: " + String.join(" | ", draft.aliases));
        }
        System.out.println("  ──────────────────────────────────────────");
        System.out.println("  1. 그대로 확정 저장 (knowledge.txt)");
        System.out.println("  2. 답변/별칭 직접 수정 후 저장");
        System.out.println("  3. 보류 (unknown.txt 유지)");
        System.out.println("  4. 버리기 (unknown.txt 에서 삭제)" + (batchMode ? "  |  Q. 일괄 중단" : ""));
        System.out.print("검수 선택> ");
        if (!sc.hasNextLine()) return false;

        String sel = sc.nextLine().trim();
        if ("Q".equalsIgnoreCase(sel)) return false;
        if ("1".equals(sel)) {
            commitLearnedQuestion(kb, question, collapse(draft.answer), draft.aliases);
        } else if ("2".equals(sel)) {
            System.out.print("수정할 답변 (그대로 쓰려면 엔터)> ");
            if (!sc.hasNextLine()) return false;
            String editedAnswer = sc.nextLine().trim();
            if (editedAnswer.isEmpty()) editedAnswer = draft.answer;

            System.out.print("수정할 별칭 (| 구분, 그대로 쓰려면 엔터, 없애려면 -)> ");
            if (!sc.hasNextLine()) return false;
            String editedAliasLine = sc.nextLine().trim();
            List<String> finalAliases;
            if (editedAliasLine.isEmpty()) {
                finalAliases = draft.aliases;
            } else if ("-".equals(editedAliasLine)) {
                finalAliases = Collections.emptyList();
            } else {
                finalAliases = parseAliasLine(editedAliasLine);
            }
            commitLearnedQuestion(kb, question, collapse(editedAnswer), finalAliases);
        } else if ("4".equals(sel)) {
            safeRemoveUnknown(kb, question);
        } else {
            System.out.println("  보류했습니다. (unknown.txt 유지)");
        }
        return true;
    }

    private static void manualLearnUnknown(KnowledgeBase kb, Scanner sc, String question) {
        System.out.println("  [직접 등록] 질문: " + question);
        System.out.print("  답변 (2~3문장 권장, 취소: 엔터)> ");
        if (!sc.hasNextLine()) return;
        String answer = collapse(sc.nextLine());
        if (answer.isEmpty()) {
            System.out.println("  취소했습니다.");
            return;
        }
        System.out.print("  별칭 (선택, | 로 구분, 없으면 엔터)> ");
        if (!sc.hasNextLine()) return;
        List<String> aliases = parseAliasLine(sc.nextLine().trim());
        commitLearnedQuestion(kb, question, answer, aliases);
    }

    private static void commitLearnedQuestion(KnowledgeBase kb, String question,
                                              String answer, List<String> aliases) {
        if (answer == null || answer.isBlank()) {
            System.out.println("  답변이 비어 있어 저장하지 않았습니다.");
            return;
        }
        try {
            if (kb.add(question, answer, aliases)) {
                printWarnings(kb);
                safeSave(kb);
                kb.removeUnknown(question);
                System.out.println("  [확정 저장] knowledge.txt 에 등록하고 unknown.txt 에서 정리했습니다.");
            } else {
                System.out.println("  이미 등록된 질문입니다.");
            }
        } catch (UncheckedIOException e) {
            System.out.println("  [경고] 저장 실패: " + e.getMessage());
        }
    }

    private static void safeRemoveUnknown(KnowledgeBase kb, String question) {
        try {
            if (kb.removeUnknown(question)) {
                System.out.println("  unknown.txt 에서 삭제했습니다.");
            }
        } catch (UncheckedIOException e) {
            System.out.println("  [경고] unknown.txt 삭제 실패: " + e.getMessage());
        }
    }

    private static List<String> parseAliasLine(String aliasLine) {
        List<String> aliases = new ArrayList<>();
        if (aliasLine == null || aliasLine.isBlank()) return aliases;
        for (String a : aliasLine.split("\\|")) {
            if (!a.isBlank()) aliases.add(a.trim());
        }
        return aliases;
    }

    private static void handleReloadTxt(KnowledgeBase kb) {
        try {
            int added = kb.reloadTxt();
            printWarnings(kb);
            System.out.printf("knowledge.txt 와 learned.txt 를 다시 불러왔습니다. (현재 %d건, 신규 %d건)%n",
                    kb.size(), added);
        } catch (UncheckedIOException e) {
            System.out.println("[경고] 다시 불러오기 실패: " + e.getMessage());
        }
    }

    private static int parseIntOrDefault(String s, int defaultValue) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }
}
