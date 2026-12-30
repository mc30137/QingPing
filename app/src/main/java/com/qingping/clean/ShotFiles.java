package com.qingping.clean;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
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
            String safe = pkg == null ? "unknown" : pkg.substring(0, Math.min(pkg.length(), 200))
                    .replaceAll("[^A-Za-z0-9._-]", "_");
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

    static boolean validSize(int width, int height) {
        return width > 0 && height > 0 && width <= 8192 && height <= 8192
                && (long) width * height <= 16 * 1024 * 1024;
    }

    private static void checkDirectory(File dir) throws IOException {
        if (dir == null) throw new IOException("Missing screenshot directory");
        for (File parent = dir.getAbsoluteFile(); parent != null; parent = parent.getParentFile()) {
            BasicFileAttributes attrs = Files.readAttributes(parent.toPath(),
                    BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attrs.isDirectory() || attrs.isOther() || attrs.isSymbolicLink()) {
                throw new IOException("Invalid screenshot directory");
            }
        }
    }

    private static void removeTemp(File dir, File temp) throws IOException {
        checkDirectory(dir);
        if (Files.isRegularFile(temp.toPath(), LinkOption.NOFOLLOW_LINKS)) Files.delete(temp.toPath());
    }

    private static boolean screenshot(File file) {
        return file.getName().startsWith("QP_") && file.getName().endsWith(".jpg")
                && Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS);
    }

    // 路径来自旧库，目录只能来自应用。拒绝子目录、相对路径和链接。
    static FileChannel open(File dir, String path) throws IOException {
        if (dir == null || path == null) return null;
        File file = new File(path);
        if (!file.isAbsolute() || !dir.equals(file.getParentFile())) return null;
        checkDirectory(dir);
        if (!screenshot(file)) return null;
        return FileChannel.open(file.toPath(), StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS);
    }

    boolean save(File dir, Request request, Encoder encoder) throws IOException {
        if (!active(request)) return false;
        if (dir == null) throw new IOException("Screenshot directory unavailable");
        checkDirectory(dir.getAbsoluteFile().getParentFile());
        if (Files.notExists(dir.toPath(), LinkOption.NOFOLLOW_LINKS)) Files.createDirectory(dir.toPath());
        File temp = new File(dir, TEMP);
        removeTemp(dir, temp);
        OutputStream output = Files.newOutputStream(temp.toPath(), StandardOpenOption.CREATE_NEW);
        try {
            try (OutputStream stream = output) {
                if (!encoder.write(stream)) throw new IOException("JPEG compression failed");
            }
            File out = resolve(dir, request);
            if (out == null) return false;
            checkDirectory(dir);
            if (!Files.isRegularFile(temp.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Missing screenshot temporary file");
            }
            Files.move(temp.toPath(), out.toPath(), StandardCopyOption.ATOMIC_MOVE);
        } finally {
            removeTemp(dir, temp);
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
        checkDirectory(dir);
        File[] files = dir.listFiles(ShotFiles::screenshot);
        if (files == null) throw new IOException("Cannot list screenshots");
        return files;
    }

    int clear(File dir) throws IOException {
        if (dir == null) throw new IOException("Screenshot directory unavailable");
        if (Files.notExists(dir.toPath(), LinkOption.NOFOLLOW_LINKS)) return 0;
        removeTemp(dir, new File(dir, TEMP));
        int deleted = 0;
        for (File file : screenshots(dir)) {
            if (Files.deleteIfExists(file.toPath())) deleted++;
        }
        return deleted;
    }
}
