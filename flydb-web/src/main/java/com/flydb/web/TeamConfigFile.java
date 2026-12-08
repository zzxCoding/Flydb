package com.flydb.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.flydb.core.exception.FlydbException;
import com.flydb.runtime.config.ConfigLoader;
import com.flydb.runtime.config.ConfigurationDocument;
import com.flydb.runtime.state.StateJson;
import java.io.IOException;
import java.nio.file.*;
import java.util.Iterator;

/** 原文件只通过清单定位，直接共用它的环境逐一检查授权。常规快照始终走脱敏接口。 */
final class TeamConfigFile {
    private final TeamCatalog catalog;
    private final TeamDirectory directory;

    TeamConfigFile(TeamCatalog catalog, TeamDirectory directory) {
        this.catalog = catalog;
        this.directory = directory;
    }

    ObjectNode access(String actor, String project, String env, String alias, ObjectNode input, boolean save) throws IOException {
        if (!catalog.canEditConfigFiles(actor)) throw forbidden();
        if (!alias.equals(TeamCatalog.required(input, "expectedConfig")))
            throw new WebException(409, "CONFIG_CHANGED", "环境已切换连接配置，请重新打开原文件");
        Path path = Paths.get(catalog.profile(project, env, alias).path("configPath").asText()).toRealPath();
        ArrayNode refs = references(actor, path);
        ConfigurationDocument.Source source = ConfigurationDocument.readSource(path);
        String revision = revision(path, source.revision(), refs);
        if (save) {
            if (!revision.equals(TeamCatalog.required(input, "revision"))) throw conflict();
            JsonNode text = input.path("content");
            if (!text.isTextual()) throw TeamCatalog.invalid("需要完整的 UTF-8 配置文本");
            if (text.textValue().getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 2 * 1024 * 1024)
                throw new WebException(413, "FILE_TOO_LARGE", "原文件上限为 2 MiB");
            try {
                ConfigurationDocument draft = ConfigurationDocument.parse(text.textValue());
                ConfigLoader.validateDocumentValues(draft.values(), path);
                ConfigurationDocument written = source.replace(draft.content(), source.revision());
                revision = revision(path, written.revision(), refs);
                return response(path, alias, refs, revision, written.content());
            } catch (ConfigurationDocument.Conflict e) { throw conflict(); }
            catch (ConfigurationDocument.InvalidSyntax e) {
                throw new WebException(400, "CONFIG_SYNTAX", "第 " + e.line() + " 行的 Properties 转义无效");
            } catch (FlydbException e) {
                // 不把含有原始配置值的错误明细带到共享日志或普通页面。
                String key = "";
                for (String known : ConfigLoader.knownKeys())
                    if (e.detail() != null && e.detail().contains(known)) { key = known; break; }
                throw new WebException(400, e.errorCode().code(), "请核对配置键、填写值及导入文件 " + key);
            }
        }
        return response(path, alias, refs, revision, source.content());
    }

    ArrayNode references(String actor, Path target) throws IOException {
        ArrayNode result = StateJson.array();
        for (String scope : directory.scopes()) {
            String[] parts = scope.split("/", 2);
            JsonNode aliases = catalog.registered(scope).path("configs");
            for (Iterator<String> names = aliases.fieldNames(); names.hasNext();) {
                String alias = names.next();
                Path path = catalog.path(aliases.path(alias).asText());
                try { if (!path.toRealPath().equals(target)) continue; }
                catch (NoSuchFileException missing) { continue; }
                if (catalog.role(actor, parts[0], parts[1]) != TeamCatalog.Role.MANAGE) throw forbidden();
                result.add(directory.currentScope(scope) + " · " + alias);
            }
        }
        return result;
    }

    private static String revision(Path path, String digest, ArrayNode refs) throws IOException {
        // 同内容文件被重新指向、或编辑期间新增了共用环境，也要重新核对。
        return ConfigurationDocument.digest(StateJson.MAPPER.writeValueAsBytes(
                StateJson.array().add(path.toString()).add(digest).add(refs)));
    }
    private static ObjectNode response(Path file, String alias, ArrayNode refs, String revision, String content) {
        ObjectNode result = StateJson.object().put("fileName", file.getFileName().toString()).put("config", alias)
                .put("revision", revision).put("content", content);
        result.set("references", refs);
        return result;
    }
    private static WebException conflict() {
        return new WebException(409, "CONFIG_CONFLICT", "原文件或引用范围已变化，请核对磁盘版本后再保存");
    }
    private static WebException forbidden() {
        return new WebException(403, "FORBIDDEN", "原文件编辑需要执行机维护授权，以及共用此文件的环境管理权限");
    }
}
