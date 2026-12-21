package com.qingping.clean;

import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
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
        try {
            try (BufferedWriter writer = Files.newBufferedWriter(temp.toPath(), StandardCharsets.UTF_8)) {
                writer.write("\uFEFF时间,应用,包名,类型,方式\n");
                for (StatsDb.Event event : events) {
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

    private static String field(String value) {
        return "\"" + (value == null ? "" : value.replace("\"", "\"\"")) + "\"";
    }
}
