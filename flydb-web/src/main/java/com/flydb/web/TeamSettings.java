package com.flydb.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.flydb.core.exception.FlydbException;
import com.flydb.runtime.config.CliConfiguration;
import com.flydb.runtime.config.ConfigLoader;
import com.flydb.runtime.state.StateJson;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/** 环境覆盖值按项目、环境和配置别名单独保存；共享的连接文件及凭据仍由执行机维护。 */
final class TeamSettings {
    private static final List<String> EDITABLE = Arrays.asList(
            "flydb.encoding", "flydb.table", "flydb.baseline-version", "flydb.baseline-on-migrate",
            "flydb.out-of-order", "flydb.target-version", "flydb.start-version", "flydb.end-version",
            "flydb.version-selection", "flydb.version-source", "flydb.version-regex", "flydb.directory-glob",
            "flydb.file-glob", "flydb.path-glob", "flydb.directory-regex", "flydb.file-regex", "flydb.path-regex",
            "flydb.migration-order", "flydb.directory-version-regex", "flydb.placeholder-replacement",
            "flydb.placeholder-prefix", "flydb.placeholder-suffix", "flydb.sql-migration-prefix",
            "flydb.repeatable-migration-prefix", "flydb.undo-migration-prefix", "flydb.sql-migration-separator",
            "flydb.sql-migration-suffix", "flydb.lock-timeout-seconds", "flydb.batch-size");
    private static final List<String> PUBLIC_CONNECTION = Arrays.asList("flydb.url", "flydb.user", "flydb.driver",
            "flydb.database-type", "flydb.driver-download", "flydb.offline", "flydb.clean-disabled");
    private final Path file;
    private final ConfigurationService configs;
    private final TeamCatalog catalog;
    private ObjectNode saved;

    TeamSettings(Path state, ConfigurationService configs, TeamCatalog catalog) throws IOException {
        this.configs = configs;
        this.catalog = catalog;
        file = state.resolve("environment-options.json");
        saved = Files.exists(file) ? StateJson.read(file) : StateJson.object();
    }

    synchronized ObjectNode profile(String project, String environment, String alias) {
        ObjectNode profile = catalog.profile(project, environment, alias);
        JsonNode options = saved.path(project + "/" + environment + "/" + alias);
        if (options.isMissingNode()) options = catalog.copy(project + "/" + environment).path("options").path(alias);
        if (options.isObject()) profile.set("teamOptions", options.deepCopy());
        return profile;
    }

    void validateConnection(Path file, Path working, JsonNode options) {
        ObjectNode profile = StateJson.object().put("configPath", file.toString()).put("workingDirectory", working.toString());
        if (options != null) profile.set("teamOptions", options);
        try { configs.load(profile, Collections.<String,String>emptyMap()).validateFileValues(); }
        catch (FlydbException e) {
            // 载入失败时尚无完整的脱敏上下文，响应只给出可操作的诊断。
            throw new WebException(400, e.errorCode().code(), "连接配置无法加载，请核对 JDBC 地址和 Flydb 服务进程中的凭据变量");
        }
    }

    ObjectNode describeTemplate(ObjectNode profile, String alias) throws IOException {
        ObjectNode result = describe(profile, alias);
        CliConfiguration config = configs.load(profile, Collections.<String,String>emptyMap());
        ObjectNode snapshot = result.with("snapshot");
        String[] secrets = config.sensitiveValues();
        for (Map.Entry<String,String> entry : config.values().entrySet()) {
            String key = entry.getKey();
            if (!key.startsWith("flydb.placeholders.")) continue;
            result.withArray("editableKeys").add(key);
            if (key.toLowerCase(Locale.ROOT).matches(".*(?:password|secret|token|credential).*")
                    || config.sources().getOrDefault(key,"").startsWith("ENV")) {
                snapshot.withArray("secretKeys").add(key);
            } else snapshot.with("effective").set(key,StateJson.redact(StateJson.MAPPER.valueToTree(entry.getValue()),secrets));
        }
        return result;
    }

    ObjectNode templateOptions(ObjectNode profile, JsonNode edits) {
        ObjectNode options = profile.path("teamOptions").isObject() ? profile.with("teamOptions").deepCopy() : StateJson.object();
        if (edits != null) ConfigDocuments.edits(edits).forEach((key, value) -> {
            if (key.startsWith("flydb.placeholders.") && key.length() > "flydb.placeholders.".length()) return;
            if (!EDITABLE.contains(key) || (value != null && (value.length() > 2048 || value.contains("${env:"))))
                throw TeamCatalog.invalid("无效的发布配置项");
            if (value == null) options.remove(key); else options.put(key, value);
        });
        return options;
    }

    ObjectNode describe(ObjectNode profile, String alias) throws IOException {
        CliConfiguration config = configs.load(profile, Collections.<String,String>emptyMap());
        ObjectNode result = StateJson.object().put("config", alias).put("target", config.url())
                .put("encoding", config.encoding().name()).put("table", config.table()).put("outOfOrder", config.outOfOrder());
        ObjectNode snapshot = result.putObject("snapshot");
        snapshot.put("revision", configs.binding(profile, config));
        ObjectNode values = snapshot.putObject("values"), effective = snapshot.putObject("effective"), sources = snapshot.putObject("sources");
        snapshot.putArray("secretKeys");
        String[] secrets = config.sensitiveValues();
        Set<String> keys = new LinkedHashSet<>(ConfigLoader.knownKeys());
        for (String key : config.values().keySet()) if (key.startsWith("flydb.placeholders.")) keys.add(key);
        result.set("knownKeys", StateJson.MAPPER.valueToTree(keys));
        result.set("editableKeys", StateJson.MAPPER.valueToTree(EDITABLE));
        ObjectNode defaults = result.putObject("defaults");
        Map<String,String> defaultValues = ConfigLoader.defaultValues();
        for (String key : keys) {
            String source = config.sources().get(key);
            if (source != null) sources.put(key, source.split(":", 2)[0]);
            if (EDITABLE.contains(key) || PUBLIC_CONNECTION.contains(key)) {
                String value = config.values().get(key);
                if (value != null && (source == null || !source.startsWith("ENV_REFERENCE:") || key.equals("flydb.url")))
                    effective.set(key, StateJson.redact(StateJson.MAPPER.valueToTree(value), secrets));
                if (defaultValues.containsKey(key)) defaults.put(key, defaultValues.get(key));
                if (profile.path("teamOptions").has(key)) {
                    values.set(key, StateJson.redact(profile.path("teamOptions").get(key), secrets));
                    sources.put(key, "TEAM");
                }
            }
        }
        // 驱动解析在离线模式下跳过远程仓库，页面显示实际结果和阻止下载的来源。
        defaults.put("flydb.driver-download", "never");
        boolean offline = config.offline();
        effective.put("flydb.offline", Boolean.toString(offline));
        String download = config.driverDownload();
        if ("auto".equalsIgnoreCase(download) || "never".equalsIgnoreCase(download))
            effective.put("flydb.driver-download", download.toLowerCase(Locale.ROOT));
        if (offline && "auto".equalsIgnoreCase(download)) {
            effective.put("flydb.driver-download", "never");
            sources.put("flydb.driver-download", "OFFLINE_MODE");
        }
        sources.put("flydb.locations", "RELEASE").put("flydb.validate-on-migrate", "TEAM_POLICY");
        effective.put("flydb.validate-on-migrate", "true");
        for (String key : Arrays.asList("target", "table", "encoding")) result.set(key, StateJson.redact(result.get(key), secrets));
        return result;
    }

    synchronized ObjectNode save(String project, String environment, String alias, ObjectNode input) throws IOException {
        ObjectNode profile = profile(project, environment, alias);
        CliConfiguration inherited = configs.load(profile, Collections.<String,String>emptyMap());
        if (!alias.equals(TeamCatalog.required(input, "expectedConfig")) ||
                !TeamCatalog.required(input, "revision").equals(configs.binding(profile, inherited)))
            throw new WebException(409, "CONFIG_CHANGED", "配置已变更，请重新加载后合并修改");
        JsonNode edits = input.get("values");
        if (edits == null || !edits.isObject() || edits.size() > EDITABLE.size()) throw TeamCatalog.invalid("请提交要修改的配置项");
        ObjectNode options = profile.with("teamOptions");
        edits.fields().forEachRemaining(entry -> {
            String key = entry.getKey();
            JsonNode value = entry.getValue();
            if (!EDITABLE.contains(key)) throw TeamCatalog.invalid("此配置由执行机维护");
            if (value.isNull()) options.remove(key);
            else {
                if (!value.isTextual() || value.asText().length() > 2048 || value.asText().contains("${env:"))
                    throw TeamCatalog.invalid("请输入配置值；服务器环境变量引用由部署配置维护");
                options.put(key, value.asText());
            }
        });
        try { configs.load(profile, Collections.<String,String>emptyMap()).validateFileValues(); }
        catch (FlydbException e) {
            JsonNode detail = StateJson.redact(StateJson.MAPPER.valueToTree(e.detail()), inherited.sensitiveValues());
            throw new WebException(400, e.errorCode().code(), detail.asText());
        }
        ObjectNode response = describe(profile, alias);
        ObjectNode next = saved.deepCopy();
        next.set(project + "/" + environment + "/" + alias, options);
        if (StateJson.MAPPER.writeValueAsBytes(next).length > 8 * 1024 * 1024) throw TeamCatalog.invalid("在线配置过大");
        StateJson.write(file, next);
        saved = next;
        return response;
    }
}
