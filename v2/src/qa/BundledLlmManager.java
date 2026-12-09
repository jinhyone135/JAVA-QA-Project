package qa;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 프로젝트 폴더(llm/)에 내장된 llama-server.exe + 초소형 GGUF 모델을
 * 필요할 때만 지연 실행(Lazy Start)하고 종료 시 깨끗하게 정리하는 관리자.
 *
 * - 평소 0.001초 검색 시에는 실행하지 않아 RAM 0MB 유지
 * - 외부 Strata/Ollama가 없을 때 [초안 생성] 요청이 오면 자동 기동 (토큰 0원, 완전 오프라인)
 */
public class BundledLlmManager {
    private final Path baseDir;
    private final Path llmDir;
    private final HttpClient http;

    private Process process;
    private int activePort = -1;
    private LocalLlmDrafter.EndpointInfo activeEndpoint;
    private boolean hookRegistered = false;

    public BundledLlmManager(Path baseDir) {
        this.baseDir = baseDir.toAbsolutePath().normalize();
        this.llmDir = this.baseDir.resolve("llm");
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(1))
                .build();
    }

    public Path getLlmDir() {
        return llmDir;
    }

    /** llm/llama-server.exe 경로 반환 (없으면 null) */
    public Path findServerExe() {
        Path p = llmDir.resolve("llama-server.exe");
        return Files.isRegularFile(p) ? p : null;
    }

    /** llm/ 폴더(또는 프로젝트 루트)에서 첫 번째 비어 있지 않은 *.gguf 모델 파일을 찾는다. */
    public Path findModelFile() {
        Path found = findGgufInDir(llmDir);
        if (found != null) return found;
        return findGgufInDir(baseDir);
    }

    private Path findGgufInDir(Path dir) {
        if (dir == null || !Files.isDirectory(dir)) return null;
        List<Path> candidates = new ArrayList<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir, "*.gguf")) {
            for (Path p : ds) {
                if (Files.isRegularFile(p) && Files.size(p) > 0) {
                    candidates.add(p);
                }
            }
        } catch (IOException ignored) {
            return null;
        }
        if (candidates.isEmpty()) return null;
        candidates.sort(Comparator.comparing(p -> p.getFileName().toString()));
        return candidates.get(0);
    }

    /** 내장 엔진(llama-server.exe)과 모델(*.gguf)이 모두 준비되어 있는지 여부 */
    public boolean isInstalled() {
        return findServerExe() != null && findModelFile() != null;
    }

    /** 현재 내장 서버 프로세스가 살아 있는지 여부 */
    public synchronized boolean isRunning() {
        return process != null && process.isAlive() && activeEndpoint != null;
    }

    /** 화면 표시용 내장 모델 이름 (예: qwen2.5-1.5b-instruct-q4_k_m) */
    public String getInstalledModelLabel() {
        Path model = findModelFile();
        if (model == null) return null;
        String name = model.getFileName().toString();
        if (name.toLowerCase().endsWith(".gguf")) {
            name = name.substring(0, name.length() - 5);
        }
        return name;
    }

    /**
     * 내장 llama-server.exe가 실행 중이 아니면 자동으로 기동하고
     * /health 가 준비될 때까지 기다린 뒤 EndpointInfo 를 반환한다.
     */
    public synchronized LocalLlmDrafter.EndpointInfo ensureRunning() throws IOException {
        if (isRunning() && isHealthy(activePort)) {
            return activeEndpoint;
        }
        stop();

        Path exe = findServerExe();
        Path model = findModelFile();
        if (exe == null || model == null) {
            throw new IOException("내장 소형 AI 파일(llm/llama-server.exe 및 *.gguf)이 없습니다.");
        }

        int port = allocateFreePort();
        int threads = Math.max(2, Math.min(8, Runtime.getRuntime().availableProcessors() / 2));

        ProcessBuilder pb = new ProcessBuilder(
                exe.toAbsolutePath().toString(),
                "-m", model.toAbsolutePath().toString(),
                "--host", "127.0.0.1",
                "--port", String.valueOf(port),
                "-c", "2048",
                "-t", String.valueOf(threads),
                "--no-webui"
        );
        pb.directory(exe.getParent().toFile());
        pb.redirectOutput(ProcessBuilder.Redirect.DISCARD);
        pb.redirectError(ProcessBuilder.Redirect.DISCARD);

        this.process = pb.start();
        this.activePort = port;
        if (!hookRegistered) {
            hookRegistered = true;
            Runtime.getRuntime().addShutdownHook(new Thread(this::stop, "qa-bundled-llm-shutdown"));
        }

        // 최대 45초간 /health 준비 대기 (보통 1.5B CPU는 1~4초 소요)
        long deadline = System.currentTimeMillis() + 45_000L;
        while (System.currentTimeMillis() < deadline) {
            if (!process.isAlive()) {
                int code = process.exitValue();
                stop();
                throw new IOException("내장 AI 서버가 비정상 종료되었습니다 (exit code " + code + ")");
            }
            if (isHealthy(port)) {
                String label = getInstalledModelLabel();
                this.activeEndpoint = new LocalLlmDrafter.EndpointInfo(
                        "내장 AI",
                        "http://127.0.0.1:" + port + "/v1",
                        label,
                        label + " (내장 · CPU)",
                        true
                );
                return this.activeEndpoint;
            }
            try {
                Thread.sleep(250);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                stop();
                throw new IOException("내장 AI 기동 대기 중 중단되었습니다.", e);
            }
        }

        stop();
        throw new IOException("내장 AI 서버 기동 시간이 초과되었습니다.");
    }

    /** 내장 AI 서버를 즉시 종료하고 RAM을 반환한다. */
    public synchronized void stop() {
        if (process != null) {
            try {
                process.destroy();
                if (!process.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)) {
                    process.destroyForcibly();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                process.destroyForcibly();
            } finally {
                process = null;
            }
        }
        activePort = -1;
        activeEndpoint = null;
    }

    private boolean isHealthy(int port) {
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + port + "/health"))
                    .timeout(Duration.ofMillis(600))
                    .GET()
                    .build();
            HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return res.statusCode() == 200;
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            return false;
        }
    }

    private int allocateFreePort() throws IOException {
        try (ServerSocket ss = new ServerSocket()) {
            ss.bind(new InetSocketAddress("127.0.0.1", 0));
            return ss.getLocalPort();
        }
    }
}
