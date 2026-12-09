package prototype;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/**
 * [초기 v1 프로토타입]
 * - 초기 임계값 PASS 0.35 / CAND 0.20 (런타임 변경만 지원, 영속 저장 없음)
 * - 순수 2-gram + Dice 유사도 (한글 의도 가드 적용 전)
 * - .dat + knowledge.txt 단순 병합 (답변 수정 미반영 / 메뉴 삭제 재실행 시 부활 등 v1 원본 동작 그대로)
 */
public class KnowledgeBase {
    private static double PASS = 0.35;
    private static double CAND = 0.20;

    List<Knowledge> list;

    private final Path txtPath;
    private final Path datPath;
    private final Path backupPath;
    private final Path unknownPath;

    public KnowledgeBase() {
        this(Paths.get("."));
    }

    public KnowledgeBase(Path baseDir) {
        this.list = new ArrayList<>();
        this.txtPath = baseDir.resolve("knowledge.txt");
        this.datPath = baseDir.resolve("knowledge.dat");
        this.backupPath = baseDir.resolve("knowledge_backup.dat");
        this.unknownPath = baseDir.resolve("unknown.txt");
    }

    public static double getPassThreshold() { return PASS; }
    public static double getCandThreshold() { return CAND; }

    public static void setThresholds(double pass, double cand) {
        if (cand < 0.0 || pass < 0.0 || pass > 1.0 || cand > pass) {
            throw new IllegalArgumentException("임계값은 0.0 <= CAND <= PASS <= 1.0 이어야 합니다.");
        }
        PASS = pass;
        CAND = cand;
    }

    public int load() {
        this.list = new ArrayList<>();
        loadDat();
        int added = mergeFromTxt();
        if (added > 0) save();
        return added;
    }

    public int mergeFromTxt() {
        if (this.list == null) this.list = new ArrayList<>();
        File file = txtPath.toFile();
        if (!file.exists() || !file.isFile()) return 0;

        int added = 0;
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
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
                if (!exists(normQ)) {
                    Knowledge k = new Knowledge(q, a);
                    if (parts.length >= 3) {
                        for (String al : parts[2].split("\\|")) {
                            if (!al.isBlank()) k.aliases.add(al.trim());
                        }
                    }
                    list.add(k);
                    added++;
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("knowledge.txt 읽기 실패", e);
        }
        return added;
    }

    public boolean exists(String normalizedQuestion) {
        if (normalizedQuestion == null || normalizedQuestion.isEmpty() || list == null) return false;
        for (Knowledge k : list) {
            if (normalize(k.question).equals(normalizedQuestion)) return true;
            if (k.aliases != null) {
                for (String alias : k.aliases) {
                    if (normalize(alias).equals(normalizedQuestion)) return true;
                }
            }
        }
        return false;
    }

    public String normalize(String s) {
        if (s == null) return "";
        return s.toLowerCase(Locale.ROOT).replaceAll("[\\s?!,.~ㅋㅎㅠㅜ]", "");
    }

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

    public double dice(Set<String> a, Set<String> b) {
        if (a == null || b == null || a.isEmpty() || b.isEmpty()) return 0.0;
        Set<String> inter = new HashSet<>(a);
        inter.retainAll(b);
        if (inter.size() < 2) return 0.0;
        return (2.0 * inter.size()) / (a.size() + b.size());
    }

    private double scoreSingle(String normTarget, Set<String> targetGrams,
                               String normInput, Set<String> inputGrams) {
        if (normTarget.isEmpty() || normInput.isEmpty()) return 0.0;
        if (normTarget.equals(normInput)) return 1.0;
        if (normInput.length() < 3) return 0.0;
        return dice(targetGrams, inputGrams);
    }

    private double scoreOfInternal(Knowledge k, String normInput, Set<String> q) {
        if (k.gramCache == null) k.gramCache = grams(normalize(k.question));
        double best = scoreSingle(normalize(k.question), k.gramCache, normInput, q);
        if (k.aliases != null) {
            for (String alias : k.aliases) {
                String na = normalize(alias);
                double s = scoreSingle(na, grams(na), normInput, q);
                if (s > best) best = s;
            }
        }
        return best;
    }

    public double scoreOfPair(String a, String b) {
        String na = normalize(a);
        String nb = normalize(b);
        return scoreSingle(na, grams(na), nb, grams(nb));
    }

    private static class ScoredEntry implements Comparable<ScoredEntry> {
        final Knowledge knowledge;
        final double score;

        ScoredEntry(Knowledge knowledge, double score) {
            this.knowledge = knowledge;
            this.score = score;
        }

        @Override
        public int compareTo(ScoredEntry o) {
            int cmp = Double.compare(o.score, this.score);
            return cmp != 0 ? cmp : Integer.compare(o.knowledge.hitCount, this.knowledge.hitCount);
        }
    }

    private List<ScoredEntry> rankAll(String input) {
        List<ScoredEntry> ranked = new ArrayList<>();
        if (list == null || list.isEmpty()) return ranked;
        String norm = normalize(input);
        Set<String> q = grams(norm);
        if (norm.isEmpty() || q.isEmpty()) return ranked;
        for (Knowledge k : list) {
            ranked.add(new ScoredEntry(k, scoreOfInternal(k, norm, q)));
        }
        Collections.sort(ranked);
        return ranked;
    }

    public SearchResult search(String input) {
        List<ScoredEntry> ranked = rankAll(input);
        if (ranked.isEmpty() || ranked.get(0).score <= 0.0) {
            return new SearchResult(null, 0.0, new ArrayList<>(), new ArrayList<>());
        }
        ScoredEntry top = ranked.get(0);
        List<Knowledge> candidates = new ArrayList<>();
        List<Double> candidateScores = new ArrayList<>();
        for (ScoredEntry e : ranked) {
            if (candidates.size() >= 3) break;
            if (e.score > 0.0 && e.score >= CAND) {
                candidates.add(e.knowledge);
                candidateScores.add(e.score);
            }
        }
        return new SearchResult(top.knowledge, top.score, candidates, candidateScores);
    }

    public void debugSearch(String input) {
        String norm = normalize(input);
        Set<String> q = grams(norm);
        System.out.println("--- 매칭 점수 (정규화: \"" + norm + "\", 조각 " + q.size() + "개) ---");
        List<ScoredEntry> ranked = rankAll(input);
        if (ranked.isEmpty()) {
            System.out.println("  (매칭 결과 없음)");
            return;
        }
        int limit = Math.min(5, ranked.size());
        for (int i = 0; i < limit; i++) {
            System.out.printf("  %.2f  %s%n", ranked.get(i).score, ranked.get(i).knowledge.question);
        }
    }

    public boolean add(String q, String a) {
        if (q == null || a == null || q.isBlank() || a.isBlank()) return false;
        if (exists(normalize(q))) return false;
        list.add(new Knowledge(q.trim(), a.trim()));
        return true;
    }

    public boolean addAlias(Knowledge k, String input) {
        if (k == null || input == null || input.isBlank()) return false;
        if (k.aliases == null) k.aliases = new ArrayList<>();
        String trimmed = input.trim();
        String normNew = normalize(trimmed);
        if (normNew.isEmpty() || normalize(k.question).equals(normNew)) return false;
        for (String ex : k.aliases) {
            if (normalize(ex).equals(normNew)) return false;
        }
        k.aliases.add(trimmed);
        return true;
    }

    public boolean remove(String question) {
        if (list == null || question == null || question.isBlank()) return false;
        String target = normalize(question);
        Iterator<Knowledge> it = list.iterator();
        while (it.hasNext()) {
            Knowledge k = it.next();
            if (k.question.equalsIgnoreCase(question.trim())
                    || (!target.isEmpty() && normalize(k.question).equals(target))) {
                it.remove();
                return true;
            }
        }
        return false;
    }

    public void recordHit(Knowledge k) {
        if (k != null) k.hitCount++;
    }

    public void logUnknown(String q) {
        if (q == null || q.isBlank()) return;
        try (BufferedWriter bw = new BufferedWriter(
                new OutputStreamWriter(new FileOutputStream(unknownPath.toFile(), true), StandardCharsets.UTF_8))) {
            bw.write(q.trim());
            bw.newLine();
        } catch (IOException e) {
            throw new UncheckedIOException("unknown.txt 기록 실패", e);
        }
    }

    public Map<String, Integer> getUnknownCounts() {
        Map<String, Integer> counts = new HashMap<>();
        File file = unknownPath.toFile();
        if (!file.exists() || !file.isFile()) return counts;
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.isBlank()) continue;
                String key = line.trim();
                counts.put(key, counts.getOrDefault(key, 0) + 1);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("unknown.txt 읽기 실패", e);
        }
        return counts;
    }

    public List<Knowledge> getTopFrequent(int limit) {
        PriorityQueue<Knowledge> pq = new PriorityQueue<>(Comparator.reverseOrder());
        if (list != null) {
            for (Knowledge k : list) {
                if (k.hitCount > 0) pq.offer(k);
            }
        }
        List<Knowledge> top = new ArrayList<>();
        while (!pq.isEmpty() && top.size() < limit) top.add(pq.poll());
        return top;
    }

    public void save() {
        try (ObjectOutputStream oos = new ObjectOutputStream(new FileOutputStream(datPath.toFile()))) {
            oos.writeObject(list);
        } catch (IOException e) {
            throw new UncheckedIOException("knowledge.dat 저장 실패", e);
        }
        backup();
    }

    @SuppressWarnings("unchecked")
    public void loadDat() {
        File f = datPath.toFile();
        if (!f.exists() || f.length() == 0) return;
        try (ObjectInputStream ois = new ObjectInputStream(new FileInputStream(f))) {
            Object obj = ois.readObject();
            if (obj instanceof List<?>) {
                this.list = (List<Knowledge>) obj;
            }
        } catch (IOException | ClassNotFoundException ignored) {
        }
    }

    public void backup() {
        try {
            if (Files.exists(datPath) && Files.size(datPath) > 0) {
                Files.copy(datPath, backupPath, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException ignored) {
        }
    }

    public List<Knowledge> getList() { return Collections.unmodifiableList(list); }
    public int size() { return list == null ? 0 : list.size(); }
    public Path getTxtPath() { return txtPath; }
}
