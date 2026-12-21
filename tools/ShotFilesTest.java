package com.qingping.clean;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** 只使用本次创建的临时目录。模拟系统迟到回调和压缩失败。 */
public final class ShotFilesTest {
    private static int checks;

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
        checks++;
    }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("qingping-shots-");
        File dir = root.resolve("pictures").toFile();
        ShotFiles files = new ShotFiles();
        try {
            check(files.clear(dir) == 0 && !dir.exists(), "空目录不创建");
            ShotFiles.Request old = files.request("../invalid/name");
            File target = files.resolve(dir, old);
            check(target.getParentFile().equals(dir), "包名不能改变目录");
            check(!target.equals(files.resolve(dir, files.request("../invalid/name"))), "连续申请不重名");
            check(!files.save(dir, old, stream -> {
                stream.write(1);
                check(!target.exists(), "写完前不暴露半张截图");
                files.invalidate();
                return true;
            }), "压缩期间清空使旧请求失效");
            check(!target.exists() && dir.list().length == 0, "未发布且无临时文件");
            check(files.resolve(dir, old) == null, "迟到确认不再关联旧路径");
            check(!files.save(dir, old, stream -> { throw new AssertionError("旧回调执行了编码"); }),
                    "迟到截屏回调直接放弃");
            ShotFiles.Request fresh = files.request("test");
            check(files.active(fresh) && !files.active(null), "新请求仍有效");
            try {
                files.save(dir, fresh, stream -> { stream.write(2); return false; });
                throw new AssertionError("压缩失败未报告");
            } catch (IOException expected) {
                check(dir.list().length == 0, "压缩失败清理临时文件");
            }
            check(files.save(dir, fresh, stream -> { stream.write(3); return true; }),
                    "清空后可正常保存");
            check(Files.readAllBytes(files.resolve(dir, fresh).toPath())[0] == 3, "写入与记录路径一致");
            for (int i = 0; i < 60; i++) {
                Files.createFile(dir.toPath().resolve("QP_20000101_" + (100 + i) + ".jpg"));
            }
            Path other = Files.createFile(dir.toPath().resolve("other.jpg"));
            files.save(dir, files.request("next"), stream -> true);
            check(dir.list().length == 61 && !new File(dir, "QP_20000101_101.jpg").exists(),
                    "只裁掉超过上限的最旧截图");
            files.invalidate();
            check(files.clear(dir) == 60 && dir.list().length == 1 && Files.exists(other),
                    "清理只删除清屏截图");
            check(files.clear(dir) == 0, "重复清空");
            try {
                files.clear(null);
                throw new AssertionError("存储不可用误报清空成功");
            } catch (IOException expected) {
                check(true, "不可用与空目录可区分");
            }
        } finally {
            File[] temp = dir.listFiles();
            if (temp != null) {
                for (File file : temp) Files.deleteIfExists(file.toPath());
            }
            Files.deleteIfExists(dir.toPath());
            Files.deleteIfExists(root);
        }
        System.out.println("ShotFilesTest passed: " + checks);
    }
}
