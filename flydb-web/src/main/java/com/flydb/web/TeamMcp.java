package com.flydb.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import com.flydb.runtime.state.StateJson;
import java.io.IOException;
import java.util.*;

/** 无会话的 Streamable HTTP 工具映射。发布逻辑统一由 TeamService 执行。 */
final class TeamMcp {
    static final String PROTOCOL = "2025-11-25";
    private final TeamCatalog catalog;
    private final TeamService service;
    private final String version;
    TeamMcp(TeamCatalog catalog, TeamService service, String version) {
        this.catalog = catalog; this.service = service; this.version = version;
    }
    enum Tool {
        catalog("列出本人可用的项目、环境、发布版本和权限"),
        preview("校验并预演指定发布，返回目标、计划摘要和预演任务编号", "project", "environment", "release"),
        apply("本人确认上次预演后提交迁移，重复提交返回原执行任务", "reference", "confirmed"),
        task("按任务编号查询进度、计划详情或执行后核验结果", "taskId"),
        tasks("查看该环境最近的预演与执行记录", "project", "environment");
        final String description;
        final List<String> fields;
        Tool(String description, String... fields) { this.description = description; this.fields = Arrays.asList(fields); }
        ObjectNode schema() {
            ObjectNode result = StateJson.object().put("name", "flydb_" + name()).put("description", description);
            result.putObject("annotations").put("readOnlyHint", this != apply).put("destructiveHint", this == apply);
            ObjectNode schema = result.putObject("inputSchema").put("type", "object").put("additionalProperties", false);
            ObjectNode props = schema.putObject("properties"); ArrayNode required = schema.putArray("required");
            for (String field : fields) {
                props.putObject(field).put("type", field.equals("confirmed") ? "boolean" : "string");
                required.add(field);
            }
            return result;
        }
        boolean accepts(JsonNode args) {
            if (!args.isObject() || args.size() != fields.size()) return false;
            for (String field : fields)
                if (field.equals("confirmed") ? !args.path(field).isBoolean() : !args.path(field).isTextual()) return false;
            return true;
        }
    }
    ObjectNode handle(String actor, ObjectNode rpc) throws IOException {
        JsonNode id = rpc.get("id");
        if (!"2.0".equals(rpc.path("jsonrpc").asText()) || !rpc.path("method").isTextual()
                || (id != null && !id.isIntegralNumber() && !id.isTextual())) return error(null, -32600, "Invalid Request");
        String method = rpc.get("method").asText();
        if (id == null) return method.startsWith("notifications/") ? null : error(null, -32600, "Missing request ID");
        ObjectNode result = StateJson.object();
        switch (method) {
            case "initialize":
                result.put("protocolVersion", PROTOCOL);
                result.putObject("capabilities").putObject("tools");
                result.putObject("serverInfo").put("name", "flydb-team").put("title", "Flydb 在线服务版").put("version", version);
                break;
            case "ping": break;
            case "tools/list":
                ArrayNode list = result.putArray("tools");
                for (Tool tool : Tool.values()) if (tool != Tool.apply || catalog.canExecute(actor)) list.add(tool.schema());
                break;
            case "tools/call":
                JsonNode params = rpc.path("params");
                String name = params.path("name").asText("");
                Tool tool = null;
                for (Tool candidate : Tool.values()) if (name.equals("flydb_" + candidate.name())) tool = candidate;
                if (tool == null) return error(id, -32602, "Unknown tool");
                JsonNode args = params.has("arguments") ? params.get("arguments") : StateJson.object();
                if (!tool.accepts(args)) return error(id, -32602, "Invalid tool arguments");
                ObjectNode data;
                try { data = service.call(actor, tool.name(), (ObjectNode)args, "MCP"); }
                catch (WebException e) {
                    result.put("isError", true); data = StateJson.object().put("code", e.code).put("detail", e.getMessage());
                } catch (Exception e) {
                    result.put("isError", true); data = StateJson.object().put("code", "RELEASE_FAILED").put("detail", "请核对环境配置和发布制品");
                }
                if ("FAILED".equals(data.path("status").asText()) || "UNKNOWN".equals(data.path("status").asText())) result.put("isError", true);
                result.set("structuredContent", data);
                result.putArray("content").addObject().put("type", "text").put("text", data.toString());
                break;
            default: return error(id, -32601, "Method not found");
        }
        ObjectNode reply = StateJson.object().put("jsonrpc", "2.0"); reply.set("id", id); reply.set("result", result); return reply;
    }
    private static ObjectNode error(JsonNode id, int code, String detail) {
        ObjectNode reply = StateJson.object().put("jsonrpc", "2.0"); reply.set("id", id);
        reply.putObject("error").put("code", code).put("message", detail); return reply;
    }
}
