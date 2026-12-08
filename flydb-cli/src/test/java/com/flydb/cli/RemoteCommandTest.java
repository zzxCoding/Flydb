package com.flydb.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.flydb.runtime.state.StateJson;
import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.assertj.core.api.Assertions.*;

class RemoteCommandTest {
    @TempDir Path dir;

    @Test void remoteHttpRequiresExplicitOptInOffLoopback() {
        String address = "http://192.0.2.10:8822";
        assertThatThrownBy(() -> new RemoteClient(address, "fixture-client", false))
                .hasMessageContaining("--allow-http");
        assertThatCode(() -> new RemoteClient(address, "fixture-client", true)).doesNotThrowAnyException();
        assertThatCode(() -> new RemoteClient("http://127.0.0.1:8822", "fixture-client", false)).doesNotThrowAnyException();
        assertThatThrownBy(() -> new RemoteClient("http://user@192.0.2.10:8822", "fixture-client", true))
                .hasMessageContaining("有效的在线服务地址");
    }

    @Test void remoteCommandsPreserveConfirmationAndCiExitStatus() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        AtomicInteger writes = new AtomicInteger();
        server.createContext("/team/", exchange -> {
            JsonNode input = StateJson.MAPPER.readTree(exchange.getRequestBody());
            String path = exchange.getRequestURI().getPath();
            boolean submit = path.endsWith("/apply");
            int status = 200;
            String body;
            if (!"Bearer fixture-client".equals(exchange.getRequestHeaders().getFirst("Authorization"))
                    || !"CLI".equals(exchange.getRequestHeaders().getFirst("X-Flydb-Client"))) {
                status = 403; body = "{\"code\":\"FORBIDDEN\"}";
            } else if (path.endsWith("/removeRelease") && "orders".equals(input.path("project").asText())
                    && "qa".equals(input.path("environment").asText()) && "v2".equals(input.path("release").asText())) {
                writes.incrementAndGet(); body = "{\"release\":\"v2\",\"removed\":true}";
            } else if (submit && input.path("confirmed").asBoolean() && "my-preview".equals(input.path("reference").asText())) {
                writes.incrementAndGet(); body = "{\"id\":\"run1\",\"status\":\"RUNNING\"}";
            } else if (path.endsWith("/preview") && "orders".equals(input.path("project").asText())
                    && "qa".equals(input.path("environment").asText()) && "v2".equals(input.path("release").asText())) {
                body = "{\"id\":\"my-preview\",\"status\":\"SUCCEEDED\",\"reference\":\"my-preview\"}";
            } else if (path.endsWith("/task") && "run1".equals(input.path("taskId").asText())) {
                body = "{\"id\":\"run1\",\"command\":\"migrate\",\"status\":\"SUCCEEDED\",\"verification\":\"FAILED\"}";
            } else { status = 409; body = "{\"code\":\"CONFIG_CHANGED\",\"detail\":\"需要重新预演\"}"; }
            byte[] data = body.getBytes("UTF-8");
            exchange.getResponseHeaders().set("Content-Type","application/json");
            exchange.sendResponseHeaders(status,data.length);
            try (OutputStream out = exchange.getResponseBody()) { out.write(data); }
        });
        server.start();
        try {
            Map<String,String> env = new HashMap<>();
            env.put("FLYDB_SERVER_URL","http://127.0.0.1:"+server.getAddress().getPort());
            env.put("FLYDB_TEAM_TOKEN","fixture-client");
            env.put("FLYDB_REMOTE_SCOPE","orders/qa");
            assertThat(run(env,0,"remote","preview","v2").at("/remote/reference").asText()).isEqualTo("my-preview");
            run(env,4,"remote","apply","my-preview");
            run(env,4,"--dry-run","remote","apply","my-preview","--confirm");
            run(env,4,"remote","apply","my-preview","--confirm","--dry-run");
            assertThat(writes.get()).isZero();
            run(env,0,"remote","apply","my-preview","--confirm");
            assertThat(writes.get()).isEqualTo(1);
            run(env,4,"remote","remove-release","v2");
            assertThat(writes.get()).isEqualTo(1);
            assertThat(run(env,0,"remote","remove-release","v2","--confirm").at("/remote/removed").asBoolean()).isTrue();
            assertThat(writes.get()).isEqualTo(2);
            assertThat(run(env,2,"remote","wait","run1").at("/remote/verification").asText()).isEqualTo("FAILED");
            assertThat(run(env,4,"remote","task","missing").at("/error/detail").asText()).contains("CONFIG_CHANGED");
            env.put("FLYDB_SERVER_URL","http://intranet.example");
            run(env,4,"remote","catalog");
        } finally { server.stop(0); }
    }

    private JsonNode run(Map<String,String> env, int expected, String...args) throws Exception {
        List<String> command = new ArrayList<>(Arrays.asList(args)); command.add("--json");
        StringWriter out = new StringWriter(), err = new StringWriter();
        int status = new FlydbCli(new PrintWriter(out,true),new PrintWriter(err,true),env,dir,dir)
                .execute(command.toArray(new String[0]));
        assertThat(status).as("命令 %s 的诊断 %s",command,err).isEqualTo(expected);
        assertThat(out.toString()).doesNotContain("fixture-client");
        assertThat(out.toString().trim().split("\\R")).hasSize(1);
        JsonNode result = StateJson.MAPPER.readTree(out.toString());
        assertThat(result.path("exitCode").asInt()).isEqualTo(status);
        return result;
    }
}
