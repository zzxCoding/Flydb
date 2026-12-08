package com.flydb.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.flydb.runtime.state.StateJson;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;

/** 仅服务运维者可修改的身份、制品和环境清单。客户端永远只传这些条目的名称。 */
final class TeamCatalog {
    enum Role { VIEW, EXECUTE, MANAGE }
    final ObjectNode projects;
    final String publicOrigin;
    // 副本只保存已登记环境的引用，权限始终从原环境的当前授权推导。
    private volatile ObjectNode copies = StateJson.object();
    private final Path base;
    private final ObjectNode users;
    private final Map<String, String> keys = new LinkedHashMap<>();
    private final String gateway;
    private TeamAccounts accounts;

    TeamCatalog(Path file, Map<String, String> environment) throws IOException {
        ObjectNode doc = StateJson.read(file);
        base = file.toAbsolutePath().getParent();
        publicOrigin = doc.path("publicOrigin").asText("");
        if (!publicOrigin.isEmpty() && !publicOrigin.matches("https://[a-zA-Z0-9.-]+(:[0-9]{1,5})?"))
            throw new IOException("publicOrigin 必须是 HTTPS 源地址");
        projects = mapping(doc, "projects");
        users = object(doc, "users");
        gateway = secret(doc, "gatewayTokenEnv", "", environment);
        Set<String> distinct = new HashSet<>();
        if (gateway != null) distinct.add(gateway);
        for (Iterator<String> it = projects.fieldNames(); it.hasNext();) {
            String projectId = name(it.next());
            JsonNode releases = projects.get(projectId).path("releases");
            if (!releases.isMissingNode() && !releases.isObject()) throw invalid("releases 应是发布版本映射");
            for (Iterator<String> releaseNames = releases.fieldNames(); releaseNames.hasNext();) {
                JsonNode release = releases.get(name(releaseNames.next()));
                required(release, "archive");
                if (!required(release, "sha256").matches("[0-9a-f]{64}")) throw invalid("无效的制品 SHA-256");
            }
            ObjectNode environments = object(projects.get(projectId), "environments");
            for (Iterator<String> environmentNames = environments.fieldNames(); environmentNames.hasNext();) {
                ObjectNode configs = object(environments.get(name(environmentNames.next())), "configs");
                required(configs, "default");
                for (Iterator<String> configNames = configs.fieldNames(); configNames.hasNext();) required(configs, name(configNames.next()));
            }
        }
        for (Iterator<String> it = users.fieldNames(); it.hasNext();) {
            String actor = name(it.next());
            JsonNode user = users.get(actor);
            if (user.has("editConfigFiles") && !user.path("editConfigFiles").isBoolean())
                throw invalid("editConfigFiles 应为布尔值");
            if (user.has("manageUsers") && !user.path("manageUsers").isBoolean()) throw invalid("manageUsers 应为布尔值");
            String key = secret(user, "tokenEnv", "users." + actor + ".", environment);
            if (key == null && gateway == null) throw invalid("用户缺少身份入口");
            if (key != null && !distinct.add(key)) throw invalid("每个身份须使用独立凭据");
            if (key != null) keys.put(actor, key);
            ObjectNode grants = mapping(user, "grants");
            for (Iterator<String> scopeNames = grants.fieldNames(); scopeNames.hasNext();) {
                String scope = scopeNames.next();
                String[] parts = scope.split("/", -1);
                if (parts.length != 2) throw invalid("未知授权环境");
                name(parts[0]);
                name(parts[1]);
                parseRole(required(grants, scope));
            }
        }
    }
    String authenticate(String authorization, String proxyKey, String proxyUser) {
        if (gatewayUser(proxyKey, proxyUser)) return proxyUser;
        String actor = deploymentIdentity(authorization);
        if (actor == null && accounts != null && authorization != null && authorization.startsWith("Bearer "))
            actor = accounts.tokenActor(authorization.substring(7));
        if (actor != null) return actor;
        throw new WebException(401, "AUTH_REQUIRED", "请登录工作台，或为自动化客户端提供有效凭据");
    }
    boolean gatewayUser(String key, String user) {
        return gateway != null && same(gateway, key) && user != null && users.has(user) && active(user);
    }
    String deploymentIdentity(String authorization) {
        if (authorization != null && authorization.startsWith("Bearer ")) {
            String value = authorization.substring(7);
            for (Map.Entry<String, String> e : keys.entrySet())
                if (same(e.getValue(), value) && active(e.getKey()) && deploymentTokenActive(e.getKey())) return e.getKey();
        }
        return null;
    }
    void useAccounts(TeamAccounts value) { accounts = value; }
    boolean declared(String actor) { return users.has(actor); }
    Set<String> declaredNames() {
        Set<String> names = new TreeSet<>();
        users.fieldNames().forEachRemaining(names::add);
        return names;
    }
    boolean active(String actor) { return accounts == null ? declared(actor) : accounts.active(actor); }
    boolean canManageUsers(String actor) { return users.path(actor).path("manageUsers").asBoolean(false); }
    void useCopies(ObjectNode snapshot) { copies = snapshot; }
    JsonNode copy(String scope) { return copies.path(scope); }
    String root(String scope) { return copy(scope).path("root").asText(scope); }
    // 权限可沿用另一个环境，新建连接和并发执行范围始终独立。
    String connectionScope(String scope) { return copy(scope).path("connectionScope").asText(root(scope)); }
    void validateGrants(Set<String> scopes) {
        for (JsonNode user : users) {
            Iterator<String> grants = user.path("grants").fieldNames();
            while (grants.hasNext()) {
                String grant = grants.next();
                if (!scopes.contains(grant) || !grant.equals(root(grant))) throw invalid("未知授权环境：" + grant);
            }
        }
    }
    JsonNode registered(String scope) {
        String connection = connectionScope(scope);
        JsonNode registration = copy(connection).path("registration");
        if (registration.isObject()) return registration;
        String[] parts = connection.split("/", 2);
        return projects.path(parts[0]).path("environments").path(parts[1]);
    }
    Role role(String actor, String project, String environment) {
        String access = root(project + "/" + environment);
        String grant = grant(actor, access);
        return !grant.isEmpty() && active(actor) ? parseRole(grant) : null;
    }
    String defaultGrant(String actor, String access) {
        return users.path(actor).path("grants").path(access).asText(actor.equals(copy(access).path("owner").textValue()) ? "manage" : "").toLowerCase(Locale.ROOT);
    }
    String grant(String actor, String access) {
        return accounts == null ? defaultGrant(actor, access) : accounts.record(actor).path("grants").path(access).asText(defaultGrant(actor, access));
    }
    static Role parseRole(String grant) {
        try { return Role.valueOf(grant.toUpperCase(Locale.ROOT)); }
        catch (IllegalArgumentException e) { throw invalid("未知环境角色"); }
    }
    void require(String actor, String projectId, String e, Role minimum) {
        Role granted = role(actor, projectId, e);
        if (granted == null || granted.ordinal() < minimum.ordinal()) throw new WebException(403, "FORBIDDEN", "当前身份没有该环境的操作权限");
    }
    boolean canEditConfigFiles(String actor) { return users.path(actor).path("editConfigFiles").asBoolean(false); }
    boolean hasDeploymentToken(String actor) { return keys.containsKey(actor); }
    String deploymentFingerprint(String actor) { return TeamAccounts.digest(keys.get(actor)); }
    boolean deploymentTokenActive(String actor) {
        return hasDeploymentToken(actor) && (accounts == null || !accounts.record(actor).path("retiredDeployment").asText().equals(deploymentFingerprint(actor)));
    }
    boolean hasPersonalToken(String actor) {
        return hasDeploymentToken(actor) || actor.startsWith("@") && accounts != null && accounts.active(actor);
    }
    boolean canExecute(String actor) {
        Set<String> grants = new HashSet<>();
        users.path(actor).path("grants").fieldNames().forEachRemaining(grants::add);
        if (accounts != null) accounts.record(actor).path("grants").fieldNames().forEachRemaining(grants::add);
        for (String scope : grants) {
            String role = grant(actor, scope);
            if (!role.isEmpty() && !"view".equalsIgnoreCase(role) && active(actor)) return true;
        }
        for (Iterator<String> it = copies.fieldNames(); it.hasNext();) {
            String scope = it.next();
            if (!actor.equals(copy(scope).path("owner").textValue())) continue;
            String[] parts = scope.split("/", 2);
            if (role(actor, parts[0], parts[1]) == Role.MANAGE) return true;
        }
        return false;
    }
    ObjectNode profile(String projectId, String e, String config) {
        String scope = projectId + "/" + e;
        JsonNode target = registered(scope);
        ObjectNode profile = StateJson.object().put("id", projectId + "/" + e).put("name", projectId + " / " + e)
                .put("connectionScope", connectionScope(scope))
                .put("configPath", path(required(target.path("configs"), config)).toString())
                .put("workingDirectory", path(target.path("workingDirectory").asText(".")).toString());
        if (target.has("driversDirectory")) profile.put("driversDirectory", path(required(target, "driversDirectory")).toString());
        return profile;
    }
    Path path(String value) { return base.resolve(value).normalize(); }
    static String name(String id) {
        if (!id.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,63}")) throw invalid("无效的项目、环境或发布标识");
        return id;
    }
    static String required(JsonNode obj, String key) {
        JsonNode value = obj.path(key);
        if (!value.isTextual() || value.textValue().trim().isEmpty()) throw invalid("缺少字段或值无效 " + key);
        return value.textValue();
    }
    private static ObjectNode mapping(JsonNode node, String key) {
        if (!node.path(key).isObject()) throw invalid("缺少清单 " + key);
        return (ObjectNode)node.get(key);
    }
    private static ObjectNode object(JsonNode node, String key) {
        if (!node.path(key).isObject() || node.path(key).size() == 0) throw invalid("缺少清单 " + key);
        return (ObjectNode)node.get(key);
    }
    private static String secret(JsonNode obj, String key, String pathPrefix, Map<String, String> values) {
        if (!obj.has(key)) return null;
        String value = values.get(required(obj, key));
        // 只显示清单位置，避免运维者误填的密钥出现在日志中。
        String field = pathPrefix + key;
        if (value == null) throw invalid(field + " 指定的环境变量未设置，请将它导出到启动 flydb serve 的进程");
        if (value.length() < 32) throw invalid(field + " 指定的环境变量值不足 32 个字符，请加载该身份的完整密钥");
        return value;
    }
    private static boolean same(String a, String b) {
        return b != null && MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }
    static WebException invalid(String text) { return new WebException(400, "INVALID_REQUEST", text); }
}
