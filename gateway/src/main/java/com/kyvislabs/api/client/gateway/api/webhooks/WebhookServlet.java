package com.kyvislabs.api.client.gateway.api.webhooks;

import com.kyvislabs.api.client.gateway.api.API;
import com.kyvislabs.api.client.gateway.managers.APIManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

public class WebhookServlet extends HttpServlet {
    private final Logger logger = LoggerFactory.getLogger("API.Webhook.Servlet");

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
        resp.sendError(501, "Not Implemented");
    }

    @Override
    protected void doHead(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
        resp.sendError(501, "Not Implemented");
    }

    // Inbound webhook payloads are notifications, not file uploads. The endpoint is reachable without
    // a gateway login, so cap what an anonymous caller can make the gateway buffer.
    static final int MAX_BODY_BYTES = 1024 * 1024;

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
        try {
            if (req.getContentLengthLong() > MAX_BODY_BYTES) {
                resp.sendError(413, "Payload too large");
                return;
            }

            String[] uriParts = req.getRequestURI().split("/");
            if (uriParts.length < 5) {
                resp.sendError(404, "Not found");
                return;
            }

            // URI: /system/webhook/{apiName}/{webhookName}/{key}
            String apiName = URLDecoder.decode(uriParts[uriParts.length - 3], StandardCharsets.UTF_8);
            String webhookName = URLDecoder.decode(uriParts[uriParts.length - 2], StandardCharsets.UTF_8);
            String webhookKey = URLDecoder.decode(uriParts[uriParts.length - 1], StandardCharsets.UTF_8);

            WebhookKey key;
            API api;
            try {
                api = APIManager.get().getAPI(apiName);
                key = api.getWebhooks().getWebhook(webhookName).getWebhookKey(webhookKey);
            } catch (Throwable notFound) {
                logger.debug("Webhook request for unknown API/webhook/key");
                resp.sendError(404, "Not found");
                return;
            }

            // Don't drive tag writes/scripts for an API that's disabled, faulted, or paused waiting
            // for authorization - previously inbound webhooks were processed regardless.
            API.APIStatus status = api.getStatus();
            if (status != API.APIStatus.RUNNING && status != API.APIStatus.STARTING && status != API.APIStatus.NEEDS_2FA_CODE) {
                resp.sendError(503, "API not running");
                return;
            }

            byte[] bytes = req.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
            if (bytes.length > MAX_BODY_BYTES) {
                resp.sendError(413, "Payload too large");
                return;
            }
            Charset charset = StandardCharsets.UTF_8;
            if (req.getCharacterEncoding() != null) {
                try {
                    charset = Charset.forName(req.getCharacterEncoding());
                } catch (Exception ignored) {
                    // Unknown charset - fall back to UTF-8.
                }
            }
            String body = new String(bytes, charset);
            if (logger.isDebugEnabled()) {
                logger.debug("Webhook " + apiName + "/" + webhookName + " received " + bytes.length + " bytes: " + body);
            }

            try {
                key.handleResponse(200, req.getContentType(), body);
            } catch (Throwable ex) {
                // The payload was received; a failure in our own handling shouldn't make the sender
                // retry it indefinitely. Logged (with the handle function's status set to FAILED).
                logger.error("Webhook: Error handling payload for " + apiName + "/" + webhookName, ex);
            }
            resp.setStatus(HttpServletResponse.SC_OK);
        } catch (Throwable ex) {
            logger.error("Webhook: Error processing post", ex);
            resp.sendError(500, "Internal server error");
        }
    }

    @Override protected void doPut(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException { resp.sendError(501, "Not Implemented"); }
    @Override protected void doDelete(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException { resp.sendError(501, "Not Implemented"); }
    @Override protected void doOptions(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException { resp.sendError(501, "Not Implemented"); }
    @Override protected void doTrace(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException { resp.sendError(501, "Not Implemented"); }
}
