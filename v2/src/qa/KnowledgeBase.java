package qa;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/**
 * 지식 로딩(txt 단일 원본 + learned.txt + dat), 2-gram/Dice 유사도 검색,
 * 별칭 학습, 세션 단위 백업을 담당한다. (Scanner / System.out 미사용)
 */
public class KnowledgeBase {
    public static final double DEFAULT_PASS = 0.65;
    public static final double DEFAULT_CAND = 0.30;

    List<Knowledge> list;
    private final List<String> lastWarnings = new ArrayList<>();

    private final Path txtPath;
    private final Path learnedPath;
    private final Path datPath;
    private final Path backupPath;
    private final Path unknownPath;

    private static class ScoredKnowledge implements Comparable<ScoredKnowledge> {
        final Knowledge knowledge;
        final double score;

        ScoredKnowledge(Knowledge knowledge, double score) {
            this.knowledge = knowledge;
            this.score = score;
        }

        @Override
        public int compareTo(ScoredKnowledge other) {
            int cmp = Double.compare(other.score, this.score);
            return cmp != 0 ? cmp : Integer.compare(other.knowledge.hitCount, this.knowledge.hitCount);
        }
    }

    public KnowledgeBase() {
        this(Paths.get("."));
    }

    public KnowledgeBase(Path baseDir) {
        this.list = new ArrayList<>();
        this.txtPath = baseDir.resolve("knowledge.txt");
        this.learnedPath = baseDir.resolve("learned.txt");
        this.datPath = baseDir.resolve("knowledge.dat");
        this.backupPath = baseDir.resolve("knowledge_backup.dat");
        this.unknownPath = baseDir.resolve("unknown.txt");
    }

    public double getPassThreshold() {
        return DEFAULT_PASS;
    }

    public double getCandThreshold() {
        return DEFAULT_CAND;
    }

    // ────────────────────────── 로딩 / 동기화 ──────────────────────────

    /**
     * 시작 시 1회 호출: 직전 세션 유효 .dat 백업 -> txt(단일 원본) + learned.txt + dat(hitCount) 병합.
     * @return 이전 .dat 대비 knowledge.txt에서 새로 인식된 지식 수
     */
    public int load() {
        this.list = new ArrayList<>();
        this.lastWarnings.clear();

        List<Knowledge> datList = loadDatWithBackup(true);
        return syncFromTxtWithState(datList);
    }

    /**
     * 실행 중 knowledge.txt / learned.txt 변경 사항(추가·수정·삭제)을 다시 불러온다.
     * 현재 메모리의 hitCount는 유지한다.
     * @return 새로 추가된 지식 수
     */
    public int reloadTxt() {
        this.lastWarnings.clear();
        List<Knowledge> currentState = new ArrayList<>(this.list);
        return syncFromTxtWithState(currentState);
    }

    /** 지정 경로의 knowledge.txt 를 UTF-8 로 읽어 현재 목록에 병합한다. */
    public void loadTxt(String path) {
        if (this.list == null) this.list = new ArrayList<>();
        parseTxtIntoList(Paths.get(path), Collections.emptyMap(), false);
    }

    private int syncFromTxtWithState(List<Knowledge> prevState) {
        Map<String, Knowledge> prevMap = new HashMap<>();
        if (prevState != null) {
            for (Knowledge k : prevState) {
                prevMap.put(normalize(k.question), k);
            }
        }

        if (Files.exists(txtPath)) {
            this.list = new ArrayList<>();
            boolean hasLearnedFile = Files.exists(learnedPath);
            int added = parseTxtIntoList(txtPath, prevMap, !hasLearnedFile);
            if (hasLearnedFile) {
                loadLearnedAliases();
            }
            if (!list.isEmpty() || Files.exists(datPath)) {
                save();
            }
            return added;
        }

        // knowledge.txt 가 없을 때는 .dat / 백업 복원본으로 기동 (없으면 빈 목록)
        this.list = prevState != null ? prevState : new ArrayList<>();
        return 0;
    }

    private int parseTxtIntoList(Path path, Map<String, Knowledge> prevMap, boolean carryDatAliases) {
        File file = path.toFile();
        if (!file.exists() || !file.isFile()) return 0;

        int newlyAdded = 0;
        try (BufferedReader br = utf8Reader(file)) {
            String line;
            boolean firstLine = true;
            while ((line = br.readLine()) != null) {
                if (firstLine) {
                    firstLine = false;
                    if (line.startsWith("\uFEFF")) line = line.substring(1);
                }
                if (line.isBlank() || line.startsWith("#")) continue;

                String[] parts = line.split("@@@");
                if (parts.length < 2) continue;

                String q = parts[0].trim();
                String a = parts[1].trim();
                if (q.isEmpty() || a.isEmpty()) continue;

                String normQ = normalize(q);
                if (normQ.isEmpty()) continue;

                Knowledge dupOwner = findByNormalized(normQ);
                if (dupOwner != null) {
                    lastWarnings.add("중복 질문 건너뜀: \"" + q + "\" (이미 \"" + dupOwner.question + "\"에 존재)");
                    continue;
                }

                Knowledge k = new Knowledge(q, a);
                list.add(k);

                if (parts.length >= 3) {
                    for (String rawAlias : parts[2].split("\\|")) {
                        if (!rawAlias.isBlank()) {
                            addAliasToMemory(k, rawAlias.trim());
                        }
                    }
                }

                Knowledge prev = prevMap.get(normQ);
                if (prev != null) {
                    k.hitCount = prev.hitCount;
                    if (carryDatAliases && prev.aliases != null) {
                        for (String oldAlias : prev.aliases) {
                            if (addAliasToMemory(k, oldAlias)) {
                                appendToLearned(k.question, oldAlias);
                            }
                        }
                    }
                } else {
                    newlyAdded++;
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("knowledge.txt 읽기 실패: " + file.getAbsolutePath(), e);
        }
        return newlyAdded;
    }

    private void loadLearnedAliases() {
        File file = learnedPath.toFile();
        if (!file.exists() || !file.isFile()) return;

        try (BufferedReader br = utf8Reader(file)) {
            String line;
            boolean firstLine = true;
            while ((line = br.readLine()) != null) {
                if (firstLine) {
                    firstLine = false;
                    if (line.startsWith("\uFEFF")) line = line.substring(1);
                }
                if (line.isBlank() || line.startsWith("#")) continue;
                String[] parts = line.split("@@@");
                if (parts.length < 2) continue;

                Knowledge owner = findByQuestionNormalized(normalize(parts[0].trim()));
                if (owner != null) {
                    addAliasToMemory(owner, parts[1].trim());
                }
            }
        } catch (IOException e) {
            lastWarnings.add("learned.txt 읽기 실패: " + e.getMessage());
        }
    }

    /** 대표 질문 또는 별칭 중 정규화 결과가 일치하는 항목이 있는지 확인한다. */
    public boolean exists(String normalizedQuestion) {
        return findByNormalized(normalizedQuestion) != null;
    }

    private Knowledge findByQuestionNormalized(String normQ) {
        if (normQ == null || normQ.isEmpty() || list == null) return null;
        for (Knowledge k : list) {
            if (normalize(k.question).equals(normQ)) return k;
        }
        return null;
    }

    private Knowledge findByNormalized(String norm) {
        if (norm == null || norm.isEmpty() || list == null) return null;
        for (Knowledge k : list) {
            if (normalize(k.question).equals(norm)) return k;
            if (k.aliases != null) {
                for (String alias : k.aliases) {
                    if (normalize(alias).equals(norm)) return k;
                }
            }
        }
        return null;
    }

    // ────────────────────────── 정규화 · 유사도 ──────────────────────────

    /** 소문자 변환 + 공백/문장부호/초성/괄호·따옴표 제거 (==, :, -, \ 는 유지) */
    public String normalize(String s) {
        if (s == null) return "";
        return s.toLowerCase(Locale.ROOT).replaceAll("[\\s?!,.~ㅋㅎㅠㅜ()\\[\\]'\"]", "");
    }

    /** 문자 2-gram 집합 (빈 문자열 -> 빈 집합, 1글자 -> 문자 자체 1개) */
    public Set<String> grams(String s) {
        Set<String> result = new HashSet<>();
        if (s == null || s.isEmpty()) return result;
        if (s.length() == 1) {
            result.add(s);
            return result;
        }
        for (int i = 0; i < s.length() - 1; i++) {
            result.add(s.substring(i, i + 2));
        }
        return result;
    }

    /** 데이스 계수: 2 * |A ∩ B| / (|A| + |B|). 빈 집합이거나 교집합이 2 미만이면 0 반환. */
    public double dice(Set<String> a, Set<String> b) {
        if (a == null || b == null || a.isEmpty() || b.isEmpty()) return 0.0;
        Set<String> intersection = new HashSet<>(a);
        intersection.retainAll(b);
        if (intersection.size() < 2) return 0.0;
        return (2.0 * intersection.size()) / (a.size() + b.size());
    }

    /** 지식 한 건(대표 질문 + 모든 별칭)과 질의 2-gram 집합의 최고 유사도 점수 */
    public double scoreOf(Knowledge k, Set<String> q) {
        if (k == null || q == null || q.isEmpty()) return 0.0;
        if (k.gramCache == null) {
            k.gramCache = grams(normalize(k.question));
        }
        double best = scoreGrams(k.gramCache, q);
        if (k.aliases != null) {
            for (String alias : k.aliases) {
                double s = scoreGrams(grams(normalize(alias)), q);
                if (s > best) best = s;
            }
        }
        return best;
    }

    private static final double KOREAN_MISMATCH_CAP = 0.55;

    private double scoreGrams(Set<String> targetGrams, Set<String> queryGrams) {
        if (targetGrams == null || queryGrams == null
                || targetGrams.isEmpty() || queryGrams.isEmpty()) {
            return 0.0;
        }
        if (targetGrams.equals(queryGrams)) return 1.0;
        // 1~2글자 입력(조각 1개)은 정확 일치 외 우연 일치 차단
        if (queryGrams.size() < 2) return 0.0;
        double score = dice(targetGrams, queryGrams);
        return applyKoreanIntentGuard(targetGrams, queryGrams, score);
    }

    /**
     * 영문+한글 혼합 질문에서 긴 영문 식별자(ArrayList, NullPointerException 등)만으로
     * 높은 점수를 받아 오답 통과하는 것을 막는다.
     * 양쪽에 영문이 있고 질의에 한글 2-gram이 있는데 한글 2-gram 교집합이 0이면
     * 바로 답변(PASS) 대신 후보 구간(최대 0.55)으로 낮춘다.
     */
    private double applyKoreanIntentGuard(Set<String> targetGrams, Set<String> queryGrams, double score) {
        if (score <= KOREAN_MISMATCH_CAP) return score;
        if (!hasAsciiGram(targetGrams) || !hasAsciiGram(queryGrams)) return score;

        boolean queryHasKoreanGram = false;
        for (String g : queryGrams) {
            if (isPureHangulGram(g)) {
                queryHasKoreanGram = true;
                if (targetGrams.contains(g)) {
                    return score; // 한글 의도 2-gram 이 1개 이상 겹치면 원점수 유지
                }
            }
        }
        return queryHasKoreanGram ? Math.min(score, KOREAN_MISMATCH_CAP) : score;
    }

    private static boolean hasAsciiGram(Set<String> grams) {
        for (String g : grams) {
            for (int i = 0; i < g.length(); i++) {
                char c = g.charAt(i);
                if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')) return true;
            }
        }
        return false;
    }

    private static boolean isPureHangulGram(String g) {
        if (g.length() < 2) return false;
        for (int i = 0; i < g.length(); i++) {
            char c = g.charAt(i);
            if (c < '가' || c > '힣') return false;
        }
        return true;
    }

    /** 테스트 및 스위프 전용: 두 문장의 유사도 점수 */
    public double scoreOfPair(String a, String b) {
        String na = normalize(a);
        String nb = normalize(b);
        if (na.isEmpty() || nb.isEmpty()) return 0.0;
        if (na.equals(nb)) return 1.0;
        if (na.length() < 3 || nb.length() < 3) return 0.0;
        return scoreGrams(grams(na), grams(nb));
    }

    // ────────────────────────── 검색 · 디버그 ──────────────────────────

    private List<ScoredKnowledge> rankAll(String input) {
        List<ScoredKnowledge> ranked = new ArrayList<>();
        if (list == null || list.isEmpty()) return ranked;

        String norm = normalize(input);
        Set<String> q = grams(norm);
        if (norm.isEmpty() || q.isEmpty()) return ranked;

        boolean shortQuery = norm.length() < 3;
        for (Knowledge k : list) {
            double s;
            if (shortQuery) {
                s = matchesNormalizedExactly(k, norm) ? 1.0 : 0.0;
            } else {
                s = scoreOf(k, q);
            }
            ranked.add(new ScoredKnowledge(k, s));
        }
        Collections.sort(ranked);
        return ranked;
    }

    private boolean matchesNormalizedExactly(Knowledge k, String norm) {
        if (normalize(k.question).equals(norm)) return true;
        if (k.aliases != null) {
            for (String alias : k.aliases) {
                if (normalize(alias).equals(norm)) return true;
            }
        }
        return false;
    }

    /** 순수 검색 함수: 최고 매칭 및 후보 구간(>= CAND) 상위 3개 반환 */
    public SearchResult search(String input) {
        List<ScoredKnowledge> ranked = rankAll(input);
        if (ranked.isEmpty() || ranked.get(0).score <= 0.0) {
            return new SearchResult(null, 0.0, new ArrayList<>(), new ArrayList<>());
        }

        ScoredKnowledge top = ranked.get(0);
        List<Knowledge> candidates = new ArrayList<>();
        List<Double> candidateScores = new ArrayList<>();
        for (ScoredKnowledge entry : ranked) {
            if (candidates.size() >= 3) break;
            if (entry.score > 0.0 && entry.score >= DEFAULT_CAND) {
                candidates.add(entry.knowledge);
                candidateScores.add(entry.score);
            }
        }
        return new SearchResult(top.knowledge, top.score, candidates, candidateScores);
    }

    // ────────────────────────── 변경 · 학습 · 기록 ──────────────────────────

    /** 지식을 추가하고 knowledge.txt 에도 기록한다. */
    public boolean add(String q, String a) {
        return add(q, a, Collections.emptyList());
    }

    public boolean add(String q, String a, List<String> aliases) {
        if (q == null || a == null || q.isBlank() || a.isBlank()) return false;
        String trimmedQ = q.trim();
        String trimmedA = a.trim();
        String normQ = normalize(trimmedQ);
        if (normQ.isEmpty() || exists(normQ)) return false;

        Knowledge k = new Knowledge(trimmedQ, trimmedA);
        list.add(k);
        if (aliases != null) {
            for (String alias : aliases) {
                if (!alias.isBlank()) addAliasToMemory(k, alias.trim());
            }
        }
        appendToTxt(k);
        return true;
    }

    /** 후보 선택 시 사용자의 표현을 별칭으로 학습시키고 learned.txt 에 기록한다. */
    public boolean addAlias(Knowledge k, String input) {
        this.lastWarnings.clear();
        if (!addAliasToMemory(k, input)) {
            return false;
        }
        appendToLearned(k.question, input.trim());
        return true;
    }

    private boolean addAliasToMemory(Knowledge k, String input) {
        if (k == null || input == null || input.isBlank()) return false;
        if (k.aliases == null) k.aliases = new ArrayList<>();

        String trimmed = input.trim();
        String normNew = normalize(trimmed);
        if (normNew.isEmpty()) return false;

        Knowledge owner = findByNormalized(normNew);
        if (owner != null) {
            if (owner != k) {
                lastWarnings.add("중복 별칭 무시: \"" + trimmed + "\" (이미 \"" + owner.question + "\"에 등록됨)");
            }
            return false;
        }
        k.aliases.add(trimmed);
        return true;
    }

    /** 대표 질문 또는 별칭으로 지식을 삭제한다 (Iterator.remove() 사용 + txt/learned 동기화). */
    public boolean remove(String query) {
        if (list == null || query == null || query.isBlank()) return false;
        String targetNorm = normalize(query);
        if (targetNorm.isEmpty()) return false;

        Iterator<Knowledge> it = list.iterator();
        while (it.hasNext()) {
            Knowledge k = it.next();
            if (matchesNormalizedExactly(k, targetNorm)) {
                it.remove();
                removeQuestionFromTxt(txtPath, k.question);
                removeQuestionFromTxt(learnedPath, k.question);
                return true;
            }
        }
        return false;
    }

    public void recordHit(Knowledge k) {
        if (k != null) k.hitCount++;
    }

    /** 모르는 질문을 unknown.txt 에 UTF-8 이어쓰기로 기록한다. */
    public void logUnknown(String q) {
        if (q == null || q.isBlank()) return;
        appendLineUtf8(unknownPath, q.trim());
    }

    /** unknown.txt 를 읽어 모르는 질문별 등장 빈도를 HashMap 으로 집계한다 (대소문자·공백 무시 묶음). */
    public Map<String, Integer> getUnknownCounts() {
        Map<String, Integer> counts = new HashMap<>();
        Map<String, String> displayKeyByNorm = new HashMap<>();
        File file = unknownPath.toFile();
        if (!file.exists() || !file.isFile()) return counts;

        try (BufferedReader br = utf8Reader(file)) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.isBlank()) continue;
                String trimmed = line.trim();
                String norm = normalize(trimmed);
                String groupKey = norm.isEmpty() ? trimmed : displayKeyByNorm.computeIfAbsent(norm, k -> trimmed);
                counts.put(groupKey, counts.getOrDefault(groupKey, 0) + 1);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("unknown.txt 읽기 실패", e);
        }
        return counts;
    }

    /** unknown.txt 에서 특정 질문(정규화 기준 일치)을 모두 제거한다. */
    public boolean removeUnknown(String question) {
        if (question == null || question.isBlank() || !Files.exists(unknownPath)) return false;
        String targetNorm = normalize(question);
        if (targetNorm.isEmpty()) return false;
        return filterUnknownLines(line -> normalize(line).equals(targetNorm)) > 0;
    }

    /** 이미 지식베이스에 등록된 항목들을 unknown.txt 에서 일괄 정리한다. */
    public int pruneRegisteredUnknowns() {
        if (!Files.exists(unknownPath)) return 0;
        return filterUnknownLines(line -> exists(normalize(line)));
    }

    private int filterUnknownLines(java.util.function.Predicate<String> shouldRemove) {
        List<String> kept = new ArrayList<>();
        int removed = 0;
        try (BufferedReader br = utf8Reader(unknownPath.toFile())) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.isBlank()) continue;
                String trimmed = line.trim();
                if (shouldRemove.test(trimmed)) {
                    removed++;
                } else {
                    kept.add(trimmed);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("unknown.txt 읽기 실패", e);
        }
        if (removed == 0) return 0;

        Path tmp = unknownPath.resolveSibling(unknownPath.getFileName() + ".tmp");
        try {
            Files.write(tmp, kept, StandardCharsets.UTF_8);
            Files.move(tmp, unknownPath, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            try { Files.deleteIfExists(tmp); } catch (IOException ignored) {}
            throw new UncheckedIOException("unknown.txt 갱신 실패", e);
        }
        return removed;
    }

    /** 자주 묻는 질문 TOP N 을 PriorityQueue(Comparator.reverseOrder()) 로 추출한다. */
    public List<Knowledge> getTopFrequent(int limit) {
        PriorityQueue<Knowledge> pq = new PriorityQueue<>(Comparator.reverseOrder());
        if (list != null) {
            for (Knowledge k : list) {
                if (k.hitCount > 0) pq.offer(k);
            }
        }
        List<Knowledge> top = new ArrayList<>();
        while (!pq.isEmpty() && top.size() < limit) {
            top.add(pq.poll());
        }
        return top;
    }

    // ────────────────────────── 영속성 (.dat / 백업 / txt 동기화) ──────────────────────────

    /** 임시 파일에 안전하게 직렬화한 뒤 knowledge.dat 로 교체한다. 최초 저장 시 백업본을 만든다. */
    public void save() {
        Path tmpPath = datPath.resolveSibling(datPath.getFileName() + ".tmp");
        try {
            try (ObjectOutputStream oos = new ObjectOutputStream(new FileOutputStream(tmpPath.toFile()))) {
                oos.writeObject(list);
            }
            Files.move(tmpPath, datPath, StandardCopyOption.REPLACE_EXISTING);
            if (!Files.exists(backupPath)) {
                backup();
            }
        } catch (IOException e) {
            try { Files.deleteIfExists(tmpPath); } catch (IOException ignored) {}
            throw new UncheckedIOException("knowledge.dat 저장 실패", e);
        }
    }

    /** knowledge.dat(손상 시 백업본)에서 직렬화 목록을 복원한다. */
    public void loadDat() {
        this.list = new ArrayList<>();
        List<Knowledge> loaded = loadDatWithBackup(false);
        if (loaded != null) {
            this.list = loaded;
        }
    }

    private List<Knowledge> loadDatWithBackup(boolean createSessionBackup) {
        List<Knowledge> loaded = readDatFile(datPath.toFile());
        if (loaded != null) {
            if (createSessionBackup) {
                backup(); // 이번 실행 변경 전의 유효 스냅샷을 백업으로 보존
            }
            return sanitizeLoaded(loaded);
        }

        if (Files.exists(datPath)) {
            lastWarnings.add("knowledge.dat 를 읽을 수 없어 백업(knowledge_backup.dat)에서 복구를 시도합니다.");
        }
        List<Knowledge> fromBackup = readDatFile(backupPath.toFile());
        if (fromBackup != null) {
            return sanitizeLoaded(fromBackup);
        }
        return null;
    }

    private List<Knowledge> sanitizeLoaded(List<Knowledge> loaded) {
        for (Knowledge k : loaded) {
            if (k.aliases == null) k.aliases = new ArrayList<>();
        }
        return loaded;
    }

    @SuppressWarnings("unchecked")
    private List<Knowledge> readDatFile(File file) {
        if (!file.exists() || !file.isFile() || file.length() == 0) return null;
        try (ObjectInputStream ois = new ObjectInputStream(new FileInputStream(file))) {
            Object obj = ois.readObject();
            return (obj instanceof List<?>) ? (List<Knowledge>) obj : null;
        } catch (IOException | ClassNotFoundException e) {
            return null;
        }
    }

    /** Files.copy 로 knowledge.dat 를 knowledge_backup.dat 에 백업한다. */
    public void backup() {
        try {
            if (Files.exists(datPath) && Files.size(datPath) > 0) {
                Files.copy(datPath, backupPath, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("knowledge_backup.dat 백업 실패", e);
        }
    }

    private void appendToTxt(Knowledge k) {
        StringBuilder sb = new StringBuilder();
        sb.append(k.question).append("@@@").append(k.answer);
        if (k.aliases != null && !k.aliases.isEmpty()) {
            sb.append("@@@").append(String.join("|", k.aliases));
        }
        appendLineUtf8(txtPath, sb.toString());
    }

    private void appendToLearned(String question, String alias) {
        if (!Files.exists(learnedPath)) {
            appendLineUtf8(learnedPath, "# 후보 선택으로 학습된 별칭 (형식: 대표질문@@@별칭). 잘못 학습된 줄은 삭제 후 재실행하세요.");
        }
        appendLineUtf8(learnedPath, question + "@@@" + alias);
    }

    private void appendLineUtf8(Path path, String line) {
        try {
            if (path.getParent() != null) {
                Files.createDirectories(path.getParent());
            }
            boolean needsLeadingNewline = false;
            if (Files.exists(path) && Files.size(path) > 0) {
                try (RandomAccessFile raf = new RandomAccessFile(path.toFile(), "r")) {
                    raf.seek(raf.length() - 1);
                    int lastByte = raf.read();
                    needsLeadingNewline = (lastByte != '\n' && lastByte != '\r');
                }
            }
            try (BufferedWriter bw = new BufferedWriter(
                    new OutputStreamWriter(new FileOutputStream(path.toFile(), true), StandardCharsets.UTF_8))) {
                if (needsLeadingNewline) bw.newLine();
                bw.write(line);
                bw.newLine();
            }
        } catch (IOException e) {
            throw new UncheckedIOException(path.getFileName() + " 기록 실패", e);
        }
    }

    private void removeQuestionFromTxt(Path path, String question) {
        if (!Files.exists(path)) return;
        String targetNorm = normalize(question);
        List<String> kept = new ArrayList<>();
        boolean changed = false;

        try (BufferedReader br = utf8Reader(path.toFile())) {
            String line;
            boolean firstLine = true;
            while ((line = br.readLine()) != null) {
                String check = line;
                if (firstLine) {
                    firstLine = false;
                    if (check.startsWith("\uFEFF")) check = check.substring(1);
                }
                if (!check.isBlank() && !check.startsWith("#")) {
                    String[] parts = check.split("@@@");
                    if (parts.length >= 2 && normalize(parts[0].trim()).equals(targetNorm)) {
                        changed = true;
                        continue;
                    }
                }
                kept.add(line);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(path.getFileName() + " 읽기 실패", e);
        }

        if (!changed) return;
        Path tmp = path.resolveSibling(path.getFileName() + ".tmp");
        try {
            Files.write(tmp, kept, StandardCharsets.UTF_8);
            Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            try { Files.deleteIfExists(tmp); } catch (IOException ignored) {}
            throw new UncheckedIOException(path.getFileName() + " 갱신 실패", e);
        }
    }

    private BufferedReader utf8Reader(File file) throws FileNotFoundException {
        return new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8));
    }

    // ────────────────────────── 접근자 ──────────────────────────

    public List<Knowledge> getList() { return Collections.unmodifiableList(list); }
    public int size() { return list == null ? 0 : list.size(); }
    public List<String> getLastWarnings() { return Collections.unmodifiableList(lastWarnings); }
    public Path getTxtPath() { return txtPath; }
    public Path getLearnedPath() { return learnedPath; }
    public Path getDatPath() { return datPath; }
    public Path getBackupPath() { return backupPath; }
    public Path getUnknownPath() { return unknownPath; }
}
