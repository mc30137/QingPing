package com.qingping.clean;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.util.LruCache;

import java.io.File;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.function.Consumer;

/** 每个日志页独享。请求和缓存只在主线程管理，后台只读文件、解码。 */
final class ShotLoader {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final HandlerThread thread = new HandlerThread("QingPing-Shots");
    private final Handler worker;
    private final Map<Object, Runnable> pending = new IdentityHashMap<>();
    private final LruCache<String, Bitmap> thumbnails = new LruCache<String, Bitmap>(4 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap value) {
            return value.getAllocationByteCount();
        }
    };

    ShotLoader() {
        thread.start();
        worker = new Handler(thread.getLooper());
    }

    void load(Object target, String path, boolean preview, Consumer<Bitmap> display) {
        cancel(target);
        Bitmap cached = preview ? null : thumbnails.get(path);
        if (cached != null) {
            display.accept(cached);
            return;
        }
        Runnable task = new Runnable() {
            @Override public void run() {
                Bitmap image = decode(path, preview ? 2 : 8);
                main.post(() -> {
                    // 复用行、关闭预览或刷新时，已开始的解码也可能稍后才返回。
                    if (pending.get(target) != this) {
                        return;
                    }
                    pending.remove(target);
                    if (!preview && image != null) {
                        thumbnails.put(path, image);
                    }
                    display.accept(image);
                });
            }
        };
        pending.put(target, task);
        if (preview) {
            worker.postAtFrontOfQueue(task);
        } else {
            worker.post(task);
        }
    }

    void cancel(Object target) {
        Runnable task = pending.remove(target);
        if (task != null) {
            worker.removeCallbacks(task);
        }
    }

    void reset() {
        pending.clear();
        worker.removeCallbacksAndMessages(null);
        main.removeCallbacksAndMessages(null);
        thumbnails.evictAll();
    }

    void close() {
        reset();
        thread.quit();
    }

    private static Bitmap decode(String path, int sample) {
        try {
            if (!new File(path).isFile()) {
                return null;
            }
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inSampleSize = sample;
            return BitmapFactory.decodeFile(path, options);
        } catch (RuntimeException | OutOfMemoryError e) {
            return null;
        }
    }
}
