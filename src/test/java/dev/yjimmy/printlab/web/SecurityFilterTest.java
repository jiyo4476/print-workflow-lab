package dev.yjimmy.printlab.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.Assert.assertEquals;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * The filter in front of every request: only allowed Host names are answered (DNS rebinding), and
 * every response forbids framing and content sniffing. Requests go over a raw socket, because
 * Java's HTTP client won't send a Host header of the caller's choosing.
 */
public class SecurityFilterTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private TomcatTestServer server;
    private int port;

    /** A JSON endpoint that answers GET and POST with {"ok": true}. */
    public static final class EchoServlet extends JsonServlet {
        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
            writeJson(resp, 200, Map.of("ok", true));
        }

        @Override
        protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
            writeJson(resp, 200, Map.of("ok", true));
        }
    }

    @Before
    public void startServer() throws Exception {
        Path root = folder.getRoot().toPath();
        Files.writeString(root.resolve("index.html"), "<!DOCTYPE html><title>dashboard</title>");
        server = new TomcatTestServer(root)
                .filter("security", new SecurityFilter(Set.of("printlab.example")), "/*")
                .servlet("echo", new EchoServlet(), "/api/echo")
                .servlet("health", new HealthServlet(), "/api/health")
                .staticFiles()
                .start();
        port = server.uri("/").getPort();
    }

    @After
    public void stopServer() throws Exception {
        server.close();
    }

    @Test
    public void requestsNamingAnotherHostAreRefusedOnEveryPath() throws Exception {
        String evil = "evil.example:" + port;
        for (String path : new String[] {"/api/echo", "/api/health", "/index.html", "/nope"}) {
            Raw response = send("GET", path, evil);
            assertEquals("GET " + path, 421, response.status);
        }
        Raw post = send("POST", "/api/echo", evil);
        assertEquals("POST", 421, post.status);
        assertThat(post.header("content-type")).startsWith("application/json");
        assertThat(post.body).contains("\"status\":421").contains("PRINTLAB_ALLOWED_HOSTS");
        assertThat(send("GET", "/index.html", evil).body).doesNotContain("dashboard");
    }

    @Test
    public void localNamesAndConfiguredHostsAreAnsweredOnAnyPort() throws Exception {
        for (String host : new String[] {"localhost:" + port, "LocalHost", "127.0.0.1:" + port,
                "[::1]:" + port, "printlab.example:8443", "printlab.example"}) {
            assertEquals(host, 200, send("GET", "/api/echo", host).status);
            assertEquals(host, 200, send("GET", "/index.html", host).status);
        }
    }

    @Test
    public void aLookalikeOfAnAllowedHostIsRefused() throws Exception {
        for (String host : new String[] {"localhost.evil.example", "printlab.example.evil",
                "127.0.0.2", "evil-localhost"}) {
            assertEquals(host, 421, send("GET", "/api/echo", host).status);
        }
    }

    @Test
    public void everyResponseForbidsFramingAndSniffing() throws Exception {
        for (Raw response : new Raw[] {send("GET", "/index.html", "localhost"),
                send("GET", "/api/health", "localhost"), send("GET", "/nope", "localhost"),
                send("GET", "/api/echo", "evil.example")}) {
            assertEquals("X-Frame-Options", "DENY", response.header("x-frame-options"));
            assertEquals("Content-Security-Policy", "frame-ancestors 'none'",
                    response.header("content-security-policy"));
            assertEquals("X-Content-Type-Options", "nosniff",
                    response.header("x-content-type-options"));
        }
    }

    @Test
    public void errorPagesOutsideTheApiNameNoServerVersion() throws Exception {
        Raw missing = send("GET", "/nope.html", "localhost");

        assertEquals("status", 404, missing.status);
        assertThat(missing.header("content-type")).startsWith("text/plain");
        assertThat(missing.body).doesNotContainIgnoringCase("tomcat").doesNotContain("<html");
    }

    /** A response read off the socket: status, headers (lower-case names) and body. */
    private record Raw(int status, Map<String, String> headers, String body) {
        String header(String name) {
            return headers.get(name);
        }
    }

    private Raw send(String method, String path, String host) throws IOException {
        try (Socket socket = new Socket("localhost", port)) {
            socket.setSoTimeout(10_000);
            String request = method + " " + path + " HTTP/1.1\r\nHost: " + host
                    + "\r\nConnection: close\r\nContent-Length: 0\r\n\r\n";
            OutputStream out = socket.getOutputStream();
            out.write(request.getBytes(StandardCharsets.US_ASCII));
            out.flush();
            InputStream in = socket.getInputStream();
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            in.transferTo(bytes);
            String text = bytes.toString(StandardCharsets.UTF_8);
            int end = text.indexOf("\r\n\r\n");
            String[] lines = text.substring(0, end).split("\r\n");
            Map<String, String> headers = new LinkedHashMap<>();
            for (int i = 1; i < lines.length; i++) {
                int colon = lines[i].indexOf(':');
                headers.put(lines[i].substring(0, colon).trim().toLowerCase(Locale.ROOT),
                        lines[i].substring(colon + 1).trim());
            }
            return new Raw(Integer.parseInt(lines[0].split(" ")[1]), headers,
                    text.substring(end + 4));
        }
    }
}
