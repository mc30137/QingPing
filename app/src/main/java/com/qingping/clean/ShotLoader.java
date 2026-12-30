package com.qingping.clean;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.LruCache;

import java.io.File;
import java.io.IOException;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** 每个日志页独享。请求和缓存只在主线程管理，后台只读文件、解码。 */
final class ShotLoader extends RowLoader {
    private final Supplier<File> directory;
    private final LruCache<String, Bitmap> thumbnails = new LruCache<String, Bitmap>(4 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap value) {
            return value.getAllocationByteCount();
        }
    };

    ShotLoader(Supplier<File> directory) {
        super("QingPing-Shots");
        this.directory = directory;
    }

    void load(Object target, String path, boolean preview, Consumer<Bitmap> display) {
        Bitmap cached = preview || path == null ? null : thumbnails.get(path);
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

    private Bitmap decode(String path, int sample) {
        try (FileChannel file = ShotFiles.open(directory.get(), path)) {
            if (file == null || file.size() > 32L * 1024 * 1024) return null;
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            BitmapFactory.decodeStream(Channels.newInputStream(file), null, options);
            if (!"image/jpeg".equals(options.outMimeType)
                    || !ShotFiles.validSize(options.outWidth, options.outHeight)) return null;
            file.position(0);
            options.inJustDecodeBounds = false;
            options.inSampleSize = sample;
            return BitmapFactory.decodeStream(Channels.newInputStream(file), null, options);
        } catch (IOException | RuntimeException | OutOfMemoryError e) {
            return null;
        }
    }
}
