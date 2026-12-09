package qa;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.awt.Desktop;
import java.io.*;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * JDK 내장 HttpServer(외부 라이브러리 0개) 기반 로컬 웹 UI 진입점.
 * 기존 KnowledgeBase / LocalLlmDrafter 를 그대로 재사용하며
 * 127.0.0.1(로컬 전용)에서만 요청을 받는다.
 */
public class WebServer {
    public static final int DEFAULT_PORT = 8765;

    private final Path baseDir;
    private final KnowledgeBase kb;
    private final LocalLlmDrafter drafter;
    private final Object lock = new Object();
    private volatile LocalLlmDrafter.EndpointInfo cachedEndpoint;
    private java.util.concurrent.ExecutorService executor;
    private HttpServer server;

    public WebServer(Path baseDir) {
        this.baseDir = baseDir.toAbsolutePath().normalize();
        this.kb = new KnowledgeBase(this.baseDir);
        this.drafter = new LocalLlmDrafter(this.baseDir, null, null);
    }

    public int start(int preferredPort) throws IOException {
        synchronized (lock) {
            kb.load();
        }
        this.server = bindServer(preferredPort);
        registerRoutes(this.server);
        this.executor = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "qa-web-worker");
            t.setDaemon(true);
            return t;
        });
        this.server.setExecutor(this.executor);
        this.server.start();
        // 시작 시 백그라운드에서 로컬 AI 상태를 1회 미리 감지
        this.executor.submit(() -> cachedEndpoint = drafter.detectEndpoint());
        return this.server.getAddress().getPort();
    }

    public void stop() {
        drafter.stopBundled();
        if (server != null) {
            synchronized (lock) {
                try { kb.save(); } catch (UncheckedIOException ignored) {}
            }
            server.stop(0);
            server = null;
        }
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
    }

    private HttpServer bindServer(int preferredPort) throws IOException {
        if (preferredPort == 0) {
            return HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        }
        for (int p = preferredPort; p < preferredPort + 10; p++) {
            try {
                return HttpServer.create(new InetSocketAddress("127.0.0.1", p), 0);
            } catch (IOException ignored) {
                // 포트가 사용 중이면 다음 포트 시도
            }
        }
        return HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    }

    private void registerRoutes(HttpServer s) {
        s.createContext("/", ex -> handleStatic(ex));
        s.createContext("/api/status", ex -> handleJson(ex, this::apiStatus));
        s.createContext("/api/ask", ex -> handleJson(ex, this::apiAsk));
        s.createContext("/api/learn-alias", ex -> handleJson(ex, this::apiLearnAlias));
        s.createContext("/api/reject-candidates", ex -> handleJson(ex, this::apiRejectCandidates));
        s.createContext("/api/knowledge", ex -> handleJson(ex, this::apiKnowledgeList));
        s.createContext("/api/knowledge/add", ex -> handleJson(ex, this::apiKnowledgeAdd));
        s.createContext("/api/knowledge/delete", ex -> handleJson(ex, this::apiKnowledgeDelete));
        s.createContext("/api/reload", ex -> handleJson(ex, this::apiReload));
        s.createContext("/api/unknown", ex -> handleJson(ex, this::apiUnknownList));
        s.createContext("/api/unknown/draft", ex -> handleJson(ex, this::apiUnknownDraft));
        s.createContext("/api/unknown/approve", ex -> handleJson(ex, this::apiUnknownApprove));
        s.createContext("/api/unknown/discard", ex -> handleJson(ex, this::apiUnknownDiscard));
        s.createContext("/api/unknown/prune", ex -> handleJson(ex, this::apiUnknownPrune));
        s.createContext("/api/llm/stop-bundled", ex -> handleJson(ex, this::apiStopBundled));
        s.createContext("/api/open-file", ex -> handleJson(ex, this::apiOpenFile));
        s.createContext("/api/shutdown", ex -> handleJson(ex, this::apiShutdown));
    }

    // ────────────────────────── 정적 파일 (web/index.html) ──────────────────────────

    private void handleStatic(HttpExchange ex) throws IOException {
        try {
            String path = ex.getRequestURI().getPath();
            if ("/".equals(path) || "/index.html".equals(path)) {
                Path htmlPath = baseDir.resolve("web").resolve("index.html");
                if (!Files.isRegularFile(htmlPath)) {
                    sendText(ex, 404, "text/plain; charset=UTF-8",
                            "web/index.html 파일을 찾지 못했습니다: " + htmlPath);
                    return;
                }
                byte[] bytes = Files.readAllBytes(htmlPath);
                ex.getResponseHeaders().set("Content-Type", "text/html; charset=UTF-8");
                ex.getResponseHeaders().set("Cache-Control", "no-store");
                ex.sendResponseHeaders(200, bytes.length);
                try (OutputStream os = ex.getResponseBody()) {
                    os.write(bytes);
                }
            } else {
                sendText(ex, 404, "text/plain; charset=UTF-8", "Not Found");
            }
        } finally {
            ex.close();
        }
    }

    @FunctionalInterface
    private interface ApiHandler {
        String handle(String body) throws Exception;
    }

    private void handleJson(HttpExchange ex, ApiHandler handler) throws IOException {
        try {
            String body = readRequestBody(ex);
            String json = handler.handle(body);
            sendText(ex, 200, "application/json; charset=UTF-8", json);
        } catch (IllegalArgumentException e) {
            sendText(ex, 400, "application/json; charset=UTF-8",
                    "{\"ok\":false,\"error\":\"" + esc(e.getMessage()) + "\"}");
        } catch (Exception e) {
            sendText(ex, 500, "application/json; charset=UTF-8",
                    "{\"ok\":false,\"error\":\"" + esc(e.getMessage() != null ? e.getMessage() : e.toString()) + "\"}");
        } finally {
            ex.close();
        }
    }

    // ────────────────────────── API 구현 ──────────────────────────

    private String apiStatus(String body) {
        LocalLlmDrafter.EndpointInfo ep = this.cachedEndpoint;
        synchronized (lock) {
            Map<String, Integer> unkCounts = kb.getUnknownCounts();
            int pendingCount = 0;
            int registeredCount = 0;
            for (String q : unkCounts.keySet()) {
                if (kb.exists(kb.normalize(q))) registeredCount++;
                else pendingCount++;
            }

            List<Knowledge> top = kb.getTopFrequent(5);
            StringBuilder sb = new StringBuilder();
            sb.append("{");
            sb.append("\"ok\":true");
            sb.append(",\"kbCount\":").append(kb.size());
            sb.append(",\"pass\":").append(num(kb.getPassThreshold()));
            sb.append(",\"cand\":").append(num(kb.getCandThreshold()));
            sb.append(",\"pendingUnknownCount\":").append(pendingCount);
            sb.append(",\"registeredUnknownCount\":").append(registeredCount);
            sb.append(",\"projectDir\":\"").append(esc(baseDir.toString())).append("\"");
            sb.append(",\"llm\":").append(endpointJson(ep));
            sb.append(",\"bundledAvailable\":").append(drafter.isBundledAvailable());
            sb.append(",\"bundledRunning\":").append(drafter.isBundledRunning());
            String bModel = drafter.getBundledModelLabel();
            sb.append(",\"bundledModel\":").append(bModel == null ? "null" : "\"" + esc(bModel) + "\"");
            sb.append(",\"warnings\":").append(stringArrayJson(kb.getLastWarnings()));
            sb.append(",\"top5\":[");
            for (int i = 0; i < top.size(); i++) {
                if (i > 0) sb.append(",");
                Knowledge k = top.get(i);
                sb.append("{\"question\":\"").append(esc(k.question))
                  .append("\",\"hitCount\":").append(k.hitCount).append("}");
            }
            sb.append("]}");
            return sb.toString();
        }
    }

    private String apiAsk(String body) {
        String input = strField(body, "q");
        if (input == null || input.isBlank() || kb.normalize(input).isEmpty()) {
            throw new IllegalArgumentException("질문 내용을 입력해 주세요.");
        }

        long t0 = System.nanoTime();
        synchronized (lock) {
            SearchResult r = kb.search(input);
            double elapsedMs = (System.nanoTime() - t0) / 1_000_000.0;

            // 1단계: PASS 이상
            if (r.best != null && r.score > 0.0 && r.score >= kb.getPassThreshold()) {
                kb.recordHit(r.best);
                trySaveQuietly();
                return "{\"ok\":true,\"type\":\"PASS\",\"score\":" + num(r.score)
                        + ",\"confidence\":" + Math.round(r.score * 100)
                        + ",\"elapsedMs\":" + num(elapsedMs)
                        + ",\"item\":" + knowledgeJson(r.best) + "}";
            }

            // 2단계: 후보 구간 (CAND <= score < PASS)
            if (r.score >= kb.getCandThreshold() && !r.candidates.isEmpty()) {
                StringBuilder sb = new StringBuilder();
                sb.append("{\"ok\":true,\"type\":\"CAND\",\"score\":").append(num(r.score))
                  .append(",\"confidence\":").append(Math.round(r.score * 100))
                  .append(",\"elapsedMs\":").append(num(elapsedMs))
                  .append(",\"query\":\"").append(esc(input.trim())).append("\"")
                  .append(",\"candidates\":[");
                for (int i = 0; i < r.candidates.size(); i++) {
                    if (i > 0) sb.append(",");
                    Knowledge c = r.candidates.get(i);
                    double cs = r.candidateScores.get(i);
                    sb.append("{\"question\":\"").append(esc(c.question))
                      .append("\",\"answer\":\"").append(esc(c.answer))
                      .append("\",\"score\":").append(num(cs))
                      .append(",\"confidence\":").append(Math.round(cs * 100)).append("}");
                }
                sb.append("]}");
                return sb.toString();
            }

            // 3단계: 미스 -> unknown.txt 기록
            return buildMissJson(input, elapsedMs);
        }
    }

    private String apiLearnAlias(String body) {
        String question = strField(body, "question");
        String alias = strField(body, "alias");
        if (question == null || question.isBlank() || alias == null || alias.isBlank()) {
            throw new IllegalArgumentException("대표 질문과 별칭이 필요합니다.");
        }
        synchronized (lock) {
            String normTarget = kb.normalize(question);
            Knowledge target = null;
            for (Knowledge k : kb.getList()) {
                if (kb.normalize(k.question).equals(normTarget)) {
                    target = k;
                    break;
                }
            }
            if (target == null) {
                throw new IllegalArgumentException("지식을 찾을 수 없습니다: " + question);
            }
            boolean learned = kb.addAlias(target, alias);
            kb.recordHit(target);
            trySaveQuietly();
            return "{\"ok\":true,\"learned\":" + learned
                    + ",\"item\":" + knowledgeJson(target)
                    + ",\"warnings\":" + stringArrayJson(kb.getLastWarnings()) + "}";
        }
    }

    private String apiRejectCandidates(String body) {
        String input = strField(body, "q");
        if (input == null || input.isBlank()) {
            throw new IllegalArgumentException("질문이 비어 있습니다.");
        }
        synchronized (lock) {
            return buildMissJson(input, 0.0);
        }
    }

    private String buildMissJson(String input, double elapsedMs) {
        try { kb.logUnknown(input); } catch (UncheckedIOException ignored) {}
        return "{\"ok\":true,\"type\":\"MISS\",\"score\":0.0,\"elapsedMs\":" + num(elapsedMs)
                + ",\"query\":\"" + esc(input.trim()) + "\"}";
    }

    private String apiKnowledgeList(String body) {
        synchronized (lock) {
            StringBuilder sb = new StringBuilder("{\"ok\":true,\"items\":[");
            List<Knowledge> items = kb.getList();
            for (int i = 0; i < items.size(); i++) {
                if (i > 0) sb.append(",");
                sb.append(knowledgeJson(items.get(i)));
            }
            sb.append("]}");
            return sb.toString();
        }
    }

    private String apiKnowledgeAdd(String body) {
        String q = strField(body, "q");
        String a = PersonalQA.collapse(strField(body, "a"));
        String aliasLine = strField(body, "aliases");
        if (q == null || q.isBlank() || a.isEmpty()) {
            throw new IllegalArgumentException("대표 질문과 답변을 모두 입력해 주세요.");
        }
        List<String> aliases = splitAliases(aliasLine);
        synchronized (lock) {
            if (kb.exists(kb.normalize(q))) {
                throw new IllegalArgumentException("이미 등록된 질문 또는 별칭입니다.");
            }
            boolean added = kb.add(q, a, aliases);
            if (added) {
                kb.save();
                kb.removeUnknown(q);
            }
            return "{\"ok\":true,\"added\":" + added
                    + ",\"kbCount\":" + kb.size()
                    + ",\"warnings\":" + stringArrayJson(kb.getLastWarnings()) + "}";
        }
    }

    private String apiKnowledgeDelete(String body) {
        String q = strField(body, "q");
        if (q == null || q.isBlank()) {
            throw new IllegalArgumentException("삭제할 질문을 지정해 주세요.");
        }
        synchronized (lock) {
            boolean removed = kb.remove(q);
            if (removed) kb.save();
            return "{\"ok\":true,\"removed\":" + removed + ",\"kbCount\":" + kb.size() + "}";
        }
    }

    private String apiReload(String body) {
        synchronized (lock) {
            int added = kb.reloadTxt();
            return "{\"ok\":true,\"kbCount\":" + kb.size()
                    + ",\"added\":" + added
                    + ",\"warnings\":" + stringArrayJson(kb.getLastWarnings()) + "}";
        }
    }

    private String apiUnknownList(String body) {
        LocalLlmDrafter.EndpointInfo ep = drafter.detectEndpoint();
        this.cachedEndpoint = ep;
        synchronized (lock) {
            Map<String, Integer> counts = kb.getUnknownCounts();
            List<Map.Entry<String, Integer>> sorted = new ArrayList<>(counts.entrySet());
            sorted.sort((a, b) -> {
                int cmp = Integer.compare(b.getValue(), a.getValue());
                return cmp != 0 ? cmp : a.getKey().compareTo(b.getKey());
            });

            StringBuilder pendingJson = new StringBuilder("[");
            int pendingIdx = 0;
            int registeredCount = 0;
            for (Map.Entry<String, Integer> e : sorted) {
                if (kb.exists(kb.normalize(e.getKey()))) {
                    registeredCount++;
                } else {
                    if (pendingIdx++ > 0) pendingJson.append(",");
                    pendingJson.append("{\"question\":\"").append(esc(e.getKey()))
                               .append("\",\"count\":").append(e.getValue()).append("}");
                }
            }
            pendingJson.append("]");

            String bModel = drafter.getBundledModelLabel();
            return "{\"ok\":true,\"pending\":" + pendingJson
                    + ",\"registeredCount\":" + registeredCount
                    + ",\"llm\":" + endpointJson(ep)
                    + ",\"bundledAvailable\":" + drafter.isBundledAvailable()
                    + ",\"bundledRunning\":" + drafter.isBundledRunning()
                    + ",\"bundledModel\":" + (bModel == null ? "null" : "\"" + esc(bModel) + "\"") + "}";
        }
    }

    private String apiUnknownDraft(String body) throws IOException {
        String q = strField(body, "q");
        if (q == null || q.isBlank()) {
            throw new IllegalArgumentException("초안을 생성할 질문이 비어 있습니다.");
        }
        // 네트워크 I/O는 lock 바깥에서 실행해 다른 검색 요청을 막지 않는다
        LocalLlmDrafter.DraftResult draft = drafter.generateDraft(q);
        this.cachedEndpoint = drafter.detectEndpoint();
        return "{\"ok\":true"
                + ",\"answer\":\"" + esc(draft.answer) + "\""
                + ",\"aliases\":" + stringArrayJson(draft.aliases)
                + ",\"confidence\":" + draft.confidence
                + ",\"confidenceLabel\":\"" + esc(draft.confidenceLabel()) + "\""
                + ",\"modelName\":\"" + esc(draft.modelName) + "\""
                + ",\"engineName\":\"" + esc(draft.engineName) + "\"}";
    }

    private String apiUnknownApprove(String body) {
        return apiKnowledgeAdd(body);
    }

    private String apiUnknownDiscard(String body) {
        String q = strField(body, "q");
        if (q == null || q.isBlank()) {
            throw new IllegalArgumentException("삭제할 질문이 비어 있습니다.");
        }
        synchronized (lock) {
            boolean removed = kb.removeUnknown(q);
            return "{\"ok\":true,\"removed\":" + removed + "}";
        }
    }

    private String apiUnknownPrune(String body) {
        synchronized (lock) {
            int pruned = kb.pruneRegisteredUnknowns();
            return "{\"ok\":true,\"pruned\":" + pruned + "}";
        }
    }

    private String apiStopBundled(String body) {
        drafter.stopBundled();
        this.cachedEndpoint = drafter.detectEndpoint();
        return "{\"ok\":true,\"bundledRunning\":" + drafter.isBundledRunning() + "}";
    }

    private String apiOpenFile(String body) throws IOException {
        Path p = kb.getTxtPath();
        if (Desktop.isDesktopSupported() && Files.exists(p)) {
            Desktop.getDesktop().open(p.toFile());
            return "{\"ok\":true,\"path\":\"" + esc(p.toAbsolutePath().normalize().toString()) + "\"}";
        }
        throw new IllegalArgumentException("파일을 열 수 없습니다: " + p);
    }

    private String apiShutdown(String body) {
        new Thread(() -> {
            try { Thread.sleep(200); } catch (InterruptedException ignored) {}
            stop();
        }, "qa-web-shutdown").start();
        return "{\"ok\":true}";
    }

    // ────────────────────────── 직렬화 / 파싱 유틸 ──────────────────────────

    private void trySaveQuietly() {
        try { kb.save(); } catch (UncheckedIOException ignored) {}
    }

    private String knowledgeJson(Knowledge k) {
        return "{\"question\":\"" + esc(k.question)
                + "\",\"answer\":\"" + esc(k.answer)
                + "\",\"aliases\":" + stringArrayJson(k.aliases)
                + ",\"hitCount\":" + k.hitCount + "}";
    }

    private String endpointJson(LocalLlmDrafter.EndpointInfo ep) {
        if (ep == null) return "null";
        return "{\"engineName\":\"" + esc(ep.engineName)
                + "\",\"displayName\":\"" + esc(ep.displayName)
                + "\",\"baseUrl\":\"" + esc(ep.baseUrl) + "\"}";
    }

    private String stringArrayJson(List<String> list) {
        StringBuilder sb = new StringBuilder("[");
        if (list != null) {
            for (int i = 0; i < list.size(); i++) {
                if (i > 0) sb.append(",");
                sb.append("\"").append(esc(list.get(i))).append("\"");
            }
        }
        sb.append("]");
        return sb.toString();
    }

    private List<String> splitAliases(String aliasLine) {
        List<String> list = new ArrayList<>();
        if (aliasLine == null || aliasLine.isBlank()) return list;
        for (String a : aliasLine.split("\\|")) {
            if (!a.isBlank()) list.add(a.trim());
        }
        return list;
    }

    private static String strField(String json, String field) {
        return LocalLlmDrafter.extractJsonStringField(json, field);
    }

    private static Double doubleField(String json, String field) {
        if (json == null) return null;
        Pattern p = Pattern.compile("\"" + Pattern.quote(field) + "\"\\s*:\\s*(-?\\d+(?:\\.\\d+)?)");
        Matcher m = p.matcher(json);
        return m.find() ? Double.parseDouble(m.group(1)) : null;
    }

    private static String esc(String s) {
        return LocalLlmDrafter.escapeJson(s);
    }

    private static String num(double d) {
        return String.format(Locale.ROOT, "%.2f", d);
    }

    private static String readRequestBody(HttpExchange ex) throws IOException {
        try (InputStream is = ex.getRequestBody()) {
            return new String(is.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static void sendText(HttpExchange ex, int status, String contentType, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", contentType);
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    // ────────────────────────── 실행 진입점 + Edge 앱 창 자동 오픈 ──────────────────────────

    private static void openAppWindow(String url) {
        // 1순위: Windows Edge 앱 창 모드 (주소창·탭 없는 깔끔한 독립 창)
        String[] edgePaths = {
            "C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe",
            "C:\\Program Files\\Microsoft\\Edge\\Application\\msedge.exe"
        };
        for (String edge : edgePaths) {
            if (Files.isExecutable(Paths.get(edge))) {
                try {
                    new ProcessBuilder(edge, "--app=" + url, "--window-size=1080,720").start();
                    return;
                } catch (IOException ignored) {
                }
            }
        }
        // 2순위: 기본 브라우저
        try {
            if (Desktop.isDesktopSupported()) {
                Desktop.getDesktop().browse(URI.create(url));
            }
        } catch (IOException ignored) {
        }
    }

    private static Path resolveAppBaseDir() {
        String prop = System.getProperty("qa.home");
        if (prop != null && !prop.isBlank()) {
            return Paths.get(prop).toAbsolutePath().normalize();
        }
        // jpackage 로 만든 PersonalQA.exe 로 실행된 경우, .exe 가 있는 폴더를 기준으로 사용
        Optional<String> cmd = ProcessHandle.current().info().command();
        if (cmd.isPresent()) {
            Path exe = Paths.get(cmd.get()).toAbsolutePath().normalize();
            String exeName = exe.getFileName().toString().toLowerCase(Locale.ROOT);
            if (!exeName.equals("java.exe") && !exeName.equals("javaw.exe")
                    && !exeName.equals("java") && exe.getParent() != null) {
                Path exeDir = exe.getParent();
                if (Files.isDirectory(exeDir.resolve("web"))
                        || Files.isRegularFile(exeDir.resolve("knowledge.txt"))) {
                    return exeDir;
                }
            }
        }
        return Paths.get(".").toAbsolutePath().normalize();
    }

    public static void main(String[] args) throws IOException {
        boolean noBrowser = false;
        int port = DEFAULT_PORT;
        for (String arg : args) {
            if ("--no-browser".equals(arg)) noBrowser = true;
            else if (arg.startsWith("--port=")) port = Integer.parseInt(arg.substring(7));
        }

        Path appBase = resolveAppBaseDir();
        WebServer ws = new WebServer(appBase);
        int actualPort = ws.start(port);
        String url = "http://127.0.0.1:" + actualPort;

        System.out.println("==========================================");
        System.out.println("  오프라인 개념 Q&A — 로컬 웹 UI 실행됨");
        System.out.println("  주소: " + url);
        System.out.println("  (종료하려면 웹 화면 좌측 하단 '종료' 버튼 또는 Ctrl+C)");
        System.out.println("==========================================");

        Runtime.getRuntime().addShutdownHook(new Thread(ws::stop));
        if (!noBrowser) {
            openAppWindow(url);
        }
    }
}
