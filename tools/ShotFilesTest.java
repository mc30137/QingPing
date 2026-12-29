package com.qingping.clean;

import java.io.File;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;

/** 只使用本次创建的临时目录。模拟系统迟到回调和压缩失败。 */
public final class ShotFilesTest {
    private static int checks;

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
        checks++;
    }

    private static void boundaries(ShotFiles files, File dir, Path root) throws Exception {
        check(ShotFiles.validSize(1440, 3200) && ShotFiles.validSize(4096, 4096)
                && !ShotFiles.validSize(4097, 4096) && !ShotFiles.validSize(1, 8193)
                && !ShotFiles.validSize(0, 1) && !ShotFiles.validSize(Integer.MAX_VALUE, 2),
                "截图尺寸和像素预算");
        Path outside = Files.write(root.resolve("QP_other.jpg"), new byte[]{42});
        Path folder = Files.createDirectory(dir.toPath().resolve("QP_folder.jpg"));
        Path pending = dir.toPath().resolve("QP_pending.tmp");
        Path link = dir.toPath().resolve("QP_link.jpg");
        Path alias = root.resolve("alias");
        try {
            check(ShotFiles.open(dir, outside.toString()) == null
                    && ShotFiles.open(dir, dir.toPath().resolve("../QP_other.jpg").toString()) == null
                    && ShotFiles.open(dir, folder.toString()) == null
                    && ShotFiles.open(dir, dir.toPath().resolve("other.jpg").toString()) == null
                    && ShotFiles.open(dir, null) == null, "拒绝越界、目录和非截图");
            Files.createLink(pending, outside);
            ShotFiles.Request request = files.request("pkg".repeat(200));
            check(files.save(dir, request, out -> { out.write(1); return true; })
                    && Files.readAllBytes(outside)[0] == 42, "临时文件硬链接不截断原文件");
            try (FileChannel image = ShotFiles.open(dir, files.resolve(dir, request).getAbsolutePath())) {
                check(image != null && image.size() == 1, "只读直接子文件");
            }
            check(files.clear(dir) == 1 && Files.isDirectory(folder), "非普通文件不删除");
            try {
                Files.createSymbolicLink(link, outside);
                Files.createSymbolicLink(alias, dir.toPath());
            } catch (UnsupportedOperationException | java.nio.file.FileSystemException unavailable) {
                System.out.println("ShotFilesTest symlink skipped: " + unavailable.getMessage());
                return;
            }
            check(ShotFiles.open(dir, link.toString()) == null && files.clear(dir) == 0
                    && Files.isSymbolicLink(link), "不跟随截图链接");
            try {
                files.clear(alias.toFile());
                throw new AssertionError("不能进入链接目录清理");
            } catch (IOException expected) {
                check(Files.exists(outside), "目录外文件保留");
            }
            try {
                files.save(alias.toFile(), request, out -> true);
                throw new AssertionError("不能向链接目录保存");
            } catch (IOException expected) {
                check(!files.resolve(dir, request).exists(), "链接目录无写入");
            }
        } finally {
            for (Path p : new Path[]{alias, link, pending, folder, outside}) Files.deleteIfExists(p);
        }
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
            boundaries(files, dir, root);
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
