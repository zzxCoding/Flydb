package com.flydb.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.flydb.runtime.state.StateJson;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.time.Instant;
import java.util.*;

/** 账号状态按整份快照提交。读取者只看已经落盘的版本，密钥明文只在创建时返回。 */
final class TeamAccounts {
    private static final int ITERATIONS = 600000;
    private final TeamCatalog catalog;
    private final Path file;
    private volatile ObjectNode records;
    private final Map<String, Deque<Long>> attempts = new LinkedHashMap<>();
    private final Deque<Long> requests = new ArrayDeque<>();

    TeamAccounts(Path state, TeamCatalog catalog) throws IOException {
        this.catalog = catalog;
        file = state.resolve("accounts.json");
        records = Files.exists(file) ? StateJson.read(file) : StateJson.object();
        for (Iterator<String> names = records.fieldNames(); names.hasNext();) {
            String name = names.next();
            if (name.startsWith("@") && catalog.declared(name.substring(1)))
                throw new IOException("部署清单与自注册账号重名，请核对账号来源：" + name);
        }
    }
    JsonNode record(String actor) { return records.path(actor); }
    // 新注册账号使用独立的身份空间，不能通过重用旧账号名取得历史执行或环境所有权。
    String principal(String username) { return catalog.declared(username) ? username : "@" + username; }
    boolean active(String actor) {
        JsonNode row = record(actor);
        return !row.path("disabled").asBoolean() && (catalog.declared(actor) || row.isObject() && !row.path("declared").asBoolean());
    }

    String signIn(ObjectNode data, boolean register, String authorization) throws IOException {
        String username = TeamCatalog.required(data, "username");
        if (!username.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,63}")) throw TeamCatalog.invalid("账号使用 1 至 64 个字母、数字、点、下划线或短横线，以字母或数字开头");
        String actor = principal(username);
        String password = TeamCatalog.required(data, "password");
        if (password.length() > 256) throw TeamCatalog.invalid("密码最多 256 个字符");
        limit(actor);
        JsonNode row = record(actor);
        if (register) {
            if (password.codePointCount(0, password.length()) < 12) throw TeamCatalog.invalid("请设置至少 12 个字符的密码");
            if (row.has("hash") || row.path("disabled").asBoolean()) throw new WebException(409, "ACCOUNT_EXISTS", "此账号已被使用");
            if (catalog.declared(actor)) {
                if (!catalog.hasDeploymentToken(actor)) throw TeamCatalog.invalid("此账号使用公司的统一登录入口");
                if (authorization == null) throw new WebException(409, "ACTIVATION_REQUIRED", "这是服务器已有账号，请用原个人凭据验证一次，设置登录密码");
                if (!actor.equals(catalog.deploymentIdentity(authorization))) throw denied();
            }
            String salt = WebServer.random();
            String hash = Base64.getEncoder().encodeToString(derive(password, salt, ITERATIONS));
            synchronized (this) {
                if (!record(actor).equals(row)) throw new WebException(409, "ACCOUNT_CHANGED", "账号已更新，请重新登录");
                ObjectNode next = records.deepCopy();
                next.with(actor).put("declared", catalog.declared(actor)).put("salt", salt).put("hash", hash).put("iterations", ITERATIONS);
                commit(next);
            }
        } else {
            String salt = row.path("salt").asText("Zmx5ZGI=");
            byte[] hash = derive(password, salt, row.path("iterations").asInt(ITERATIONS));
            if (!row.has("hash") || !MessageDigest.isEqual(hash, Base64.getDecoder().decode(row.get("hash").asText())) || !active(actor))
                throw denied();
        }
        synchronized (this) { attempts.remove(actor); }
        return actor;
    }
    private static byte[] derive(String password, String salt, int iterations) {
        PBEKeySpec key = new PBEKeySpec(password.toCharArray(), Base64.getUrlDecoder().decode(salt), iterations, 256);
        try { return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(key).getEncoded(); }
        catch (GeneralSecurityException e) { throw new IllegalStateException("当前 Java 环境无法校验密码", e); }
        finally { key.clearPassword(); }
    }
    private static WebException denied() { return new WebException(401, "SIGN_IN_FAILED", "账号或密码不正确，或账号已停用"); }
    private synchronized void limit(String actor) {
        long now = System.currentTimeMillis();
        while (!requests.isEmpty() && requests.peekFirst() < now - 60000) requests.removeFirst();
        if (requests.size() >= 120) throw limited();
        attempts.values().removeIf(times -> times.peekLast() < now - 300000);
        Deque<Long> recent = attempts.computeIfAbsent(actor, unused -> new ArrayDeque<>());
        while (!recent.isEmpty() && recent.peekFirst() < now - 300000) recent.removeFirst();
        if (recent.size() >= 10) throw limited();
        requests.addLast(now);
        recent.addLast(now);
    }
    private static WebException limited() { return new WebException(429, "TRY_LATER", "登录或注册尝试过多，请稍后再试"); }

    ObjectNode tokens(String actor) {
        ObjectNode result = StateJson.object().put("deploymentToken", catalog.deploymentTokenActive(actor));
        ArrayNode list = result.putArray("tokens");
        record(actor).path("tokens").fields().forEachRemaining(e -> list.addObject().put("id", e.getKey())
                .put("name", e.getValue().path("name").asText()).put("createdAt", e.getValue().path("createdAt").asText()));
        return result;
    }
    synchronized ObjectNode createToken(String actor, ObjectNode data) throws IOException {
        if (!catalog.hasPersonalToken(actor)) throw new WebException(403, "GATEWAY_ONLY", "此账号由统一登录网关提供身份");
        String label = TeamCatalog.required(data, "name").trim();
        if (label.length() > 80) throw TeamCatalog.invalid("凭据名称最多 80 个字符");
        ObjectNode next = records.deepCopy();
        ObjectNode entries = account(next, actor).with("tokens");
        if (entries.size() >= 32) throw TeamCatalog.invalid("每个账号最多保留 32 份凭据");
        String id = UUID.randomUUID().toString();
        String clear = "fdb_" + id + "." + WebServer.random();
        entries.putObject(id).put("name", label).put("createdAt", Instant.now().toString()).put("digest", digest(clear));
        commit(next);
        return tokens(actor).put("secret", clear);
    }
    synchronized ObjectNode revokeToken(String actor, ObjectNode data) throws IOException {
        ObjectNode next = records.deepCopy();
        String id = TeamCatalog.required(data, "id");
        if ("deployment".equals(id) && catalog.deploymentTokenActive(actor)) {
            if (!record(actor).has("hash")) throw TeamCatalog.invalid("请先为原账号设置登录密码，再撤销部署凭据");
            account(next, actor).put("retiredDeployment", catalog.deploymentFingerprint(actor));
            commit(next);
            return tokens(actor);
        }
        ObjectNode entries = account(next, actor).with("tokens");
        if (entries.remove(id) != null) commit(next);
        return tokens(actor);
    }
    String tokenActor(String token) {
        if (!token.startsWith("fdb_") || token.length() != 84 || token.charAt(40) != '.') return null;
        String id = token.substring(4,40);
        for (Iterator<Map.Entry<String,JsonNode>> it = records.fields(); it.hasNext();) {
            Map.Entry<String,JsonNode> entry = it.next();
            JsonNode saved = entry.getValue().path("tokens").get(id);
            if (saved != null && MessageDigest.isEqual(digest(token).getBytes(StandardCharsets.US_ASCII),
                    saved.path("digest").asText().getBytes(StandardCharsets.US_ASCII)) && active(entry.getKey())) return entry.getKey();
        }
        return null;
    }
    static String digest(String value) {
        try { return Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (GeneralSecurityException ex) { throw new IllegalStateException(ex); }
    }

    synchronized ObjectNode users(Set<String> scopes, java.util.function.UnaryOperator<String> currentScope) {
        ObjectNode result = StateJson.object();
        Set<String> names = catalog.declaredNames();
        records.fieldNames().forEachRemaining(names::add);
        ArrayNode list = result.putArray("users"), roots = result.putArray("scopes");
        for (String scope : scopes) if (scope.equals(catalog.root(scope))) roots.add(currentScope.apply(scope));
        for (String name : names) {
            JsonNode row = record(name);
            if (row.path("declared").asBoolean() && !catalog.declared(name)) continue;
            ObjectNode user = list.addObject().put("username", name.startsWith("@") ? name.substring(1) : name).put("disabled", row.path("disabled").asBoolean())
                    .put("manager", catalog.canManageUsers(name)).put("revision", row.path("revision").asText("none"));
            ObjectNode grants = user.putObject("grants");
            for (String scope : scopes) {
                if (!scope.equals(catalog.root(scope))) continue;
                String grant = catalog.grant(name, scope);
                if (!grant.isEmpty()) grants.put(currentScope.apply(scope), grant);
            }
        }
        return result;
    }
    synchronized void updateUser(ObjectNode data, Set<String> scopes) throws IOException {
        String actor = principal(TeamCatalog.required(data, "username"));
        JsonNode row = record(actor);
        if (!catalog.declared(actor) && (!row.isObject() || row.path("declared").asBoolean())) throw TeamCatalog.invalid("账号不存在");
        if (catalog.canManageUsers(actor)) throw TeamCatalog.invalid("账号管理员由部署清单管理");
        if (!TeamCatalog.required(data,"revision").equals(row.path("revision").asText("none"))) throw new WebException(409, "ACCOUNT_CHANGED", "账号已被修改，请刷新列表");
        if (!data.path("disabled").isBoolean() || !data.path("grants").isObject()) throw TeamCatalog.invalid("请填写账号状态和环境权限");
        ObjectNode changes = StateJson.object();
        for (Iterator<String> it = data.get("grants").fieldNames(); it.hasNext();) {
            String scope = it.next();
            if (!scopes.contains(scope) || !scope.equals(catalog.root(scope))) throw TeamCatalog.invalid("请选择有效的权限来源环境");
            TeamCatalog.parseRole(TeamCatalog.required(data.get("grants"), scope));
        }
        for (String scope : scopes) {
            if (!scope.equals(catalog.root(scope))) continue;
            String grant = data.get("grants").path(scope).asText("").toLowerCase(Locale.ROOT);
            if (!grant.equals(catalog.defaultGrant(actor, scope))) changes.put(scope, grant);
        }
        ObjectNode next = records.deepCopy();
        ObjectNode target = account(next, actor);
        target.set("grants", changes);
        target.put("disabled",data.get("disabled").asBoolean()).put("revision", UUID.randomUUID().toString());
        if (target.get("disabled").booleanValue()) target.remove("tokens");
        commit(next);
    }
    private ObjectNode account(ObjectNode next, String actor) { return next.with(actor).put("declared", catalog.declared(actor)); }
    private void commit(ObjectNode next) throws IOException {
        if (StateJson.MAPPER.writeValueAsBytes(next).length > 8 * 1024 * 1024) throw TeamCatalog.invalid("账号清单已满");
        StateJson.write(file, next);
        records = next;
    }
}
