package prototype;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * [초기 v1 프로토타입] 오프라인 개념 Q&A 콘솔 (비교 기준선).
 * - 임계값 0.35 / 0.20, 한글 의도 가드 없음, notes/ 없음, AI 초안 없음, 웹 UI 없음
 */
public class PersonalQA {
    public static void main(String[] args) {
        KnowledgeBase kb = new KnowledgeBase();
        int added = kb.load();

        System.out.println("==========================================");
        System.out.println("  오프라인 개념 Q&A 콘솔  [초기 프로토타입 v1]");
        System.out.println("==========================================");
        if (added > 0) {
            System.out.println("[안내] 시드(knowledge.txt)에서 " + added + "건을 새로 불러왔습니다.");
        }
        System.out.println("[경로] " + kb.getTxtPath().toAbsolutePath().normalize());

        Charset inputCharset = resolveInputCharset();
        try (Scanner sc = new Scanner(System.in, inputCharset)) {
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
                    case "6": handleUnknownReport(kb); break;
                    case "7": handleReloadTxt(kb); break;
                    case "8": handleDebugSearch(kb, sc); break;
                    case "9": handleAdjustThresholds(sc); break;
                    case "0":
                        kb.save();
                        System.out.println("지식을 저장하고 백업했습니다. 프로그램을 종료합니다.");
                        running = false;
                        break;
                    default:
                        System.out.println("메뉴 번호(0~9)를 입력해 주세요.");
                        break;
                }
            }
        }
    }

    private static Charset resolveInputCharset() {
        String stdinEnc = System.getProperty("stdin.encoding");
        if (stdinEnc != null && !stdinEnc.isBlank()) {
            try { return Charset.forName(stdinEnc); } catch (Exception ignored) {}
        }
        return StandardCharsets.UTF_8;
    }

    private static void printMenu(KnowledgeBase kb) {
        System.out.println();
        System.out.println("──────────────────────────────────────────");
        System.out.printf("  메뉴 [v1 프로토타입]  (보유 지식: %d건)%n", kb.size());
        System.out.println("──────────────────────────────────────────");
        System.out.println("  1. 질문하기");
        System.out.println("  2. 지식 목록 보기");
        System.out.println("  3. 지식 직접 추가");
        System.out.println("  4. 지식 삭제");
        System.out.println("  5. 자주 묻는 질문 TOP 5");
        System.out.println("  6. 모르는 질문 리포트");
        System.out.println("  7. knowledge.txt 다시 불러오기");
        System.out.println("  8. 디버그 검색 (점수표)");
        System.out.printf("  9. 임계값 조정 (현재 %.2f / %.2f)%n",
                KnowledgeBase.getPassThreshold(), KnowledgeBase.getCandThreshold());
        System.out.println("  0. 종료 (저장 및 백업)");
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

        if (result.best != null && result.score > 0.0 && result.score >= KnowledgeBase.getPassThreshold()) {
            System.out.println();
            System.out.println("[Q] " + result.best.question);
            System.out.println("[A] " + result.best.answer);
            System.out.println("[신뢰도 " + Math.round(result.score * 100) + "%]");
            kb.recordHit(result.best);
            kb.save();
            return;
        }

        if (result.score >= KnowledgeBase.getCandThreshold() && !result.candidates.isEmpty()) {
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
                System.out.println("[A] " + chosen.answer);
                if (kb.addAlias(chosen, input)) {
                    System.out.println("[학습 완료] \"" + input.trim() + "\" 표현을 별칭으로 등록했습니다.");
                }
                kb.recordHit(chosen);
                kb.save();
            } else {
                System.out.println("모르는 질문입니다. (unknown.txt 에 기록했습니다)");
                kb.logUnknown(input);
            }
            return;
        }

        System.out.println("모르는 질문입니다. (unknown.txt 에 기록했습니다)");
        kb.logUnknown(input);
    }

    private static void handleList(KnowledgeBase kb) {
        List<Knowledge> items = kb.getList();
        if (items.isEmpty()) {
            System.out.println("등록된 지식이 없습니다.");
            return;
        }
        System.out.println();
        System.out.println("=== 지식 목록 (" + items.size() + "건) ===");
        for (int i = 0; i < items.size(); i++) {
            Knowledge k = items.get(i);
            System.out.printf("%d. %s  [조회 %d회]%n", i + 1, k.question, k.hitCount);
            System.out.println("   답변: " + k.answer);
            if (k.aliases != null && !k.aliases.isEmpty()) {
                System.out.println("   별칭: " + String.join(" | ", k.aliases));
            }
        }
    }

    private static void handleAdd(KnowledgeBase kb, Scanner sc) {
        System.out.print("대표 질문> ");
        if (!sc.hasNextLine()) return;
        String q = sc.nextLine().trim();
        if (q.isEmpty()) return;
        System.out.print("답변> ");
        if (!sc.hasNextLine()) return;
        String a = sc.nextLine().trim();
        if (a.isEmpty()) return;
        if (kb.add(q, a)) {
            kb.save();
            System.out.println("지식을 추가했습니다.");
        } else {
            System.out.println("이미 존재하는 질문입니다.");
        }
    }

    private static void handleRemove(KnowledgeBase kb, Scanner sc) {
        List<Knowledge> items = kb.getList();
        if (items.isEmpty()) return;
        for (int i = 0; i < items.size(); i++) {
            System.out.printf("  %d. %s%n", i + 1, items.get(i).question);
        }
        System.out.print("삭제할 번호 또는 대표 질문> ");
        if (!sc.hasNextLine()) return;
        String in = sc.nextLine().trim();
        if (in.isEmpty()) return;
        int idx = parseIntOrDefault(in, -1);
        String target = (idx >= 1 && idx <= items.size()) ? items.get(idx - 1).question : in;
        if (kb.remove(target)) {
            kb.save();
            System.out.println("\"" + target + "\" 지식을 삭제했습니다.");
        } else {
            System.out.println("일치하는 질문을 찾지 못했습니다.");
        }
    }

    private static void handleTopFrequent(KnowledgeBase kb) {
        List<Knowledge> top = kb.getTopFrequent(5);
        System.out.println("\n=== 자주 묻는 질문 TOP 5 ===");
        if (top.isEmpty()) { System.out.println("조회된 질문이 없습니다."); return; }
        for (int i = 0; i < top.size(); i++) {
            System.out.printf("  %d위. %s (%d회)%n", i + 1, top.get(i).question, top.get(i).hitCount);
        }
    }

    private static void handleUnknownReport(KnowledgeBase kb) {
        Map<String, Integer> counts = kb.getUnknownCounts();
        System.out.println("\n=== 모르는 질문 리포트 (unknown.txt) ===");
        if (counts.isEmpty()) { System.out.println("누적된 모르는 질문이 없습니다."); return; }
        List<Map.Entry<String, Integer>> list = new ArrayList<>(counts.entrySet());
        list.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
        int r = 1;
        for (var e : list) {
            System.out.printf("  %d. %s (%d회)%n", r++, e.getKey(), e.getValue());
        }
    }

    private static void handleReloadTxt(KnowledgeBase kb) {
        int added = kb.mergeFromTxt();
        if (added > 0) {
            kb.save();
            System.out.println("knowledge.txt 에서 " + added + "건을 추가했습니다.");
        } else {
            System.out.println("새로 추가할 항목이 없습니다.");
        }
    }

    private static void handleDebugSearch(KnowledgeBase kb, Scanner sc) {
        System.out.print("디버그 질문> ");
        if (!sc.hasNextLine()) return;
        kb.debugSearch(sc.nextLine());
    }

    private static void handleAdjustThresholds(Scanner sc) {
        System.out.printf("현재 임계값: PASS = %.2f, CAND = %.2f%n",
                KnowledgeBase.getPassThreshold(), KnowledgeBase.getCandThreshold());
        System.out.print("새 PASS 값 (취소: 엔터)> ");
        if (!sc.hasNextLine()) return;
        String p = sc.nextLine().trim();
        if (p.isEmpty()) return;
        System.out.print("새 CAND 값 (취소: 엔터)> ");
        if (!sc.hasNextLine()) return;
        String c = sc.nextLine().trim();
        if (c.isEmpty()) return;
        try {
            KnowledgeBase.setThresholds(Double.parseDouble(p), Double.parseDouble(c));
            System.out.printf("변경 완료: PASS = %.2f, CAND = %.2f%n",
                    KnowledgeBase.getPassThreshold(), KnowledgeBase.getCandThreshold());
        } catch (IllegalArgumentException e) {
            System.out.println("변경 실패: " + e.getMessage());
        }
    }

    private static int parseIntOrDefault(String s, int def) {
        try { return Integer.parseInt(s); } catch (NumberFormatException e) { return def; }
    }
}
