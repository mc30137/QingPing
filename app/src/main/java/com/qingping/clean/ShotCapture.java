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
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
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
    private static final int MAX_KEEP = 60;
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

    /** 先算出确定性路径：截屏回调是异步的，但记账那一刻就要把路径写进明细。 */
    public String prepare(String pkg) {
        File d = dirOf(app);
        if (d == null) {
            return null;
        }
        if (!d.exists() && !d.mkdirs()) {
            return null;
        }
        String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US)
                .format(new Date());
        String safe = pkg == null ? "unknown" : pkg.replaceAll("[^A-Za-z0-9._-]", "_");
        return new File(d, "QP_" + stamp + "_" + safe + ".jpg").getAbsolutePath();
    }

    public void capture(final String path) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || path == null) {
            return;
        }
        captureApi30(path);
    }

    @android.annotation.TargetApi(Build.VERSION_CODES.R)
    private void captureApi30(final String path) {
        try {
            service.takeScreenshot(Display.DEFAULT_DISPLAY, EXEC,
                    new AccessibilityService.TakeScreenshotCallback() {
                        @Override
                        public void onSuccess(AccessibilityService.ScreenshotResult screenshot) {
                            HardwareBuffer hb = screenshot.getHardwareBuffer();
                            Bitmap hw = null;
                            Bitmap bmp = null;
                            try {
                                ColorSpace cs = screenshot.getColorSpace();
                                hw = Bitmap.wrapHardwareBuffer(hb, cs);
                                if (hw == null) {
                                    return;
                                }
                                // hardware bitmap 不能直接 compress，必须复制成普通 ARGB_8888
                                bmp = hw.copy(Bitmap.Config.ARGB_8888, false);
                                FileOutputStream out = new FileOutputStream(path);
                                try {
                                    bmp.compress(Bitmap.CompressFormat.JPEG, 78, out);
                                    out.flush();
                                } finally {
                                    out.close();
                                }
                                Log.d(TAG, "SHOT saved " + path);
                                trim();
                            } catch (Throwable t) {
                                Log.w(TAG, "SHOT save failed", t);
                            } finally {
                                if (bmp != null) {
                                    bmp.recycle();
                                }
                                if (hw != null) {
                                    hw.recycle();
                                }
                                if (hb != null) {
                                    hb.close();
                                }
                            }
                        }

                        @Override
                        public void onFailure(int errorCode) {
                            // ERROR_TAKE_SCREENSHOT_SECURE_WINDOW=2：银行/支付类窗口禁止截屏
                            Log.w(TAG, "SHOT failed code=" + errorCode + " path=" + path);
                        }
                    });
        } catch (Throwable t) {
            Log.w(TAG, "SHOT takeScreenshot failed", t);
        }
    }

    /** 只保留最近 MAX_KEEP 张，避免测试模式长期开启占满存储。 */
    private void trim() {
        File d = dirOf(app);
        if (d == null) {
            return;
        }
        File[] files = d.listFiles();
        if (files == null || files.length <= MAX_KEEP) {
            return;
        }
        java.util.Arrays.sort(files, new java.util.Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return a.getName().compareTo(b.getName());
            }
        });
        for (int i = 0; i < files.length - MAX_KEEP; i++) {
            //noinspection ResultOfMethodCallIgnored
            files[i].delete();
        }
    }

    public static int clearAll(Context c) {
        File d = dirOf(c);
        if (d == null) {
            return 0;
        }
        File[] files = d.listFiles();
        if (files == null) {
            return 0;
        }
        int n = 0;
        for (File f : files) {
            if (f.isFile() && f.delete()) {
                n++;
            }
        }
        return n;
    }
}
