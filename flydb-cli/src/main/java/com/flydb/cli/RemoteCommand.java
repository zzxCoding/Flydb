package com.flydb.cli;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.flydb.runtime.output.json.JsonRenderers;
import com.flydb.runtime.state.StateJson;
import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import picocli.CommandLine;
import picocli.CommandLine.*;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Model.OptionSpec;

/** 命令只组织服务请求和输出，不在客户端加载 JDBC 或重新推导发布计划。 */
@Command(name = "remote", mixinStandardHelpOptions = true, description = "从命令行操作 Flydb 在线服务版")
final class RemoteCommand implements Runnable {
    @ParentCommand FlydbCli.RootCommand root;
    @Spec CommandSpec spec;
    @Option(names = "--server", scope = ScopeType.INHERIT, description = "服务根地址，默认取 FLYDB_SERVER_URL") String server;
    @Option(names = "--scope", scope = ScopeType.INHERIT, description = "项目/环境，默认取 FLYDB_REMOTE_SCOPE") String scope;
    @Option(names = "--allow-http", scope = ScopeType.INHERIT, description = "允许连接可信内网的 HTTP 服务") boolean allowHttp;

    public void run() { spec.commandLine().usage(root.out()); }

    private RemoteClient client() {
        // 本地 --dry-run、--config 等不能静默失效，特别是提交操作。
        CommandLine cli = spec.root().commandLine();
        for (CommandLine.ParseResult r = cli.getParseResult(); r != null; r = r.subcommand()) {
            for (OptionSpec opt : r.matchedOptions()) {
                String key = opt.longestName();
                if (cli.getCommandSpec().findOption(key) != null
                        && !java.util.Arrays.asList("--json","--quiet","--color","--debug").contains(key))
                    throw RemoteClient.invalid("remote 不使用本地数据库参数 " + key + "；预演请用 remote preview");
            }
        }
        return new RemoteClient(server == null ? root.env("FLYDB_SERVER_URL") : server, root.env("FLYDB_TEAM_TOKEN"), allowHttp);
    }

    private ObjectNode target() {
        String value = scope == null ? root.env("FLYDB_REMOTE_SCOPE") : scope;
        if (value == null || !value.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,63}/[A-Za-z0-9][A-Za-z0-9_.-]{0,63}"))
            throw RemoteClient.invalid("请通过 --scope 或 FLYDB_REMOTE_SCOPE 选择 项目/环境");
        String[] parts = value.split("/");
        return StateJson.object().put("project", parts[0]).put("environment", parts[1]);
    }

    @Command(name="catalog", description="列出可访问的环境、角色和版本")
    int catalog() throws IOException { return post("catalog", StateJson.object()); }
    @Command(name="tasks", description="列出当前环境最近的任务")
    int tasks() throws IOException { return post("tasks", target()); }
    @Command(name="settings", description="查看当前环境的脱敏配置和来源")
    int settings() throws IOException { return post("settings", target()); }
    @Command(name="create-environment", description="为 --scope 创建环境，可从已有连接复制并只提供差异")
    int createEnvironment(@Option(names="--from", description="来源 项目/环境/配置名") String from,
            @Option(names="--follow-source", description="新环境随来源文件更新") boolean follow,
            @Option(names="--access-from", description="已有项目内沿用权限的环境标识") String access,
            @Option(names="--jdbc-url", description="服务器可访问的 JDBC 地址") String jdbc,
            @Option(names="--database-user", description="数据库用户") String user,
            @Option(names="--password-env", description="保存数据库密码的服务器环境变量名") String variable) throws IOException {
        ObjectNode data = target();
        RemoteClient remote = client();
        if (from != null) {
            String[] parts = from.split("/",-1);
            if (parts.length != 3) throw RemoteClient.invalid("--from 格式为 项目/环境/配置名");
            ObjectNode source = StateJson.object().put("project",parts[0]).put("environment",parts[1]).put("config",parts[2]);
            ObjectNode snapshot = remote.post("environmentTemplate",source);
            source.put("revision",snapshot.at("/snapshot/revision").asText()).put("inherit",follow);
            data.set("template",source);
        } else if (follow || jdbc == null) throw RemoteClient.invalid("从空白创建需提供 --jdbc-url；跟随源文件需提供 --from");
        if (jdbc != null) data.put("url",jdbc);
        if (user != null) data.put("user",user);
        if (access != null) data.put("accessFrom",access);
        if (variable != null) data.put("passwordEnv",variable);
        return output("create-environment",remote.post("createEnvironment",data),null,0);
    }
    @Command(name="rename-environment", description="修改当前环境的标识或显示名称")
    int renameEnvironment(@Option(names="--id", description="新的环境标识") String identifier,
            @Option(names="--display-name", description="显示名称，空字符串恢复默认") String displayName,
            @Option(names="--revision", required=true, description="目录返回的 environmentRevision") String revision) throws IOException {
        if (identifier == null && displayName == null) throw RemoteClient.invalid("请指定 --id 或 --display-name");
        ObjectNode data = target().put("revision", revision);
        if (identifier != null) data.put("newEnvironment", identifier);
        if (displayName != null) data.put("displayName", displayName);
        return post("renameEnvironment", data);
    }
    @Command(name="remove-environment", description="删除当前环境并保留连接、制品及历史")
    int removeEnvironment(@Option(names="--revision", required=true) String revision,
            @Option(names="--confirm", required=true) boolean confirmed) throws IOException {
        if (!confirmed) throw RemoteClient.invalid("请核对环境并确认删除");
        return post("removeEnvironment", target().put("revision", revision).put("confirmed", true));
    }
    @Command(name="restore-environment", description="恢复已删除环境")
    int restoreEnvironment(@Option(names="--revision", required=true) String revision) throws IOException {
        return post("restoreEnvironment", target().put("revision", revision));
    }
    @Command(name="draft", description="查看草稿及其修订号")
    int draft() throws IOException { return post("draft", target()); }
    @Command(name="upload", description="上传 ZIP 为草稿，替换现有草稿需提供修订号")
    int upload(@Parameters(paramLabel="ZIP") Path file, @Option(names="--revision", defaultValue="none") String revision) throws IOException {
        ObjectNode dest = target();
        return output("upload", client().upload(dest.get("project").asText()+"/"+dest.get("environment").asText(),
                root.workingDirectory().resolve(file), revision), null, 0);
    }
    @Command(name="publish", description="将指定修订的草稿发布为不可覆盖的新版本")
    int publish(@Parameters(paramLabel="VERSION") String release, @Option(names="--revision", required=true) String revision) throws IOException {
        return post("publish", target().put("release",release).put("revision",revision));
    }
    @Command(name="remove-release", description="从当前环境移除整份发布版本，保留执行记录")
    int removeRelease(@Parameters(paramLabel="VERSION") String release, @Option(names="--confirm", required=true) boolean confirm) throws IOException {
        if (!confirm) throw RemoteClient.invalid("请核对环境和版本后使用 --confirm");
        return post("removeRelease", target().put("release", release));
    }
    @Command(name="validate", description="在服务器校验指定版本")
    int validate(@Parameters(paramLabel="VERSION") String release) throws Exception { return readRelease("validate",release); }
    @Command(name="preview", description="预演指定版本，返回目标、计划和确认引用")
    int preview(@Parameters(paramLabel="VERSION") String release) throws Exception { return readRelease("preview",release); }

    private int readRelease(String action,String version) throws IOException, InterruptedException {
        ObjectNode result = client().post(action,target().put("release",version));
        if ("RUNNING".equals(result.path("status").asText()) && result.hasNonNull("id"))
            return awaitTask(action,result.get("id").asText(),600);
        return taskOutput(action,result);
    }
    @Command(name="apply", description="确认本人已核对的预演，在服务器后台执行")
    int apply(@Parameters(paramLabel="REFERENCE") String reference, @Option(names="--confirm", required=true) boolean confirm) throws IOException {
        if (!confirm) throw RemoteClient.invalid("请确认目标和计划后使用 --confirm");
        return post("apply", StateJson.object().put("reference",reference).put("confirmed",true));
    }
    @Command(name="task", description="按任务编号读取进度、SQL 或核验结果")
    int task(@Parameters(paramLabel="ID") String id) throws IOException { return post("task", StateJson.object().put("taskId",id)); }
    @Command(name="wait", description="等待已有任务，执行失败或写入后未通过核验时返回非零")
    int waitFor(@Parameters(paramLabel="ID") String id, @Option(names="--timeout", defaultValue="600", description="最长等待秒数") int timeout)
            throws IOException, InterruptedException {
        return awaitTask("wait",id,timeout);
    }
    private int awaitTask(String action, String id, int timeout) throws IOException, InterruptedException {
        if (timeout <= 0) throw RemoteClient.invalid("等待秒数必须大于零");
        RemoteClient client = client();
        ObjectNode args = StateJson.object().put("taskId",id);
        long start = System.nanoTime(), budget = TimeUnit.SECONDS.toNanos(timeout);
        while (true) {
            long remaining = budget - (System.nanoTime() - start);
            if (remaining <= 0) return output(action,args,"等待超时，使用原编号继续查询",1);
            ObjectNode result;
            try { result = client.task(args, remaining); }
            catch (java.net.SocketTimeoutException e) { return output(action, args, "查询超时，使用原编号继续查询", 1); }
            if (!"RUNNING".equals(result.path("status").asText())) return taskOutput(action,result);
            remaining = budget - (System.nanoTime() - start);
            if (remaining > 0) TimeUnit.NANOSECONDS.sleep(Math.min(TimeUnit.SECONDS.toNanos(1), remaining));
        }
    }
    private int post(String action, ObjectNode data) throws IOException {
        ObjectNode result = client().post(action, data);
        if (java.util.Arrays.asList("task","apply").contains(action)) return taskOutput(action,result);
        return output(action,result,null,0);
    }
    private int taskOutput(String action, ObjectNode result) throws IOException {
        String state = result.path("status").asText("");
        if (!result.hasNonNull("id")) throw new IOException("服务未返回任务编号");
        if ("RUNNING".equals(state)) return output(action,result,null,0);
        if (!"SUCCEEDED".equals(state)) {
            String detail = result.at("/error/detail").asText("请按任务编号检查执行记录");
            return output(action,result,"服务器任务 " + state + " · " + detail,"validate".equals(result.path("command").asText()) ? 2 : 1);
        }
        if (java.util.Arrays.asList("migrate","undo","baseline","repair","clean").contains(result.path("command").asText()) && !"PASSED".equals(result.path("verification").asText()))
            return output(action,result,"执行已完成，执行后核验未通过",2);
        return output(action,result,null,0);
    }
    private int output(String action, ObjectNode result, String error, int exit) throws IOException {
        if (root.json) {
            ObjectNode envelope = StateJson.object().put("protocolVersion",JsonRenderers.PROTOCOL_VERSION).put("command",action)
                    .put("status",error == null ? "success" : "error").put("exitCode",exit);
            if (error != null) envelope.putObject("error").putNull("code").put("detail",error).putArray("problems");
            envelope.set("remote",result);
            root.out().println(envelope);
        } else if (!root.quiet) root.out().println(result.toPrettyString());
        if (error != null) spec.commandLine().getErr().println(error);
        return exit;
    }
}
