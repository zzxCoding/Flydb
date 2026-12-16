package com.flydb.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import com.flydb.runtime.state.*;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.*;
import java.util.*;

/** 共享 Web 与远程 MCP 使用同一个发布入口，计划、执行和核验复用工作台执行器。 */
final class TeamService implements AutoCloseable {
    private final TeamCatalog catalog;
    final TeamAccounts accounts;
    private final ConfigurationService configs;
    private final TeamSettings environmentSettings;
    private final OperationService operations;
    private final RunStore runs;
    private final TeamDirectory directory;
    private final TeamSidebar sidebar;
    private final TeamConfigFile configFiles;
    private final Path selections;
    private ObjectNode selected;
    TeamService(TeamCatalog catalog, Path state, Path installation, Map<String, String> env) throws IOException {
        this.catalog = catalog;
        accounts = new TeamAccounts(state, catalog);
        catalog.useAccounts(accounts);
        runs = new RunStore(state);
        configs = new ConfigurationService(installation, env, true);
        environmentSettings = new TeamSettings(state, configs, catalog);
        operations = new OperationService(new ProfileStore(state), configs, runs);
        directory = new TeamDirectory(catalog, environmentSettings, state);
        sidebar = new TeamSidebar(state, directory);
        configFiles = new TeamConfigFile(catalog, directory);
        selections = state.resolve("selections.json");
        selected = Files.exists(selections) ? StateJson.read(selections) : StateJson.object();
    }
    ObjectNode call(String actor, String action, ObjectNode inputData) throws IOException {
        return call(actor, action, inputData, "WEB");
    }
    ObjectNode call(String actor, String action, ObjectNode inputData, String client) throws IOException {
        if ("catalog".equals(action)) return catalog(actor, "WEB".equals(client), !"MCP".equals(client));
        if ("organize".equals(action)) return organize(actor, inputData);
        if ("history".equals(action)) return history(actor, inputData);
        if ("task".equals(action)) {
            String id = TeamCatalog.required(inputData, "taskId");
            authorizedRun(actor, id);
            return present(runs.read(id), true);
        }
        if ("apply".equals(action) || "undoApply".equals(action)) return apply(actor, inputData, client, "undoApply".equals(action));
        String projectId = TeamCatalog.name(TeamCatalog.required(inputData, "project"));
        String requested = TeamCatalog.name(TeamCatalog.required(inputData, "environment"));
        if ("environmentTemplate".equals(action) || "createEnvironment".equals(action)) {
            if (!("WEB".equals(client) || "CLI".equals(client)) || !catalog.canEditConfigFiles(actor))
                throw new WebException(403, "FORBIDDEN", "新建环境需要服务器连接配置管理权限");
            synchronized (this) {
                if ("environmentTemplate".equals(action))
                    return directory.template(actor, inputData);
                return directory.createEnvironment(actor, projectId, requested, inputData);
            }
        }
        String scope = directory.resolveScope(projectId + "/" + requested);
        String environmentId = scope.substring(projectId.length() + 1);
        if (Arrays.asList("renameEnvironment", "removeEnvironment", "restoreEnvironment").contains(action))
            return updateEnvironment(actor, projectId, environmentId, action, inputData);
        boolean manage = Arrays.asList("configFile", "saveConfigFile", "suggestScript", "duplicateProject", "duplicateEnvironment", "configure", "saveSettings", "prepareMaintenance", "runMaintenance", "undoPreview", "draft", "beginDraft", "draftFile", "saveFile", "deleteFile", "publish", "removeRelease").contains(action);
        catalog.require(actor, projectId, environmentId, manage ? TeamCatalog.Role.MANAGE : TeamCatalog.Role.VIEW);
        if (!"tasks".equals(action)) directory.requireAvailable(scope);
        TeamReleaseWorkspace workspace = directory.workspace(scope);
        switch (action) {
            case "duplicateProject":
            case "duplicateEnvironment": return duplicate(actor, projectId, environmentId, inputData, "duplicateProject".equals(action));
            case "suggestScript": return workspace.suggestScript(configs,
                    environmentSettings.profile(projectId, environmentId, config(projectId, environmentId)), inputData);
            case "releaseFiles": return workspace.listFiles(TeamCatalog.name(TeamCatalog.required(inputData, "release")));
            case "draft": return workspace.draft();
            case "beginDraft":
                synchronized (workspace) {
                    directory.requireAvailable(scope);
                    return workspace.begin(actor, TeamCatalog.required(inputData, "revision"), inputData.path("base").asText(""));
                }
            case "releaseFile":
            case "draftFile":
            case "saveFile": {
                java.nio.charset.Charset charset = configs.scriptEncoding(environmentSettings.profile(projectId, environmentId, config(projectId, environmentId)));
                String path = TeamCatalog.required(inputData, "path");
                if ("releaseFile".equals(action)) return workspace.openFile(TeamCatalog.name(TeamCatalog.required(inputData, "release")), path, charset);
                if ("draftFile".equals(action)) return workspace.openFile("", path, charset);
                synchronized (workspace) {
                    directory.requireAvailable(scope);
                    return workspace.save(actor, inputData, charset);
                }
            }
            case "deleteFile":
                synchronized (workspace) {
                    directory.requireAvailable(scope);
                    return workspace.deleteFile(actor, inputData);
                }
            case "removeRelease":
                synchronized (this) {
                    directory.requireAvailable(scope);
                    return workspace.removeRelease(actor, TeamCatalog.name(TeamCatalog.required(inputData, "release")));
                }
            case "publish":
                synchronized (workspace) {
                    directory.requireAvailable(scope);
                    return workspace.publish(actor, TeamCatalog.required(inputData, "revision"), TeamCatalog.name(TeamCatalog.required(inputData, "release")));
                }
            case "configure": return configure(projectId, environmentId, inputData);
            case "configFile":
            case "saveConfigFile":
                if (!"WEB".equals(client)) throw new WebException(403, "FORBIDDEN", "请从在线工作台访问原文件");
                return configFile(actor, projectId, environmentId, inputData, "saveConfigFile".equals(action));
            case "settings": return settings(projectId, environmentId);
            case "saveSettings": return saveSettings(projectId, environmentId, inputData);
            case "prepareMaintenance":
            case "runMaintenance": return maintenance(actor, projectId, environmentId, inputData, client, "runMaintenance".equals(action));
            case "validate":
            case "undoPreview":
            case "inspect":
            case "preview": return readRelease(actor, projectId, environmentId, TeamCatalog.name(TeamCatalog.required(inputData, "release")),
                    "preview".equals(action) ? "plan" : "undoPreview".equals(action) ? "undo-plan" : action, client);
            case "tasks": {
                ObjectNode result = StateJson.object();
                ArrayNode list = result.putArray("tasks");
                for (ObjectNode run : runs.listSummaries(50, item -> projectId.equals(item.path("project").asText())
                        && environmentId.equals(item.path("environment").asText()))) list.add(present(run, false));
                return result;
            }
            default: throw TeamCatalog.invalid("未知操作");
        }
    }
    private String uploadScope(String actor, String p, String e) {
        String scope = directory.resolveScope(p + "/" + e);
        catalog.require(actor, p, scope.substring(p.length() + 1), TeamCatalog.Role.MANAGE);
        directory.requireAvailable(scope);
        return scope;
    }
    ObjectNode upload(String actor, String p, String e, String expected, InputStream body) throws IOException {
        String scope = uploadScope(actor, p, e);
        return directory.workspace(scope).upload(actor, expected, body, () -> directory.requireAvailable(scope));
    }
    ObjectNode importSql(String actor, String p, String e, String revision, String base, boolean overwrite, InputStream body) throws IOException {
        String scope = uploadScope(actor, p, e);
        ObjectNode options = StateJson.object().put("revision", revision);
        if (base != null) options.put("base", TeamCatalog.name(base));
        else if ("none".equals(revision)) options.put("base", "");
        return directory.workspace(scope).importSql(actor, options, overwrite, body, () -> directory.requireAvailable(scope));
    }
    private synchronized ObjectNode updateEnvironment(String actor, String project, String environment,
                                                       String action, ObjectNode input) throws IOException {
        catalog.require(actor, project, environment, TeamCatalog.Role.MANAGE);
        String scope = project + "/" + environment;
        TeamReleaseWorkspace workspace = directory.workspace(scope);
        if (workspace == null) throw new WebException(404, "NOT_FOUND", "环境不存在");
        // 与制品写入共用工作区锁；数据库任务由服务锁串行登记。
        synchronized (workspace) {
            if ("removeEnvironment".equals(action) && operations.runningProfiles().contains(scope))
                throw new WebException(409, "ENVIRONMENT_BUSY", "此环境仍有任务运行，请等待任务结束后再删除");
            return directory.updateEnvironment(scope, action, input);
        }
    }
    private synchronized ObjectNode duplicate(String actor, String project, String environment, ObjectNode input, boolean whole) throws IOException {
        directory.requireAvailable(project + "/" + environment);
        return directory.duplicate(actor, project, environment, input, selected, whole);
    }
    private ObjectNode history(String actor, ObjectNode input) throws IOException {
        String project = input.path("project").asText(""), requested = input.path("environment").asText("");
        String environment = directory.resolveScope(project + "/" + requested).substring(project.length() + 1);
        if (!project.isEmpty() || !environment.isEmpty()) catalog.require(actor, project, environment, TeamCatalog.Role.VIEW);
        String before = input.path("before").asText("");
        if (!before.isEmpty() && !before.matches("[0-9]{13}-[0-9a-f-]{36}")) throw TeamCatalog.invalid("无效的分页位置");
        String search = input.path("search").asText("").trim().toLowerCase(Locale.ROOT);
        if (search.length() > 200) throw TeamCatalog.invalid("搜索词过长");
        List<ObjectNode> page = runs.listSummaries(26, row -> {
            String p = row.path("project").asText(), e = row.path("environment").asText();
            if (catalog.role(actor, p, e) == null || (!project.isEmpty() && !(project.equals(p) && environment.equals(e)))) return false;
            if (!before.isEmpty() && before.compareTo(row.path("id").asText()) <= 0) return false;
            if (search.isEmpty()) return true;
            StringBuilder terms = new StringBuilder(p).append('/').append(e).append(' ').append(directory.currentScope(p + "/" + e));
            for (String key : Arrays.asList("id", "release", "actor", "client", "command", "status", "verification"))
                terms.append(' ').append(row.path(key).asText());
            return terms.toString().toLowerCase(Locale.ROOT).contains(search);
        });
        ObjectNode result = StateJson.object();
        ArrayNode rows = result.putArray("tasks");
        for (int i = 0; i < Math.min(page.size(), 25); i++) rows.add(present(page.get(i), false));
        if (page.size() > 25) result.put("next", rows.get(24).path("id").asText());
        return result;
    }
    private ArrayNode environments(String actor) {
        ArrayNode rows = StateJson.array();
        Map<String, Boolean> canCopy = new HashMap<>();
        Set<String> running = operations.runningProfiles();
        for (String scope : directory.scopes()) {
            if (directory.removed(scope)) continue;
            String[] parts = scope.split("/", 2);
            TeamCatalog.Role role = catalog.role(actor, parts[0], parts[1]);
            if (role == null) continue;
            ObjectNode row = rows.addObject().put("project", parts[0]).put("environment", directory.identifier(scope))
                    .put("role", role.name().toLowerCase(Locale.ROOT)).put("config", config(parts[0], parts[1]))
                    .put("running", running.contains(scope));
            row.set("releases", directory.workspace(scope).versions());
            row.put("displayName", directory.displayName(scope));
            if (role == TeamCatalog.Role.MANAGE) {
                row.put("environmentRevision", directory.revision(scope));
                catalog.registered(scope).path("configs").fieldNames().forEachRemaining(row.putArray("configs")::add);
                row.put("canCopyProject", canCopy.computeIfAbsent(parts[0], p -> directory.canCopyProject(actor, p)));
            }
        }
        return rows;
    }
    private synchronized ObjectNode catalog(String actor, boolean withLayout, boolean includeRemoved) throws IOException {
        ObjectNode result = StateJson.object().put("user", actor).put("mcpEndpoint", catalog.publicOrigin + "/mcp")
                .put("personalToken", catalog.hasPersonalToken(actor));
        ArrayNode rows = environments(actor);
        result.set("environments", rows);
        if (includeRemoved) {
            ArrayNode removed = result.putArray("removedEnvironments");
            for (String scope : directory.scopes()) {
                if (!directory.removed(scope)) continue;
                String[] parts = scope.split("/", 2);
                if (catalog.role(actor, parts[0], parts[1]) == TeamCatalog.Role.MANAGE)
                    removed.addObject().put("project", parts[0]).put("environment", directory.identifier(scope))
                            .put("displayName", directory.displayName(scope)).put("environmentRevision", directory.revision(scope));
            }
        }
        if (withLayout) {
            result.put("canManageUsers", catalog.canManageUsers(actor));
            result.put("canEditConfigFiles", catalog.canEditConfigFiles(actor));
            for (JsonNode row : rows) {
                String identifier = row.path("environment").asText();
                String scope = directory.resolveScope(row.path("project").asText() + "/" + identifier);
                Set<String> aliases = directory.names(scope);
                aliases.remove(identifier);
                if (!aliases.isEmpty()) aliases.forEach(((ObjectNode) row).putArray("previousIdentifiers")::add);
            }
            ObjectNode layout = sidebar.layout(actor, rows);
            result.set("groups", layout.get("groups"));
            result.put("groupRevision", layout.path("revision").asText());
        }
        return result;
    }
    private synchronized ObjectNode organize(String actor, ObjectNode input) throws IOException {
        sidebar.organize(actor, sidebar.layout(actor, environments(actor)), input);
        return catalog(actor, true, true);
    }
    synchronized ObjectNode manageUsers(String actor, ObjectNode input, boolean save) throws IOException {
        if (!catalog.canManageUsers(actor)) throw new WebException(403, "FORBIDDEN", "需要账号管理权限");
        if (save && input.path("grants").isObject()) {
            ObjectNode grants = StateJson.object();
            input.path("grants").fields().forEachRemaining(entry -> {
                String key = directory.resolveScope(entry.getKey());
                if (grants.has(key)) throw TeamCatalog.invalid("同一个环境指定了多次授权");
                grants.set(key, entry.getValue());
            });
            input = input.deepCopy().set("grants", grants);
        }
        if (save) accounts.updateUser(input, directory.scopes());
        return accounts.users(directory.scopes(), directory::currentScope);
    }
    private synchronized String config(String projectId, String environmentId) {
        String scope = projectId + "/" + environmentId;
        return selected.path(scope).asText(catalog.copy(scope).path("config").asText("default"));
    }
    private synchronized ObjectNode configFile(String actor, String project, String env, ObjectNode input, boolean save) throws IOException {
        directory.requireAvailable(project + "/" + env);
        return configFiles.access(actor, project, env, config(project, env), input, save);
    }
    private synchronized ObjectNode settings(String project, String environment) throws IOException {
        String alias = config(project, environment);
        return environmentSettings.describe(environmentSettings.profile(project, environment, alias), alias);
    }
    private synchronized ObjectNode saveSettings(String project, String environment, ObjectNode input) throws IOException {
        directory.requireAvailable(project + "/" + environment);
        return environmentSettings.save(project, environment, config(project, environment), input);
    }
    private synchronized ObjectNode configure(String projectId, String environmentId, ObjectNode inputData) throws IOException {
        directory.requireAvailable(projectId + "/" + environmentId);
        String key = TeamCatalog.name(TeamCatalog.required(inputData, "config"));
        catalog.profile(projectId, environmentId, key);
        if (!config(projectId, environmentId).equals(TeamCatalog.required(inputData, "expectedConfig"))) throw new WebException(409, "CONFIG_CHANGED", "环境配置已被修改");
        ObjectNode next = selected.deepCopy().put(projectId + "/" + environmentId, key);
        StateJson.write(selections, next);
        selected = next;
        return StateJson.object().put("config", key);
    }
    private ObjectNode readRelease(String actor, String projectId, String environmentId, String version, String command, String client) throws IOException {
        ObjectNode run = submitRead(actor, projectId, environmentId, version, command, client);
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(30);
        while ("RUNNING".equals(run.path("status").asText()) && System.nanoTime() < deadline) {
            try { Thread.sleep(90); } catch (InterruptedException ex) { Thread.currentThread().interrupt(); break; }
            run = runs.readSummary(run.path("id").asText());
        }
        return present(run, false);
    }
    private ObjectNode attribution(String actor, String project, String environment, String version, String alias, String client, ObjectNode profile) throws IOException {
        return StateJson.object().put("source", "TEAM").put("client", client).put("actor", actor)
                .put("project", project).put("environment", environment).put("release", version).put("config", alias)
                .put("artifactSha256", directory.workspace(project + "/" + environment).digest(version))
                .put("settingsRevision", configs.binding(profile, configs.load(profile, Collections.<String,String>emptyMap())));
    }
    private synchronized ObjectNode submitRead(String actor, String project, String environment, String version, String command, String client) throws IOException {
        directory.requireAvailable(project + "/" + environment);
        String alias = config(project, environment);
        ObjectNode profile = environmentSettings.profile(project, environment, alias);
        ObjectNode meta = attribution(actor, project, environment, version, alias, client, profile);
        Path releaseDirectory = directory.workspace(project + "/" + environment).materialize(version);
        ObjectNode input = StateJson.object().put("command", command).put("revision", configs.document(profile).revision())
                .put("requestId", UUID.randomUUID().toString()).put("releaseDirectory", releaseDirectory.toString());
        return operations.submit(profile, input, meta, null);
    }
    private synchronized ObjectNode maintenance(String actor, String project, String environment, ObjectNode data, String client, boolean submit) throws IOException {
        directory.requireAvailable(project + "/" + environment);
        String command = TeamCatalog.required(data, "command");
        if (!Arrays.asList("baseline", "repair", "clean").contains(command)) throw TeamCatalog.invalid("未知的维护操作");
        String version = TeamCatalog.name(TeamCatalog.required(data, "release"));
        String alias = TeamCatalog.required(data, "expectedConfig");
        String token = submit ? TeamCatalog.required(data, "token") : null;
        if (submit) {
            if (!data.path("confirmed").isBoolean() || !data.path("confirmed").booleanValue()
                    || ("clean".equals(command) && !"CLEAN".equals(data.path("confirmationText").asText())))
                throw TeamCatalog.invalid("请核对目标并确认操作");
            if (!token.matches("[0-9]{13}-[0-9a-f-]{36}")) throw TeamCatalog.invalid("无效的操作确认");
            try {
                ObjectNode previous = runs.readSummary(token);
                if (!actor.equals(previous.path("actor").asText()) || !project.equals(previous.path("project").asText())
                        || !environment.equals(previous.path("environment").asText()) || !version.equals(previous.path("release").asText())
                        || !command.equals(previous.path("command").asText()) || !alias.equals(previous.path("config").asText()))
                    throw TeamCatalog.invalid("此确认不属于当前操作");
                return present(previous, false);
            } catch (NoSuchFileException missing) { /* 首次提交时由执行器校验确认记录。 */ }
        }
        if (!alias.equals(config(project, environment))) throw new WebException(409, "CONFIG_CHANGED", "已切换配置，请重新核对");
        ObjectNode profile = environmentSettings.profile(project, environment, alias);
        ObjectNode meta = attribution(actor, project, environment, version, alias, client, profile);
        ObjectNode input = StateJson.object().put("command", command).put("revision", configs.document(profile).revision())
                .put("releaseDirectory", directory.workspace(project + "/" + environment).materialize(version).toString());
        if ("baseline".equals(command)) input.put("baselineVersion", TeamCatalog.required(data, "baselineVersion"));
        if (!submit) {
            ObjectNode ticket = operations.prepareConfirmation(profile, input, meta);
            return ticket.put("config", alias).put("release", version).put("artifactSha256", meta.path("artifactSha256").asText());
        }
        input.put("confirmed", true).put("confirmationText", data.path("confirmationText").asText())
                .put("confirmation", token).put("requestId", token.substring(14));
        return present(operations.submit(profile, input, meta, token), false);
    }
    private synchronized ObjectNode apply(String actor, ObjectNode inputData, String client, boolean undo) throws IOException {
        String previewId = TeamCatalog.required(inputData, "reference");
        ObjectNode preview = authorizedRun(actor, previewId);
        String projectId = preview.path("project").asText(), environmentId = preview.path("environment").asText();
        catalog.require(actor, projectId, environmentId, undo ? TeamCatalog.Role.MANAGE : TeamCatalog.Role.EXECUTE);
        if (!actor.equals(preview.path("actor").asText())) throw new WebException(403, "NOT_OWNER", "请先用自己的身份预演");
        if (!inputData.path("confirmed").isBoolean() || !inputData.get("confirmed").booleanValue())
            throw TeamCatalog.invalid("请先核对目标和计划并确认执行");
        JsonNode result = preview.path("result");
        if (!(undo ? "undo-plan" : "plan").equals(preview.path("command").asText()) || !"SUCCEEDED".equals(preview.path("status").asText()) || !result.hasNonNull("planId"))
            throw TeamCatalog.invalid("需要已成功的预演任务编号");
        String planId = result.get("planId").asText();
        // 一份预演只有一个执行任务编号。重启后仍可取回原任务，即使计划已过期。
        String taskId = previewId.substring(0, 14) + planId;
        try { return present(runs.readSummary(taskId), false); }
        catch (NoSuchFileException missing) { /* 首次提交，执行器将原子占用该编号。 */ }
        directory.requireAvailable(projectId + "/" + environmentId);
        String digest = directory.workspace(projectId + "/" + environmentId).digest(preview.path("release").asText());
        if (!digest.equals(preview.path("artifactSha256").asText()))
            throw new WebException(409, "PLAN_CHANGED", "发布包已变更，请重新预演");
        String config = config(projectId, environmentId);
        if (!config.equals(preview.path("config").asText())) throw new WebException(409, "PLAN_CHANGED", "环境已切换配置，请重新预演");
        ObjectNode input = StateJson.object().put("command", undo ? "undo" : "migrate").put("planId", planId).put("revision", preview.path("configRevision").asText())
                .put("requestId", planId);
        ObjectNode metadata = StateJson.object();
        for (String field : Arrays.asList("source", "actor", "project", "environment", "release", "artifactSha256", "config", "settingsRevision")) if (preview.has(field)) metadata.set(field, preview.get(field));
        metadata.put("reference", previewId).put("client", client);
        return present(operations.submit(environmentSettings.profile(projectId, environmentId, config), input, metadata, taskId), false);
    }
    private ObjectNode authorizedRun(String actor, String id) throws IOException {
        if (!id.matches("[0-9]{13}-[0-9a-f-]{36}")) throw TeamCatalog.invalid("无效的任务编号");
        ObjectNode run;
        try { run = runs.readSummary(id); }
        catch (NoSuchFileException missing) { throw new WebException(404, "NOT_FOUND", "未找到任务"); }
        catalog.require(actor, run.path("project").asText(), run.path("environment").asText(), TeamCatalog.Role.VIEW);
        return run;
    }
    private ObjectNode present(ObjectNode run, boolean details) {
        ObjectNode value = StateJson.object();
        for (String key : Arrays.asList("id", "actor", "project", "environment", "release", "artifactSha256", "config", "command", "status", "target", "verification", "startedAt", "lastActivityAt", "endedAt", "script", "progress", "transactionResult", "reference", "recovery", "settingsRevision"))
            if (run.has(key)) value.set(key, run.get(key));
        if (run.has("environment"))
            value.put("environment", directory.identifier(run.path("project").asText() + "/" + run.path("environment").asText()));
        JsonNode result = run.path("result");
        if (run.has("client")) value.set("client", run.get("client"));
        if (details && "inspect".equals(run.path("command").asText())) value.set("inspection", result);
        if (details && result.has("inspection")) value.set("inspection", result.get("inspection"));
        for (String key : Arrays.asList("plan", "error", "verificationError", "executed", "baselineVersion", "removedFailedRecords", "alignedChecksums", "undoneVersion"))
            if (result.has(key)) value.set(key, result.get(key));
        if (result.has("planId")) value.put("reference", run.path("id").asText());
        if (details && result.has("migrations")) value.set("migrations", result.get("migrations"));
        return value;
    }
    @Override public void close() { operations.closeAndAwait(); }
}
