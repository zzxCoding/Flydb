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
    private final TeamDirectory environments;
    TeamSidebar(Path state, TeamDirectory environments) {
        directory = state.resolve("sidebars");
        this.environments = environments;
    }

    private Path file(String actor) {
        return directory.resolve(UUID.nameUUIDFromBytes(actor.getBytes(StandardCharsets.UTF_8)) + ".json");
    }
    private ObjectNode read(String actor) throws IOException {
        Path file = file(actor);
        return Files.exists(file) ? StateJson.read(file) : StateJson.object();
    }
    ObjectNode layout(String actor, ArrayNode environments) throws IOException {
        ObjectNode saved = read(actor);
        ObjectNode layout = StateJson.object().put("revision", saved.path("revision").asText("initial"));
        layout.set("groups", saved.path("groups"));
        ArrayNode profiles = layout.putArray("profiles");
        for (JsonNode e : environments) {
            String project = e.path("project").asText();
            String id = this.environments.resolveScope(project + "/" + e.path("environment").asText());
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
        if ("moveProfile".equals(input.path("action").asText()))
            input = input.deepCopy().put("profileId", environments.resolveScope(TeamCatalog.required(input, "profileId")));
        ProfileStore.applyOrganization(layout, (ArrayNode)layout.get("profiles"), input);
        ObjectNode saved = StateJson.object().put("revision", UUID.randomUUID().toString());
        saved.set("groups", layout.get("groups"));
        ObjectNode members = read(actor).with("members").deepCopy();
        // 已删除的环境恢复时还能找回原分组；分组改名或删除也会同步到这些环境。
        String action = input.path("action").asText();
        if ("rename".equals(action) || "delete".equals(action)) {
            String oldName = input.path("name").asText();
            String newName = "rename".equals(action) ? input.path("newName").asText().trim() : "";
            members.fields().forEachRemaining(entry -> {
                if (oldName.equals(entry.getValue().asText())) members.put(entry.getKey(), newName);
            });
        }
        for (JsonNode p : layout.path("profiles")) members.put(p.path("id").asText(), p.path("group").asText());
        saved.set("members", members);
        if (StateJson.MAPPER.writeValueAsBytes(saved).length > 8 * 1024 * 1024) throw TeamCatalog.invalid("分组数据过大");
        StateJson.write(file(actor), saved);
    }
}
