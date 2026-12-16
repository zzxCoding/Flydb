package com.flydb.web;

import com.sun.net.httpserver.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.flydb.runtime.state.StateJson;
import java.io.IOException;
import java.net.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

/** 在线服务以监听地址和配置的 HTTPS 源校验请求来源。 */
public final class TeamServer implements AutoCloseable {
    private final HttpServer server;
    private final TeamCatalog catalog;
    private final TeamService service;
    private final TeamMcp mcp;
    private final TeamBrowserSessions sessions = new TeamBrowserSessions(java.time.Clock.systemUTC());
    private final Semaphore passwordChecks = new Semaphore(3);
    private final FileChannel lockChannel;
    private final FileLock lock;
    private final ExecutorService http = new ThreadPoolExecutor(16, 16, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<Runnable>(64), new ThreadPoolExecutor.AbortPolicy());
    private final ScheduledExecutorService deadlines = Executors.newSingleThreadScheduledExecutor();
    private final CountDownLatch stopped = new CountDownLatch(1);
    private boolean closed;

    public TeamServer(Path file, Path state, Path installation, Map<String, String> env, int port, String version) throws IOException {
        this(file, state, installation, env, "127.0.0.1", port, version);
    }

    public TeamServer(Path file, Path state, Path installation, Map<String, String> env,
                      String bind, int port, String version) throws IOException {
        InetSocketAddress listener = listener(bind, port);
        catalog = new TeamCatalog(file, env);
        Files.createDirectories(state); StateJson.restrict(state, true);
        lockChannel = FileChannel.open(state.resolve("team.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        try {
            lock = lockChannel.tryLock();
            if (lock == null) throw new IOException("共享状态目录已有服务实例");
            service = new TeamService(catalog, state, installation, env);
            mcp = new TeamMcp(catalog, service, version);
            server = HttpServer.create(listener, 32);
            server.setExecutor(http); server.createContext("/", this::handle);
        } catch (IOException | RuntimeException e) { lockChannel.close(); throw e; }
    }

    private static InetSocketAddress listener(String bind, int port) throws IOException {
        // 固定为具体 IPv4 地址，浏览器和 MCP 的 Host 都可用实际监听地址核对。
        String octet = "(?:0|[1-9][0-9]{0,2})";
        if (!bind.matches(octet + "(?:\\." + octet + "){3}") || "0.0.0.0".equals(bind))
            throw new IOException("--bind 请填写服务器网卡的具体 IPv4 地址，例如 192.168.1.86");
        try {
            return new InetSocketAddress(InetAddress.getByName(bind), port);
        } catch (UnknownHostException e) {
            throw new IOException("--bind 指定的 IPv4 地址无效", e);
        }
    }

    public void start() { server.start(); }
    public String origin() {
        InetSocketAddress listener = server.getAddress();
        return "http://" + listener.getAddress().getHostAddress() + ":" + listener.getPort();
    }
    public void await() throws InterruptedException { stopped.await(); }
    private void handle(HttpExchange exchange) throws IOException {
        try {
            Headers requestHeaders = exchange.getRequestHeaders();
            String origin = requestHeaders.getFirst("Origin"), host = requestHeaders.getFirst("Host");
            String listenerOrigin = origin(), publicOrigin = catalog.publicOrigin;
            if (!(listenerOrigin.equals("http://" + host) || (!publicOrigin.isEmpty() && publicOrigin.equals("https://" + host)))
                    || (origin != null && !origin.equals(listenerOrigin) && (publicOrigin.isEmpty() || !origin.equals(publicOrigin)))
                    || "cross-site".equals(requestHeaders.getFirst("Sec-Fetch-Site"))) throw new WebException(403, "ORIGIN", "来源不匹配");
            Headers headers = exchange.getResponseHeaders();
            headers.set("Cache-Control", "no-store"); headers.set("X-Content-Type-Options", "nosniff");
            headers.set("Referrer-Policy", "no-referrer");
            headers.set("Content-Security-Policy", "default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'");
            String path = exchange.getRequestURI().getPath();
            if (path.equals("/") || path.startsWith("/assets/")) {
                WebServer.staticFile(exchange, path.equals("/") ? "/team.html" : path); return;
            }
            boolean protocol = path.equals("/mcp");
            boolean login = path.equals("/team/login") || path.equals("/team/register"), logout = path.equals("/team/logout");
            boolean accounts = path.matches("/team/(myTokens|createToken|revokeToken|users|updateUser)");
            boolean upload = path.matches("/team/(upload|importSql)/[A-Za-z0-9_.-]{1,64}/[A-Za-z0-9_.-]{1,64}");
            if (!protocol && !accounts && !login && !logout && !upload && !path.matches("/team/(catalog|environmentTemplate|createEnvironment|renameEnvironment|removeEnvironment|restoreEnvironment|suggestScript|organize|duplicateProject|duplicateEnvironment|history|preview|apply|task|tasks|settings|inspect|configure|saveSettings|configFile|saveConfigFile|validate|undoPreview|undoApply|prepareMaintenance|runMaintenance|releaseFiles|releaseFile|draft|beginDraft|draftFile|saveFile|deleteFile|publish|removeRelease)"))
                throw new WebException(404, "NOT_FOUND", "未知共享服务入口");
            if (!"POST".equals(exchange.getRequestMethod())) {
                headers.set("Allow", "POST"); throw new WebException(405, "METHOD", "请使用 POST");
            }
            String actor;
            boolean browserSession = requestHeaders.containsKey(TeamBrowserSessions.PROOF_HEADER);
            if (login || logout || browserSession) {
                if (origin == null) throw new WebException(403, "ORIGIN", "请从工作台页面登录");
                String cookieName = "flydb_team_" + server.getAddress().getPort();
                if (login) {
                    ObjectNode body = WebServer.body(exchange, deadlines, 8192);
                    if (!passwordChecks.tryAcquire()) throw new WebException(429, "TRY_LATER", "登录请求较多，请稍后再试");
                    try { actor = service.accounts.signIn(body, path.equals("/team/register"), requestHeaders.getFirst("Authorization")); }
                    finally { passwordChecks.release(); }
                    String proof;
                    synchronized (sessions) {
                        if (!catalog.active(actor)) throw new WebException(401, "AUTH_REQUIRED", "账号已停用");
                        proof = sessions.start(actor, origin, cookieName, body.path("remember").asBoolean(false), requestHeaders, headers);
                    }
                    WebServer.json(exchange, 200, StateJson.object().put("session", proof));
                    return;
                }
                if (logout) {
                    sessions.end(requestHeaders, origin, cookieName, headers);
                    WebServer.json(exchange, 200, StateJson.object().put("signedOut", true));
                    return;
                }
                actor = sessions.authenticate(requestHeaders, origin, cookieName);
                if (!catalog.active(actor)) throw new WebException(401, "SESSION_EXPIRED", "账号已停用");
            } else {
                actor = catalog.authenticate(requestHeaders.getFirst("Authorization"), requestHeaders.getFirst("X-Flydb-Gateway"), requestHeaders.getFirst("X-Flydb-User"));
            }
            if (protocol && requestHeaders.getFirst("MCP-Protocol-Version") != null && !TeamMcp.PROTOCOL.equals(requestHeaders.getFirst("MCP-Protocol-Version")))
                throw TeamCatalog.invalid("不支持的 MCP 协议版本");
            if (accounts) {
                if (origin == null || !browserSession && !catalog.gatewayUser(requestHeaders.getFirst("X-Flydb-Gateway"), requestHeaders.getFirst("X-Flydb-User")))
                    throw new WebException(403, "WEB_LOGIN_REQUIRED", "请先在工作台登录");
                ObjectNode body = WebServer.body(exchange, deadlines);
                ObjectNode result;
                synchronized (sessions) {
                    if (browserSession) sessions.authenticate(requestHeaders, origin, "flydb_team_" + server.getAddress().getPort());
                    if (path.equals("/team/myTokens")) result = service.accounts.tokens(actor);
                    else if (path.equals("/team/createToken")) result = service.accounts.createToken(actor, body);
                    else if (path.equals("/team/revokeToken")) result = service.accounts.revokeToken(actor, body);
                    else {
                        boolean save = path.equals("/team/updateUser");
                        result = service.manageUsers(actor, body, save);
                        if (save && body.path("disabled").asBoolean()) sessions.revokeActor(service.accounts.principal(body.path("username").asText()));
                    }
                }
                WebServer.json(exchange, 200, result);
                return;
            }
            if (upload) {
                if (!"application/zip".equals(requestHeaders.getFirst("Content-Type")))
                    throw new WebException(415, "ZIP_REQUIRED", "请选择 ZIP 制品");
                String[] parts = path.split("/");
                ScheduledFuture<?> deadline = deadlines.schedule(exchange::close, 5, TimeUnit.MINUTES);
                String revision = requestHeaders.getFirst("X-Flydb-Draft-Revision");
                try {
                    ObjectNode result = "importSql".equals(parts[2])
                            ? service.importSql(actor, parts[3], parts[4], revision, requestHeaders.getFirst("X-Flydb-Base"),
                                    "true".equals(requestHeaders.getFirst("X-Flydb-Overwrite")), exchange.getRequestBody())
                            : service.upload(actor, parts[3], parts[4], revision, exchange.getRequestBody());
                    WebServer.json(exchange, 200, result);
                }
                finally { deadline.cancel(false); }
                return;
            }
            boolean saveFile = path.equals("/team/saveConfigFile");
            if ((saveFile || path.equals("/team/configFile")) && !catalog.canEditConfigFiles(actor))
                throw new WebException(403, "FORBIDDEN", "此账号没有原文件编辑授权");
            // 2 MiB 的 UTF-8 原文经 JSON 转义后最多约占原文的六倍。
            ObjectNode input = saveFile ? WebServer.body(exchange, deadlines, 12 * 1024 * 1024 + 8192) : WebServer.body(exchange, deadlines);
            ObjectNode output = protocol ? mcp.handle(actor, input) : service.call(actor, path.substring(6), input,
                    "CLI".equals(requestHeaders.getFirst("X-Flydb-Client")) ? "CLI" : "WEB");
            if (output == null) exchange.sendResponseHeaders(202, -1);
            else WebServer.json(exchange, 200, output);
        } catch (WebException e) {
            if (e.status == 401) exchange.getResponseHeaders().set("WWW-Authenticate", "Bearer realm=\"Flydb\"");
            WebServer.fail(exchange, e.status, e.code, e.getMessage());
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            WebServer.fail(exchange, 400, "INVALID_JSON", "请输入有效的 JSON 对象");
        } catch (Exception e) { WebServer.fail(exchange, 500, "RELEASE_FAILED", "请核对服务器上的制品、环境配置与执行记录"); }
        finally { exchange.close(); }
    }
    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        server.stop(0);
        http.shutdownNow();
        boolean interrupted = false;
        try {
            // 有请求可能正在校验制品。先等请求退出，再停止执行器并释放状态目录锁。
            while (!http.isTerminated()) {
                try { http.awaitTermination(1, TimeUnit.SECONDS); }
                catch (InterruptedException e) { interrupted = true; }
            }
            service.close();
        } finally {
            deadlines.shutdownNow();
            try { lockChannel.close(); } catch (IOException ignored) { }
            stopped.countDown();
            if (interrupted) Thread.currentThread().interrupt();
        }
    }
}
