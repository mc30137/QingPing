package com.qingping.clean;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.ColorSpace;
import android.hardware.HardwareBuffer;
import android.os.Build;
import android.os.Environment;
import android.util.Log;
import android.view.Display;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 测试模式专用：调用无障碍服务的系统截屏能力，把「拦截发生前」的画面存成 JPEG。
 *
 * 不需要 MediaProjection 授权，也不需要存储权限：文件写在应用私有外部目录
 * /sdcard/Android/data/&lt;pkg&gt;/files/Pictures/qingping/，其它应用读不到，
 * 可用 adb pull 取出。API 30+ 可用，且服务配置必须声明 canTakeScreenshot=true。
 */
public final class ShotCapture {
    private static final String TAG = "QingPing";
    private static final ShotFiles FILES = new ShotFiles();
    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor();

    private final Context app;
    private final AccessibilityService service;

    public ShotCapture(AccessibilityService s) {
        this.service = s;
        this.app = s.getApplicationContext();
    }

    public static boolean supported() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.R;
    }

    public static File dirOf(Context c) {
        File base = c.getApplicationContext()
                .getExternalFilesDir(Environment.DIRECTORY_PICTURES);
        if (base == null) {
            return null;
        }
        return new File(base, "qingping");
    }

    // 无障碍手势派发前只申请系统截屏，目录查询、建目录和压缩均在后台。
    ShotFiles.Request capture(String pkg) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null;
        ShotFiles.Request request = FILES.request(pkg);
        captureApi30(request);
        return request;
    }

    static String pathOf(Context app, ShotFiles.Request request) {
        if (!FILES.active(request)) return null;
        try {
            File file = FILES.resolve(dirOf(app), request);
            return file == null ? null : file.getAbsolutePath();
        } catch (RuntimeException e) {
            // 存储不可用不能阻止成功动作记账。
            Log.w(TAG, "SHOT path unavailable", e);
            return null;
        }
    }

    static CompletableFuture<Integer> clearAll(Context app) {
        FILES.invalidate();
        return CompletableFuture.supplyAsync(() -> {
            try {
                return FILES.clear(dirOf(app));
            } catch (IOException e) {
                throw new CompletionException(e);
            }
        }, EXEC);
    }

    @android.annotation.TargetApi(Build.VERSION_CODES.R)
    private void captureApi30(ShotFiles.Request request) {
        try {
            service.takeScreenshot(Display.DEFAULT_DISPLAY, EXEC,
                    new AccessibilityService.TakeScreenshotCallback() {
                        @Override
                        public void onSuccess(AccessibilityService.ScreenshotResult screenshot) {
                            try (HardwareBuffer buffer = screenshot.getHardwareBuffer()) {
                                if (!FILES.active(request)) return;
                                save(request, buffer, screenshot.getColorSpace());
                            } catch (IOException | RuntimeException | OutOfMemoryError e) {
                                Log.w(TAG, "SHOT save failed", e);
                            }
                        }

                        @Override
                        public void onFailure(int errorCode) {
                            Log.w(TAG, "SHOT failed code=" + errorCode);
                        }
                    });
        } catch (RuntimeException e) {
            Log.w(TAG, "SHOT takeScreenshot failed", e);
        }
    }

    @android.annotation.TargetApi(Build.VERSION_CODES.R)
    private void save(ShotFiles.Request request, HardwareBuffer buffer, ColorSpace color)
            throws IOException {
        if (!ShotFiles.validSize(buffer.getWidth(), buffer.getHeight())) return;
        Bitmap hardware = Bitmap.wrapHardwareBuffer(buffer, color);
        if (hardware == null) return;
        try {
            Bitmap image = hardware.copy(Bitmap.Config.ARGB_8888, false);
            if (image == null) return;
            try {
                if (FILES.save(dirOf(app), request,
                        stream -> image.compress(Bitmap.CompressFormat.JPEG, 78, stream))) {
                    Log.d(TAG, "SHOT saved");
                }
            } finally {
                image.recycle();
            }
        } finally {
            hardware.recycle();
        }
    }
}
