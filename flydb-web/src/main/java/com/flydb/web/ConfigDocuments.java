package com.flydb.web;

import java.io.IOException;
import java.util.*;
import java.nio.file.Path;
import java.nio.file.Paths;
import com.flydb.runtime.init.InitScaffolder;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.flydb.runtime.config.ConfigLoader;
import com.flydb.runtime.config.ConfigurationDocument;
import com.flydb.runtime.state.StateJson;

/** Explicit file-editor operations. Pure conversion never reads credentials from the environment. */
final class ConfigDocuments {
    static ObjectNode init(ObjectNode input) throws IOException {
        for (String key : Arrays.asList("workingDirectory", "url"))
            if (!input.path(key).isTextual() || input.path(key).asText().trim().isEmpty())
                throw new WebException(400, "INVALID_REQUEST", key + " is required");
        String content = new InitScaffolder().configurationDraft(
                Paths.get(input.path("workingDirectory").asText()).toAbsolutePath().normalize(),
                input.path("url").asText(), input.path("user").asText(),
                input.path("driver").asText(), input.path("databaseType").asText());
        return response(ConfigurationDocument.parse(content));
    }
    static ConfigurationDocument parse(ObjectNode input) throws IOException {
        if (!input.path("content").isTextual()) throw new WebException(400, "INVALID_REQUEST", "Expected configuration content");
        ConfigurationDocument document;
        try { document = ConfigurationDocument.parse(input.path("content").asText()); }
        catch (ConfigurationDocument.InvalidSyntax e) { throw new WebException(400, "CONFIG_SYNTAX", "Line " + e.line() + ": invalid Properties escape"); }
        catch (IOException e) { throw new WebException(400, "CONFIG_SYNTAX", "Invalid Properties syntax or document larger than 2 MiB"); }
        if (input.has("values")) document = document.withEdits(edits(input.path("values")));
        if (input.path("validate").asBoolean(true)) ConfigLoader.validateDocumentValues(document.values());
        return document;
    }
    static Map<String, String> edits(JsonNode values) {
        if (!values.isObject() || values.size() > 200) throw new WebException(400, "INVALID_REQUEST", "Expected at most 200 fields");
        Map<String, String> result = new LinkedHashMap<String, String>();
        values.fields().forEachRemaining(entry -> {
            if (!entry.getValue().isNull() && !entry.getValue().isTextual())
                throw new WebException(400, "INVALID_REQUEST", "Configuration values must be strings");
            result.put(entry.getKey(), entry.getValue().isNull() ? null : entry.getValue().asText());
        });
        return result;
    }
    /** 两个工作台共用复制与导入规则，跨目录移动配置时保留原有引用。 */
    static ConfigurationDocument copy(ConfigurationDocument original, Path source, Path target,
            Map<String, String> edits, boolean inherit) throws IOException {
        String base = original.values().get("flydb.config-import");
        if (inherit) {
            if (edits.containsKey("flydb.config-import") || edits.containsValue(null))
                throw new WebException(400, "INVALID_REQUEST", "Inherited fields can be overridden. Use an independent copy to remove fields.");
            Path parent = target.getParent().toRealPath();
            String reference = parent.getRoot().equals(source.getRoot())
                    ? parent.relativize(source).toString() : source.toString();
            edits.put("flydb.config-import", reference);
        } else if (base != null && !edits.containsKey("flydb.config-import") && !Paths.get(base).isAbsolute()
                && !source.getParent().equals(target.getParent())) {
            edits.put("flydb.config-import", source.getParent().resolve(base).normalize().toString());
        }
        // 独立副本切换凭据来源时，需要移除源文件中的另一种凭据。
        if (!inherit && edits.get("flydb.password.file") != null && !edits.get("flydb.password.file").isEmpty()
                && !edits.containsKey("flydb.password")) {
            edits.put("flydb.password", null);
        } else if (!inherit && edits.get("flydb.password") != null && !edits.get("flydb.password").isEmpty()
                && !edits.containsKey("flydb.password.file")) {
            edits.put("flydb.password.file", null);
        }
        ConfigurationDocument template = inherit ? ConfigurationDocument.parse("") : original;
        ConfigurationDocument copy = edits.isEmpty() ? template : template.withEdits(edits);
        if (!edits.isEmpty()) com.flydb.runtime.config.ConfigLoader.validateDocumentValues(copy.values(), target);
        return copy;
    }
    static ObjectNode response(ConfigurationDocument document) {
        ObjectNode result = StateJson.object().put("content", document.content()).put("revision", document.revision());
        result.set("values", StateJson.MAPPER.valueToTree(document.values()));
        return result;
    }
}
