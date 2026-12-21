package com.qingping.clean;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Locale;

/** 截图请求在主线程创建、失效，文件写入与清理在同一个后台队列串行执行。 */
final class ShotFiles {
    private static final int MAX_KEEP = 60;
    private static final String TEMP = "QP_pending.tmp";
    private static final DateTimeFormatter STAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss_SSS", Locale.US);
    private volatile Object generation = new Object();
    private long sequence;

    static final class Request {
        private final Object generation;
        private final String name;
        final String pkg;

        private Request(Object generation, String pkg, long sequence) {
            this.generation = generation;
            this.pkg = pkg;
            String safe = pkg == null ? "unknown" : pkg.replaceAll("[^A-Za-z0-9._-]", "_");
            name = "QP_" + STAMP.format(LocalDateTime.now()) + "_" + sequence + "_" + safe + ".jpg";
        }
    }

    interface Encoder {
        boolean write(OutputStream stream) throws IOException;
    }

    Request request(String pkg) {
        return new Request(generation, pkg, ++sequence);
    }

    void invalidate() {
        generation = new Object();
    }

    boolean active(Request request) {
        return request != null && generation == request.generation;
    }

    File resolve(File dir, Request request) {
        return dir != null && active(request) ? new File(dir, request.name) : null;
    }

    boolean save(File dir, Request request, Encoder encoder) throws IOException {
        if (!active(request)) return false;
        if (dir == null) throw new IOException("Screenshot directory unavailable");
        Files.createDirectories(dir.toPath());
        File temp = new File(dir, TEMP);
        try {
            try (OutputStream stream = Files.newOutputStream(temp.toPath())) {
                if (!encoder.write(stream)) throw new IOException("JPEG compression failed");
            }
            File out = resolve(dir, request);
            if (out == null) return false;
            Files.move(temp.toPath(), out.toPath(), StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temp.toPath());
        }
        File[] files = screenshots(dir);
        if (files.length > MAX_KEEP) {
            Arrays.sort(files, Comparator.comparing(File::getName));
            for (int i = 0; i < files.length - MAX_KEEP; i++) {
                Files.deleteIfExists(files[i].toPath());
            }
        }
        return true;
    }

    private static File[] screenshots(File dir) throws IOException {
        File[] files = dir.listFiles(f -> f.isFile() && f.getName().startsWith("QP_")
                && f.getName().endsWith(".jpg"));
        if (files == null) throw new IOException("Cannot list screenshots");
        return files;
    }

    int clear(File dir) throws IOException {
        if (dir == null) throw new IOException("Screenshot directory unavailable");
        if (Files.notExists(dir.toPath())) return 0;
        Files.deleteIfExists(new File(dir, TEMP).toPath());
        int deleted = 0;
        for (File file : screenshots(dir)) {
            if (Files.deleteIfExists(file.toPath())) deleted++;
        }
        return deleted;
    }
}
