package com.kyvislabs.api.client.gateway.api.functions.actions.actions;

import com.kyvislabs.api.client.common.exceptions.APIException;
import com.kyvislabs.api.client.common.scripting.AbstractScriptFunctionsScriptModule;
import com.kyvislabs.api.client.gateway.api.ValueString;
import com.kyvislabs.api.client.gateway.api.functions.Function;
import com.kyvislabs.api.client.gateway.api.functions.actions.Action;
import com.kyvislabs.api.client.gateway.api.interfaces.VariableStore;
import org.apache.commons.codec.binary.Base64;
import org.apache.commons.io.FileUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Map;

public class StoreFileAction extends Action {
    public static final String ACTION = "storefile";
    public static final String SERVLET_PATH = "api-file";

    private Logger logger;
    private ValueString fileId;
    private ValueString fileName;
    private String extension;
    private String contentType;
    private ValueString path;

    public StoreFileAction(Function function) {
        super(function);
        this.logger = LoggerFactory.getLogger(String.format("API.%s.Function.%s.Action.StoreFile", function.getApi().getName(), function.getLoggerName()));
    }

    @Override
    public void parse(Integer version, Map yamlMap) throws APIException {
        super.parse(version, yamlMap);

        if (!yamlMap.containsKey("fileId")) {
            throw new APIException("File id missing");
        }

        if (!yamlMap.containsKey("fileName")) {
            throw new APIException("File name missing");
        }

        this.fileId = ValueString.parseValueString(function.getApi(), yamlMap, "fileId", true);
        this.fileName = ValueString.parseValueString(function.getApi(), yamlMap, "fileName", true);
        this.extension = (String) yamlMap.getOrDefault("extension", "jpeg");
        this.contentType = (String) yamlMap.getOrDefault("contentType", "image/jpeg");
        this.path = ValueString.parseValueString(function.getApi(), yamlMap, "path", function.getName());
    }

    public synchronized ValueString getFileId() {
        return fileId;
    }

    public synchronized ValueString getFileName() {
        return fileName;
    }

    public synchronized String getExtension() {
        return extension;
    }

    public synchronized String getContentType() {
        return contentType;
    }

    public synchronized ValueString getPath() {
        return path;
    }

    private String getServletPath(String accessToken) {
        return "/system/" + SERVLET_PATH + "/" + function.getApi().getName() + "/" + accessToken;
    }

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String TOKEN_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";

    // The token is the only thing protecting a stored file (the servlet is reachable without a
    // gateway login), so it must come from a CSPRNG - RandomStringUtils uses java.util.Random in the
    // commons-lang3 versions Ignition has shipped.
    private String generateAccessToken() {
        StringBuilder sb = new StringBuilder(32);
        for (int i = 0; i < 32; i++) {
            sb.append(TOKEN_ALPHABET.charAt(RANDOM.nextInt(TOKEN_ALPHABET.length())));
        }
        return sb.toString();
    }

    /**
     * fileName/extension are templated, often from the remote API's own response, so they're
     * untrusted: reject anything that isn't a plain file name, and verify the resolved path still
     * lands inside this API's directory. Previously a value like "../../../somewhere/file" wrote
     * wherever the gateway process had write access.
     */
    static File resolveInside(File apiDir, String fullFileName) throws APIException {
        if (fullFileName == null || fullFileName.isBlank() || fullFileName.contains("/") || fullFileName.contains("\\")
                || fullFileName.contains("\0") || fullFileName.equals(".") || fullFileName.equals("..")) {
            throw new APIException("Invalid stored file name '" + fullFileName + "'");
        }
        Path base = apiDir.toPath().toAbsolutePath().normalize();
        Path target = base.resolve(fullFileName).normalize();
        if (!target.getParent().equals(base)) {
            throw new APIException("Invalid stored file name '" + fullFileName + "'");
        }
        return target.toFile();
    }

    // fileId is the caller's stable, unique identifier for the remote file (per the README), which
    // is independent of fileName - fileName is just how it's named on disk and can be templated
    // from other response fields. storeFileIdNotExists needs to check "have we already stored the
    // file for this id" without caring what it was named, so we key a marker file on a sanitized
    // fileId rather than matching on fileName prefixes on disk.
    public static String getIdMarkerFileName(String fileId) {
        return fileId.replaceAll("[^a-zA-Z0-9._-]", "_") + ".id";
    }

    private void removeExistingTokenFiles(Path apiDir, String fullFileName) {
        try (DirectoryStream<Path> tokenFiles = Files.newDirectoryStream(apiDir, "*.token")) {
            for (Path tokenFile : tokenFiles) {
                try {
                    if (Files.readString(tokenFile).lines().findFirst().orElse("").trim().equals(fullFileName)) {
                        Files.delete(tokenFile);
                    }
                } catch (IOException ex) {
                    logger.warn("Error inspecting token file '" + tokenFile + "'", ex);
                }
            }
        } catch (IOException ex) {
            logger.warn("Error listing token files in '" + apiDir + "'", ex);
        }
    }

    @Override
    public void handleResponse(VariableStore store, int statusCode, String contentType, String response) throws APIException {
        try {
            byte[] fileBytes = Base64.decodeBase64(response);
            String api = function.getApi().getName();
            String fileId = getFileId().getValue(store, response);
            String fileName = getFileName().getValue(store, response);
            String tagPath = getPath().getValue(store, response);
            String accessToken = generateAccessToken();
            String fullFileName = fileName + "." + getExtension();

            File dataDir = function.getApi().getGatewayContext().getSystemManager().getDataDir();
            File moduleDir = new File(dataDir, "modules/" + AbstractScriptFunctionsScriptModule.MODULE_ID);
            if (!moduleDir.exists()) {
                moduleDir.mkdir();
            }
            File apiDir = new File(moduleDir, api);
            if (!apiDir.exists()) {
                apiDir.mkdir();
            }

            File targetFile = resolveInside(apiDir, fullFileName);
            FileUtils.writeByteArrayToFile(targetFile, fileBytes);

            // Remove any previously-issued token file(s) for this fileName so old access URLs stop
            // working and we don't accumulate one orphaned token file per execution.
            removeExistingTokenFiles(apiDir.toPath(), fullFileName);

            // Write a token file that maps accessToken -> fullFileName (line 1) and the configured
            // content type (line 2) for StoreFileServlet. Older token files have only line 1.
            File tokenFile = new File(apiDir, accessToken + ".token");
            Files.writeString(tokenFile.toPath(), fullFileName + "\n" + getContentType());

            // Write an id marker file so storeFileIdNotExists can check existence by fileId
            File idFile = new File(apiDir, getIdMarkerFileName(fileId));
            Files.writeString(idFile.toPath(), fullFileName);

            function.getApi().getTagManager().tagUpdate(tagPath + "/FileURL", getServletPath(accessToken));
        } catch (Throwable ex) {
            throw new APIException("Error handling store file action", ex);
        }
    }
}
