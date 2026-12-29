package com.qingping.clean;

import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;

/** 由 StatsRecorder 串行导出，同目录临时文件成功关闭后再替换旧文件。 */
final class StatsCsv {
    private StatsCsv() {}

    static File write(File dir, List<StatsDb.Event> events, Function<String, String> label)
            throws IOException {
        File out = new File(dir, "qingping_stats.csv");
        File temp = new File(dir, "qingping_stats.csv.tmp");
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault());
        // 旧临时文件可能与正式导出指向同一文件。先解除目录项，再独占创建。
        if (Files.isRegularFile(temp.toPath(), LinkOption.NOFOLLOW_LINKS)) Files.delete(temp.toPath());
        BufferedWriter output = Files.newBufferedWriter(temp.toPath(), StandardCharsets.UTF_8,
                StandardOpenOption.CREATE_NEW);
        try {
            try (BufferedWriter writer = output) {
                writer.write("\uFEFF时间,应用,包名,类型,方式\n");
                for (StatsDb.Event event : events) {
                    if (!StatsDb.validEvent(event.pkg, event.type, event.atMs)) {
                        throw new IOException("无效统计明细");
                    }
                    writer.write(field(format.format(new Date(event.atMs))) + ","
                            + field(label.apply(event.pkg)) + "," + field(event.pkg) + ","
                            + field(event.type == StatsDb.TYPE_JUMP ? "拦截跳转" : "跳过开屏") + ","
                            + field(event.how) + "\n");
                }
            }
            Files.move(temp.toPath(), out.toPath(), StandardCopyOption.ATOMIC_MOVE);
            return out;
        } finally {
            Files.deleteIfExists(temp.toPath());
        }
    }

    private static String field(String value) throws IOException {
        if (value == null) return "\"\"";
        if (value.length() > 65536) throw new IOException("统计字段过长");
        StringBuilder text = new StringBuilder(value.length() + 2);
        text.append('"');
        boolean leading = true;
        for (int i = 0; i < value.length();) {
            int c = value.codePointAt(i);
            i += Character.charCount(c);
            if (Character.isISOControl(c) || c == '\u2028' || c == '\u2029') c = ' ';
            if (leading && !Character.isSpaceChar(c) && Character.getType(c) != Character.FORMAT) {
                if ("=+-@＝＋－＠".indexOf(c) >= 0) text.insert(1, '\'');
                leading = false;
            }
            if (c == '"') text.append('"');
            text.appendCodePoint(c);
        }
        return text.append('"').toString();
    }
}
