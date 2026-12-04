package dev.yjimmy.printlab.web;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The base of the API servlets. Every response is JSON with {@code Cache-Control: no-store}. A
 * refused request becomes {@code {"error": "...", "status": N}}, and an uncaught exception a 500
 * whose body has no stack trace (the trace goes to the log).
 */
public abstract class JsonServlet extends HttpServlet {

    private static final Logger log = LoggerFactory.getLogger(JsonServlet.class);

    @Override
    protected void service(HttpServletRequest req, HttpServletResponse resp)
            throws ServletException, IOException {
        try {
            refuseCrossSite(req);
            super.service(req, new HttpServletResponseWrapper(resp) {
                // The servlet API answers an unsupported method with the container's HTML page.
                @Override
                public void sendError(int status, String message) throws IOException {
                    writeError((HttpServletResponse) getResponse(), status, message, null);
                }
            });
        } catch (ApiException e) {
            writeError(resp, e.status(), e.getMessage(), e.offset());
        } catch (IOException e) {
            if (resp.isCommitted()) {
                // Usually the client went away mid-download: not a server fault, so no stack trace.
                log.warn("{} {} ended early: {}", req.getMethod(), req.getRequestURI(),
                        e.getMessage());
            } else {
                log.error("{} {} failed", req.getMethod(), req.getRequestURI(), e);
                resp.resetBuffer();
                writeError(resp, 500, "internal server error", null);
            }
        } catch (RuntimeException | StackOverflowError | OutOfMemoryError e) {
            // The Errors too, or the container's error page would show the stack trace.
            log.error("{} {} failed", req.getMethod(), req.getRequestURI(), e);
            if (!resp.isCommitted()) {
                resp.resetBuffer();
                writeError(resp, 500, "internal server error", null);
            }
        }
    }

    /**
     * Refuses a request that changes something when a browser says a page from somewhere else
     * sent it: any web page an operator visits could otherwise start a retry or a reprint.
     * Clients that aren't browsers send neither header and are let through.
     */
    private static void refuseCrossSite(HttpServletRequest req) {
        if (req.getMethod().equals("GET") || req.getMethod().equals("HEAD")) {
            return;
        }
        String site = req.getHeader("Sec-Fetch-Site");
        String origin = req.getHeader("Origin");
        boolean allowed;
        if (site != null) {
            allowed = site.equals("same-origin") || site.equals("none");
        } else {
            allowed = origin == null || sameHost(origin, req.getHeader("Host"));
        }
        if (!allowed) {
            throw new ApiException(403, "requests from another site are refused");
        }
    }

    private static boolean sameHost(String origin, String host) {
        try {
            String authority = new URI(origin).getAuthority();
            return authority != null && authority.equalsIgnoreCase(host);
        } catch (URISyntaxException e) {
            return false;
        }
    }

    /** The path segments after the servlet's mapping: {@code /12/file} gives [12, file]. */
    static String[] segments(String pathInfo) {
        if (pathInfo == null) {
            return new String[0];
        }
        return Arrays.stream(pathInfo.split("/"))
                .filter(s -> !s.isEmpty())
                .toArray(String[]::new);
    }

    static void writeJson(HttpServletResponse resp, int status, Object body) throws IOException {
        resp.setStatus(status);
        resp.setContentType("application/json");
        resp.setCharacterEncoding("UTF-8");
        resp.setHeader("Cache-Control", "no-store");
        resp.setHeader("X-Content-Type-Options", "nosniff");
        ApiJson.MAPPER.writeValue(resp.getWriter(), body);
    }

    static void writeError(HttpServletResponse resp, int status, String message, Long offset)
            throws IOException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", message);
        body.put("status", status);
        if (offset != null) {
            body.put("offset", offset);
        }
        writeJson(resp, status, body);
    }
}
