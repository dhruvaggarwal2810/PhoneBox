package com.phonebox.lite;

import android.content.Context;
import android.content.res.AssetManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Build;
import android.os.Environment;
import android.os.StatFs;
import android.util.LruCache;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Comparator;

/**
 * Bounded memory + permanent local storage for HP 7 Plus (API 17).
 * - Serves curated wallpapers directly from bundled APK assets (0 laptop usage)
 * - Persists synced personal photos permanently in saved_photos/
 * - Decodes in crisp 32-bit ARGB_8888 to avoid gradient/sky banding
 * Never deletes notes, focus state, pairing, saved photos, or user preferences.
 */
public final class AssetCache {
    private static final long DEFAULT_DISK_CAP_BYTES = 96L * 1024L * 1024L;
    private final AssetManager assets;
    private final LruCache<String, Bitmap> memCache;
    private final File diskDir;
    private final File savedPhotosDir;
    private final File lyricsDir;
    private final long diskCapBytes;
    private final boolean usingExternal;

    public AssetCache(Context ctx) {
        this.assets = ctx.getAssets();
        int maxKb = (int) (Runtime.getRuntime().maxMemory() / 1024L);
        int cacheKb = Math.min(20480, Math.max(4096, maxKb / 6));
        this.memCache = new LruCache<String, Bitmap>(cacheKb) {
            @Override
            protected int sizeOf(String key, Bitmap value) {
                if (value == null) return 1;
                if (Build.VERSION.SDK_INT >= 19) {
                    return Api19Compat.bitmapByteCount(value) / 1024;
                }
                return (value.getRowBytes() * value.getHeight()) / 1024;
            }
        };
        File chosen = null;
        boolean ext = false;
        try {
            if (Environment.MEDIA_MOUNTED.equals(Environment.getExternalStorageState())) {
                File extDir = ctx.getExternalFilesDir("asset_cache");
                if (extDir != null && (extDir.isDirectory() || extDir.mkdirs())) {
                    chosen = extDir;
                    ext = true;
                }
            }
        } catch (Throwable ignored) {
        }
        if (chosen == null) {
            chosen = new File(ctx.getCacheDir(), "asset_cache");
            chosen.mkdirs();
        }
        this.diskDir = chosen;
        this.usingExternal = ext;
        this.savedPhotosDir = new File(ctx.getFilesDir(), "saved_photos");
        this.savedPhotosDir.mkdirs();
        this.lyricsDir = new File(ctx.getFilesDir(), "lyrics_cache");
        this.lyricsDir.mkdirs();
        this.diskCapBytes = DEFAULT_DISK_CAP_BYTES;
    }

    public static String shaKey(String raw) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] dig = md.digest((raw == null ? "" : raw).getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 8 && i < dig.length; i++) {
                String h = Integer.toHexString(dig[i] & 0xff);
                if (h.length() == 1) sb.append('0');
                sb.append(h);
            }
            return sb.toString();
        } catch (Exception e) {
            return String.valueOf((raw == null ? "" : raw).hashCode());
        }
    }

    public Bitmap getMemoryBitmap(String key) {
        Bitmap b = memCache.get(key);
        if (b != null && !b.isRecycled()) return b;
        return null;
    }

    public void putMemoryBitmap(String key, Bitmap bmp) {
        if (key != null && bmp != null && !bmp.isRecycled()) {
            memCache.put(key, bmp);
        }
    }

    public Bitmap loadOrDecode(String key, byte[] bytes, int targetW, int targetH, boolean rgb565) {
        String memKey = key + "@" + targetW + "x" + targetH + (rgb565 ? ":565" : "");
        Bitmap mem = getMemoryBitmap(memKey);
        if (mem != null) return mem;
        byte[] raw = bytes;
        if (raw == null) raw = readSavedPhotoBytes(key);
        if (raw == null) raw = readBundledAssetBytes(key);
        if (raw == null) raw = readDiskBytes(key);
        else if (bytes != null) writeDiskBytes(key, raw);
        if (raw == null || raw.length == 0) return null;
        Bitmap decoded = decodeSampled(raw, targetW, targetH, rgb565);
        if (decoded != null) {
            memCache.put(memKey, decoded);
        }
        return decoded;
    }

    public byte[] readBundledAssetBytes(String keyUrl) {
        if (keyUrl == null || !keyUrl.startsWith("/wallpapers/")) return null;
        String rel = keyUrl.substring(1); // "wallpapers/..."
        return readAssetRelBytes(rel);
    }

    public byte[] readAssetRelBytes(String relPath) {
        if (relPath == null || relPath.contains("..")) return null;
        try {
            InputStream is = assets.open(relPath);
            try {
                ByteArrayOutputStream bos = new ByteArrayOutputStream(65536);
                byte[] buf = new byte[8192];
                int n;
                while ((n = is.read(buf)) != -1) bos.write(buf, 0, n);
                return bos.toByteArray();
            } finally {
                is.close();
            }
        } catch (IOException ignored) {
            return null;
        }
    }

    public byte[] readSavedPhotoBytes(String key) {
        if (key == null) return null;
        File f = new File(savedPhotosDir, shaKey(key) + ".bin");
        if (!f.isFile()) return null;
        return readFileBytes(f);
    }

    public void writeSavedPhotoBytes(String key, byte[] data) {
        if (key == null || data == null || data.length == 0) return;
        File f = new File(savedPhotosDir, shaKey(key) + ".bin");
        try {
            FileOutputStream fos = new FileOutputStream(f);
            try {
                fos.write(data);
            } finally {
                fos.close();
            }
        } catch (IOException ignored) {
        }
    }

    public int getSavedPhotoCount() {
        File[] files = savedPhotosDir.listFiles();
        return files != null ? files.length : 0;
    }

    public static Bitmap decodeSampled(byte[] raw, int reqW, int reqH, boolean rgb565) {
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(raw, 0, raw.length, opts);
            int inSample = 1;
            int h = opts.outHeight;
            int w = opts.outWidth;
            if (h <= 0 || w <= 0) return null;
            if (h > reqH || w > reqW) {
                int halfH = h / 2;
                int halfW = w / 2;
                while ((halfH / inSample) >= reqH && (halfW / inSample) >= reqW) {
                    inSample *= 2;
                }
            }
            BitmapFactory.Options real = new BitmapFactory.Options();
            real.inSampleSize = inSample;
            real.inPreferredConfig = rgb565 ? Bitmap.Config.RGB_565 : Bitmap.Config.ARGB_8888;
            real.inDither = rgb565;
            real.inPreferQualityOverSpeed = !rgb565;
            real.inPurgeable = true;
            real.inInputShareable = true;
            return BitmapFactory.decodeByteArray(raw, 0, raw.length, real);
        } catch (OutOfMemoryError oom) {
            System.gc();
            try {
                BitmapFactory.Options fb = new BitmapFactory.Options();
                fb.inSampleSize = 2;
                fb.inPreferredConfig = Bitmap.Config.RGB_565;
                fb.inDither = true;
                return BitmapFactory.decodeByteArray(raw, 0, raw.length, fb);
            } catch (Throwable ignored) {
                return null;
            }
        } catch (Throwable t) {
            return null;
        }
    }

    public byte[] readDiskBytes(String key) {
        File f = new File(diskDir, shaKey(key) + ".bin");
        if (!f.isFile()) return null;
        f.setLastModified(System.currentTimeMillis());
        return readFileBytes(f);
    }

    public void writeDiskBytes(String key, byte[] data) {
        if (data == null || data.length == 0) return;
        File f = new File(diskDir, shaKey(key) + ".bin");
        try {
            FileOutputStream fos = new FileOutputStream(f);
            try {
                fos.write(data);
            } finally {
                fos.close();
            }
            evictIfNeeded();
        } catch (IOException ignored) {
        }
    }

    public String readCachedLyrics(String trackKey) {
        File f = new File(lyricsDir, shaKey(trackKey) + ".json");
        if (!f.isFile()) return null;
        byte[] b = readFileBytes(f);
        if (b == null) return null;
        try {
            return new String(b, "UTF-8");
        } catch (Exception e) {
            return null;
        }
    }

    public void writeCachedLyrics(String trackKey, String json) {
        if (json == null || json.length() == 0) return;
        File f = new File(lyricsDir, shaKey(trackKey) + ".json");
        try {
            FileOutputStream fos = new FileOutputStream(f);
            try {
                fos.write(json.getBytes("UTF-8"));
            } finally {
                fos.close();
            }
            File[] files = lyricsDir.listFiles();
            if (files != null && files.length > 48) {
                Arrays.sort(files, OLDEST_FIRST);
                for (int i = 0; i < files.length - 48; i++) {
                    files[i].delete();
                }
            }
        } catch (IOException ignored) {
        }
    }

    private void evictIfNeeded() {
        File[] files = diskDir.listFiles();
        if (files == null) return;
        long total = 0;
        for (File f : files) total += f.length();
        if (total <= diskCapBytes) return;
        Arrays.sort(files, OLDEST_FIRST);
        for (File f : files) {
            if (total <= (long) (diskCapBytes * 0.78)) break;
            long sz = f.length();
            if (f.delete()) total -= sz;
        }
    }

    public long getDiskUsageBytes() {
        long sum = 0;
        File[] a = diskDir.listFiles();
        if (a != null) for (File f : a) sum += f.length();
        File[] b = lyricsDir.listFiles();
        if (b != null) for (File f : b) sum += f.length();
        File[] s = savedPhotosDir.listFiles();
        if (s != null) for (File f : s) sum += f.length();
        return sum;
    }

    public void clearTempCache() {
        memCache.evictAll();
        File[] a = diskDir.listFiles();
        if (a != null) for (File f : a) f.delete();
        File[] b = lyricsDir.listFiles();
        if (b != null) for (File f : b) f.delete();
    }

    public long getAvailableStorageBytes() {
        try {
            StatFs sf = new StatFs(diskDir.getAbsolutePath());
            if (Build.VERSION.SDK_INT >= 18) {
                return Api18Compat.availableBytes(sf);
            }
            return availableBytesLegacy(sf);
        } catch (Throwable t) {
            return -1L;
        }
    }

    @SuppressWarnings("deprecation")
    private static long availableBytesLegacy(StatFs sf) {
        return (long) sf.getAvailableBlocks() * (long) sf.getBlockSize();
    }

    private static final class Api18Compat {
        static long availableBytes(StatFs sf) {
            return sf.getAvailableBlocksLong() * sf.getBlockSizeLong();
        }
    }

    private static final class Api19Compat {
        static int bitmapByteCount(Bitmap b) {
            return b.getAllocationByteCount();
        }
    }

    public boolean isUsingExternalStorage() {
        return usingExternal;
    }

    private static byte[] readFileBytes(File f) {
        try {
            FileInputStream fis = new FileInputStream(f);
            try {
                ByteArrayOutputStream bos = new ByteArrayOutputStream((int) Math.min(262144, f.length() + 64));
                byte[] buf = new byte[8192];
                int n;
                while ((n = fis.read(buf)) != -1) bos.write(buf, 0, n);
                return bos.toByteArray();
            } finally {
                fis.close();
            }
        } catch (IOException e) {
            return null;
        }
    }

    private static final Comparator<File> OLDEST_FIRST = new Comparator<File>() {
        @Override
        public int compare(File a, File b) {
            long d = a.lastModified() - b.lastModified();
            return d < 0 ? -1 : (d > 0 ? 1 : 0);
        }
    };
}
