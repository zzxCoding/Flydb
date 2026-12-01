package com.flydb.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import com.flydb.runtime.state.StateJson;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.UUID;

/** 分组是账号的查看偏好，与环境授权和共享项目目录独立保存。 */
final class TeamSidebar {
    private final Path directory;
    TeamSidebar(Path state) { directory = state.resolve("sidebars"); }

    private Path file(String actor) {
        return directory.resolve(UUID.nameUUIDFromBytes(actor.getBytes(StandardCharsets.UTF_8)) + ".json");
    }
    ObjectNode layout(String actor, ArrayNode environments) throws IOException {
        Path file = file(actor);
        ObjectNode saved = Files.exists(file) ? StateJson.read(file) : StateJson.object();
        ObjectNode layout = StateJson.object().put("revision", saved.path("revision").asText("initial"));
        layout.set("groups", saved.path("groups"));
        ArrayNode profiles = layout.putArray("profiles");
        for (JsonNode e : environments) {
            String project = e.path("project").asText();
            String id = project + "/" + e.path("environment").asText();
            String group = saved.path("members").path(id).asText(project);
            profiles.addObject().put("id", id).put("group", group);
            ((ObjectNode)e).put("group", group);
        }
        layout.set("groups", ProfileStore.groupNames(layout, profiles));
        return layout;
    }
    void organize(String actor, ObjectNode layout, ObjectNode input) throws IOException {
        if (!TeamCatalog.required(input, "revision").equals(layout.path("revision").asText()))
            throw new WebException(409, "LAYOUT_CHANGED", "分组已在另一窗口更新，请核对后重试");
        ProfileStore.applyOrganization(layout, (ArrayNode)layout.get("profiles"), input);
        ObjectNode saved = StateJson.object().put("revision", UUID.randomUUID().toString());
        saved.set("groups", layout.get("groups"));
        ObjectNode members = saved.putObject("members");
        for (JsonNode p : layout.path("profiles")) members.put(p.path("id").asText(), p.path("group").asText());
        if (StateJson.MAPPER.writeValueAsBytes(saved).length > 8 * 1024 * 1024) throw TeamCatalog.invalid("分组数据过大");
        StateJson.write(file(actor), saved);
    }
}
