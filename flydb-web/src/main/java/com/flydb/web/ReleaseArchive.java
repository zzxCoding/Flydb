package com.flydb.web;

import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.*;
import java.util.*;
import java.util.zip.*;

/** 从内网制品挂载读取 ZIP，用清单固定的摘要建立本机不可变脚本目录。 */
final class ReleaseArchive {
    private final Path cache;
    private final Path packages;
    static final long LIMIT = 512L * 1024 * 1024;
    static final int MAX_ENTRIES = 20000;
    ReleaseArchive(Path state) throws IOException {
        cache = Files.createDirectories(state.resolve("artifacts"));
        packages = Files.createDirectories(state.resolve("packages"));
        if (cache.toString().contains(",")) throw new IOException("状态路径不能含迁移目录分隔符（逗号）");
    }
    Path stored(String sha) { return packages.resolve(sha + ".zip"); }

    /** 先校验内容和解包上限，再登记可供团队重复使用的原始 ZIP。 */
    String importZip(InputStream input) throws IOException {
        Path temp = Files.createTempFile(packages, ".upload-", ".zip");
        try {
            MessageDigest digest;
            try { digest = MessageDigest.getInstance("SHA-256"); }
            catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
            try (OutputStream out = new DigestOutputStream(Files.newOutputStream(temp), digest)) {
                copy(input, out, LIMIT);
            }
            StringBuilder sha = new StringBuilder();
            for (byte b : digest.digest()) sha.append(String.format(Locale.ROOT, "%02x", b));
            String hash = sha.toString();
            materialize(temp, hash);
            Files.move(temp, stored(hash), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            return hash;
        } catch (ZipException e) {
            throw TeamCatalog.invalid("请上传有效且未加密的 ZIP 制品");
        } finally { Files.deleteIfExists(temp); }
    }

    synchronized Path materialize(Path source, String sha) throws IOException {
        Path dest = cache.resolve(sha);
        if (Files.isDirectory(dest)) return dest;
        Path staging = Files.createTempDirectory(cache, ".import-");
        try {
            Path zip = staging.resolve("release.zip");
            MessageDigest digest;
            try { digest = MessageDigest.getInstance("SHA-256"); }
            catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
            try (InputStream in = new DigestInputStream(Files.newInputStream(source), digest);
                 OutputStream out = Files.newOutputStream(zip)) { copy(in, out, LIMIT); }
            StringBuilder hash = new StringBuilder();
            for (byte b : digest.digest()) hash.append(String.format(Locale.ROOT, "%02x", b));
            if (!sha.equals(hash.toString())) throw new WebException(409, "ARTIFACT_CHANGED", "制品 SHA-256 与发布清单不一致");
            Path sql = Files.createDirectory(staging.resolve("sql"));
            int entries = 0;
            long remaining = LIMIT;
            try (ZipFile archive = new ZipFile(zip.toFile())) {
                Enumeration<? extends ZipEntry> files = archive.entries();
                while (files.hasMoreElements()) {
                    ZipEntry entry = files.nextElement();
                    String name = entry.getName();
                    if (++entries > MAX_ENTRIES || name.isEmpty() || name.startsWith("/") || name.contains("\\") || name.contains(":")
                            || Arrays.asList(name.split("/")).contains("..")) throw TeamCatalog.invalid("制品内存在无效路径或文件过多");
                    Path file = sql.resolve(name).normalize();
                    if (!file.startsWith(sql) || (file.equals(sql) && !entry.isDirectory()))
                        throw TeamCatalog.invalid("无效的制品路径");
                    if (entry.isDirectory()) { Files.createDirectories(file); continue; }
                    Files.createDirectories(file.getParent());
                    try (InputStream in = archive.getInputStream(entry);
                         OutputStream out = Files.newOutputStream(file, StandardOpenOption.CREATE_NEW)) { remaining -= copy(in, out, remaining); }
                }
            }
            if (entries == 0) throw TeamCatalog.invalid("发布制品为空");
            return Files.move(sql, dest, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.walkFileTree(staging, new SimpleFileVisitor<Path>() {
                @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    Files.delete(file); return FileVisitResult.CONTINUE;
                }
                @Override public FileVisitResult postVisitDirectory(Path dir, IOException error) throws IOException {
                    if (error != null) throw error;
                    Files.delete(dir); return FileVisitResult.CONTINUE;
                }
            });
        }
    }
    static long copy(InputStream in, OutputStream out, long limit) throws IOException {
        byte[] buffer = new byte[32768];
        long total = 0; int n;
        while ((n = in.read(buffer)) != -1) {
            total += n;
            if (total > limit) throw TeamCatalog.invalid("制品超过大小限制");
            out.write(buffer, 0, n);
        }
        return total;
    }
}
