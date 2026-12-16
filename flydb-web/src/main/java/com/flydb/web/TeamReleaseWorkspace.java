package com.flydb.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.flydb.runtime.state.StateJson;
import java.io.*;
import java.nio.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.util.*;
import java.time.Instant;
import java.util.stream.Stream;
import java.util.zip.*;

/** 一个环境共用一份草稿。基包只读，保存 SQL 只增加一个覆盖文件，发布时才重新打包。 */
final class TeamReleaseWorkspace {
    private static final int MAX_TEXT = 512 * 1024;
    private final Path directory, manifest;
    private final ReleaseArchive archive;
    private final TeamCatalog catalog;
    private final JsonNode registered;
    private ObjectNode state;

    TeamReleaseWorkspace(Path directory, ReleaseArchive archive, TeamCatalog catalog, JsonNode registered) throws IOException {
        this.directory = directory;
        this.archive = archive;
        this.catalog = catalog;
        this.registered = registered;
        manifest = directory.resolve("versions.json");
        state = Files.exists(manifest) ? StateJson.read(manifest) : StateJson.object();
        for (Iterator<String> names = state.path("published").fieldNames(); names.hasNext();)
            if (registered.has(names.next())) throw new IOException("发布清单与此环境线上版本重名");
    }

    synchronized ArrayNode versions() {
        ArrayNode names = StateJson.array();
        registered.fieldNames().forEachRemaining(names::add);
        state.path("published").fieldNames().forEachRemaining(names::add);
        for (Iterator<JsonNode> entries = names.iterator(); entries.hasNext();)
            if (state.path("removedReleases").has(entries.next().asText())) entries.remove();
        return names;
    }

    /** 只引用已发布的只读包，草稿仍归原环境独立维护。 */
    synchronized ObjectNode copyReleases() {
        ObjectNode releases = StateJson.object();
        for (JsonNode version : versions()) {
            String name = version.asText();
            if (registered.has(name)) {
                ObjectNode entry = ((ObjectNode) registered.get(name)).deepCopy();
                releases.set(name, entry.put("copied", true));
            } else {
                String sha = digest(name);
                JsonNode published = state.path("published").get(name);
                ObjectNode entry = releases.putObject(name).put("archive", archive.stored(sha).toAbsolutePath().toString()).put("sha256", sha).put("copied", true);
                if (published.has("actor")) entry.set("actor", published.get("actor"));
                if (published.has("time")) entry.set("time", published.get("time"));
            }
        }
        return releases;
    }

    synchronized String digest(String name) {
        if (state.path("removedReleases").has(name))
            throw new WebException(410, "RELEASE_REMOVED", "版本 " + name + " 已从此环境移除，请选择其他版本");
        if (registered.has(name)) return registered.path(name).path("sha256").asText();
        JsonNode release = state.path("published").get(name);
        if (release != null) return release.isTextual() ? release.asText() : release.path("sha256").asText();
        throw TeamCatalog.invalid("此环境没有该发布版本");
    }

    synchronized ObjectNode removeRelease(String actor, String name) throws IOException {
        // 只移除当前环境的版本入口。共享草稿、其他环境和已提交的任务仍可使用原始制品。
        if (!state.path("removedReleases").has(name)) {
            String sha = digest(name);
            ObjectNode next = state.deepCopy();
            next.with("removedReleases").putObject(name).put("sha256", sha).put("actor", actor).put("time", Instant.now().toString());
            commit(next);
        }
        return StateJson.object().put("release", name).put("removed", true);
    }

    synchronized Path materialize(String name) throws IOException {
        String sha = digest(name);
        Path source = registered.has(name) ? catalog.path(registered.path(name).path("archive").asText()) : archive.stored(sha);
        return archive.materialize(source, sha);
    }

    synchronized ObjectNode listFiles(String version) throws IOException {
        ObjectNode result = StateJson.object().put("release", version).put("sha256", digest(version));
        JsonNode published = registered.has(version) ? registered.get(version) : state.path("published").path(version);
        result.put("source", published.path("copied").asBoolean() ? "copy" : registered.has(version) ? "catalog" : "workspace");
        if (published.has("actor")) result.put("publishedBy", published.get("actor").asText()).put("publishedAt", published.path("time").asText());
        describeFiles(result, files(materialize(version)));
        return result;
    }

    synchronized ObjectNode draft() throws IOException {
        JsonNode draft = state.path("draft");
        ObjectNode result = StateJson.object().put("revision", revision()).put("base", draft.path("base").asText(""));
        result.put("source", draft.has("base") ? "version" : draft.has("baseSha") ? "upload" : "empty");
        if (draft.has("actor")) result.put("updatedBy", draft.get("actor").asText()).put("updatedAt", draft.path("time").asText());
        describeFiles(result, draftFiles(draft));
        return result;
    }

    synchronized ObjectNode begin(String actor, String expected, String base) throws IOException {
        checkRevision(expected);
        ObjectNode next = state.deepCopy();
        initializeDraft(next, base);
        replaceDraft(next, actor);
        return draft();
    }

    private void initializeDraft(ObjectNode next, String base) throws IOException {
        ObjectNode draft = next.putObject("draft");
        if (!base.isEmpty()) {
            materialize(base);
            draft.put("base", base).put("baseSha", digest(base));
        }
    }

    ObjectNode upload(String actor, String expected, InputStream input, Runnable requireAvailable) throws IOException {
        synchronized (this) { checkRevision(expected); }
        String sha = archive.importZip(input);
        synchronized (this) {
            requireAvailable.run();
            checkRevision(expected);
            ObjectNode next = state.deepCopy();
            next.putObject("draft").put("baseSha", sha);
            replaceDraft(next, actor);
            return draft();
        }
    }

    /** 目录上传只合并 SQL。网络接收期间不锁住共享草稿，提交时再次核对环境和修订号。 */
    ObjectNode importSql(String actor, ObjectNode options, boolean overwrite, InputStream input, Runnable requireAvailable) throws IOException {
        synchronized (this) { checkRevision(TeamCatalog.required(options, "revision")); }
        Files.createDirectories(directory);
        Map<String, Path> staged = new LinkedHashMap<>();
        try {
            stageSql(input, staged);
            synchronized (this) {
                requireAvailable.run();
                ObjectNode next = workingCopy(options);
                ObjectNode draft = next.with("draft");
                Map<String, Path> merged = draftFiles(draft);
                for (Map.Entry<String, Path> file : staged.entrySet()) {
                    String path = file.getKey();
                    if (merged.put(path, file.getValue()) != null && !overwrite)
                        throw new WebException(409, "FILE_EXISTS", "草稿中已有相同路径的文件，请核对后再导入");
                    draft.with("edits").put(path, file.getValue().getFileName().toString());
                }
                checkMergedFiles(merged);
                replaceDraft(next, actor);
                staged.clear(); // 提交后文件归草稿所有，不能再清理。
                return draft();
            }
        } finally {
            for (Path file : staged.values()) Files.deleteIfExists(file);
        }
    }

    private void stageSql(InputStream input, Map<String, Path> staged) throws IOException {
        Path zip = Files.createTempFile(directory, ".sql-import-", ".zip");
        try {
            try (OutputStream out = Files.newOutputStream(zip)) { ReleaseArchive.copy(input, out, ReleaseArchive.LIMIT); }
            long remaining = ReleaseArchive.LIMIT;
            try (ZipFile archive = new ZipFile(zip.toFile())) {
                if (archive.size() == 0) throw TeamCatalog.invalid("目录中没有 SQL 文件");
                if (archive.size() > ReleaseArchive.MAX_ENTRIES) throw TeamCatalog.invalid("制品文件过多");
                Enumeration<? extends ZipEntry> files = archive.entries();
                while (files.hasMoreElements()) {
                    ZipEntry entry = files.nextElement();
                    String path = entry.getName();
                    checkSqlPath(path);
                    if (staged.containsKey(path)) throw TeamCatalog.invalid("导入的 SQL 文件路径重复");
                    // 路径只写入清单，原始内容写入服务器生成的独立文件，保留编码和换行。
                    Path blob = Files.createTempFile(directory, "edit-", ".sql");
                    staged.put(path, blob);
                    try (CheckedInputStream in = new CheckedInputStream(archive.getInputStream(entry), new CRC32());
                         OutputStream out = Files.newOutputStream(blob)) {
                        long size = ReleaseArchive.copy(in, out, remaining);
                        if (size != entry.getSize() || in.getChecksum().getValue() != entry.getCrc())
                            throw TeamCatalog.invalid("SQL 文件校验失败，请重新选择目录");
                        remaining -= size;
                    }
                }
            }
        } catch (ZipException e) {
            throw TeamCatalog.invalid("SQL 目录上传不完整，请重新选择目录");
        } finally { Files.deleteIfExists(zip); }
    }

    private static void checkMergedFiles(Map<String, Path> files) throws IOException {
        if (files.size() > ReleaseArchive.MAX_ENTRIES) throw TeamCatalog.invalid("合并后超过 20,000 个文件");
        long remaining = ReleaseArchive.LIMIT;
        for (Map.Entry<String, Path> entry : files.entrySet()) {
            remaining -= Files.size(entry.getValue());
            if (remaining < 0) throw TeamCatalog.invalid("合并后文件总大小超过 512 MiB");
            String path = entry.getKey();
            for (int i = path.indexOf('/'); i >= 0; i = path.indexOf('/', i + 1))
                if (files.containsKey(path.substring(0, i))) throw TeamCatalog.invalid("文件名与目录重名");
        }
    }

    synchronized ObjectNode suggestScript(ConfigurationService configs, ObjectNode profile, ObjectNode input) throws IOException {
        checkRevision(TeamCatalog.required(input, "revision"));
        String release = input.path("release").asText("");
        Map<String, Path> entries = release.isEmpty() ? draftFiles(state.path("draft")) : files(materialize(TeamCatalog.name(release)));
        String parent = input.path("directory").asText("").trim();
        if (!parent.isEmpty()) checkPath(parent);
        ObjectNode suggestion = configs.suggestScript(profile, entries.keySet(), TeamCatalog.required(input, "description"),
                input.has("scriptVersion") ? TeamCatalog.required(input, "scriptVersion") : null, parent.isEmpty() ? null : Paths.get(parent));
        checkSqlPath(suggestion.path("path").asText());
        return suggestion;
    }

    synchronized ObjectNode openFile(String version, String path, Charset charset) throws IOException {
        checkSqlPath(path);
        Map<String, Path> entries = version.isEmpty() ? draftFiles(state.path("draft")) : files(materialize(version));
        Path file = entries.get(path);
        if (file == null) throw new WebException(404, "NOT_FOUND", "脚本不存在");
        if (Files.size(file) > MAX_TEXT) throw TeamCatalog.invalid("在线编辑支持 512 KiB 以内的 SQL 文件");
        try {
            String text = charset.newDecoder().decode(ByteBuffer.wrap(Files.readAllBytes(file))).toString();
            return StateJson.object().put("text", text).put("revision", revision()).put("encoding", charset.name());
        } catch (CharacterCodingException ex) { throw TeamCatalog.invalid("脚本与环境配置的字符编码不匹配"); }
    }

    private ObjectNode workingCopy(ObjectNode input) throws IOException {
        checkRevision(TeamCatalog.required(input, "revision"));
        ObjectNode next = state.deepCopy();
        // 只有清单提交成功，首次保存、改名或删除才会建立或替换草稿。
        if (input.has("base")) {
            if (!input.path("base").isTextual()) throw TeamCatalog.invalid("请选择基础版本");
            if (state.has("draft") && !(input.path("replaceDraft").isBoolean() && input.path("replaceDraft").booleanValue()))
                throw new WebException(409, "DRAFT_EXISTS", "此环境已有共享草稿，请先确认是否替换");
            initializeDraft(next, input.get("base").textValue());
        } else if (!state.has("draft")) throw TeamCatalog.invalid("请先选择版本或建立草稿");
        return next;
    }

    synchronized ObjectNode save(String actor, ObjectNode input, Charset charset) throws IOException {
        String path = TeamCatalog.required(input, "path");
        checkPath(path);
        String original = input.has("originalPath") ? TeamCatalog.required(input, "originalPath") : path;
        boolean rename = !original.equals(path);
        boolean write = input.has("text");
        if (!write && !rename) throw TeamCatalog.invalid("请填写 SQL 内容或新的文件名");
        ObjectNode next = workingCopy(input);
        ObjectNode draft = next.with("draft");
        Map<String, Path> existing = draftFiles(draft);
        if (input.has("originalPath") && !existing.containsKey(original)) throw new WebException(404, "NOT_FOUND", "原文件不存在");
        if ((rename || input.path("createOnly").asBoolean(false)) && existing.containsKey(path))
            throw new WebException(409, "FILE_EXISTS", "文件已存在，请使用其他文件名");
        for (String name : existing.keySet())
            if (!(rename && name.equals(original)) && (name.startsWith(path + "/") || path.startsWith(name + "/")))
                throw TeamCatalog.invalid("文件名与目录重名");
        if (!rename && !existing.containsKey(path) && existing.size() >= ReleaseArchive.MAX_ENTRIES) throw TeamCatalog.invalid("制品文件过多");
        if (rename) {
            // 纯改名只变更清单引用，保留 ZIP 内的原始字节及已经保存的覆盖内容。
            JsonNode blob = draft.path("edits").get(original);
            String basePath = draft.path("moves").path(original).asText(original);
            removeEntry(draft, original);
            if (blob != null) draft.with("edits").set(path, blob);
            else draft.with("moves").put(path, basePath);
        }
        if (write) {
            if (!input.get("text").isTextual()) throw TeamCatalog.invalid("请输入 SQL 内容");
            checkSqlPath(path);
            if (rename) checkSqlPath(original);
            ByteBuffer bytes;
            try { bytes = charset.newEncoder().encode(CharBuffer.wrap(input.get("text").textValue())); }
            catch (CharacterCodingException e) { throw TeamCatalog.invalid("环境字符编码无法保存部分字符"); }
            if (bytes.remaining() > MAX_TEXT) throw TeamCatalog.invalid("在线编辑支持 512 KiB 以内的 SQL 文件");
            byte[] content = new byte[bytes.remaining()];
            bytes.get(content);
            Files.createDirectories(directory);
            Path blob = Files.createTempFile(directory, "edit-", ".sql");
            try {
                Files.write(blob, content);
                draft.with("edits").put(path, blob.getFileName().toString());
                replaceDraft(next, actor);
            } catch (IOException | RuntimeException e) { Files.deleteIfExists(blob); throw e; }
        } else replaceDraft(next, actor);
        return draft();
    }

    synchronized ObjectNode deleteFile(String actor, ObjectNode input) throws IOException {
        ObjectNode next = workingCopy(input);
        ObjectNode draft = next.with("draft");
        String path = TeamCatalog.required(input, "path");
        if (!draftFiles(draft).containsKey(path)) throw new WebException(404, "NOT_FOUND", "文件不存在");
        removeEntry(draft, path);
        replaceDraft(next, actor);
        return draft();
    }

    private static void removeEntry(ObjectNode draft, String path) {
        draft.with("removed").put(path, true);
        draft.with("edits").remove(path);
        draft.with("moves").remove(path);
    }

    synchronized ObjectNode publish(String actor, String expected, String version) throws IOException {
        checkRevision(expected);
        if (!state.has("draft")) throw TeamCatalog.invalid("请先建立草稿");
        if (registered.has(version) || state.path("published").has(version) || state.path("removedReleases").has(version))
            throw new WebException(409, "VERSION_EXISTS", "版本名已使用，请填写新的版本");
        JsonNode draft = state.path("draft");
        Map<String, Path> entries = draftFiles(draft);
        if (entries.isEmpty()) throw TeamCatalog.invalid("草稿没有文件");
        String sha = draft.path("baseSha").asText("");
        if (sha.isEmpty() || draft.path("edits").size() > 0 || draft.path("removed").size() > 0 || !Files.isRegularFile(archive.stored(sha))) {
            Path zip = Files.createTempFile(directory, ".publish-", ".zip");
            try {
                long total = 0;
                try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(zip))) {
                    for (Map.Entry<String, Path> file : entries.entrySet()) {
                        total += Files.size(file.getValue());
                        if (total > 512L * 1024 * 1024) throw TeamCatalog.invalid("制品超过大小限制");
                        ZipEntry entry = new ZipEntry(file.getKey());
                        entry.setTime(0);
                        out.putNextEntry(entry);
                        Files.copy(file.getValue(), out);
                        out.closeEntry();
                    }
                }
                try (InputStream in = Files.newInputStream(zip)) { sha = archive.importZip(in); }
            } finally { Files.deleteIfExists(zip); }
        }
        ObjectNode next = state.deepCopy();
        next.with("published").putObject(version).put("sha256", sha).put("actor", actor).put("time", Instant.now().toString());
        next.remove("draft");
        commit(next);
        return StateJson.object().put("release", version).put("sha256", sha);
    }

    private String revision() { return state.path("draft").path("revision").asText("none"); }

    private void checkRevision(String expected) {
        if (!revision().equals(expected)) throw new WebException(409, "DRAFT_CHANGED", "草稿已被其他同事修改，请重新加载后再保存");
    }

    private void replaceDraft(ObjectNode next, String actor) throws IOException {
        next.with("draft").put("revision", UUID.randomUUID().toString()).put("actor", actor).put("time", Instant.now().toString());
        commit(next);
    }

    private void commit(ObjectNode next) throws IOException {
        // 指针落盘是提交点。旧覆盖文件在成功提交后才可回收，回收失败不影响已保存的数据。
        if (StateJson.MAPPER.writeValueAsBytes(next).length > 8 * 1024 * 1024) throw TeamCatalog.invalid("环境制品清单过大");
        StateJson.write(manifest, next);
        JsonNode previous = state.path("draft").path("edits");
        state = next;
        Set<String> retained = new HashSet<>();
        next.path("draft").path("edits").forEach(blob -> retained.add(blob.asText()));
        previous.fields().forEachRemaining(entry -> {
            if (!retained.contains(entry.getValue().asText())) {
                try { Files.deleteIfExists(directory.resolve(entry.getValue().asText())); } catch (IOException ignored) { }
            }
        });
    }

    private Map<String, Path> draftFiles(JsonNode draft) throws IOException {
        String sha = draft.path("baseSha").asText("");
        Map<String, Path> original = sha.isEmpty() ? new TreeMap<String, Path>() : files(archive.materialize(
                draft.path("base").isTextual() && registered.has(draft.get("base").asText())
                    ? catalog.path(registered.get(draft.get("base").asText()).path("archive").asText()) : archive.stored(sha), sha));
        Map<String, Path> result = new TreeMap<>(original);
        draft.path("removed").fieldNames().forEachRemaining(result::remove);
        draft.path("moves").fields().forEachRemaining(entry -> result.put(entry.getKey(), original.get(entry.getValue().asText())));
        draft.path("edits").fields().forEachRemaining(entry -> result.put(entry.getKey(), directory.resolve(entry.getValue().asText())));
        return result;
    }

    private static Map<String, Path> files(Path root) throws IOException {
        Map<String, Path> result = new TreeMap<>();
        try (Stream<Path> walk = Files.walk(root)) {
            walk.filter(Files::isRegularFile).forEach(file -> result.put(root.relativize(file).toString().replace(File.separatorChar, '/'), file));
        }
        return result;
    }
    private static void describeFiles(ObjectNode result, Map<String, Path> files) throws IOException {
        ArrayNode list = result.putArray("files");
        for (Map.Entry<String, Path> entry : files.entrySet()) list.addObject().put("path", entry.getKey()).put("size", Files.size(entry.getValue()));
    }
    private static void checkSqlPath(String path) {
        checkPath(path);
        if (!path.toLowerCase(Locale.ROOT).endsWith(".sql")) throw TeamCatalog.invalid("编辑 SQL 内容时请使用 .sql 文件名");
    }
    private static void checkPath(String path) {
        if (path.length() > 768 || path.contains("\\") || path.contains(":")
                || path.chars().anyMatch(Character::isISOControl)) throw TeamCatalog.invalid("请输入版本内的相对文件路径");
        for (String part : path.split("/", -1))
            if (part.isEmpty() || ".".equals(part) || "..".equals(part)) throw TeamCatalog.invalid("无效的文件路径");
    }
}
