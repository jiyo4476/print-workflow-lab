package dev.yjimmy.printlab.web;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.FilterConfig;
import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.annotation.WebFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import java.io.IOException;
import java.util.LinkedHashSet;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * In front of every request, the dashboard's files included:
 * <ul>
 *   <li><b>Only allowed host names are answered.</b> A request whose {@code Host} isn't
 *       {@code localhost}, {@code 127.0.0.1}, {@code [::1]} or a name in
 *       {@code PRINTLAB_ALLOWED_HOSTS} (ports ignored) gets 421 Misdirected Request, with a JSON
 *       body under {@code /api}. Tomcat answers any {@code Host}, so without this a page on an
 *       attacker's domain whose DNS is rebound to this server would be same-origin to the browser
 *       and could read the API and post retries and reprints, even with the app bound to
 *       127.0.0.1.</li>
 *   <li><b>No framing, no sniffing.</b> Every response says {@code X-Frame-Options: DENY},
 *       {@code Content-Security-Policy: frame-ancestors 'none'} and
 *       {@code X-Content-Type-Options: nosniff}: a framed dashboard's own POSTs carry
 *       {@code Sec-Fetch-Site: same-origin}, so a page that tricks an operator into clicking
 *       Retry or Reprint would get past {@code JsonServlet}'s cross-site check.</li>
 *   <li><b>No server version in error pages.</b> An error the app sends (a missing file) gets a
 *       one-line text body, not Tomcat's HTML page.</li>
 * </ul>
 */
@WebFilter(filterName = "security", urlPatterns = "/*")
public class SecurityFilter implements Filter {

    private static final Logger log = LoggerFactory.getLogger(SecurityFilter.class);

    /** Always answered: the names of this machine's loopback interface. */
    static final Set<String> LOCAL_HOSTS = Set.of("localhost", "127.0.0.1", "::1");

    /** Null until {@link #init} reads the settings, unless a test passed them in. */
    private Set<String> allowedHosts;

    /** For the container: the extra hosts come from {@code PRINTLAB_ALLOWED_HOSTS} at init. */
    public SecurityFilter() {
    }

    /** For tests: {@code extraHosts} as {@link PrintLabConfig#allowedHosts()} gives them. */
    SecurityFilter(Set<String> extraHosts) {
        this.allowedHosts = withLocalHosts(extraHosts);
    }

    private static Set<String> withLocalHosts(Set<String> extraHosts) {
        Set<String> hosts = new LinkedHashSet<>(LOCAL_HOSTS);
        hosts.addAll(extraHosts);
        return Set.copyOf(hosts);
    }

    @Override
    public void init(FilterConfig config) {
        if (allowedHosts == null) {
            ServletContext context = config.getServletContext();
            allowedHosts = withLocalHosts(PrintLabConfig.from(System::getenv,
                    context::getInitParameter).allowedHosts());
            log.info("Answering requests for hosts {}", allowedHosts);
        }
    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        HttpServletRequest req = (HttpServletRequest) request;
        HttpServletResponse resp = (HttpServletResponse) response;
        resp.setHeader("X-Frame-Options", "DENY");
        resp.setHeader("Content-Security-Policy", "frame-ancestors 'none'");
        resp.setHeader("X-Content-Type-Options", "nosniff");
        // Tomcat takes the name from the Host header (or an absolute request URI, which must
        // agree with it) and has already refused a malformed one.
        String host = PrintLabConfig.hostName(req.getServerName());
        if (!allowedHosts.contains(host)) {
            refuse(req, resp, host);
            return;
        }
        chain.doFilter(request, new PlainErrors(resp));
    }

    /**
     * Answers {@code sendError} (a missing static file, say) with a one-line text body instead of
     * Tomcat's HTML error page, which names the Tomcat version. The API servlets write their own
     * JSON errors; errors Tomcat raises before the app sees the request (a malformed request
     * line) still get its page, which the image configures to leave the version out.
     */
    private static final class PlainErrors extends HttpServletResponseWrapper {

        PlainErrors(HttpServletResponse response) {
            super(response);
        }

        @Override
        public void sendError(int status) throws IOException {
            sendError(status, null);
        }

        @Override
        public void sendError(int status, String message) throws IOException {
            if (isCommitted()) {
                super.sendError(status, message);
                return;
            }
            resetBuffer();
            setStatus(status);
            setContentType("text/plain");
            setCharacterEncoding("UTF-8");
            setHeader("Cache-Control", "no-store");
            getWriter().write(status + (status == 404 ? " Not Found" : " Error") + "\n");
        }
    }

    private static void refuse(HttpServletRequest req, HttpServletResponse resp, String host)
            throws IOException {
        log.warn("Refused {} {} for host '{}': not localhost and not in {}", req.getMethod(),
                req.getRequestURI(), host, PrintLabConfig.ALLOWED_HOSTS);
        String message = "this server doesn't answer for host '" + host + "'; add it to "
                + PrintLabConfig.ALLOWED_HOSTS + " if it should";
        int status = 421;
        String path = req.getRequestURI().substring(req.getContextPath().length());
        if (path.equals("/api") || path.startsWith("/api/")) {
            JsonServlet.writeError(resp, status, message, null);
        } else {
            resp.setStatus(status);
            resp.setContentType("text/plain");
            resp.setCharacterEncoding("UTF-8");
            resp.setHeader("Cache-Control", "no-store");
            resp.getWriter().write(message);
        }
    }
}
