package com.flydb.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.flydb.runtime.state.StateJson;
import com.flydb.runtime.config.ConfigurationDocument;
import com.flydb.runtime.init.InitScaffolder;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** 运维清单提供连接和权限；在线副本独立维护发布、编辑和任务状态。 */
final class TeamDirectory {
    private final TeamCatalog catalog;
    private final TeamSettings settings;
    private final ReleaseArchive archives;
    private final Path state, file, metadataFile;
    private ObjectNode copies;
    private volatile ObjectNode metadata;
    private volatile Map<String, TeamReleaseWorkspace> workspaces;

    TeamDirectory(TeamCatalog catalog, TeamSettings settings, Path state) throws IOException {
        this.catalog = catalog;
        this.settings = settings;
        this.state = state;
        archives = new ReleaseArchive(state);
        file = state.resolve("copies.json");
        copies = Files.exists(file) ? StateJson.read(file) : StateJson.object();
        metadataFile = state.resolve("environment-directory.json");
        metadata = Files.exists(metadataFile) ? StateJson.read(metadataFile) : StateJson.object();
        Map<String, TeamReleaseWorkspace> initial = new LinkedHashMap<>();
        for (Iterator<String> it = catalog.projects.fieldNames(); it.hasNext();) {
            String p = it.next();
            JsonNode project = catalog.projects.get(p);
            for (Iterator<String> env = project.path("environments").fieldNames(); env.hasNext();) {
                String e = env.next();
                initial.put(p + "/" + e, new TeamReleaseWorkspace(state.resolve("workspaces").resolve(p).resolve(e),
                        archives, catalog, project.path("releases")));
            }
        }
        for (Iterator<String> it = copies.fieldNames(); it.hasNext();) {
            String scope = it.next();
            if (initial.containsKey(scope)) throw new IOException("在线副本与部署清单的环境标识重复：" + scope);
            initial.put(scope, copiedWorkspace(scope, copies.get(scope)));
        }
        workspaces = initial;
        catalog.useCopies(copies);
        catalog.validateGrants(scopes());
    }
    private TeamReleaseWorkspace copiedWorkspace(String scope, JsonNode definition) throws IOException {
        String key = UUID.nameUUIDFromBytes(scope.getBytes(StandardCharsets.UTF_8)).toString();
        return new TeamReleaseWorkspace(state.resolve("copies").resolve(key), archives, catalog, definition.path("releases"));
    }
    Set<String> scopes() { return Collections.unmodifiableSet(workspaces.keySet()); }
    TeamReleaseWorkspace workspace(String scope) { return workspaces.get(scope); }
    boolean removed(String scope) { return metadata.path(scope).path("removed").asBoolean(); }
    void requireAvailable(String scope) {
        if (!workspaces.containsKey(scope)) throw new WebException(404, "NOT_FOUND", "环境不存在");
        if (removed(scope)) throw new WebException(410, "ENVIRONMENT_REMOVED", "环境已删除，请从已删除环境恢复后再操作");
    }
    String displayName(String scope) { return metadata.path(scope).path("displayName").asText(""); }
    String revision(String scope) { return metadata.path(scope).path("revision").asText("none"); }
    String identifier(String scope) {
        return metadata.path(scope).path("identifier").asText(scope.substring(scope.indexOf('/') + 1));
    }
    String currentScope(String scope) {
        int separator = scope.indexOf('/');
        return separator < 0 ? scope : scope.substring(0, separator + 1) + identifier(scope);
    }
    String resolveScope(String requested) {
        if (workspaces.containsKey(requested)) return requested;
        String[] parts = requested.split("/", 2);
        if (parts.length == 2) {
            for (String scope : scopes()) {
                if (scope.startsWith(parts[0] + "/") && names(scope).contains(parts[1])) return scope;
            }
        }
        return requested;
    }
    Set<String> names(String scope) {
        JsonNode entry = metadata.path(scope);
        Set<String> result = new LinkedHashSet<>();
        String original = scope.substring(scope.indexOf('/') + 1);
        result.add(original);
        result.add(entry.path("identifier").asText(original));
        for (JsonNode alias : entry.path("previousIdentifiers")) result.add(alias.asText());
        return result;
    }
    private boolean matchesName(String scope, String candidate) {
        return names(scope).stream().anyMatch(candidate::equalsIgnoreCase);
    }

    ObjectNode updateEnvironment(String scope, String action, ObjectNode input) throws IOException {
        if (!workspaces.containsKey(scope)) throw new WebException(404, "NOT_FOUND", "环境不存在");
        if (!revision(scope).equals(TeamCatalog.required(input, "revision")))
            throw new WebException(409, "ENVIRONMENT_CHANGED", "环境已被修改，请刷新后再操作");
        ObjectNode next = metadata.deepCopy();
        ObjectNode entry = next.with(scope);
        switch (action) {
            case "renameEnvironment":
                requireAvailable(scope);
                if (!input.has("displayName") && !input.has("newEnvironment")) throw TeamCatalog.invalid("请选择要修改的名称或标识");
                if (input.has("displayName")) {
                    String name = field(input, "displayName").trim();
                    if (name.length() > 80 || name.chars().anyMatch(Character::isISOControl))
                        throw TeamCatalog.invalid("显示名称最多 80 个字符");
                    entry.put("displayName", name);
                }
                if (input.has("newEnvironment")) changeIdentifier(scope, entry, input);
                break;
            case "removeEnvironment":
                if (!input.path("confirmed").isBoolean() || !input.path("confirmed").booleanValue())
                    throw TeamCatalog.invalid("请核对环境并确认删除");
                entry.put("removed", true);
                break;
            case "restoreEnvironment":
                entry.remove("removed");
                break;
            default:
                throw TeamCatalog.invalid("未知环境管理操作");
        }
        entry.put("revision", UUID.randomUUID().toString());
        if (StateJson.MAPPER.writeValueAsBytes(next).length > 8 * 1024 * 1024)
            throw TeamCatalog.invalid("在线环境目录过大");
        // 名称和可见性单独持久化，保留连接、授权、发布目录以及历史使用的环境标识。
        StateJson.write(metadataFile, next);
        metadata = next;
        return entry.deepCopy().put("project", scope.substring(0, scope.indexOf('/'))).put("environment", identifier(scope));
    }

    private void changeIdentifier(String scope, ObjectNode entry, ObjectNode input) {
        String name = TeamCatalog.name(TeamCatalog.required(input, "newEnvironment"));
        String project = scope.substring(0, scope.indexOf('/'));
        for (String other : scopes()) {
            if (!other.equals(scope) && other.startsWith(project + "/") && matchesName(other, name))
                throw new WebException(409, "NAME_IN_USE", "环境标识已被使用，请换一个名称");
        }
        // 旧标识继续指向同一环境，防止旧流水线在标识复用后连接到另一数据库。
        Set<String> previous = names(scope);
        previous.remove(name);
        entry.put("identifier", name);
        ArrayNode aliases = entry.putArray("previousIdentifiers");
        previous.forEach(aliases::add);
    }

    boolean canCopyProject(String actor, String project) {
        for (String scope : scopes()) {
            if (removed(scope)) continue;
            String[] parts = scope.split("/", 2);
            if (parts[0].equals(project) && catalog.role(actor, project, parts[1]) != TeamCatalog.Role.MANAGE) return false;
        }
        return true;
    }

    ObjectNode duplicate(String actor, String project, String environment, ObjectNode input, ObjectNode selected, boolean whole) throws IOException {
        String name = TeamCatalog.name(TeamCatalog.required(input, "name"));
        if (whole && !canCopyProject(actor, project))
            throw new WebException(403, "FORBIDDEN", "复制整个项目需要拥有该项目所有环境的管理权限");
        String destination = whole ? name : project;
        for (String scope : scopes()) {
            String existing = scope.split("/", 2)[0];
            if (whole ? existing.equalsIgnoreCase(name) : existing.equals(project) && matchesName(scope, name))
                throw new WebException(409, "NAME_IN_USE", "该标识已被使用，请换一个名称");
        }
        ObjectNode next = copies.deepCopy();
        Map<String, TeamReleaseWorkspace> updated = new LinkedHashMap<>(workspaces);
        for (String scope : scopes()) {
            if (removed(scope)) continue;
            String[] parts = scope.split("/", 2);
            if (!project.equals(parts[0]) || (!whole && !environment.equals(parts[1]))) continue;
            String target = destination + "/" + (whole ? identifier(scope) : name);
            String alias = selected.path(scope).asText(catalog.copy(scope).path("config").asText("default"));
            if (!whole && input.has("config")) alias = TeamCatalog.name(TeamCatalog.required(input, "config"));
            JsonNode aliases = catalog.registered(scope).path("configs");
            if (!aliases.has(alias)) throw TeamCatalog.invalid("所选连接配置未在服务器登记");
            ObjectNode definition = next.putObject(target).put("root", catalog.root(scope))
                    .put("connectionScope", catalog.connectionScope(scope)).put("config", alias);
            ObjectNode options = definition.putObject("options");
            aliases.fieldNames().forEachRemaining(a -> {
                JsonNode values = settings.profile(project, parts[1], a).get("teamOptions");
                if (values != null) options.set(a, values);
            });
            definition.set("releases", workspace(scope).copyReleases());
            updated.put(target, copiedWorkspace(target, definition));
        }
        commit(next, updated);
        return StateJson.object().put("project", destination).put("environment", whole ? identifier(project + "/" + environment) : name);
    }

    private ObjectNode templateProfile(String actor, JsonNode source) throws IOException {
        String project = TeamCatalog.name(TeamCatalog.required(source, "project"));
        String scope = resolveScope(project + "/" + TeamCatalog.name(TeamCatalog.required(source, "environment")));
        String environment = scope.substring(project.length() + 1);
        String alias = TeamCatalog.name(TeamCatalog.required(source, "config"));
        catalog.require(actor, project, environment, TeamCatalog.Role.MANAGE);
        requireAvailable(project + "/" + environment);
        ObjectNode profile = settings.profile(project, environment, alias);
        // 复制的文件可能含凭据，沿用原文件编辑器对共用环境的权限检查。
        new TeamConfigFile(catalog, this).references(actor, Paths.get(profile.path("configPath").asText()).toRealPath());
        return profile;
    }

    ObjectNode template(String actor, JsonNode source) throws IOException {
        return settings.describeTemplate(templateProfile(actor, source), TeamCatalog.required(source, "config"));
    }

    private WebException missingAccessSource(String actor, String project) {
        boolean canRestore = false;
        for (String scope : scopes()) {
            String[] parts = scope.split("/", 2);
            if (!project.equals(parts[0]) || catalog.role(actor, project, parts[1]) != TeamCatalog.Role.MANAGE) continue;
            if (!removed(scope)) return TeamCatalog.invalid("项目标识已存在，请在「所属项目」选择已有项目并确认权限来源，或换一个新项目标识");
            canRestore = true;
        }
        // 已删除环境仍保留项目归属，不向无管理权限的账号暴露环境信息。
        if (canRestore) return TeamCatalog.invalid("该项目的环境已删除，请先从「已删除环境」恢复一个环境，或换一个新项目标识");
        return TeamCatalog.invalid("该项目标识不可用，请更换标识或联系管理员分配环境管理权限");
    }

    ObjectNode createEnvironment(String actor, String project, String environment, ObjectNode input) throws IOException {
        String target = project + "/" + environment;
        boolean existingProject = false;
        for (String scope : scopes()) {
            String existing = scope.split("/", 2)[0];
            boolean sameName = existing.equals(project) && matchesName(scope, environment);
            if (sameName && removed(scope))
                throw new WebException(409, "NAME_IN_USE", "相同标识的环境已删除，请从「已删除环境」恢复后再修改");
            if (sameName || (existing.equalsIgnoreCase(project) && !existing.equals(project)))
                throw new WebException(409, "NAME_IN_USE", "项目大小写不同或环境标识已被使用");
            if (existing.equals(project)) existingProject = true;
        }

        String access = target;
        if (existingProject) {
            if (!input.path("accessFrom").isTextual() || input.path("accessFrom").asText().trim().isEmpty())
                throw missingAccessSource(actor, project);
            String source = TeamCatalog.name(TeamCatalog.required(input, "accessFrom"));
            String scope = resolveScope(project + "/" + source);
            catalog.require(actor, project, scope.substring(project.length() + 1), TeamCatalog.Role.MANAGE);
            requireAvailable(scope);
            access = catalog.root(scope);
        } else if (input.hasNonNull("accessFrom")) {
            throw TeamCatalog.invalid("新项目的第一个环境由创建人管理");
        }

        String url = field(input, "url");
        String user = field(input, "user");
        String password = field(input, "password");
        String variable = field(input, "passwordEnv");
        JsonNode source = input.get("template");
        ObjectNode base = source == null ? null : templateProfile(actor, source);
        ConfigurationDocument original = null;
        Path sourceFile = null;
        ObjectNode options = null;
        if (base != null) {
            sourceFile = Paths.get(base.path("configPath").asText()).toRealPath();
            original = ConfigurationDocument.read(sourceFile);
            if (!TeamCatalog.required(source, "revision").equals(settings.describe(base, source.get("config").asText()).at("/snapshot/revision").asText())
                    || !original.revision().equals(ConfigurationDocument.readSource(sourceFile).revision()))
                throw new WebException(409, "CONFIG_CHANGED", "来源配置已更新，请重新载入后核对差异");
            options = settings.templateOptions(base, input.get("optionEdits"));
        }
        if ((base == null || input.has("url")) && !url.matches("jdbc:[A-Za-z][A-Za-z0-9_-]*:.+")) throw TeamCatalog.invalid("请输入完整 JDBC 地址");
        if (!variable.isEmpty() && (!password.isEmpty() || !variable.matches("[A-Za-z_][A-Za-z0-9_]{0,127}")))
            throw TeamCatalog.invalid("请选择一种密码来源，并填写有效的服务器环境变量名");

        Path connections = Files.createDirectories(state.resolve("connections"));
        Path directory = Files.createTempDirectory(connections, "env-").toAbsolutePath();
        Path config = directory.resolve("flydb.conf"), credential = directory.resolve("database.password");
        boolean committed = false;
        try {
            StateJson.restrict(directory, true);
            Map<String, String> values = new LinkedHashMap<>();
            Path working = base == null ? directory : Paths.get(base.path("workingDirectory").asText());
            if (!variable.isEmpty()) values.put("flydb.password", "${env:" + variable + "}");
            if (!password.isEmpty()) {
                writePrivate(credential, password);
                values.put("flydb.password.file", base == null ? credential.getFileName().toString() : credential.toString());
            }
            ConfigurationDocument document;
            if (base == null) {
                values.put("flydb.driver-download", "never");
                String template = new InitScaffolder().configurationDraft(directory, url, user, null, null);
                document = ConfigurationDocument.parse(template).withEdits(values);
            } else {
                if (input.has("optionEdits")) ConfigDocuments.edits(input.get("optionEdits")).forEach((key,value) -> {
                    if (key.startsWith("flydb.placeholders.") && value != null) values.put(key,value);
                });
                if (input.has("url")) values.put("flydb.url", url);
                if (input.has("user")) values.put("flydb.user", user);
                document = ConfigDocuments.copy(original, sourceFile, config, values, source.path("inherit").asBoolean(false));
            }
            writePrivate(config, document.content());
            settings.validateConnection(config, working, options);
            ObjectNode next = copies.deepCopy();
            ObjectNode definition = next.putObject(target).put("root", access).put("connectionScope", target).put("config", "default");
            if (!existingProject) definition.put("owner", actor);
            ObjectNode registration = definition.putObject("registration").put("workingDirectory", working.toString());
            registration.putObject("configs").put("default", config.toString());
            if (base != null && base.has("driversDirectory")) registration.set("driversDirectory", base.get("driversDirectory"));
            if (options != null && options.size() > 0) definition.putObject("options").set("default", options);
            definition.putObject("releases");
            Map<String, TeamReleaseWorkspace> updated = new LinkedHashMap<>(workspaces);
            updated.put(target, copiedWorkspace(target, definition));
            commit(next, updated);
            committed = true;
            return StateJson.object().put("project", project).put("environment", environment);
        } finally {
            // 目录由本次请求独占，登记失败时只回收本次创建的连接和凭据。
            if (!committed) {
                Files.deleteIfExists(credential);
                Files.deleteIfExists(config);
                Files.deleteIfExists(directory);
            }
        }
    }

    private static String field(ObjectNode input, String key) {
        if (!input.has(key)) return "";
        JsonNode value = input.path(key);
        if (!value.isTextual() || value.textValue().length() > 8192
                || value.textValue().chars().anyMatch(ch -> ch == 0 || ch == '\r' || ch == '\n'))
            throw TeamCatalog.invalid("请输入单行文本：" + key);
        return value.textValue();
    }

    private static void writePrivate(Path file, String value) throws IOException {
        Files.createFile(file);
        StateJson.restrict(file, false);
        Files.write(file, value.getBytes(StandardCharsets.UTF_8));
    }

    private void commit(ObjectNode next, Map<String, TeamReleaseWorkspace> updated) throws IOException {
        if (StateJson.MAPPER.writeValueAsBytes(next).length > 8 * 1024 * 1024) throw TeamCatalog.invalid("在线项目目录过大");
        // 整组环境一次提交；异常退出后只会读到完整旧目录或完整新目录。
        StateJson.write(file, next);
        copies = next;
        catalog.useCopies(next);
        workspaces = updated;
    }
}
