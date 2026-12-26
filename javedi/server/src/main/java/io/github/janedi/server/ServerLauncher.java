package io.github.janedi.server;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/** Launches the Java test console for the Web editor and native runtime. */
public class ServerLauncher {
    private static final int DEFAULT_PORT = 8080;
    private static final String EDITOR_URL = "http://127.0.0.1:5175/";
    private static final Path DEFAULT_EXAMPLES = Path.of("sourse", "gandi3-main", "examples");
    private static final Path DEFAULT_NATIVE_JAR = Path.of("lwjgl3", "build", "libs", "javedi-1.0.0.jar");

    public static void main(String[] args) throws IOException {
        int port = Integer.parseInt(System.getenv().getOrDefault("PORT", String.valueOf(DEFAULT_PORT)));
        Path examples = Path.of(System.getenv().getOrDefault("JAVEDI_EXAMPLES", DEFAULT_EXAMPLES.toString()));
        Path nativeJar = Path.of(System.getenv().getOrDefault("JAVEDI_NATIVE_JAR", DEFAULT_NATIVE_JAR.toString()));

        HttpServer server = HttpServer.create(new InetSocketAddress(port), 0);
        server.createContext("/", exchange -> sendHtml(exchange, dashboard(examples, nativeJar)));
        server.createContext("/health", exchange -> sendJson(exchange, "{\"status\":\"ok\",\"service\":\"javedi-test-console\"}"));
        server.createContext("/api/projects", exchange -> sendJson(exchange, projectsJson(examples)));
        server.createContext("/api/runtime", exchange -> sendJson(exchange, runtimeJson(nativeJar)));
        server.start();
        System.out.println("javedi test console: http://127.0.0.1:" + port + "/");
    }

    private static String dashboard(Path examples, Path nativeJar) {
        String projectRows = listProjects(examples).stream()
            .map(project -> "<tr><td>" + escape(project) + "</td><td><code>" + escape(examples.resolve(project).toString())
                + "</code></td><td><button onclick=\"copyPath('" + escapeJs(examples.resolve(project).toString())
                + "')\">复制路径</button></td></tr>")
            .reduce("", String::concat);
        String jarStatus = Files.isRegularFile(nativeJar) ? "可用" : "未找到";
        String jarClass = Files.isRegularFile(nativeJar) ? "ok" : "warn";
        return """
            <!doctype html>
            <html lang="zh-CN">
            <head>
              <meta charset="UTF-8">
              <meta name="viewport" content="width=device-width, initial-scale=1">
              <title>javedi 测试版</title>
              <style>
                :root { color-scheme: light; font-family: Inter, system-ui, sans-serif; color: #20252b; background: #eef2f5; }
                body { margin: 0; padding: 36px; }
                main { max-width: 1080px; margin: auto; }
                header, section { background: #fff; border: 1px solid #d9e0e6; border-radius: 14px; padding: 24px; margin-bottom: 18px; }
                h1 { margin: 0 0 8px; font-size: 28px; } h2 { font-size: 18px; margin: 0 0 14px; }
                p { line-height: 1.6; color: #58636f; } .grid { display: grid; grid-template-columns: repeat(3, 1fr); gap: 12px; }
                .card { padding: 16px; border-radius: 10px; background: #f5f8fa; border: 1px solid #e3e9ed; }
                .label { color: #697784; font-size: 13px; } .value { margin-top: 7px; font-weight: 600; font-size: 17px; }
                .ok { color: #147a52; } .warn { color: #ad6500; }
                a, button { display: inline-block; border: 0; border-radius: 8px; padding: 10px 14px; font-size: 14px; cursor: pointer; text-decoration: none; }
                a.primary { color: #fff; background: #1769aa; } a.secondary, button { color: #244152; background: #e7eef3; }
                table { width: 100%; border-collapse: collapse; } th, td { text-align: left; padding: 11px 8px; border-bottom: 1px solid #e7ecef; vertical-align: top; }
                th { color: #58636f; font-size: 13px; } code { font-size: 12px; color: #58636f; word-break: break-all; }
                .actions { display: flex; gap: 10px; flex-wrap: wrap; margin-top: 18px; }
                @media (max-width: 720px) { body { padding: 16px; } .grid { grid-template-columns: 1fr; } }
              </style>
            </head>
            <body>
              <main>
                <header>
                  <h1>javedi 测试版</h1>
                  <p>先验证 Web 编辑器、Java 服务和原生运行时之间的连接。当前版本保留 Gandi 3 原有积木界面，Java 端提供测试控制台。</p>
                  <div class="actions">
                    <a class="primary" href="%EDITOR_URL%" target="_blank">打开 Gandi Web 编辑器</a>
                    <a class="secondary" href="/health" target="_blank">查看服务健康状态</a>
                    <a class="secondary" href="/api/runtime" target="_blank">查看运行时信息</a>
                  </div>
                </header>
                <section>
                  <h2>运行状态</h2>
                  <div class="grid">
                    <div class="card"><div class="label">Java 测试服务</div><div class="value ok">运行中</div></div>
                    <div class="card"><div class="label">原生运行 JAR</div><div class="value %JAR_CLASS%">%JAR_STATUS%</div></div>
                    <div class="card"><div class="label">Web 编辑器</div><div class="value">5175 端口</div></div>
                  </div>
                </section>
                <section>
                  <h2>示例 SB3 项目</h2>
                  <p>在 Web 编辑器里完成积木编辑后，可以把项目导出为 SB3，再交给 Java 原生运行时测试。</p>
                  <table><thead><tr><th>项目</th><th>本地路径</th><th>操作</th></tr></thead><tbody>%PROJECT_ROWS%</tbody></table>
                </section>
                <section>
                  <h2>下一步测试命令</h2>
                  <p>将导出的文件保存为 <code>project.sb3</code> 后，在项目根目录运行：</p>
                  <p><code>java -jar %NATIVE_JAR% project.sb3 --state</code></p>
                  <p>只跑逻辑、不打开窗口时使用：</p>
                  <p><code>java -jar %NATIVE_JAR% project.sb3 --headless --frames 120 --state</code></p>
                </section>
              </main>
              <script>
                async function copyPath(path) {
                  await navigator.clipboard.writeText(path);
                  alert('路径已复制');
                }
              </script>
            </body>
            </html>
            """.replace("%EDITOR_URL%", EDITOR_URL)
            .replace("%JAR_CLASS%", jarClass)
            .replace("%JAR_STATUS%", jarStatus)
            .replace("%PROJECT_ROWS%", projectRows)
            .replace("%NATIVE_JAR%", escapeHtml(nativeJar.toString()));
    }

    private static List<String> listProjects(Path examples) {
        if (!Files.isDirectory(examples)) return List.of();
        try (Stream<Path> paths = Files.walk(examples)) {
            return paths.filter(Files::isRegularFile)
                .filter(path -> path.getFileName().toString().endsWith(".sb3"))
                .map(path -> examples.relativize(path).toString())
                .sorted(Comparator.naturalOrder())
                .toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    private static String projectsJson(Path examples) {
        String projects = listProjects(examples).stream()
            .map(project -> "\"" + escapeJson(project) + "\"")
            .reduce((left, right) -> left + "," + right)
            .orElse("");
        return "{\"examples\":\"" + escapeJson(examples.toString()) + "\",\"projects\":[" + projects + "]}";
    }

    private static String runtimeJson(Path nativeJar) {
        return "{\"java\":\"" + escapeJson(System.getProperty("java.version"))
            + "\",\"nativeJar\":\"" + escapeJson(nativeJar.toString())
            + "\",\"nativeJarPresent\":" + Files.isRegularFile(nativeJar) + "}";
    }

    private static void sendHtml(HttpExchange exchange, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
        exchange.sendResponseHeaders(200, bytes.length);
        try (var output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }

    private static void sendJson(HttpExchange exchange, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(200, bytes.length);
        try (var output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }

    private static String escape(String value) {
        return escapeHtml(value);
    }

    private static String escapeHtml(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            .replace("\"", "&quot;").replace("'", "&#39;");
    }

    private static String escapeJs(String value) {
        return value.replace("\\", "\\\\").replace("'", "\\'").replace("\n", "\\n");
    }

    private static String escapeJson(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n");
    }
}
