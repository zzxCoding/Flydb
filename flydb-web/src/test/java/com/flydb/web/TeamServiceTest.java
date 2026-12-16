package com.flydb.web;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.flydb.runtime.state.StateJson;
import com.flydb.runtime.state.RunStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

class TeamServiceTest {
    @TempDir Path dir;

    private java.io.InputStream sqlFolder(String... paths) throws Exception {
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        try (java.util.zip.ZipOutputStream zip = new java.util.zip.ZipOutputStream(bytes)) {
            int index = 0;
            for (String path : paths) {
                zip.putNextEntry(new java.util.zip.ZipEntry(path));
                zip.write(("SELECT " + ++index + ";").getBytes("UTF-8"));
                zip.closeEntry();
            }
        }
        return new java.io.ByteArrayInputStream(bytes.toByteArray());
    }

    @Test void sqlFolderMergesOnceAndPreservesDraftOnFailure() throws Exception {
        Map<String,String> env = catalogFixture();
        ObjectNode scope = StateJson.object().put("project", "orders").put("environment", "qa");
        String first = "mysql/V1__init.sql", second = "子目录/V1__init.SQL", third = "V2__more.sql";
        try (TeamService team = new TeamService(new TeamCatalog(dir.resolve("team.json"), env), dir.resolve("state"), dir, env)) {
            assertThatThrownBy(() -> team.importSql("operator", "orders", "qa", "none", null, false, sqlFolder(first)))
                    .hasFieldOrPropertyWithValue("status", 403);
            ObjectNode draft = team.importSql("admin", "orders", "qa", "none", null, false, sqlFolder(first, second));
            String revision = draft.path("revision").asText();
            assertThat(draft.path("files").findValuesAsText("path")).containsExactlyInAnyOrder(first, second);
            for (String invalid : Arrays.asList("../bad.sql", "/bad.sql", "notes.txt", "a//bad.sql", first + "/child.sql")) {
                assertThatThrownBy(() -> team.importSql("admin", "orders", "qa", revision, null, true, sqlFolder(third, invalid)))
                        .isInstanceOf(WebException.class);
            }
            assertThatThrownBy(() -> team.importSql("admin", "orders", "qa", revision, null, true, sqlFolder()))
                    .isInstanceOf(WebException.class);
            assertThatThrownBy(() -> team.importSql("admin", "orders", "qa", "none", null, true, sqlFolder(third)))
                    .hasFieldOrPropertyWithValue("status", 409);
            assertThatThrownBy(() -> team.importSql("admin", "orders", "qa", revision, null, false, sqlFolder(third, first)))
                    .hasFieldOrPropertyWithValue("code", "FILE_EXISTS");
            assertThat(team.call("admin", "draft", scope)).isEqualTo(draft);
            ObjectNode merged = team.importSql("admin", "orders", "qa", revision, null, true, sqlFolder(third, first));
            assertThat(merged.path("files")).hasSize(3);
            assertThat(team.call("admin", "draftFile", scope.deepCopy().put("path", first)).path("text").asText()).isEqualTo("SELECT 2;");
            team.call("admin", "publish", scope.deepCopy().put("revision", merged.path("revision").asText()).put("release", "r1"));
            ObjectNode next = team.importSql("admin", "orders", "qa", "none", "r1", false, sqlFolder("V3__test.sql"));
            assertThat(next.path("files")).hasSize(4);
            assertThat(team.call("reader", "releaseFiles", scope.deepCopy().put("release", "r1")).path("files")).hasSize(3);
        }
    }

    @Test void startupIdentifiesTheMissingOrShortCredentialWithoutPrintingSecrets() throws Exception {
        Map<String,String> env = catalogFixture();
        Path file = dir.resolve("team.json");
        env.remove("ADMIN");
        assertThatThrownBy(() -> new TeamCatalog(file, env)).isInstanceOf(WebException.class)
                .hasMessageContaining("users.admin.tokenEnv").hasMessageContaining("未设置");

        env.put("ADMIN", "short-test-secret");
        assertThatThrownBy(() -> new TeamCatalog(file, env)).isInstanceOf(WebException.class)
                .hasMessageContaining("users.admin.tokenEnv").hasMessageContaining("不足 32 个字符")
                .hasMessageNotContaining("short-test-secret");

        // 即使误把密钥直接填进引用字段，错误信息也只应指出清单位置。
        ObjectNode catalog = StateJson.read(file);
        catalog.put("gatewayTokenEnv", "accidentally-inlined-secret");
        StateJson.write(file, catalog);
        assertThatThrownBy(() -> new TeamCatalog(file, env)).isInstanceOf(WebException.class)
                .hasMessageContaining("gatewayTokenEnv").hasMessageContaining("未设置")
                .hasMessageNotContaining("accidentally-inlined-secret");
    }

    @Test void scopeAndConfigSelectionAreCheckedOnTheService() throws Exception {
        Map<String,String> env = catalogFixture();
        TeamCatalog config = new TeamCatalog(dir.resolve("team.json"), env);
        checkScopeAndSelection(config, env);
        checkDurableConfirmation(config, env);
    }

    private Map<String,String> catalogFixture() throws Exception {
        Files.write(dir.resolve("qa.conf"), new byte[0]);
        ObjectNode catalog = StateJson.object();
        ObjectNode users = catalog.putObject("users");
        users.putObject("reader").put("tokenEnv","READER").putObject("grants").put("orders/qa","view");
        users.putObject("operator").put("tokenEnv","OPERATOR").putObject("grants").put("orders/qa","execute");
        users.putObject("admin").put("tokenEnv","ADMIN").putObject("grants").put("orders/qa","manage");
        ObjectNode project = catalog.putObject("projects").putObject("orders");
        project.putObject("releases").putObject("v1").put("archive","v1.zip").put("sha256", String.join("", Collections.nCopies(64, "a")));
        ObjectNode environments = project.putObject("environments");
        ObjectNode qa = environments.putObject("qa");
        qa.putObject("configs").put("default","qa.conf").put("next","qa.conf");
        environments.set("prod", qa.deepCopy());
        StateJson.write(dir.resolve("team.json"), catalog);
        Map<String,String> env = new HashMap<>();
        for (String key : Arrays.asList("ADMIN","READER","OPERATOR")) env.put(key, UUID.randomUUID().toString());
        return env;
    }

    private void checkScopeAndSelection(TeamCatalog config, Map<String,String> env) throws Exception {
        try (TeamService service = new TeamService(config, dir.resolve("state"), dir, env)) {
            assertThat(config.authenticate("Bearer " + env.get("READER"), null, null)).isEqualTo("reader");
            assertThatThrownBy(() -> config.authenticate(null, null, "admin")).isInstanceOf(WebException.class);
            assertThat(service.call("reader", "catalog", StateJson.object()).path("environments")).hasSize(1);
            ObjectNode input = StateJson.object().put("project","orders").put("environment","qa")
                    .put("config","next").put("expectedConfig","default");
            assertThatThrownBy(() -> service.call("operator","configure",input)).isInstanceOf(WebException.class);
            assertThat(service.call("admin","configure",input).path("config").asText()).isEqualTo("next");
            assertThatThrownBy(() -> service.call("admin","configure",input)).isInstanceOf(WebException.class);
            assertThatThrownBy(() -> service.call("reader","tasks",input.deepCopy().put("environment","prod"))).isInstanceOf(WebException.class);
        }
    }

    private void checkDurableConfirmation(TeamCatalog config, Map<String,String> env) throws Exception {
        RunStore journal = new RunStore(dir.resolve("state"));
        ObjectNode metadata = StateJson.object().put("project","orders").put("environment","qa")
                .put("actor","operator").put("config","default").put("command","plan");
        String planId = UUID.randomUUID().toString();
        String previewId;
        try (RunStore.Writer writer = journal.start(metadata)) {
            previewId = writer.id();
            writer.finish("SUCCEEDED",StateJson.object().put("planId",planId),"NOT_RUN");
        }
        String executionId = previewId.substring(0,14) + planId;
        try (RunStore.Writer writer = journal.startIdentified(executionId,metadata.deepCopy().put("command","migrate"))) {
            writer.finish("SUCCEEDED",StateJson.object(),"PASSED");
        }
        try (TeamService restarted = new TeamService(config, dir.resolve("state"), dir, env)) {
            assertThat(restarted.call("admin","catalog",StateJson.object()).path("environments").get(0).path("config").asText()).isEqualTo("next");
            ObjectNode confirm = StateJson.object().put("reference",previewId).put("confirmed",true);
            assertThat(restarted.call("operator","apply",confirm).path("id").asText()).isEqualTo(executionId);
            assertThatThrownBy(() -> restarted.call("admin","apply",confirm)).isInstanceOf(WebException.class);
            assertThatThrownBy(() -> restarted.call("reader","apply",confirm)).isInstanceOf(WebException.class);
            assertThat(restarted.call("reader","task",StateJson.object().put("taskId",executionId)).path("verification").asText()).isEqualTo("PASSED");
        }
    }

    @Test void copyingUsesCurrentGrantsAndPersistsIndependentEnvironments() throws Exception {
        Map<String,String> env = catalogFixture();
        Path deployment = dir.resolve("team.json"), state = dir.resolve("state");
        ObjectNode source = StateJson.object().put("project", "orders").put("environment", "qa");
        ObjectNode request = source.deepCopy().put("name", "winter");
        try (TeamService team = new TeamService(new TeamCatalog(deployment, env), state, dir, env)) {
            assertThatThrownBy(() -> team.call("admin", "duplicateProject", request)).isInstanceOf(WebException.class);
            assertThatThrownBy(() -> team.call("operator", "duplicateEnvironment", request)).isInstanceOf(WebException.class);
        }
        ObjectNode doc = StateJson.read(deployment);
        ((ObjectNode)doc.at("/users/admin/grants")).put("orders/prod", "manage");
        StateJson.write(deployment, doc);
        try (TeamService team = new TeamService(new TeamCatalog(deployment, env), state, dir, env)) {
            team.call("admin", "configure", source.deepCopy().put("expectedConfig","default").put("config","next"));
            ObjectNode edit = source.deepCopy().put("expectedConfig","next")
                    .put("revision",team.call("admin","settings",source).at("/snapshot/revision").asText());
            edit.putObject("values").put("flydb.table","before_copy");
            team.call("admin","saveSettings",edit);
            team.call("admin","duplicateProject",request);
            team.call("admin","duplicateEnvironment",request.deepCopy().put("project","winter").put("config","default"));
            assertThatThrownBy(() -> team.call("admin","duplicateProject",request)).isInstanceOf(WebException.class);
            assertThatThrownBy(() -> team.call("admin","duplicateEnvironment",request.deepCopy().put("name","bad").put("config","absent"))).isInstanceOf(WebException.class);
            edit.put("revision",team.call("admin","settings",source).at("/snapshot/revision").asText());
            edit.with("values").put("flydb.table","after_copy");
            team.call("admin","saveSettings",edit);
            assertThat(team.call("reader","settings",source.deepCopy().put("project","winter")).path("table").asText()).isEqualTo("before_copy");
            assertThat(team.call("reader","settings",source.deepCopy().put("project","winter").put("environment","winter")).path("config").asText()).isEqualTo("default");
            assertThatThrownBy(() -> team.call("reader","tasks",source.deepCopy().put("project","winter").put("environment","prod"))).isInstanceOf(WebException.class);
        }
        ((ObjectNode)doc.at("/users/reader/grants")).remove("orders/qa");
        ((ObjectNode)doc.at("/users/reader/grants")).put("orders/prod","view");
        StateJson.write(deployment,doc);
        try (TeamService team = new TeamService(new TeamCatalog(deployment, env), state, dir, env)) {
            assertThat(team.call("admin","catalog",StateJson.object()).path("environments")).hasSize(5);
            assertThat(team.call("reader","catalog",StateJson.object()).path("environments")).hasSize(2);
            assertThatThrownBy(() -> team.call("reader","settings",source.deepCopy().put("project","winter").put("environment","winter"))).isInstanceOf(WebException.class);
        }
    }

    @Test void groupsArePersonalAndHistoryIsFilteredBeforePaging() throws Exception {
        Map<String,String> env = catalogFixture();
        Path state = dir.resolve("state");
        TeamCatalog catalog = new TeamCatalog(dir.resolve("team.json"), env);
        ObjectNode group = StateJson.object().put("action","create").put("newName","常用").put("revision","initial");
        try (TeamService team = new TeamService(catalog,state,dir,env)) {
            ObjectNode created = team.call("reader","organize",group);
            assertThat(created.path("groups")).hasSize(2);
            assertThatThrownBy(() -> team.call("reader","organize",group)).isInstanceOf(WebException.class);
            ObjectNode move = StateJson.object().put("action","moveProfile").put("name","常用")
                    .put("revision",created.path("groupRevision").asText()).put("profileId","orders/prod");
            assertThatThrownBy(() -> team.call("reader","organize",move)).isInstanceOf(WebException.class);
            team.call("reader","organize",move.put("profileId","orders/qa"));
            assertThat(team.call("admin","catalog",StateJson.object()).at("/environments/0/group").asText()).isEqualTo("orders");
        }
        RunStore journal = new RunStore(state);
        ObjectNode row = StateJson.object().put("project","orders").put("actor","operator").put("command","inspect");
        for (int i = 0; i < 28; i++) {
            try (RunStore.Writer writer = journal.start(row.deepCopy().put("environment",i < 27 ? "qa" : "prod"))) {
                writer.finish("SUCCEEDED",StateJson.object(),"NOT_RUN");
            }
        }
        try (TeamService team = new TeamService(catalog,state,dir,env)) {
            assertThat(team.call("reader","catalog",StateJson.object()).at("/environments/0/group").asText()).isEqualTo("常用");
            ObjectNode first = team.call("reader","history",StateJson.object().put("search","orders/qa"));
            assertThat(first.path("tasks")).hasSize(25);
            ObjectNode second = team.call("reader","history",StateJson.object().put("before",first.path("next").asText()));
            assertThat(second.path("tasks")).hasSize(2);
            assertThat(second.has("next")).isFalse();
            assertThat(team.call("reader","history",StateJson.object().put("search","prod")).path("tasks")).isEmpty();
        }
    }

    @Test void sharedHttpChecksIdentityAndExposesOnlyTheTeamApi() throws Exception {
        Map<String,String> env = catalogFixture();
        try (TeamServer server = new TeamServer(dir.resolve("team.json"), dir.resolve("state"), dir, env, 0, "test")) {
            server.start();
            assertThat(post(server, "/team/catalog", null, StateJson.object()).path("code").asText()).isEqualTo("AUTH_REQUIRED");
            assertThat(post(server, "/api/profiles", env.get("ADMIN"), StateJson.object()).path("code").asText()).isEqualTo("NOT_FOUND");
            ObjectNode request = StateJson.object().put("jsonrpc","2.0").put("id",1).put("method","tools/list");
            assertThat(post(server, "/mcp", env.get("READER"), request).at("/result/tools")).hasSize(4);
            assertThat(post(server, "/mcp", env.get("OPERATOR"), request).at("/result/tools")).hasSize(5);
            assertThat(post(server, "/team/catalog", env.get("READER"), StateJson.object()).path("user").asText()).isEqualTo("reader");
        }
    }

    @Test void directListenerKeepsOneTrustedAddressAndRequiresAuthentication() throws Exception {
        Map<String,String> env = catalogFixture();
        Path catalog = dir.resolve("team.json");
        assertThatThrownBy(() -> new TeamServer(catalog, dir.resolve("state"), dir, env, "0.0.0.0", 0, "test"))
                .isInstanceOf(java.io.IOException.class).hasMessageContaining("--bind");
        String address = Collections.list(java.net.NetworkInterface.getNetworkInterfaces()).stream()
                .flatMap(network -> Collections.list(network.getInetAddresses()).stream())
                .filter(ip -> ip instanceof java.net.Inet4Address && !ip.isLoopbackAddress())
                .map(java.net.InetAddress::getHostAddress).findFirst().orElse(null);
        org.junit.jupiter.api.Assumptions.assumeTrue(address != null, "需要一个非回环 IPv4 地址");
        try (TeamServer server = new TeamServer(catalog, dir.resolve("state"), dir, env, address, 0, "test")) {
            server.start();
            assertThat(server.origin()).startsWith("http://" + address + ":");
            assertThat(post(server, "/team/catalog", null, StateJson.object()).path("code").asText()).isEqualTo("AUTH_REQUIRED");
            assertThat(post(server, "/team/catalog", env.get("READER"), StateJson.object()).path("user").asText()).isEqualTo("reader");
            int port = new java.net.URL(server.origin()).getPort();
            try (java.net.Socket request = new java.net.Socket(address, port)) {
                request.setSoTimeout(5000);
                String headers = "GET / HTTP/1.1\r\nHost: " + address + ":" + port
                        + "\r\nOrigin: http://unrelated.example\r\nConnection: close\r\n\r\n";
                request.getOutputStream().write(headers.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                java.io.BufferedReader response = new java.io.BufferedReader(new java.io.InputStreamReader(
                        request.getInputStream(), java.nio.charset.StandardCharsets.US_ASCII));
                assertThat(response.readLine()).startsWith("HTTP/1.1 403");
            }
        }
    }

    @Test void driverDownloadPolicyAgreesWithThePublishedConfigurationAndActualRun() throws Exception {
        Map<String,String> env = catalogFixture();
        env.put("FLYDB_DRIVER_DOWNLOAD", "never");
        env.put("FLYDB_OFFLINE", "true");
        Path manifest = dir.resolve("team.json");
        ObjectNode registry = StateJson.read(manifest);
        ObjectNode admin = (ObjectNode) registry.at("/users/admin");
        admin.put("editConfigFiles", true);
        ((ObjectNode) admin.path("grants")).put("orders/prod", "manage");
        java.util.concurrent.atomic.AtomicInteger requests = new java.util.concurrent.atomic.AtomicInteger();
        com.sun.net.httpserver.HttpServer mirror = com.sun.net.httpserver.HttpServer.create(
                new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        mirror.createContext("/", exchange -> {
            requests.incrementAndGet();
            exchange.sendResponseHeaders(404, -1);
            exchange.close();
        });
        mirror.start();
        try {
            Files.write(dir.resolve("settings.xml"), ("<settings><mirrors><mirror><id>test</id><mirrorOf>*</mirrorOf>"
                    + "<url>http://127.0.0.1:" + mirror.getAddress().getPort() + "/repo</url>"
                    + "</mirror></mirrors></settings>").getBytes("UTF-8"));
            java.io.ByteArrayOutputStream archive = new java.io.ByteArrayOutputStream();
            try (java.util.zip.ZipOutputStream zip = new java.util.zip.ZipOutputStream(archive)) {
                zip.putNextEntry(new java.util.zip.ZipEntry("V1__probe.sql"));
                zip.write("SELECT 1;".getBytes("UTF-8"));
            }
            Files.write(dir.resolve("v1.zip"), archive.toByteArray());
            ((ObjectNode) registry.at("/projects/orders/releases/v1")).put("sha256",
                    com.flydb.runtime.config.ConfigurationDocument.digest(archive.toByteArray()));
            StateJson.write(manifest, registry);
            String connection = "flydb.url=jdbc:mysql://127.0.0.1:1/fixture\n"
                    + "flydb.driver=com.flydb.fixture.MissingDriver\nflydb.driver-coordinate=fixture:missing-driver:0.0.0\n"
                    + "flydb.maven-settings=" + dir.resolve("settings.xml") + "\n"
                    + "flydb.maven-local-repository=" + dir.resolve("m2") + "\n"
                    + "flydb.driver-cache=" + dir.resolve("cache") + "\n";
            Files.write(dir.resolve("qa.conf"), connection.getBytes("UTF-8"));
            try (TeamService team = new TeamService(new TeamCatalog(manifest, env), dir.resolve("state"), dir, env)) {
                ObjectNode target = StateJson.object().put("project", "orders").put("environment", "qa").put("expectedConfig", "default");
                for (String[] values : new String[][] {{"auto", "true"}, {"auto", "false"}, {"never", "false"}}) {
                    ObjectNode original = team.call("admin", "configFile", target);
                    String saved = connection + "flydb.driver-download=" + values[0] + "\nflydb.offline=" + values[1] + "\n";
                    team.call("admin", "saveConfigFile", target.deepCopy().put("revision", original.path("revision").asText()).put("content", saved));
                    boolean canDownload = "auto".equals(values[0]) && "false".equals(values[1]);
                    ObjectNode settings = team.call("admin", "settings", target);
                    assertThat(settings.at("/snapshot/effective/flydb.offline").asText()).isEqualTo(values[1]);
                    assertThat(settings.at("/snapshot/effective/flydb.driver-download").asText()).isEqualTo(canDownload ? "auto" : "never");
                    assertThat(settings.at("/snapshot/sources/flydb.driver-download").asText())
                            .isEqualTo("true".equals(values[1]) ? "OFFLINE_MODE" : "FILE");
                    requests.set(0);
                    ObjectNode validation = team.call("admin", "validate", target.deepCopy().put("release", "v1"));
                    assertThat(validation.path("status").asText()).isEqualTo("FAILED");
                    assertThat(validation.at("/error/code").asText()).isEqualTo("FLYDB-1003");
                    assertThat(requests.get() > 0).isEqualTo(canDownload);
                }
            }
        } finally { mirror.stop(0); }
    }

    @Test void environmentRemovalPreservesHistoryPermissionsAndIndependentWorkspace() throws Exception {
        Map<String,String> env = catalogFixture();
        Path file = dir.resolve("team.json"), state = dir.resolve("state");
        ObjectNode target = StateJson.object().put("project", "orders").put("environment", "qa");
        ObjectNode input = target.deepCopy().put("revision", "none");
        String taskId;
        String removedRevision;
        try (TeamService team = new TeamService(new TeamCatalog(file, env), state, dir, env)) {
            team.call("admin", "duplicateEnvironment", target.deepCopy().put("name", "uat"));
            assertThatThrownBy(() -> team.call("reader", "renameEnvironment", input))
                    .hasFieldOrPropertyWithValue("status", 403);
            ObjectNode renamed = team.call("admin", "renameEnvironment", input.deepCopy().put("displayName", "订单测试"));
            assertThat(team.call("reader", "catalog", StateJson.object()).at("/environments/0/displayName").asText()).isEqualTo("订单测试");
            ObjectNode remove = target.deepCopy().put("revision", renamed.path("revision").asText());
            assertThatThrownBy(() -> team.call("admin", "removeEnvironment", remove))
                    .hasFieldOrPropertyWithValue("status", 400);
            RunStore store = new RunStore(state);
            try (RunStore.Writer writer = store.start(target.deepCopy().put("command", "migrate").put("actor", "operator"))) {
                taskId = writer.id();
                writer.finish("SUCCEEDED", StateJson.object(), "PASSED");
            }
            ObjectNode removed = team.call("admin", "removeEnvironment", remove.put("confirmed", true));
            removedRevision = removed.path("revision").asText();
            assertThat(team.call("reader", "catalog", StateJson.object()).path("environments").findValuesAsText("environment"))
                    .contains("uat").doesNotContain("qa");
            assertThat(team.call("reader", "catalog", StateJson.object()).path("removedEnvironments")).isEmpty();
            assertThat(team.call("admin", "catalog", StateJson.object()).at("/removedEnvironments/0/environment").asText()).isEqualTo("qa");
            assertThatThrownBy(() -> team.call("operator", "preview", target.deepCopy().put("release", "v1"), "MCP"))
                    .hasFieldOrPropertyWithValue("status", 410);
            assertThat(team.call("reader", "history", target).path("tasks").findValuesAsText("id")).containsExactly(taskId);
        }
        try (TeamService restarted = new TeamService(new TeamCatalog(file, env), state, dir, env)) {
            assertThat(restarted.call("reader", "task", StateJson.object().put("taskId", taskId)).path("verification").asText())
                    .isEqualTo("PASSED");
            assertThatThrownBy(() -> restarted.call("admin", "restoreEnvironment", input))
                    .hasFieldOrPropertyWithValue("status", 409);
            restarted.call("admin", "restoreEnvironment", target.deepCopy().put("revision", removedRevision));
            ObjectNode restored = restarted.call("reader", "catalog", StateJson.object());
            assertThat(restored.path("environments").findValuesAsText("environment")).contains("qa", "uat");
            assertThat(restored.at("/environments/0/displayName").asText()).isEqualTo("订单测试");
            assertThat(restored.at("/environments/0/releases/0").asText()).isEqualTo("v1");
        }
    }

    @Test void changingEnvironmentIdPreservesAliasesGrantsGroupsAndHistoryAcrossRestart() throws Exception {
        Map<String,String> env = catalogFixture();
        Path file = dir.resolve("team.json"), state = dir.resolve("state");
        ObjectNode registry = StateJson.read(file);
        ObjectNode admin = (ObjectNode) registry.at("/users/admin");
        admin.put("manageUsers", true).put("editConfigFiles", true);
        ((ObjectNode) admin.path("grants")).put("orders/prod", "manage");
        StateJson.write(file, registry);
        ObjectNode old = StateJson.object().put("project", "orders").put("environment", "qa");
        ObjectNode first = old.deepCopy().put("environment", "stage-one");
        ObjectNode latest = old.deepCopy().put("environment", "uat");
        String task;
        try (TeamService service = new TeamService(new TeamCatalog(file, env), state, dir, env)) {
            RunStore store = new RunStore(state);
            try (RunStore.Writer writer = store.start(old.deepCopy().put("actor", "operator").put("command", "migrate"))) {
                task = writer.id();
                writer.finish("SUCCEEDED", StateJson.object(), "PASSED");
            }
            ObjectNode group = service.call("reader", "organize", StateJson.object().put("revision", "initial")
                    .put("action", "create").put("newName", "测试组"));
            service.call("reader", "organize", StateJson.object().put("revision", group.path("groupRevision").asText())
                    .put("action", "moveProfile").put("profileId", "orders/qa").put("name", "测试组"));
            assertThatThrownBy(() -> service.call("admin", "renameEnvironment", old.deepCopy().put("revision", "none").put("newEnvironment", "PROD")))
                    .hasFieldOrPropertyWithValue("status", 409);
            ObjectNode renamed = service.call("admin", "renameEnvironment", old.deepCopy()
                    .put("revision", "none").put("newEnvironment", "stage-one"));
            service.call("admin", "renameEnvironment", first.deepCopy()
                    .put("revision", renamed.path("revision").asText()).put("newEnvironment", "uat"));
            assertThat(service.call("reader", "catalog", StateJson.object()).at("/environments/0/group").asText()).isEqualTo("测试组");
            ObjectNode config = service.call("admin", "configFile", latest.deepCopy().put("expectedConfig", "default"));
            assertThat(config.path("references")).anyMatch(scope -> scope.asText().equals("orders/uat · default"));
            ObjectNode users = service.manageUsers("admin", StateJson.object(), false);
            assertThat(users.path("scopes")).anyMatch(scope -> "orders/uat".equals(scope.asText()));
            ObjectNode change = StateJson.object().put("username", "reader").put("revision", "none").put("disabled", false);
            change.putObject("grants").put("orders/uat", "execute");
            service.manageUsers("admin", change, true);
            assertThatThrownBy(() -> service.call("admin", "duplicateEnvironment", latest.deepCopy().put("name", "QA")))
                    .hasFieldOrPropertyWithValue("status", 409);
        }
        try (TeamService service = new TeamService(new TeamCatalog(file, env), state, dir, env)) {
            assertThat(service.call("reader", "catalog", StateJson.object(), "MCP").at("/environments/0/environment").asText()).isEqualTo("uat");
            assertThat(service.call("reader", "catalog", StateJson.object(), "MCP").at("/environments/0/role").asText()).isEqualTo("execute");
            for (ObjectNode address : Arrays.asList(old, first, latest)) {
                assertThat(service.call("reader", "tasks", address, "MCP").at("/tasks/0/id").asText()).isEqualTo(task);
                assertThat(service.call("reader", "history", address).at("/tasks/0/environment").asText()).isEqualTo("uat");
            }
            assertThat(service.call("reader", "task", StateJson.object().put("taskId", task)).path("verification").asText()).isEqualTo("PASSED");
        }
    }

    @Test void editsAreScopedToOneEnvironmentAndPublishingPinsTheOriginalAndNewVersion() throws Exception {
        Map<String,String> env = catalogFixture();
        TeamCatalog config = new TeamCatalog(dir.resolve("team.json"), env);
        ObjectNode target = StateJson.object().put("project","orders").put("environment","qa");
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        try (java.util.zip.ZipOutputStream zip = new java.util.zip.ZipOutputStream(bytes)) {
            zip.putNextEntry(new java.util.zip.ZipEntry("db/V1__check.sql"));
            zip.write("SELECT 1;".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        String sha;
        try (TeamService team = new TeamService(config, dir.resolve("state"), dir, env)) {
            assertThatThrownBy(() -> team.upload("reader","orders","qa","none",new java.io.ByteArrayInputStream(bytes.toByteArray())))
                    .isInstanceOf(WebException.class);
            ObjectNode draft = team.upload("admin","orders","qa","none",new java.io.ByteArrayInputStream(bytes.toByteArray()));
            assertThat(draft.path("files")).hasSize(1);
            assertThat(draft.path("updatedBy").asText()).isEqualTo("admin");
            ObjectNode publish = target.deepCopy().put("revision",draft.get("revision").asText()).put("release","r1");
            sha = team.call("admin","publish",publish).get("sha256").asText();
            assertThat(team.call("reader","releaseFiles",target.deepCopy().put("release","r1")).get("sha256").asText()).isEqualTo(sha);
            assertThatThrownBy(() -> team.call("operator","draft",target)).isInstanceOf(WebException.class);
            draft = team.call("admin","beginDraft",target.deepCopy().put("base","r1").put("revision","none"));
            ObjectNode edit = target.deepCopy().put("path","db/V1__check.sql").put("text","SELECT 2;")
                    .put("revision",draft.get("revision").asText());
            assertThatThrownBy(() -> team.call("admin","saveFile",edit.deepCopy().put("path","../x.sql"))).isInstanceOf(WebException.class);
            ObjectNode changed = team.call("admin","saveFile",edit);
            assertThatThrownBy(() -> team.call("admin","saveFile",edit)).isInstanceOf(WebException.class);
            assertThat(team.call("admin","draftFile",edit).get("text").asText()).isEqualTo("SELECT 2;");
            publish.put("revision",changed.get("revision").asText());
            assertThatThrownBy(() -> team.call("admin","publish",publish)).isInstanceOf(WebException.class);
            assertThat(team.call("admin","publish",publish.put("release","r2")).get("sha256").asText()).isNotEqualTo(sha);
        }
        try (TeamService restarted = new TeamService(config, dir.resolve("state"), dir, env)) {
            assertThat(restarted.call("reader","releaseFiles",target.deepCopy().put("release","r1")).get("sha256").asText()).isEqualTo(sha);
            assertThat(restarted.call("reader","releaseFiles",target.deepCopy().put("release","r1")).path("publishedBy").asText()).isEqualTo("admin");
            assertThat(restarted.call("reader","catalog",StateJson.object()).at("/environments/0/releases").toString()).contains("r2","r1");
            assertThatThrownBy(() -> restarted.call("reader","releaseFiles",target.deepCopy().put("environment","prod").put("release","r2"))).isInstanceOf(WebException.class);
        }
    }

    @Test void removingReleaseIsDurableAndScopedAndPreservesDraftAndCopies() throws Exception {
        Map<String,String> env = catalogFixture();
        TeamCatalog catalog = new TeamCatalog(dir.resolve("team.json"), env);
        Path state = dir.resolve("state");
        ObjectNode scope = StateJson.object().put("project", "orders").put("environment", "qa");
        ObjectNode release = scope.deepCopy().put("release", "r1");
        ObjectNode registered = scope.deepCopy().put("release", "v1");
        String draftRevision;
        try (TeamService team = new TeamService(catalog, state, dir, env)) {
            ObjectNode draft = team.call("admin", "saveFile", scope.deepCopy().put("base", "").put("revision", "none")
                    .put("path", "V1__test.sql").put("text", "SELECT 1;"));
            team.call("admin", "publish", release.deepCopy().put("revision", draft.path("revision").asText()));
            team.call("admin", "duplicateEnvironment", scope.deepCopy().put("name", "before"));
            draftRevision = team.call("admin", "beginDraft", scope.deepCopy().put("base", "r1").put("revision", "none")).path("revision").asText();
            for (String who : Arrays.asList("reader", "operator"))
                assertThatThrownBy(() -> team.call(who, "removeRelease", release)).hasFieldOrPropertyWithValue("status", 403);
            ObjectNode removed = team.call("admin", "removeRelease", release);
            assertThat(team.call("admin", "removeRelease", release)).isEqualTo(removed);
            team.call("admin", "removeRelease", registered);
            team.call("admin", "duplicateEnvironment", scope.deepCopy().put("name", "after"));
        }
        try (TeamService team = new TeamService(catalog, state, dir, env)) {
            for (String action : Arrays.asList("releaseFiles", "preview", "validate"))
                assertThatThrownBy(() -> team.call("reader", action, release)).hasFieldOrPropertyWithValue("code", "RELEASE_REMOVED");
            assertThatThrownBy(() -> team.call("reader", "releaseFiles", registered)).hasFieldOrPropertyWithValue("status", 410);
            for (com.fasterxml.jackson.databind.JsonNode row : team.call("admin", "catalog", scope).path("environments")) {
                if ("before".equals(row.path("environment").asText())) assertThat(row.path("releases")).hasSize(2);
                else assertThat(row.path("releases")).isEmpty();
            }
            assertThat(team.call("reader", "releaseFiles", release.deepCopy().put("environment", "before")).path("files")).hasSize(1);
            assertThat(team.call("admin", "draftFile", scope.deepCopy().put("path", "V1__test.sql")).path("text").asText()).isEqualTo("SELECT 1;");
            assertThatThrownBy(() -> team.call("admin", "publish", release.deepCopy().put("revision", draftRevision))).hasFieldOrPropertyWithValue("code", "VERSION_EXISTS");
            assertThat(team.call("admin", "publish", scope.deepCopy().put("release", "r2").put("revision", draftRevision)).path("release").asText()).isEqualTo("r2");
        }
    }

    @Test void removedReleaseBlocksNewSubmissionsButPreviousReceiptsCanBeReopened() throws Exception {
        Map<String,String> env = catalogFixture();
        TeamCatalog config = new TeamCatalog(dir.resolve("team.json"), env);
        Path state = dir.resolve("state");
        RunStore journal = new RunStore(state);
        String planId = UUID.randomUUID().toString();
        ObjectNode release = StateJson.object().put("project","orders").put("environment","qa").put("release","v1");
        ObjectNode meta = release.deepCopy().put("command","plan").put("config","default").put("actor","operator")
                .put("artifactSha256", config.projects.at("/orders/releases/v1/sha256").asText());
        String reference;
        try (RunStore.Writer writer = journal.start(meta)) {
            reference = writer.id();
            writer.finish("SUCCEEDED", StateJson.object().put("planId", planId), "NOT_RUN");
        }
        ObjectNode confirmation = StateJson.object().put("reference", reference).put("confirmed", true);
        try (TeamService team = new TeamService(config, state, dir, env)) {
            team.call("admin", "removeRelease", release);
            assertThatThrownBy(() -> team.call("operator", "apply", confirmation)).hasFieldOrPropertyWithValue("code", "RELEASE_REMOVED");
            assertThat(team.call("reader", "task", StateJson.object().put("taskId", reference)).path("release").asText()).isEqualTo("v1");
            String execution = reference.substring(0,14) + planId;
            try (RunStore.Writer writer = journal.startIdentified(execution, meta.deepCopy().put("command", "migrate"))) {
                writer.finish("SUCCEEDED", StateJson.object(), "PASSED");
            }
            assertThat(team.call("operator", "apply", confirmation).path("id").asText()).isEqualTo(execution);
            assertThat(team.call("reader", "task", StateJson.object().put("taskId", execution)).path("verification").asText()).isEqualTo("PASSED");
        }
    }

    @Test void firstSaveCreatesDraftAtomicallyAndPreservesPublishedFiles() throws Exception {
        Map<String,String> env = catalogFixture();
        TeamCatalog config = new TeamCatalog(dir.resolve("team.json"), env);
        ObjectNode scope = StateJson.object().put("project", "orders").put("environment", "qa");
        try (TeamService team = new TeamService(config, dir.resolve("state"), dir, env)) {
            ObjectNode first = scope.deepCopy().put("path", "db/V1__test.sql").put("text", "SELECT 1;")
                    .put("revision", "none").put("base", "").put("createOnly", true);
            ObjectNode empty = team.call("admin", "saveFile", first);
            team.call("admin", "publish", scope.deepCopy().put("revision", empty.path("revision").asText()).put("release", "r1"));

            ObjectNode suggest = scope.deepCopy().put("release", "r1").put("revision", "none").put("description", "add index");
            assertThat(team.call("admin","suggestScript",suggest).path("path").asText()).isEqualTo("db/V2__add_index.sql");
            assertThatThrownBy(() -> team.call("reader","suggestScript",suggest)).isInstanceOf(WebException.class);
            assertThatThrownBy(() -> team.call("admin","suggestScript",suggest.deepCopy().put("scriptVersion","1"))).isInstanceOf(WebException.class);
            assertThat(team.call("admin","draft",scope).path("revision").asText()).isEqualTo("none");

            ObjectNode edit = first.deepCopy().put("base", "r1").put("text", "SELECT 2;");
            assertThatThrownBy(() -> team.call("admin", "saveFile", edit)).hasMessageContaining("文件已存在");
            assertThat(team.call("admin", "draft", scope).path("revision").asText()).isEqualTo("none");
            edit.put("createOnly", false);
            ObjectNode saved = team.call("admin", "saveFile", edit);
            assertThat(saved.path("base").asText()).isEqualTo("r1");
            assertThat(team.call("admin","suggestScript",scope.deepCopy()
                    .put("revision",saved.path("revision").asText()).put("description","next")).path("path").asText()).isEqualTo("db/V2__next.sql");
            team.call("admin","duplicateEnvironment",scope.deepCopy().put("name","copy"));
            ObjectNode copy = scope.deepCopy().put("environment","copy");
            assertThat(team.call("reader","releaseFile",copy.deepCopy().put("release","r1").put("path","db/V1__test.sql")).path("text").asText()).isEqualTo("SELECT 1;");
            assertThat(team.call("admin","draft",copy).path("revision").asText()).isEqualTo("none");

            assertThat(team.call("reader", "releaseFile", edit.deepCopy().put("release", "r1")).path("text").asText()).isEqualTo("SELECT 1;");
            assertThatThrownBy(() -> team.call("admin", "saveFile", edit)).hasMessageContaining("重新加载");
            edit.put("revision", saved.path("revision").asText()).put("base", "").put("text", "SELECT 3;");
            assertThatThrownBy(() -> team.call("admin", "saveFile", edit)).hasMessageContaining("替换");
            assertThat(team.call("admin", "draftFile", edit).path("text").asText()).isEqualTo("SELECT 2;");
            edit.put("replaceDraft", true);
            assertThat(team.call("admin", "saveFile", edit).path("base").asText()).isEmpty();
        }
    }

    @Test void renamesAndRemovalsSurvivePublicationAndPreserveOriginalBytes() throws Exception {
        Map<String,String> env = catalogFixture();
        TeamCatalog config = new TeamCatalog(dir.resolve("team.json"), env);
        ObjectNode scope = StateJson.object().put("project", "orders").put("environment", "qa");
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        byte[] binary = new byte[]{0, -1, 13, 10};
        try (java.util.zip.ZipOutputStream zip = new java.util.zip.ZipOutputStream(bytes)) {
            for (String name : Arrays.asList("assets/logo.bin", "sql/V1__example.sql", "obsolete.txt")) {
                zip.putNextEntry(new java.util.zip.ZipEntry(name));
                zip.write(name.endsWith(".bin") ? binary : "SELECT 1;".getBytes(java.nio.charset.StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        Path state = dir.resolve("state");
        try (TeamService team = new TeamService(config, state, dir, env)) {
            ObjectNode uploaded = team.upload("admin","orders","qa","none",new java.io.ByteArrayInputStream(bytes.toByteArray()));
            team.call("admin","publish",scope.deepCopy().put("release","r1").put("revision",uploaded.get("revision").asText()));
            ObjectNode edit = scope.deepCopy().put("base","r1").put("revision","none").put("originalPath","assets/logo.bin");
            assertThatThrownBy(() -> team.call("admin","saveFile",edit.deepCopy().put("path","obsolete.txt"))).hasMessageContaining("文件已存在");
            ObjectNode draft = team.call("admin","saveFile",edit.put("path","static/icon.bin"));
            ObjectNode remove = scope.deepCopy().put("path","obsolete.txt").put("revision",draft.get("revision").asText());
            assertThatThrownBy(() -> team.call("reader","deleteFile",remove)).isInstanceOf(WebException.class);
            draft = team.call("admin","deleteFile",remove);
            assertThatThrownBy(() -> team.call("admin","deleteFile",remove)).hasMessageContaining("重新加载");
            team.call("admin","publish",scope.deepCopy().put("release","r2").put("revision",draft.get("revision").asText()));
        }
        ReleaseArchive archives = new ReleaseArchive(state);
        TeamReleaseWorkspace versions = new TeamReleaseWorkspace(state.resolve("workspaces/orders/qa"), archives, config, config.projects.path("orders").path("releases"));
        assertThat(Files.readAllBytes(versions.materialize("r2").resolve("static/icon.bin"))).containsExactly(binary);
        assertThat(versions.materialize("r2").resolve("obsolete.txt")).doesNotExist();
        assertThat(versions.materialize("r2").resolve("assets/logo.bin")).doesNotExist();
        assertThat(versions.materialize("r1").resolve("assets/logo.bin")).exists();

        try (TeamService team = new TeamService(config, state, dir, env)) {
            ObjectNode edit = scope.deepCopy().put("base","r2").put("revision","none").put("originalPath","sql/V1__example.sql")
                    .put("path","V1__edited.sql").put("text","SELECT 2;");
            ObjectNode draft = team.call("admin","saveFile",edit);
            ObjectNode rename = scope.deepCopy().put("revision",draft.get("revision").asText()).put("originalPath","V1__edited.sql").put("path","sql/V1__final.sql");
            draft = team.call("admin","saveFile",rename);
            assertThat(team.call("admin","draftFile",rename).path("text").asText()).isEqualTo("SELECT 2;");
            team.call("admin","publish",scope.deepCopy().put("release","r3").put("revision",draft.get("revision").asText()));
            assertThat(team.call("reader","releaseFile",rename.put("release","r3")).path("text").asText()).isEqualTo("SELECT 2;");
        }
    }

    @Test void environmentSettingsAreScopedVersionedAndInherited() throws Exception {
        Map<String,String> env = catalogFixture();
        Path conf = dir.resolve("qa.conf");
        byte[] original = ("flydb.table=base_history\nflydb.password=local-secret-marker\n" +
                "flydb.placeholders.customer=private-placeholder-value\n").getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Files.write(conf, original);
        TeamCatalog config = new TeamCatalog(dir.resolve("team.json"), env);
        ObjectNode scope = StateJson.object().put("project","orders").put("environment","qa");
        try (TeamService service = new TeamService(config, dir.resolve("state"), dir, env)) {
            ObjectNode view = service.call("reader","settings",scope);
            assertThat(view.at("/snapshot/secretKeys").isArray()).isTrue();
            assertThat(view.at("/snapshot/sources/flydb.password").asText()).isEqualTo("FILE");
            assertThat(view.toString()).doesNotContain("local-secret-marker","private-placeholder-value", conf.toString());
            assertThat(view.at("/snapshot/sources/flydb.locations").asText()).isEqualTo("RELEASE");
            ObjectNode patch = scope.deepCopy().put("revision",view.at("/snapshot/revision").asText()).put("expectedConfig","default");
            patch.putObject("values").put("flydb.table","online_history");
            assertThatThrownBy(() -> service.call("operator","saveSettings",patch)).isInstanceOf(WebException.class);
            ObjectNode invalid = patch.deepCopy();
            invalid.putObject("values").put("flydb.url","jdbc:other");
            assertThatThrownBy(() -> service.call("admin","saveSettings",invalid)).isInstanceOf(WebException.class);
            invalid.putObject("values").put("flydb.out-of-order","bad-value");
            assertThatThrownBy(() -> service.call("admin","saveSettings",invalid)).isInstanceOf(WebException.class);
            ObjectNode updated = service.call("admin","saveSettings",patch);
            assertThat(updated.at("/snapshot/sources/flydb.table").asText()).isEqualTo("TEAM");
            assertThat(updated.path("table").asText()).isEqualTo("online_history");
            assertThatThrownBy(() -> service.call("admin","saveSettings",patch)).isInstanceOf(WebException.class);
            service.call("admin","configure",scope.deepCopy().put("config","next").put("expectedConfig","default"));
            assertThat(service.call("reader","settings",scope).path("table").asText()).isEqualTo("base_history");
            service.call("admin","configure",scope.deepCopy().put("config","default").put("expectedConfig","next"));
        }
        try (TeamService service = new TeamService(config, dir.resolve("state"), dir, env)) {
            ObjectNode view = service.call("reader","settings",scope);
            assertThat(view.path("table").asText()).isEqualTo("online_history");
            ObjectNode reset = scope.deepCopy().put("expectedConfig","default").put("revision",view.at("/snapshot/revision").asText());
            reset.putObject("values").putNull("flydb.table");
            assertThat(service.call("admin","saveSettings",reset).path("table").asText()).isEqualTo("base_history");
            assertThat(Files.readAllBytes(conf)).containsExactly(original);
        }
    }

    @Test void originalConfigEditorIsExplicitlyAuthorizedAndWritesTheRegisteredFile() throws Exception {
        Map<String,String> env = catalogFixture();
        Path deployment = dir.resolve("team.json"), conf = dir.resolve("qa.conf");
        String original = "# 原始连接\r\nflydb.url=jdbc:mysql://localhost/qa\r\nflydb.user=old\r\nflydb.password=${env:DB_PASS}\r\ncustom=one\\\r\n  two\r\n";
        env.put("DB_PASS","resolved-secret");
        Files.write(conf, original.getBytes("UTF-8"));
        ObjectNode scope = StateJson.object().put("project","orders").put("environment","qa").put("expectedConfig","default");
        Path state = dir.resolve("state");
        try (TeamService service = new TeamService(new TeamCatalog(deployment,env),state,dir,env)) {
            assertThatThrownBy(() -> service.call("admin","configFile",scope)).isInstanceOf(WebException.class);
        }
        ObjectNode registry = StateJson.read(deployment);
        ((ObjectNode)registry.at("/users/admin")).put("editConfigFiles",true);
        StateJson.write(deployment, registry);
        try (TeamService service = new TeamService(new TeamCatalog(deployment,env),state,dir,env)) {
            // 另一个无管理权的环境直接引用同一文件时，不能借当前环境读写。
            assertThatThrownBy(() -> service.call("admin","configFile",scope)).isInstanceOf(WebException.class);
        }
        ((ObjectNode)registry.at("/users/admin/grants")).put("orders/prod","manage");
        StateJson.write(deployment, registry);
        try (TeamService service = new TeamService(new TeamCatalog(deployment,env),state,dir,env)) {
            ObjectNode file = service.call("admin","configFile",scope);
            assertThat(file.path("content").asText()).isEqualTo(original);
            assertThat(file.path("references")).hasSize(4);
            assertThat(file.toString()).doesNotContain("resolved-secret");
            String edited = original.replace("localhost/qa","localhost/new_db").replace("user=old","user=new");
            ObjectNode write = scope.deepCopy().put("revision",file.path("revision").asText()).put("content",edited);
            assertThatThrownBy(() -> service.call("reader","configFile",scope)).isInstanceOf(WebException.class);
            assertThatThrownBy(() -> service.call("operator","saveConfigFile",write)).isInstanceOf(WebException.class);
            assertThatThrownBy(() -> service.call("admin","saveConfigFile",write.deepCopy().put("expectedConfig","next"))).isInstanceOf(WebException.class);
            assertThatThrownBy(() -> service.call("admin","saveConfigFile",write.deepCopy().put("content","flydb.out-of-order=invalid\n"))).isInstanceOf(WebException.class);
            assertThat(Files.readAllBytes(conf)).containsExactly(original.getBytes("UTF-8"));
            service.call("admin","saveConfigFile",write);
            assertThat(Files.readAllBytes(conf)).containsExactly(edited.getBytes("UTF-8"));
            assertThat(service.call("reader","settings",scope).path("target").asText()).endsWith("/new_db");
            assertThat(service.call("admin","settings",scope.deepCopy().put("environment","prod")).at("/snapshot/effective/flydb.user").asText()).isEqualTo("new");
            Files.write(conf,("# 外部修改\n"+edited).getBytes("UTF-8"));
            assertThatThrownBy(() -> service.call("admin","saveConfigFile",write)).isInstanceOf(WebException.class);
            assertThat(new String(Files.readAllBytes(conf),"UTF-8")).startsWith("# 外部修改");
            Files.write(conf,"flydb.user=\\uXXXX".getBytes("UTF-8"));
            ObjectNode broken = service.call("admin","configFile",scope);
            service.call("admin","saveConfigFile",write.put("revision",broken.path("revision").asText()));
            assertThat(Files.readAllBytes(conf)).containsExactly(edited.getBytes("UTF-8"));
        }
    }

    @Test void createsIndependentConnectionsAndSharesOnlyAccess() throws Exception {
        Map<String,String> env = catalogFixture();
        Path deployment = dir.resolve("team.json"), state = dir.resolve("state");
        ObjectNode registry = StateJson.read(deployment);
        ((ObjectNode)registry.at("/users/admin")).put("editConfigFiles", true);
        StateJson.write(deployment, registry);
        ObjectNode request = StateJson.object().put("project", "orders").put("environment", "uat")
                .put("accessFrom", "qa").put("url", "jdbc:mysql://localhost/acceptance")
                .put("user", "tester").put("password", "test-only-pw");
        ObjectNode scope = StateJson.object().put("project","orders").put("environment","uat").put("expectedConfig","default");
        try (TeamService team = new TeamService(new TeamCatalog(deployment, env), state, dir, env)) {
            assertThatThrownBy(() -> team.call("reader", "createEnvironment", request)).isInstanceOf(WebException.class);
            assertThatThrownBy(() -> team.call("admin", "createEnvironment", request, "MCP")).isInstanceOf(WebException.class);
            assertThatThrownBy(() -> team.call("admin", "createEnvironment", request.deepCopy().put("accessFrom","prod"))).isInstanceOf(WebException.class);
            ObjectNode missing = request.deepCopy().put("passwordEnv","NOT_SET");
            missing.remove("password");
            assertThatThrownBy(() -> team.call("admin","createEnvironment",missing)).isInstanceOf(WebException.class);
            assertThat(state.resolve("connections").toFile().list()).isEmpty();
            assertThat(team.call("admin","createEnvironment",request).path("environment").asText()).isEqualTo("uat");
            assertThatThrownBy(() -> team.call("admin","createEnvironment",request.deepCopy().put("environment","UAT"))).isInstanceOf(WebException.class);
            ObjectNode settings = team.call("reader","settings",scope);
            assertThat(settings.path("target").asText()).isEqualTo("jdbc:mysql://localhost/acceptance");
            assertThat(settings.toString()).doesNotContain("test-only-pw");
            assertThat(team.call("reader","catalog",StateJson.object(),"MCP").path("environments").size()).isEqualTo(2);
            ObjectNode file = team.call("admin","configFile",scope);
            assertThat(file.path("references")).hasSize(1);
            assertThat(file.path("content").asText()).contains("flydb.password.file=database.password").doesNotContain("test-only-pw");
            assertThat(team.call("reader","tasks",scope).path("tasks")).isEmpty();
            team.call("admin","duplicateEnvironment",scope.deepCopy().put("name","uat-copy"));
            assertThat(team.call("admin","configFile",scope).path("references")).hasSize(2);
        }
        TeamCatalog catalog = new TeamCatalog(deployment, env);
        try (TeamService team = new TeamService(catalog, state, dir, env)) {
            assertThat(catalog.connectionScope("orders/uat")).isNotEqualTo(catalog.connectionScope("orders/qa"));
            assertThat(catalog.connectionScope("orders/uat-copy")).isEqualTo("orders/uat");
            ObjectNode file = team.call("admin","configFile",scope);
            team.call("admin","saveConfigFile",scope.deepCopy().put("revision",file.path("revision").asText())
                    .put("content",file.path("content").asText().replace("/acceptance","/uat2")));
            assertThat(team.call("reader","settings",scope.deepCopy().put("environment","uat-copy")).path("target").asText()).endsWith("/uat2");
            assertThat(Files.readAllBytes(dir.resolve("qa.conf"))).isEmpty();
            assertThat(new String(Files.readAllBytes(state.resolve("copies.json")),"UTF-8")).doesNotContain("test-only-pw");
        }
    }

    @Test void createsFromASelectedAliasWithOnlyDifferencesAndCanFollowTheSourceFile() throws Exception {
        Map<String,String> env = catalogFixture();
        Path deployment = dir.resolve("team.json"), state = dir.resolve("state");
        ObjectNode registry = StateJson.read(deployment);
        ((ObjectNode)registry.at("/users/admin")).put("editConfigFiles",true);
        Path original = dir.resolve("source.conf");
        ((ObjectNode)registry.at("/projects/orders/environments/qa/configs")).put("next","source.conf");
        String body = "# 原注释\nflydb.config-import=common.conf\nflydb.url=jdbc:mysql://localhost/old\nflydb.user=original\nflydb.password.file=secret-file\n";
        Files.write(original,body.getBytes("UTF-8"));
        Files.write(dir.resolve("common.conf"),"flydb.placeholders.schema=orders\n".getBytes("UTF-8"));
        Files.write(dir.resolve("secret-file"),"template-test-only".getBytes("UTF-8"));
        StateJson.write(deployment,registry);
        ObjectNode source = StateJson.object().put("project","orders").put("environment","qa").put("config","next");
        TeamCatalog catalog = new TeamCatalog(deployment,env);
        try (TeamService team = new TeamService(catalog,state,dir,env)) {
            assertThatThrownBy(() -> team.call("reader","environmentTemplate",source)).isInstanceOf(WebException.class);
            assertThatThrownBy(() -> team.call("admin","environmentTemplate",source.deepCopy().put("config","default"))).isInstanceOf(WebException.class);
            ObjectNode preview = team.call("admin","environmentTemplate",source);
            assertThat(preview.toString()).doesNotContain("template-test-only");
            ObjectNode request = StateJson.object().put("project","orders").put("environment","uat").put("accessFrom","qa")
                    .put("url","jdbc:mysql://localhost/uat");
            request.set("template",source.deepCopy().put("revision",preview.at("/snapshot/revision").asText()));
            request.putObject("optionEdits").put("flydb.table","uat_history").put("flydb.placeholders.schema","uat_orders");
            team.call("admin","createEnvironment",request);
            ObjectNode effective = team.call("reader","settings",request);
            assertThat(effective.path("target").asText()).endsWith("/uat");
            assertThat(effective.path("table").asText()).isEqualTo("uat_history");
            Path copy = Paths.get(catalog.profile("orders","uat","default").path("configPath").asText());
            assertThat(new String(Files.readAllBytes(copy),"UTF-8")).contains("# 原注释","flydb.password.file=secret-file","flydb.placeholders.schema=uat_orders");
            request.with("template").put("inherit",true);
            team.call("admin","createEnvironment",request.put("environment","sit"));
            Files.write(original,body.replace("user=original","user=changed").getBytes("UTF-8"));
            assertThat(team.call("reader","settings",request).at("/snapshot/effective/flydb.user").asText()).isEqualTo("changed");
            assertThat(team.call("reader","settings",request.deepCopy().put("environment","uat")).at("/snapshot/effective/flydb.user").asText()).isEqualTo("original");
            assertThatThrownBy(() -> team.call("admin","createEnvironment",request.put("environment","stale"))).isInstanceOf(WebException.class);
            assertThat(team.call("reader","catalog",StateJson.object()).path("environments")).hasSize(3);
        }
    }

    @Test void copyingIntoAnExistingProjectExplainsHowToChooseAccess() throws Exception {
        Map<String,String> env = catalogFixture();
        Path deployment = dir.resolve("team.json");
        ObjectNode registry = StateJson.read(deployment);
        ((ObjectNode) registry.at("/users/admin")).put("editConfigFiles", true);
        ((ObjectNode) registry.at("/users/reader")).put("editConfigFiles", true);
        ((ObjectNode) registry.at("/users/admin/grants")).put("orders/prod", "manage");
        StateJson.write(deployment, registry);
        Files.write(dir.resolve("qa.conf"), "flydb.url=jdbc:mysql://localhost/source\n".getBytes("UTF-8"));
        try (TeamService team = new TeamService(new TeamCatalog(deployment, env), dir.resolve("state"), dir, env)) {
            ObjectNode source = StateJson.object().put("project", "orders").put("environment", "qa").put("config", "default");
            String revision = team.call("admin", "environmentTemplate", source).at("/snapshot/revision").asText();
            ObjectNode request = StateJson.object().put("project", "7.0").put("environment", "dev");
            request.set("template", source.put("revision", revision));
            team.call("admin", "createEnvironment", request);

            ObjectNode destination = request.deepCopy().put("environment", "sit_oracle");
            assertThatThrownBy(() -> team.call("admin", "createEnvironment", destination))
                    .hasMessageContaining("所属项目").hasMessageNotContaining("accessFrom");
            ObjectNode removed = team.call("admin", "removeEnvironment", request.deepCopy().put("revision", "none").put("confirmed", true));
            assertThatThrownBy(() -> team.call("admin", "createEnvironment", destination))
                    .hasMessageContaining("已删除环境").hasMessageNotContaining("accessFrom");
            assertThatThrownBy(() -> team.call("reader", "createEnvironment", destination))
                    .hasMessageContaining("管理权限").hasMessageNotContaining("已删除环境");
            team.call("admin", "restoreEnvironment", request.deepCopy().put("revision", removed.path("revision").asText()));
            team.call("admin", "createEnvironment", destination.put("accessFrom", "dev"));
            assertThat(team.call("admin", "catalog", StateJson.object()).path("environments").findValuesAsText("environment"))
                    .contains("sit_oracle");
        }
    }

    @Test void firstEnvironmentCanBootstrapAnEmptyServiceAndBeSharedAfterRestart() throws Exception {
        Map<String,String> env = catalogFixture();
        env.put("DB_UAT_PASSWORD","from-service");
        Path deployment = dir.resolve("team.json"), state = dir.resolve("state");
        ObjectNode registry = StateJson.read(deployment);
        registry.putObject("projects");
        for (com.fasterxml.jackson.databind.JsonNode user : registry.path("users")) ((ObjectNode)user).putObject("grants");
        ((ObjectNode)registry.at("/users/admin")).put("editConfigFiles",true);
        StateJson.write(deployment, registry);
        ObjectNode request = StateJson.object().put("project","catalog").put("environment","dev")
                .put("url","jdbc:mysql://localhost/catalog_dev").put("passwordEnv","DB_UAT_PASSWORD");
        TeamCatalog catalog = new TeamCatalog(deployment,env);
        try (TeamService team = new TeamService(catalog,state,dir,env)) {
            team.call("admin","createEnvironment",request);
            assertThat(catalog.canExecute("admin")).isTrue();
            assertThat(team.call("admin","catalog",StateJson.object()).at("/environments/0/role").asText()).isEqualTo("manage");
            assertThat(team.call("admin","catalog",StateJson.object()).at("/environments/0/releases")).isEmpty();
            assertThat(team.call("reader","catalog",StateJson.object()).path("environments")).isEmpty();
            assertThat(team.call("admin","configFile",request.deepCopy().put("expectedConfig","default")).path("content").asText())
                    .contains("flydb.password=${env:DB_UAT_PASSWORD}").doesNotContain("from-service");
        }
        ((ObjectNode)registry.at("/users/reader/grants")).put("catalog/dev","view");
        StateJson.write(deployment,registry);
        try (TeamService team = new TeamService(new TeamCatalog(deployment,env),state,dir,env)) {
            assertThat(team.call("reader","settings",request).path("target").asText()).endsWith("/catalog_dev");
            assertThat(team.call("admin","catalog",StateJson.object()).at("/environments/0/role").asText()).isEqualTo("manage");
        }
    }

    @Test void maintenanceChecksIdentityTargetAndServerCleanPolicyBeforeSubmitting() throws Exception {
        Map<String,String> env = catalogFixture();
        Files.write(dir.resolve("qa.conf"), "flydb.url=jdbc:fixture:unconnected\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        TeamCatalog config = new TeamCatalog(dir.resolve("team.json"), env);
        Path state = dir.resolve("state");
        ObjectNode scope = StateJson.object().put("project","orders").put("environment","qa");
        try (TeamService service = new TeamService(config, state, dir, env)) {
            ObjectNode draft = service.call("admin","beginDraft",scope.deepCopy().put("revision","none"));
            ObjectNode file = scope.deepCopy().put("revision",draft.get("revision").asText()).put("path","V1__check.sql").put("text","SELECT 1;");
            ObjectNode edited = service.call("admin","saveFile",file);
            service.call("admin","publish",scope.deepCopy().put("release","r1").put("revision",edited.get("revision").asText()));
            ObjectNode input = scope.deepCopy().put("release","r1").put("command","clean").put("expectedConfig","default");
            assertThatThrownBy(() -> service.call("operator","prepareMaintenance",input)).isInstanceOf(WebException.class);
            assertThatThrownBy(() -> service.call("operator","undoPreview",input)).isInstanceOf(WebException.class);
            ObjectNode clean = service.call("admin","prepareMaintenance",input);
            assertThat(clean.get("disabled").asBoolean()).isTrue();
            assertThat(clean.get("target").asText()).isEqualTo("jdbc:fixture:unconnected");
            input.put("confirmed",true).put("token",clean.get("token").asText());
            assertThatThrownBy(() -> service.call("admin","runMaintenance",input)).isInstanceOf(WebException.class);
            input.put("confirmationText","CLEAN");
            assertThatThrownBy(() -> service.call("admin","runMaintenance",input)).hasMessageContaining("禁止清空");
            input.put("command","baseline").put("baselineVersion","1");
            ObjectNode baseline = service.call("admin","prepareMaintenance",input);
            assertThat(baseline.get("baselineVersion").asText()).isEqualTo("1");
            input.put("token",baseline.get("token").asText()).put("baselineVersion","2");
            assertThatThrownBy(() -> service.call("admin","runMaintenance",input)).isInstanceOf(WebException.class);
            input.put("command","repair");
            assertThatThrownBy(() -> service.call("admin","runMaintenance",input)).isInstanceOf(WebException.class);
            assertThat(service.call("reader","tasks",scope).path("tasks")).isEmpty();
            // 此配置使用无驱动的测试 URL，只验证任务受理和重试，不会建立数据库连接。
            input.put("command","baseline").put("baselineVersion","1");
            String id = service.call("admin","runMaintenance",input).get("id").asText();
            assertThat(service.call("admin","runMaintenance",input).get("id").asText()).isEqualTo(id);
            assertThat(service.call("reader","tasks",scope).path("tasks")).hasSize(1);
            assertThatThrownBy(() -> service.call("admin","undoApply",StateJson.object().put("reference",id).put("confirmed",true)))
                    .hasMessageContaining("预演");
        }
    }

    @Test void registeredAccountsKeepTheirOwnIdentityAndAccessTokensAcrossRestarts() throws Exception {
        Map<String, String> env = catalogFixture();
        Path manifest = dir.resolve("team.json"), state = dir.resolve("state");
        ObjectNode definition = StateJson.read(manifest);
        ((ObjectNode) definition.at("/users/admin")).put("manageUsers", true);
        StateJson.write(manifest, definition);
        TeamCatalog catalog = new TeamCatalog(manifest, env);
        String password = UUID.randomUUID().toString();
        ObjectNode login = StateJson.object().put("username", "developer").put("password", password);
        String token, id;
        try (TeamService service = new TeamService(catalog, state, dir, env)) {
            TeamAccounts accounts = service.accounts;
            assertThat(accounts.signIn(login, true, null)).isEqualTo("@developer");
            assertThatThrownBy(() -> accounts.signIn(login, true, null)).hasFieldOrPropertyWithValue("code", "ACCOUNT_EXISTS");
            assertThat(accounts.signIn(login, false, null)).isEqualTo("@developer");
            assertThatThrownBy(() -> accounts.signIn(login.deepCopy().put("password","incorrect"), false, null)).hasFieldOrPropertyWithValue("status",401);
            ObjectNode legacy = login.deepCopy().put("username","admin");
            assertThatThrownBy(() -> accounts.signIn(legacy, true, null)).hasFieldOrPropertyWithValue("code", "ACTIVATION_REQUIRED");
            assertThat(accounts.signIn(legacy, true, "Bearer "+env.get("ADMIN"))).isEqualTo("admin");
            accounts.revokeToken("admin", StateJson.object().put("id", "deployment"));
            assertThat(catalog.deploymentIdentity("Bearer " + env.get("ADMIN"))).isNull();
            assertThat(accounts.signIn(legacy, false, null)).isEqualTo("admin");
            assertThat(catalog.role("@developer","orders","qa")).isNull();
            assertThatThrownBy(() -> service.manageUsers("@developer", StateJson.object(), false)).hasFieldOrPropertyWithValue("status",403);
            ObjectNode edit = StateJson.object().put("username","developer").put("disabled",false).put("revision","none");
            edit.putObject("grants").put("orders/qa","execute");
            service.manageUsers("admin",edit,true);
            assertThatThrownBy(() -> service.manageUsers("admin",edit,true)).hasFieldOrPropertyWithValue("status",409);
            assertThat(catalog.canExecute("@developer")).isTrue();
            ObjectNode issued = accounts.createToken("@developer", StateJson.object().put("name","CI"));
            token = issued.get("secret").asText();
            id = issued.at("/tokens/0/id").asText();
            assertThat(catalog.authenticate("Bearer "+token,null,null)).isEqualTo("@developer");
            assertThat(accounts.tokens("@developer").toString()).doesNotContain(token,"digest","hash");
            assertThat(new String(Files.readAllBytes(state.resolve("accounts.json")), "UTF-8")).doesNotContain(password,token);
        }
        TeamCatalog fresh = new TeamCatalog(manifest,env);
        try (TeamService service = new TeamService(fresh,state,dir,env)) {
            TeamAccounts accounts = service.accounts;
            assertThat(fresh.deploymentIdentity("Bearer " + env.get("ADMIN"))).isNull();
            assertThat(accounts.signIn(login,false,null)).isEqualTo("@developer");
            assertThat(fresh.authenticate("Bearer "+token,null,null)).isEqualTo("@developer");
            accounts.revokeToken("admin",StateJson.object().put("id",id));
            assertThat(fresh.authenticate("Bearer "+token,null,null)).isEqualTo("@developer");
            accounts.revokeToken("@developer",StateJson.object().put("id",id));
            assertThatThrownBy(() -> fresh.authenticate("Bearer "+token,null,null)).hasFieldOrPropertyWithValue("status",401);
            String other = accounts.createToken("@developer", StateJson.object().put("name","Agent")).get("secret").asText();
            ObjectNode edit = StateJson.object().put("username","developer").put("disabled",true).put("revision",accounts.record("@developer").path("revision").asText());
            edit.putObject("grants");
            service.manageUsers("admin",edit,true);
            assertThatThrownBy(() -> fresh.authenticate("Bearer "+other,null,null)).hasFieldOrPropertyWithValue("status",401);
            assertThatThrownBy(() -> accounts.signIn(login,false,null)).hasFieldOrPropertyWithValue("status",401);
        }
    }

    private static ObjectNode post(TeamServer server, String path, String token, ObjectNode request) throws Exception {
        java.net.HttpURLConnection connection = (java.net.HttpURLConnection) new java.net.URL(server.origin() + path).openConnection();
        connection.setRequestMethod("POST");
        connection.setRequestProperty("Content-Type", "application/json");
        if (token != null) connection.setRequestProperty("Authorization", "Bearer " + token);
        connection.setDoOutput(true);
        try {
            try (java.io.OutputStream output = connection.getOutputStream()) {
                StateJson.MAPPER.writeValue(output, request);
            }
            try (java.io.InputStream input = connection.getResponseCode() < 400 ? connection.getInputStream() : connection.getErrorStream()) {
                return (ObjectNode) StateJson.MAPPER.readTree(input);
            }
        } finally { connection.disconnect(); }
    }
}
