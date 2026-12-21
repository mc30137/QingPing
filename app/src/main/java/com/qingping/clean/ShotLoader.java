package com.qingping.clean;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.LruCache;

import java.io.File;
import java.util.function.Consumer;

/** 每个日志页独享。请求和缓存只在主线程管理，后台只读文件、解码。 */
final class ShotLoader extends RowLoader {
    private final LruCache<String, Bitmap> thumbnails = new LruCache<String, Bitmap>(4 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap value) {
            return value.getAllocationByteCount();
        }
    };

    ShotLoader() {
        super("QingPing-Shots");
    }

    void load(Object target, String path, boolean preview, Consumer<Bitmap> display) {
        Bitmap cached = preview ? null : thumbnails.get(path);
        if (cached != null) {
            cancel(target);
            display.accept(cached);
            return;
        }
        submit(target, preview, () -> decode(path, preview ? 2 : 8), image -> {
            if (!preview && image != null) thumbnails.put(path, image);
            display.accept(image);
        });
    }

    @Override
    void reset() {
        super.reset();
        thumbnails.evictAll();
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
