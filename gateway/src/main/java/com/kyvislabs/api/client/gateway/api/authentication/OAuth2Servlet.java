package com.kyvislabs.api.client.gateway.api.authentication;

import com.kyvislabs.api.client.gateway.api.API;
import com.kyvislabs.api.client.gateway.managers.APIManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.PrintWriter;
import java.util.Optional;

/**
 * OAuth2 authorization-code redirect target ({@code /system/oauth2}). Reachable without a gateway
 * login by necessity (the user's browser is redirected here by the provider), so it only acts on a
 * callback whose {@code state} matches an authorization this gateway started - see
 * {@link OAuth2PendingAuthorizations}.
 */
public class OAuth2Servlet extends HttpServlet {
    private final Logger logger = LoggerFactory.getLogger("API.OAuth2.Servlet");

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
        boolean success = false;
        String apiName = null;
        String message;

        try {
            String code = req.getParameter("code");
            String error = req.getParameter("error");
            Optional<OAuth2PendingAuthorizations.Pending> pending = OAuth2PendingAuthorizations.consume(req.getParameter("state"));

            if (pending.isEmpty()) {
                // Unknown, expired, or already-used state: not an authorization we started. Don't
                // touch any API (previously anyone could overwrite an API's code and wipe its tokens).
                logger.warn("OAuth2 callback rejected: unknown or expired state");
                message = "This authorization link is invalid or has expired. Start the authorization again from the gateway.";
            } else {
                apiName = pending.get().apiName();
                if (error != null) {
                    // E.g. the user clicked "Deny". Leave the existing tokens alone.
                    String description = req.getParameter("error_description");
                    logger.warn("OAuth2 callback for API '" + apiName + "' returned error: " + error + (description != null ? " (" + description + ")" : ""));
                    message = "The authorization server returned an error: " + error + (description != null ? " - " + description : "");
                } else if (code == null || code.isBlank()) {
                    message = "The authorization server did not return an authorization code.";
                } else {
                    API api = APIManager.get().getAPI(apiName);
                    if (!(api.getAuthType().getAuthType() instanceof OAuth2 oauth2)) {
                        message = "This API is no longer configured for OAuth2.";
                    } else {
                        oauth2.setAuthorizationCode(code, pending.get().codeVerifier());
                        success = true;
                        message = "API " + apiName + " has been authorized. You can close this window and return to the gateway.";
                    }
                }
            }
        } catch (Throwable ex) {
            logger.error("OAuth2: Error processing callback", ex);
            message = "Authorization failed - see the gateway logs for details.";
        }

        resp.setContentType("text/html;charset=UTF-8");
        resp.setHeader("Cache-Control", "no-store");
        resp.setHeader("Content-Security-Policy", "default-src 'none'");
        resp.setHeader("X-Content-Type-Options", "nosniff");
        if (!success) {
            resp.setStatus(HttpServletResponse.SC_BAD_REQUEST);
        }
        PrintWriter out = resp.getWriter();
        out.println("<!doctype html><html><head><title>OAuth2 " + (success ? "Success" : "Failed") + "</title></head><body>");
        out.println("<p>" + escapeHtml(message) + "</p>");
        out.println("</body></html>");
    }

    private static String escapeHtml(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (char c : s.toCharArray()) {
            switch (c) {
                case '<' -> sb.append("&lt;");
                case '>' -> sb.append("&gt;");
                case '&' -> sb.append("&amp;");
                case '"' -> sb.append("&quot;");
                case '\'' -> sb.append("&#39;");
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }

    @Override protected void doHead(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException { resp.sendError(501, "Not Implemented"); }
    @Override protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException { resp.sendError(501, "Not Implemented"); }
    @Override protected void doPut(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException { resp.sendError(501, "Not Implemented"); }
    @Override protected void doDelete(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException { resp.sendError(501, "Not Implemented"); }
    @Override protected void doOptions(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException { resp.sendError(501, "Not Implemented"); }
    @Override protected void doTrace(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException { resp.sendError(501, "Not Implemented"); }
}
