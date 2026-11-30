package com.kyvislabs.api.client.gateway.api.functions.actions.actions;

import com.kyvislabs.api.client.common.scripting.AbstractScriptFunctionsScriptModule;
import com.kyvislabs.api.client.gateway.managers.APIManager;
import com.kyvislabs.api.client.gateway.api.API;
import org.apache.commons.io.FileUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;

public class StoreFileServlet extends HttpServlet {
    private final Logger logger = LoggerFactory.getLogger("API.StoreFile.Servlet");

    private static final java.util.regex.Pattern TOKEN_PATTERN = java.util.regex.Pattern.compile("[A-Za-z0-9]{8,64}");

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
        try {
            logger.debug("Store file request");

            String[] uriParts = req.getRequestURI().split("/");
            if (uriParts.length < 2) {
                resp.sendError(404, "File not found");
                return;
            }
            String apiName = java.net.URLDecoder.decode(uriParts[uriParts.length - 2], java.nio.charset.StandardCharsets.UTF_8);
            String accessToken = uriParts[uriParts.length - 1];
            if (!TOKEN_PATTERN.matcher(accessToken).matches()) {
                resp.sendError(403, "Invalid access token");
                return;
            }

            API api;
            try {
                api = APIManager.get().getAPI(apiName);
            } catch (Throwable notFound) {
                resp.sendError(404, "File not found");
                return;
            }
            File dataDir = api.getGatewayContext().getSystemManager().getDataDir();
            File moduleDir = new File(dataDir, "modules/" + AbstractScriptFunctionsScriptModule.MODULE_ID);
            File apiDir = new File(moduleDir, api.getName());

            File tokenFile = new File(apiDir, accessToken + ".token");
            if (!tokenFile.exists()) {
                resp.sendError(403, "Invalid access token");
                return;
            }

            List<String> lines = Files.readAllLines(tokenFile.toPath());
            String fileName = lines.isEmpty() ? "" : lines.get(0).trim();
            String configuredType = lines.size() > 1 ? lines.get(1).trim() : null;

            File file;
            try {
                file = StoreFileAction.resolveInside(apiDir, fileName);
            } catch (Throwable invalid) {
                resp.sendError(404, "File not found");
                return;
            }
            if (!file.exists()) {
                resp.sendError(404, "File not found");
                return;
            }

            String contentType = configuredType != null && !configuredType.isEmpty() ? configuredType : Files.probeContentType(file.toPath());
            if (contentType == null) {
                contentType = "application/octet-stream";
            }

            // These files come from a remote API and are served from the gateway's own origin, so
            // anything a browser could execute (HTML, SVG, XML, JS...) would run with access to the
            // gateway's web UI and its /data routes. Never let the browser sniff a different type,
            // sandbox the response, and only render known-passive types inline.
            resp.setContentType(contentType);
            resp.setHeader("X-Content-Type-Options", "nosniff");
            resp.setHeader("Content-Security-Policy", "sandbox; default-src 'none'; img-src 'self' data:; media-src 'self'; style-src 'unsafe-inline'");
            resp.setHeader("Cache-Control", "private, no-store");
            String safeName = file.getName().replaceAll("[^A-Za-z0-9._-]", "_");
            resp.setHeader("Content-Disposition", (isInlineSafe(contentType) ? "inline" : "attachment") + "; filename=\"" + safeName + "\"");
            FileUtils.copyFile(file, resp.getOutputStream());
        } catch (Throwable ex) {
            logger.error("Store file: Error processing get response", ex);
            resp.sendError(500, "Internal server error");
        }
    }

    private static boolean isInlineSafe(String contentType) {
        String type = contentType.toLowerCase(java.util.Locale.ROOT);
        int semi = type.indexOf(';');
        if (semi >= 0) {
            type = type.substring(0, semi).trim();
        }
        if (type.equals("image/svg+xml")) {
            return false;
        }
        return type.startsWith("image/") || type.startsWith("audio/") || type.startsWith("video/")
                || type.equals("application/pdf") || type.equals("text/plain") || type.equals("text/csv")
                || type.equals("application/json");
    }

    @Override protected void doHead(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException { resp.sendError(501, "Not Implemented"); }
    @Override protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException { resp.sendError(501, "Not Implemented"); }
    @Override protected void doPut(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException { resp.sendError(501, "Not Implemented"); }
    @Override protected void doDelete(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException { resp.sendError(501, "Not Implemented"); }
    @Override protected void doOptions(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException { resp.sendError(501, "Not Implemented"); }
    @Override protected void doTrace(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException { resp.sendError(501, "Not Implemented"); }
}
