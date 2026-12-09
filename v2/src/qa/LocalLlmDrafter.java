package qa;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;

/**
 * 로컬 AI 추론 서버(Strata / Ollama / 내장 소형 AI)와 Java 21 내장 HttpClient로 통신해
 * unknown.txt 질문의 답변 초안과 별칭 후보를 생성한다. (외부 라이브러리 0개, 토큰 0원)
 *
 * URL 탐색 우선순위:
 *   1. LLM_BASE_URL / OPENAI_BASE_URL / OLLAMA_HOST 환경변수
 *   2. Strata 기본 주소 (http://127.0.0.1:8080/v1) -> Ollama 기본 주소 (http://127.0.0.1:11434)
 *   3. 내장 소형 AI (llm/llama-server.exe + *.gguf)
 */
public class LocalLlmDrafter {
    public static final String DEFAULT_STRATA_URL = "http://127.0.0.1:8080";
    public static final String DEFAULT_OLLAMA_URL = "http://127.0.0.1:11434";

    /** 감지된 로컬 AI 서버 정보 */
    public static class EndpointInfo {
        public final String engineName;       // "Strata", "OpenAI 호환 로컬", "Ollama"
        public final String baseUrl;
        public final String modelId;          // API 호출용 실제 model id
        public final String displayName;      // 화면 표시용 모델명
        public final boolean openAiCompat;

        public EndpointInfo(String engineName, String baseUrl, String modelId,
                            String displayName, boolean openAiCompat) {
            this.engineName = engineName;
            this.baseUrl = baseUrl;
            this.modelId = modelId;
            this.displayName = (displayName != null && !displayName.isBlank()) ? displayName : modelId;
            this.openAiCompat = openAiCompat;
        }
    }

    /** 로컬 AI가 생성한 미검증 초안 결과 */
    public static class DraftResult {
        public final String answer;
        public final List<String> aliases;
        public final int confidence;          // 0~100 (AI 자체 추정, 미근거 상한 적용)
        public final String modelName;
        public final String engineName;

        public DraftResult(String answer, List<String> aliases, int confidence,
                           String modelName, String engineName) {
            this.answer = answer;
            this.aliases = aliases != null ? aliases : new ArrayList<>();
            this.confidence = Math.max(0, Math.min(100, confidence));
            this.modelName = modelName;
            this.engineName = engineName;
        }

        public String confidenceLabel() {
            if (confidence >= 80) return "높음";
            if (confidence >= 55) return "보통";
            return "낮음 — 직접 확인 권장";
        }
    }

    private final String fixedUrl;
    private final String preferredModel;
    private final BundledLlmManager bundled;
    private final HttpClient http;

    public LocalLlmDrafter() {
        this(Paths.get("."), null, null);
    }

    public LocalLlmDrafter(String baseUrl, String preferredModel) {
        this(null, normalizeUrl(baseUrl), preferredModel);
    }

    public LocalLlmDrafter(Path baseDir, String fixedUrl, String preferredModel) {
        this.fixedUrl = fixedUrl;
        this.preferredModel = preferredModel;
        this.bundled = (baseDir != null && fixedUrl == null) ? new BundledLlmManager(baseDir) : null;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(2))
                .build();
    }

    public boolean isBundledAvailable() {
        return bundled != null && bundled.isInstalled();
    }

    public boolean isBundledRunning() {
        return bundled != null && bundled.isRunning();
    }

    public String getBundledModelLabel() {
        return bundled == null ? null : bundled.getInstalledModelLabel();
    }

    public void stopBundled() {
        if (bundled != null) bundled.stop();
    }

    private List<String> buildCandidateUrls() {
        if (fixedUrl != null && !fixedUrl.isBlank()) {
            return List.of(fixedUrl);
        }
        List<String> urls = new ArrayList<>();
        addUnique(urls, normalizeEnv("LLM_BASE_URL"));
        addUnique(urls, normalizeEnv("OPENAI_BASE_URL"));
        addUnique(urls, normalizeEnv("OLLAMA_HOST"));
        addUnique(urls, DEFAULT_STRATA_URL);
        addUnique(urls, DEFAULT_OLLAMA_URL);
        return urls;
    }

    private static String normalizeEnv(String envName) {
        String val = System.getenv(envName);
        return (val == null || val.isBlank()) ? null : normalizeUrl(val);
    }

    private static void addUnique(List<String> list, String url) {
        if (url != null && !url.isBlank() && !list.contains(url)) {
            list.add(url);
        }
    }

    static String normalizeUrl(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.isEmpty()) return "";
        if (!s.startsWith("http://") && !s.startsWith("https://")) {
            s = "http://" + s;
        }
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    /**
     * 실행 중인 로컬 AI 서버(환경변수 -> Strata :8080 -> Ollama :11434 -> 내장 AI)를 자동 감지한다.
     */
    public EndpointInfo detectEndpoint() {
        for (String url : buildCandidateUrls()) {
            if (!isPortReachable(url, 300)) continue;

            EndpointInfo openAi = probeOpenAiCompat(url);
            if (openAi != null) return openAi;

            EndpointInfo ollama = probeOllama(url);
            if (ollama != null) return ollama;
        }
        if (bundled != null && bundled.isRunning()) {
            try {
                return bundled.ensureRunning();
            } catch (IOException ignored) {
            }
        }
        return null;
    }

    private static boolean isPortReachable(String url, int timeoutMs) {
        try {
            URI uri = URI.create(url);
            String host = uri.getHost();
            if (host == null) return false;
            int port = uri.getPort();
            if (port < 0) port = "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
            try (java.net.Socket s = new java.net.Socket()) {
                s.connect(new java.net.InetSocketAddress(host, port), timeoutMs);
                return true;
            }
        } catch (Exception e) {
            return false;
        }
    }

    /** 하위 호환용: 감지된 모델명만 반환 (없으면 null) */
    public String detectModel() {
        EndpointInfo info = detectEndpoint();
        return info == null ? null : info.modelId;
    }

    private EndpointInfo probeOpenAiCompat(String url) {
        String modelsUrl = url.endsWith("/v1") ? url + "/models" : url + "/v1/models";
        String apiBase = url.endsWith("/v1") ? url : url + "/v1";
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(modelsUrl))
                    .timeout(Duration.ofSeconds(2))
                    .header("Authorization", "Bearer not-needed")
                    .GET()
                    .build();
            HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (res.statusCode() != 200) return null;

            String body = res.body();
            List<String> models = extractJsonStringFields(body, "id");
            String picked = pickChatModel(models);
            if (picked == null) return null;

            boolean isStrata = body.toLowerCase(Locale.ROOT).contains("\"strata\"") || url.contains(":8080");
            String engine = isStrata ? "Strata" : "OpenAI 호환 로컬";
            String label = extractJsonStringField(body, "label");
            return new EndpointInfo(engine, apiBase, picked, label, true);
        } catch (IOException | InterruptedException | IllegalArgumentException e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            return null;
        }
    }

    private EndpointInfo probeOllama(String url) {
        String base = url.endsWith("/v1") ? url.substring(0, url.length() - 3) : url;
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(base + "/api/tags"))
                    .timeout(Duration.ofSeconds(2))
                    .GET()
                    .build();
            HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (res.statusCode() != 200) return null;

            List<String> models = extractJsonStringFields(res.body(), "name");
            String picked = pickChatModel(models);
            if (picked == null) return null;

            return new EndpointInfo("Ollama", base, picked, picked, false);
        } catch (IOException | InterruptedException | IllegalArgumentException e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            return null;
        }
    }

    private String pickChatModel(List<String> models) {
        if (models == null || models.isEmpty()) return null;
        if (preferredModel != null && !preferredModel.isBlank()) {
            for (String m : models) {
                if (m.equalsIgnoreCase(preferredModel) || m.startsWith(preferredModel + ":")) {
                    return m;
                }
            }
        }
        for (String m : models) {
            String lower = m.toLowerCase(Locale.ROOT);
            if (!lower.contains("embed") && !lower.contains("nomic") && !lower.contains("bge")) {
                return m;
            }
        }
        return models.get(0);
    }

    public DraftResult generateDraft(String question) throws IOException {
        return generateDraft(question, null);
    }

    public DraftResult generateDraft(String question, EndpointInfo cachedEndpoint) throws IOException {
        EndpointInfo ep = cachedEndpoint != null ? cachedEndpoint : detectEndpoint();
        if (ep == null && isBundledAvailable()) {
            ep = bundled.ensureRunning();
        }
        if (ep == null) {
            throw new IOException("실행 중인 로컬 AI나 내장 모델(llm/)을 찾지 못했습니다.");
        }

        String prompt = buildPrompt(question);
        String rawText = ep.openAiCompat
                ? callOpenAiChat(ep, prompt)
                : callOllamaGenerate(ep, prompt);

        if (rawText == null || rawText.isBlank()) {
            throw new IOException(ep.engineName + " 응답에서 생성 텍스트를 찾지 못했습니다.");
        }
        return parseDraftResponse(rawText, ep.displayName, ep.engineName);
    }

    private String callOpenAiChat(EndpointInfo ep, String prompt) throws IOException {
        String body = "{\"model\":\"" + escapeJson(ep.modelId)
                + "\",\"messages\":[{\"role\":\"user\",\"content\":\"" + escapeJson(prompt) + "\"}]"
                + ",\"temperature\":0.2,\"stream\":false}";
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(ep.baseUrl + "/chat/completions"))
                    .timeout(Duration.ofSeconds(120))
                    .header("Content-Type", "application/json; charset=UTF-8")
                    .header("Authorization", "Bearer not-needed")
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (res.statusCode() != 200) {
                throw new IOException(ep.engineName + " 응답 오류 (HTTP " + res.statusCode() + ")");
            }
            String content = extractJsonStringField(res.body(), "content");
            if (content == null || content.isBlank()) {
                content = extractJsonStringField(res.body(), "text");
            }
            return content;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("로컬 AI 요청이 중단되었습니다.", e);
        }
    }

    private String callOllamaGenerate(EndpointInfo ep, String prompt) throws IOException {
        String body = "{\"model\":\"" + escapeJson(ep.modelId)
                + "\",\"prompt\":\"" + escapeJson(prompt)
                + "\",\"stream\":false}";
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(ep.baseUrl + "/api/generate"))
                    .timeout(Duration.ofSeconds(120))
                    .header("Content-Type", "application/json; charset=UTF-8")
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (res.statusCode() != 200) {
                throw new IOException("Ollama 응답 오류 (HTTP " + res.statusCode() + ")");
            }
            return extractJsonStringField(res.body(), "response");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("로컬 AI 요청이 중단되었습니다.", e);
        }
    }

    static String buildPrompt(String question) {
        StringBuilder sb = new StringBuilder();
        sb.append("너는 오프라인 개인 개념 Q&A 사전의 초안 작성기다.\n");
        sb.append("반드시 한국어로 작성하고, 아래 출력 형식을 정확히 지켜라.\n");
        sb.append("모르거나 애매한 용어·외래어라면 절대 추측해서 지어내지 말고 \"확실하지 않아 직접 확인이 필요합니다.\"라고만 적어라.\n\n");
        sb.append("[출력 형식]\n");
        sb.append("답변: 핵심만 2~3문장으로 간결하게 한 줄로 작성 (@@@ 와 | 문자는 절대 쓰지 말 것)\n");
        sb.append("별칭: 같은 뜻의 짧은 질문 표현 3개를 | 로 구분해 한 줄로 작성\n");
        sb.append("신뢰도: 이 답변의 정확성에 대한 자체 추정 점수 (0~100 숫자% 형태, 예: 85%)\n\n");
        sb.append("질문: ").append(question == null ? "" : question.trim()).append("\n");
        return sb.toString();
    }

    private static final int SMALL_MODEL_CAP = 45;
    private static final int EXTERNAL_MODEL_CAP = 75;

    static boolean isSmallModel(String engineName, String modelName) {
        if ("내장 AI".equals(engineName)) return true;
        if (modelName == null) return false;
        String lower = modelName.toLowerCase(Locale.ROOT);
        return java.util.regex.Pattern.compile("(^|[^0-9.])(0\\.5|1(\\.5)?|2|3)b([^a-z0-9]|$)").matcher(lower).find();
    }

    static DraftResult parseDraftResponse(String rawText, String modelName, String engineName) {
        // 추론 모델(Qwen3 등)의 <think>...</think> 블록 제거
        String cleaned = rawText.replaceAll("(?s)<think>.*?</think>", "").trim();

        StringBuilder answerBuf = new StringBuilder();
        List<String> aliases = new ArrayList<>();
        int parsedConfidence = -1;
        boolean inAnswer = false;

        for (String rawLine : cleaned.split("\\r?\\n")) {
            String line = rawLine.trim().replaceAll("^\\*\\*|\\*\\*$", "").trim();
            if (line.isEmpty()) continue;

            String stripped = line.replaceFirst("^\\*\\*", "").replaceFirst("\\*\\*:", ":");
            if (stripped.startsWith("답변:") || stripped.startsWith("답변 :")) {
                inAnswer = true;
                String part = stripped.substring(stripped.indexOf(':') + 1).trim();
                if (!part.isEmpty()) {
                    if (answerBuf.length() > 0) answerBuf.append(' ');
                    answerBuf.append(part);
                }
            } else if (stripped.startsWith("별칭:") || stripped.startsWith("별칭 :")) {
                inAnswer = false;
                String part = stripped.substring(stripped.indexOf(':') + 1).trim();
                String delimiter = part.contains("|") ? "\\|" : ",";
                for (String a : part.split(delimiter)) {
                    String candidate = a.replace("@@@", " ").replace("|", " ").trim();
                    if (!candidate.isEmpty() && aliases.size() < 5 && !aliases.contains(candidate)) {
                        aliases.add(candidate);
                    }
                }
            } else if (stripped.startsWith("신뢰도:") || stripped.startsWith("신뢰도 :")) {
                inAnswer = false;
                String part = stripped.substring(stripped.indexOf(':') + 1).trim();
                parsedConfidence = extractFirstPercent(part);
            } else if (inAnswer) {
                if (answerBuf.length() > 0) answerBuf.append(' ');
                answerBuf.append(stripped);
            }
        }

        String finalAnswer = answerBuf.length() > 0 ? answerBuf.toString() : cleaned;
        finalAnswer = finalAnswer.replace("@@@", " ")
                .replace("|", " ")
                .replaceAll("\\s+", " ")
                .trim();

        int confidence = parsedConfidence >= 0 ? parsedConfidence : 60;
        int cap = isSmallModel(engineName, modelName) ? SMALL_MODEL_CAP : EXTERNAL_MODEL_CAP;
        confidence = Math.min(confidence, cap);
        if (finalAnswer.contains("확실하지 않아") || finalAnswer.contains("직접 확인")) {
            confidence = Math.min(confidence, 35);
        }

        return new DraftResult(finalAnswer, aliases, confidence, modelName, engineName);
    }

    private static int extractFirstPercent(String text) {
        if (text == null) return -1;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d{1,3})").matcher(text);
        if (m.find()) {
            return Math.max(0, Math.min(100, Integer.parseInt(m.group(1))));
        }
        if (text.contains("높음")) return 85;
        if (text.contains("보통")) return 65;
        if (text.contains("낮음")) return 35;
        return -1;
    }

    // ────────────────────────── 경량 JSON 유틸 (외부 라이브러리 0개) ──────────────────────────

    static String escapeJson(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\\': sb.append("\\\\"); break;
                case '"':  sb.append("\\\""); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                case '\b': sb.append("\\b"); break;
                case '\f': sb.append("\\f"); break;
                default:
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
            }
        }
        return sb.toString();
    }

    static List<String> extractJsonStringFields(String json, String fieldName) {
        List<String> values = new ArrayList<>();
        if (json == null || json.isEmpty() || fieldName == null) return values;
        int pos = 0;
        String key = "\"" + fieldName + "\"";
        while ((pos = json.indexOf(key, pos)) >= 0) {
            pos += key.length();
            int colon = skipWhitespace(json, pos);
            if (colon >= json.length() || json.charAt(colon) != ':') continue;
            int quote = skipWhitespace(json, colon + 1);
            if (quote >= json.length() || json.charAt(quote) != '"') continue;
            String val = readJsonString(json, quote);
            if (val != null && !val.isBlank() && !values.contains(val)) {
                values.add(val);
            }
            pos = quote + 1;
        }
        return values;
    }

    static String extractJsonStringField(String json, String fieldName) {
        if (json == null || fieldName == null) return null;
        String key = "\"" + fieldName + "\"";
        int pos = 0;
        while ((pos = json.indexOf(key, pos)) >= 0) {
            pos += key.length();
            int colon = skipWhitespace(json, pos);
            if (colon >= json.length() || json.charAt(colon) != ':') continue;
            int quote = skipWhitespace(json, colon + 1);
            if (quote >= json.length() || json.charAt(quote) != '"') continue;
            return readJsonString(json, quote);
        }
        return null;
    }

    private static int skipWhitespace(String s, int idx) {
        while (idx < s.length() && Character.isWhitespace(s.charAt(idx))) idx++;
        return idx;
    }

    private static String readJsonString(String json, int openQuoteIdx) {
        StringBuilder sb = new StringBuilder();
        int i = openQuoteIdx + 1;
        while (i < json.length()) {
            char c = json.charAt(i++);
            if (c == '"') return sb.toString();
            if (c == '\\' && i < json.length()) {
                char esc = json.charAt(i++);
                switch (esc) {
                    case '"':  sb.append('"'); break;
                    case '\\': sb.append('\\'); break;
                    case '/':  sb.append('/'); break;
                    case 'n':  sb.append('\n'); break;
                    case 'r':  sb.append('\r'); break;
                    case 't':  sb.append('\t'); break;
                    case 'b':  sb.append('\b'); break;
                    case 'f':  sb.append('\f'); break;
                    case 'u':
                        if (i + 4 <= json.length()) {
                            String hex = json.substring(i, i + 4);
                            try {
                                sb.append((char) Integer.parseInt(hex, 16));
                                i += 4;
                            } catch (NumberFormatException ignored) {
                                sb.append("\\u");
                            }
                        }
                        break;
                    default:
                        sb.append(esc);
                        break;
                }
            } else {
                sb.append(c);
            }
        }
        return null;
    }
}
