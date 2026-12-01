package com.flydb.web;

import java.io.IOException;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.flydb.core.Flydb;
import com.flydb.core.api.*;
import com.flydb.core.exception.*;
import com.flydb.runtime.RuntimeSession;
import com.flydb.runtime.config.CliConfiguration;
import com.flydb.runtime.output.SecretRedactor;
import com.flydb.runtime.output.json.JsonRenderers;
import com.flydb.runtime.state.*;

/** Bounded background operations survive browser navigation. No arbitrary command or SQL entrypoint. */
final class OperationService implements AutoCloseable {
    private final ProfileStore profiles;
    private final ConfigurationService configs;
    private final RunStore runs;
    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(4, 4, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<Runnable>(24), runnable -> new Thread(runnable, "flydb-web-operation"));
    private final Map<String, Plan> plans = new HashMap<String, Plan>();
    private final Map<String, TargetConfirmation> confirmations = new LinkedHashMap<String, TargetConfirmation>();
    private final Map<String, String> requests = new LinkedHashMap<String, String>();
    private final Map<String, String> busy = new HashMap<String, String>();
    synchronized Set<String> runningProfiles() { return new HashSet<>(busy.values()); }

    OperationService(ProfileStore profiles, ConfigurationService configs, RunStore runs) {
        this.profiles = profiles; this.configs = configs; this.runs = runs;
    }
    synchronized ObjectNode prepareClean(String profileId, ObjectNode input) throws IOException {
        return prepareConfirmation(profiles.get(profileId), input.deepCopy().put("command", "clean"), null);
    }

    /** 确认绑定到操作者、制品与实际配置，准备阶段只读取配置，不连接数据库。 */
    synchronized ObjectNode prepareConfirmation(ObjectNode profile, ObjectNode input, ObjectNode attribution) throws IOException {
        String command = ProfileStore.required(input, "command");
        String revision = configs.document(profile).revision();
        if (!revision.equals(ProfileStore.required(input, "revision")))
            throw new WebException(409, "PLAN_CHANGED", "配置已变化，请重新核对目标");
        String directory = releaseDirectory(command, input, attribution != null);
        CliConfiguration configuration = configs.load(profile, options(input, command, directory, attribution != null));
        if (attribution != null) {
            try { configuration.validateFileValues(); }
            catch (FlydbException e) {
                JsonNode detail = StateJson.redact(StateJson.MAPPER.valueToTree(e.detail()), configuration.sensitiveValues());
                throw new WebException(400, e.errorCode().code(), detail.asText());
            }
        }
        confirmations.values().removeIf(old -> old.expired());
        if (confirmations.size() >= 200) confirmations.remove(confirmations.keySet().iterator().next());
        String token = (attribution == null ? "" : System.currentTimeMillis() + "-") + UUID.randomUUID();
        confirmations.put(token, new TargetConfirmation(profile.path("id").asText(), configs.binding(profile, configuration), command, attribution));
        ObjectNode result = StateJson.object().put("token", token).put("revision", revision).put("command", command)
                .put("target", configuration.url()).put("user", configuration.user()).put("table", configuration.table())
                .put("scope", "CURRENT_SCHEMA").put("expiresInSeconds", 300);
        if ("baseline".equals(command)) result.put("baselineVersion", configuration.baselineVersion());
        if (attribution != null && "clean".equals(command)) result.put("disabled", configuration.cleanDisabled());
        ObjectNode visible = (ObjectNode) StateJson.redact(result, configuration.sensitiveValues());
        return visible.put("token", token);
    }

    private Map<String, String> options(ObjectNode input, String command, String directory, boolean shared) {
        Map<String, String> overrides = new HashMap<>();
        if (directory != null) overrides.put("flydb.locations", "filesystem:" + directory);
        if (shared) {
            overrides.put("flydb.driver-download", "never");
            overrides.put("flydb.validate-on-migrate", "true");
        }
        if (input.hasNonNull("password")) overrides.put("flydb.password", input.path("password").asText());
        if ("baseline".equals(command)) overrides.put("flydb.baseline-version", ProfileStore.required(input, "baselineVersion"));
        if (!shared && "clean".equals(command)) overrides.put("flydb.clean-disabled", "false");
        return overrides;
    }
    synchronized ObjectNode submit(String profileId, ObjectNode input) throws IOException {
        return submit(profiles.get(profileId), input, null, null);
    }

    /** profile 和 attribution 由服务器按环境目录构造，调用端只提交标识。 */
    synchronized ObjectNode submit(ObjectNode profile, ObjectNode input, ObjectNode attribution, String fixedId) throws IOException {
        String profileId = profile.path("id").asText();
        String command = ProfileStore.required(input, "command");
        if (!Arrays.asList("inspect", "validate", "plan", "migrate", "undo-plan", "undo", "baseline", "repair", "clean").contains(command))
            throw new WebException(400, "INVALID_REQUEST", "Unsupported operation");
        String requestId = ProfileStore.required(input, "requestId");
        if (!requestId.matches("[a-fA-F0-9-]{36}")) throw new WebException(400, "INVALID_REQUEST", "Expected request UUID");
        String requestKey = profileId + ":" + requestId;
        if (attribution == null && requests.containsKey(requestKey)) return runs.read(requests.get(requestKey));
        // Read back persisted request IDs after a restart; never replay an unknown previous result.
        if (attribution == null) for (ObjectNode previous : runs.list(1000)) {
            if (requestId.equals(previous.path("requestId").asText()) && profileId.equals(previous.path("profileId").asText()))
                return previous;
        }
        String connectionScope = profile.path("connectionScope").asText(profileId);
        if (busy.containsKey(connectionScope)) throw new WebException(409, "BUSY", "An operation is already running");
        if (!configs.document(profile).revision().equals(ProfileStore.required(input, "revision")))
            throw new WebException(409, "PLAN_CHANGED", "Configuration changed; reload before running");
        boolean shared = attribution != null;
        String releaseDirectory = releaseDirectory(command, input, shared);
        Map<String, String> overrides = options(input, command, releaseDirectory, shared);
        if (("baseline".equals(command) || "repair".equals(command)) && !input.path("confirmed").asBoolean())
            throw new WebException(400, "CONFIRM_TARGET", "Confirm this database action");
        if ("clean".equals(command)) {
            if (!input.path("confirmed").isBoolean() || !input.path("confirmed").asBoolean()
                    || !"CLEAN".equals(input.path("confirmationText").asText()))
                throw new WebException(400, "CONFIRM_TARGET", "Acknowledge deletion and type CLEAN");
            ProfileStore.required(input, shared ? "confirmation" : "cleanToken");
        }
        CliConfiguration configuration = configs.load(profile, overrides);
        if (shared && "clean".equals(command) && configuration.cleanDisabled())
            throw new WebException(403, "CLEAN_DISABLED", "此环境已禁止清空数据库");
        String binding = configs.binding(profile, configuration);
        boolean requiresToken = "clean".equals(command) || (shared && ("baseline".equals(command) || "repair".equals(command)));
        String token = input.path(shared ? "confirmation" : "cleanToken").asText();
        if (requiresToken) {
            TargetConfirmation saved = confirmations.get(token);
            if (saved == null || saved.expired()) throw new WebException(409, "PLAN_EXPIRED", "请重新核对操作目标");
            if (!saved.profileId.equals(profileId) || !saved.binding.equals(binding) || !saved.command.equals(command)
                    || !Objects.equals(saved.attribution, attribution))
                throw new WebException(409, "PLAN_CHANGED", "目标、配置、版本或操作账号已变化，请重新确认");
        }
        Plan plan = plan(command, input, profileId, binding);
        ObjectNode metadata = StateJson.object().put("profileId", profileId).put("profileName", profile.path("name").asText())
                .put("configPath", profile.path("configPath").asText()).put("workingDirectory", profile.path("workingDirectory").asText())
                .put("configRevision", configs.document(profile).revision()).put("requestId", requestId)
                .put("source", "WEB").put("command", command).put("target", SecretRedactor.redact(configuration.url()));
        if (releaseDirectory != null) metadata.put("releaseDirectory", releaseDirectory);
        if (attribution != null) metadata.setAll(attribution);
        RunStore.Writer writer = fixedId == null ? runs.start(metadata, configuration.sensitiveValues())
                : runs.startIdentified(fixedId, metadata, configuration.sensitiveValues());
        if (requiresToken) confirmations.remove(token);
        if ("clean".equals(command)) {
            plans.entrySet().removeIf(entry -> entry.getValue().profileId.equals(profileId));
        }
        busy.put(connectionScope, profileId); requests.put(requestKey, writer.id());
        while (requests.size() > 2000) requests.remove(requests.keySet().iterator().next());
        try {
            executor.execute(() -> execute(profile, overrides, binding, command, plan, releaseDirectory, writer, shared));
        } catch (RejectedExecutionException e) {
            busy.remove(connectionScope); requests.remove(requestKey);
            writer.finish("FAILED", StateJson.object().put("code", "BUSY"), "NOT_RUN"); writer.close();
            throw new WebException(503, "BUSY", "The workbench operation queue is full");
        }
        return writer.snapshot();
    }
    private String releaseDirectory(String command, ObjectNode input, boolean shared) throws IOException {
        if (input.has("releaseDirectory")) {
            if (!Arrays.asList("inspect", "validate", "plan", "undo-plan").contains(command)
                    && !(shared && Arrays.asList("baseline", "repair", "clean").contains(command)))
                throw new WebException(400, "INVALID_REQUEST", "Choose the SQL directory when previewing");
            return ProfileStore.releaseDirectory(input);
        }
        if ("migrate".equals(command) || "undo".equals(command)) {
            Plan preview = plans.get(input.path("planId").asText());
            return preview == null ? null : preview.releaseDirectory;
        }
        return null;
    }

    private Plan plan(String command, ObjectNode input, String profileId, String binding) {
        if (!"migrate".equals(command) && !"undo".equals(command)) return null;
        String id = ProfileStore.required(input, "planId");
        Plan plan = plans.get(id);
        if (plan == null || System.currentTimeMillis() - plan.createdAt > 30 * 60 * 1000L)
            throw new WebException(409, "PLAN_EXPIRED", "Preview again before running");
        if (!plan.profileId.equals(profileId) || !plan.binding.equals(binding)
                || !plan.prepared.preview().direction().equals(command))
            throw new WebException(409, "PLAN_CHANGED", "Configuration or target changed after preview");
        return plan;
    }
    private void execute(ObjectNode profile, Map<String, String> overrides, String binding,
                         String command, Plan plan, String releaseDirectory, RunStore.Writer writer, boolean shared) {
        try (RunStore.Writer recording = writer) {
          try {
            CliConfiguration configuration = configs.load(profile, overrides);
            if (!binding.equals(configs.binding(profile, configuration))) throw new WebException(409, "PLAN_CHANGED", "Configuration changed while queued");
            try (RuntimeSession session = new RuntimeSession(configuration, configs.drivers(profile),
                     Paths.get(profile.path("workingDirectory").asText()), recording)) {
                recording.event(StateJson.object().put("type", "DRIVER_RESOLVED")
                        .put("className", session.driverClass()).put("source", session.driverSource()));
                Flydb flydb = session.flydb();
                ObjectNode result = perform(flydb, configuration, profile, binding, command, plan, releaseDirectory, shared);
                String verification = "NOT_RUN";
                if (Arrays.asList("migrate", "undo", "baseline", "repair", "clean").contains(command)) {
                    recording.event(StateJson.object().put("type", "VERIFYING"));
                    try {
                        result.set("inspection", info(flydb, configuration));
                        flydb.validate(); verification = "PASSED";
                    } catch (RuntimeException e) {
                        verification = "FAILED";
                        result.set("verificationError", error(command, e));
                    }
                }
                recording.finish("SUCCEEDED", result, verification);
            }
          } catch (Throwable e) {
              recording.finish(e instanceof Error ? "UNKNOWN" : "FAILED", error(command, e), "NOT_RUN");
          }
        } catch (IOException e) {
            System.err.println("Flydb Web: execution evidence could not be persisted; inspect local run files.");
        } finally {
            synchronized (this) { busy.remove(profile.path("connectionScope").asText(profile.path("id").asText())); }
        }
    }
    private ObjectNode perform(Flydb flydb, CliConfiguration configuration, ObjectNode profile,
                               String binding, String command, Plan plan, String releaseDirectory, boolean shared) throws IOException {
        switch (command) {
            case "inspect": return info(flydb, configuration);
            case "validate":
                // 与共享预演相同，校验历史并解析待发布 SQL，避免触发可写入数据库的项目回调。
                if (shared) flydb.prepareMigrate(); else flydb.validate();
                return parse(JsonRenderers.validate());
            case "plan": case "undo-plan": {
                // 只读账号可做共享预演。prepareMigrate 执行内建校验，不触发用户配置的 validate 回调。
                if (!shared) flydb.validate();
                else if ("undo-plan".equals(command)) flydb.prepareMigrate();
                PreparedMigrationPlan prepared = "plan".equals(command) ? flydb.prepareMigrate() : flydb.prepareUndo();
                String id = UUID.randomUUID().toString();
                synchronized (this) {
                    plans.values().removeIf(old -> System.currentTimeMillis() - old.createdAt > 30 * 60 * 1000L);
                    if (plans.size() >= 200) plans.remove(plans.keySet().iterator().next());
                    plans.put(id, new Plan(profile.path("id").asText(), binding, prepared, releaseDirectory));
                }
                ObjectNode result = parse(JsonRenderers.dryRun(prepared.preview().direction(), prepared.preview(), configuration.password()));
                result.put("planId", id); return result;
            }
            case "migrate": return parse(JsonRenderers.migrate(flydb.migrate(plan.prepared)));
            case "undo": return parse(JsonRenderers.undo(flydb.undo(plan.prepared)));
            case "baseline": flydb.baseline(); return parse(JsonRenderers.baseline(configuration.baselineVersion()));
            case "repair": return parse(JsonRenderers.repair(flydb.repair()));
            case "clean": flydb.clean(); return parse(JsonRenderers.clean());
            default: throw new IllegalArgumentException(command);
        }
    }
    private ObjectNode info(Flydb flydb, CliConfiguration config) throws IOException {
        MigrationInfoService information = flydb.info();
        return parse(JsonRenderers.info(information.databaseName(), config.url(), config.table(), information));
    }
    static ObjectNode error(String command, Throwable error) {
        String code = error instanceof FlydbException ? ((FlydbException) error).errorCode().code()
                : error instanceof WebException ? ((WebException) error).code : "EXECUTION_FAILED";
        String detail = error instanceof FlydbException ? ((FlydbException) error).detail() : String.valueOf(error.getMessage());
        ObjectNode result = StateJson.object().put("command", command).put("status", "error");
        result.set("error", StateJson.object().put("code", code).put("detail", SecretRedactor.redact(detail)));
        return result;
    }
    private static ObjectNode parse(String json) throws IOException { return (ObjectNode) StateJson.MAPPER.readTree(json); }
    @Override public void close() { executor.shutdown(); }
    /** 释放共享状态目录的实例锁之前，先让已接收的后台任务落盘。 */
    void closeAndAwait() {
        close();
        boolean interrupted = false;
        while (!executor.isTerminated()) {
            try { executor.awaitTermination(1, TimeUnit.SECONDS); }
            catch (InterruptedException e) { interrupted = true; }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }
    boolean isRunning() { return executor.getActiveCount() > 0 || !executor.getQueue().isEmpty(); }
    private static final class TargetConfirmation {
        final String profileId, binding, command;
        final ObjectNode attribution;
        final long createdAt = System.currentTimeMillis();
        TargetConfirmation(String profileId, String binding, String command, ObjectNode attribution) {
            this.profileId = profileId; this.binding = binding; this.command = command; this.attribution = attribution;
        }
        boolean expired() { return System.currentTimeMillis() - createdAt > 5 * 60 * 1000L; }
    }
    private static final class Plan {
        final String profileId, binding;
        final String releaseDirectory;
        final PreparedMigrationPlan prepared;
        final long createdAt = System.currentTimeMillis();
        Plan(String profileId, String binding, PreparedMigrationPlan prepared, String releaseDirectory) {
            this.releaseDirectory = releaseDirectory;
            this.profileId = profileId; this.binding = binding; this.prepared = prepared;
        }
    }
}
