package com.flydb.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.flydb.core.exception.ErrorCode;
import com.flydb.core.exception.FlydbException;
import com.flydb.runtime.output.SecretRedactor;
import com.flydb.runtime.state.StateJson;
import java.io.*;
import java.net.*;
import java.nio.file.*;

/** 在线工作台的 HTTP 客户端。数据库凭据、驱动和任务生命周期均由服务端管理。 */
final class RemoteClient {
    private final URI base;
    private final String token;

    RemoteClient(String address, String token, boolean allowHttp) {
        URI uri;
        try { uri = URI.create(address == null ? "" : address); }
        catch (IllegalArgumentException e) { throw invalid("在线服务地址格式无效"); }
        String host = uri.getHost();
        boolean loopback = "localhost".equalsIgnoreCase(host) || "127.0.0.1".equals(host) || "[::1]".equals(host);
        boolean http = "http".equalsIgnoreCase(uri.getScheme());
        if (host == null || uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null
                || !(http || "https".equalsIgnoreCase(uri.getScheme())))
            throw invalid("请通过 --server 或 FLYDB_SERVER_URL 提供有效的在线服务地址");
        if (http && !loopback && !allowHttp)
            throw invalid("跨机器默认使用 HTTPS；可信内网 HTTP 直连请显式指定 --allow-http");
        if (token == null || token.trim().isEmpty() || token.contains("\r") || token.contains("\n"))
            throw invalid("请通过 FLYDB_TEAM_TOKEN 注入在线服务访问凭据");
        base = URI.create(uri.toASCIIString().replaceAll("/+$", "") + "/team/");
        this.token = token;
    }

    static FlydbException invalid(String detail) { return new FlydbException(ErrorCode.MISSING_REQUIRED_CONFIG, detail); }

    ObjectNode post(String action, ObjectNode input) throws IOException {
        return post(action, input, 60000);
    }

    ObjectNode task(ObjectNode input, long nanos) throws IOException {
        return post("task", input, (int)Math.min(60000L, Math.max(1L, java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(nanos))));
    }

    private ObjectNode post(String action, ObjectNode input, int timeout) throws IOException {
        byte[] body = StateJson.MAPPER.writeValueAsBytes(input);
        try (InputStream in = new ByteArrayInputStream(body)) {
            return send(action, in, body.length, null, timeout);
        }
    }

    ObjectNode upload(String scope, Path file, String revision) throws IOException {
        if (!Files.isRegularFile(file)) throw invalid("请选择可读取的版本 ZIP 文件");
        if (!revision.matches("none|[a-zA-Z0-9_-]+")) throw invalid("请使用服务器返回的草稿修订号");
        try (InputStream in = Files.newInputStream(file)) {
            return send("upload/" + scope, in, Files.size(file), revision, 300000);
        }
    }

    private ObjectNode send(String action, InputStream body, long length, String revision, int timeout) throws IOException {
        HttpURLConnection http = (HttpURLConnection)base.resolve(action).toURL().openConnection();
        try {
            http.setRequestMethod("POST");
            // 防止代理重定向带走凭据，也避免客户端自动重放上传或执行请求。
            http.setInstanceFollowRedirects(false);
            http.setConnectTimeout(Math.min(10000,timeout));
            http.setReadTimeout(timeout);
            http.setRequestProperty("Authorization", "Bearer " + token);
            http.setRequestProperty("X-Flydb-Client", "CLI");
            http.setRequestProperty("Accept", "application/json");
            http.setRequestProperty("Content-Type", revision == null ? "application/json" : "application/zip");
            if (revision != null) http.setRequestProperty("X-Flydb-Draft-Revision", revision);
            http.setDoOutput(true);
            http.setFixedLengthStreamingMode(length);
            try (OutputStream out = http.getOutputStream()) {
                byte[] buffer = new byte[32768];
                for (int n; (n = body.read(buffer)) != -1;) out.write(buffer, 0, n);
            }
            int status = http.getResponseCode();
            boolean success = status >= 200 && status < 300;
            try (InputStream in = success ? http.getInputStream() : http.getErrorStream()) {
                JsonNode data = null;
                if (in != null && http.getContentType() != null
                        && http.getContentType().startsWith("application/json")) {
                    try { data = StateJson.MAPPER.readTree(in); }
                    catch (com.fasterxml.jackson.core.JsonProcessingException e) { throw new IOException("服务返回了无效的 JSON"); }
                }
                if (!success) {
                    String detail = data == null ? "" : data.path("detail").asText("");
                    throw new Failure(status, data == null ? "" : data.path("code").asText(""),
                            "HTTP " + status + (detail.isEmpty() ? "，请核对服务地址与账号权限" : " · " + SecretRedactor.redactSecret(SecretRedactor.redact(detail),token)));
                }
                if (data == null || !data.isObject()) throw new IOException("未收到在线服务的 JSON 结果，请核对服务根地址");
                return (ObjectNode)data;
            }
        } finally { http.disconnect(); }
    }

    static final class Failure extends IOException {
        final int status;
        Failure(int status, String code, String detail) { super(code.isEmpty() ? detail : code + " · " + detail); this.status = status; }
    }
}
