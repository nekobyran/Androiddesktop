package cn.paperfly.workbench;

import android.content.ContentProvider;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/** Read-only ContentProvider serving temporary cross-window transfer files from app cache. */
public final class TransferFileProvider extends ContentProvider {
    private static final String CACHE_DIR = "cross_transfer";
    private static final String CONTENT_PREFIX = "content://" + BuildConfig.APPLICATION_ID + ".transfer/";
    private static final Pattern SAFE_NAME = Pattern.compile("[A-Za-z0-9._-]+");

    private static final class FileMeta {
        final String displayName;
        final String mimeType;
        FileMeta(String displayName, String mimeType) {
            this.displayName = displayName;
            this.mimeType = mimeType;
        }
    }

    static final class StoredFile {
        final Uri uri;
        final File file;
        final String displayName;
        final String mimeType;
        final long sizeBytes;
        StoredFile(Uri uri, File file, String displayName, String mimeType, long sizeBytes) {
            this.uri = uri;
            this.file = file;
            this.displayName = displayName;
            this.mimeType = mimeType;
            this.sizeBytes = sizeBytes;
        }
    }

    private static final ConcurrentHashMap<String, FileMeta> META = new ConcurrentHashMap<>();

    @Override public boolean onCreate() {
        if (getContext() != null) TransferImport.purgePreviousProcess(getContext());
        return true;
    }

    static String authority(Context context) {
        return context.getPackageName() + ".transfer";
    }

    static File cacheDir(Context context) {
        return new File(context.getCacheDir(), CACHE_DIR);
    }

    static Uri uriForFileName(Context context, String fileName) {
        if (!isSafeName(fileName)) throw new IllegalArgumentException("无效的传输文件名");
        return new Uri.Builder()
                .scheme("content")
                .authority(authority(context))
                .appendPath(fileName)
                .build();
    }

    /** Copies a readable content URI into private transfer cache on a background thread. */
    static StoredFile copyFromUri(Context context, Uri sourceUri, String fallbackMime) throws IOException {
        if (context == null || sourceUri == null) throw new IOException("缺少源文件 URI");
        if (!TransferPolicy.canImport(sourceUri.toString(), sourceUri.getAuthority(), context.getPackageName())) {
            throw new IOException("仅支持其他应用主动分享的文件");
        }
        ContentResolver resolver = context.getContentResolver();
        String detectedMime = null;
        try {
            detectedMime = resolver.getType(sourceUri);
        } catch (RuntimeException ignored) {}
        String mime = TransferPolicy.sanitizeMimeType(
                detectedMime != null && !detectedMime.isEmpty() ? detectedMime : fallbackMime, true);
        String displayName = queryDisplayName(resolver, sourceUri);
        String ext = TransferPolicy.inferExtension(mime, displayName);
        if ("*/*".equals(mime) || "application/octet-stream".equals(mime)) {
            String fromExt = TransferPolicy.mimeForFileName("a." + ext);
            if (!"application/octet-stream".equals(fromExt)) mime = fromExt;
        }
        File dir = cacheDir(context);
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("无法创建传输缓存目录");
        long remaining = TransferPolicy.MAX_CACHE_BYTES;
        File[] existing = dir.listFiles();
        if (existing == null) throw new IOException("无法核对缓存大小");
        for (File entry : existing) remaining -= entry.length();

        String storedName = "t_" + UUID.randomUUID() + "." + ext;
        File outFile = new File(dir, storedName);
        long total = 0L;
        try (InputStream in = resolver.openInputStream(sourceUri);
             FileOutputStream out = new FileOutputStream(outFile)) {
            if (in == null) throw new IOException("无法打开源文件流");
            byte[] buffer = new byte[32768];
            int read;
            while ((read = in.read(buffer)) != -1) {
                total += read;
                if (total > remaining || total > TransferPolicy.MAX_SINGLE_FILE_BYTES) {
                    throw new IOException("单文件或传输缓存超出上限");
                }
                out.write(buffer, 0, read);
            }
        } catch (IOException | RuntimeException failure) {
            // Includes a provider reporting failure when its input stream closes.
            //noinspection ResultOfMethodCallIgnored
            outFile.delete();
            throw failure;
        }
        String finalDisplay = displayName != null && !displayName.trim().isEmpty()
                ? displayName.trim() : storedName;
        META.put(storedName, new FileMeta(finalDisplay, mime));
        return new StoredFile(uriForFileName(context, storedName), outFile, finalDisplay, mime, total);
    }

    /** Encodes a cropped in-app image bitmap into private transfer cache on a background thread. */
    static StoredFile storeBitmap(Context context, android.graphics.Bitmap bitmap, String displayName) throws IOException {
        if (context == null || bitmap == null || bitmap.isRecycled()) throw new IOException("图片内容无效");
        File dir = cacheDir(context);
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("无法创建传输缓存目录");
        long remaining = TransferPolicy.MAX_CACHE_BYTES;
        File[] existing = dir.listFiles();
        if (existing == null) throw new IOException("无法核对缓存大小");
        for (File entry : existing) remaining -= entry.length();
        if (remaining <= 65536L) throw new IOException("传输缓存已满");

        String storedName = "t_" + UUID.randomUUID() + ".png";
        File outFile = new File(dir, storedName);
        try (FileOutputStream out = new FileOutputStream(outFile)) {
            if (!bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)) {
                throw new IOException("无法编码抓取图片");
            }
        } catch (IOException | RuntimeException failure) {
            //noinspection ResultOfMethodCallIgnored
            outFile.delete();
            throw failure;
        }
        long size = outFile.length();
        if (size <= 0L || size > remaining || size > TransferPolicy.MAX_SINGLE_FILE_BYTES) {
            //noinspection ResultOfMethodCallIgnored
            outFile.delete();
            throw new IOException("图片大小超出传输缓存上限");
        }
        String safe = TransferPolicy.safeDisplayName(displayName);
        String finalDisplay = safe != null && !safe.isEmpty() ? safe : "抓取图片.png";
        META.put(storedName, new FileMeta(finalDisplay, "image/png"));
        return new StoredFile(uriForFileName(context, storedName), outFile, finalDisplay, "image/png", size);
    }

    /** Only the canonical, single-segment URIs emitted by uriForFileName own cache entries. */
    private static FileMeta storedMeta(String rawUri) {
        if (rawUri == null || !rawUri.startsWith(CONTENT_PREFIX)) return null;
        String name = rawUri.substring(CONTENT_PREFIX.length());
        return isSafeName(name) ? META.get(name) : null;
    }

    static String storedName(String rawUri) {
        FileMeta meta = storedMeta(rawUri);
        return meta == null ? null : meta.displayName;
    }

    static String storedType(String rawUri) {
        FileMeta meta = storedMeta(rawUri);
        return meta == null ? null : meta.mimeType;
    }

    static void purgeCache(Context context) {
        File[] files = cacheDir(context).listFiles();
        if (files == null) return;
        for (File f : files) {
            if (isSafeName(f.getName())) discard(context, uriForFileName(context, f.getName()).toString());
        }
    }

    static void discard(Context context, String rawUri) {
        Uri uri = Uri.parse(rawUri);
        String name = uri.getLastPathSegment();
        if (!isSafeName(name) || !uriForFileName(context, name).equals(uri)) return;
        META.remove(name);
        try {
            context.revokeUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (RuntimeException ignored) {}
        // Even if deletion fails, new opens require live metadata, and the next process retries.
        //noinspection ResultOfMethodCallIgnored
        new File(cacheDir(context), name).delete();
    }

    private static String queryDisplayName(ContentResolver resolver, Uri uri) {
        try (Cursor cursor = resolver.query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                String name = TransferPolicy.safeDisplayName(cursor.getString(0));
                if (name != null) return name;
            }
        } catch (RuntimeException ignored) {}
        return TransferPolicy.safeDisplayName(uri.getLastPathSegment());
    }

    private static boolean isSafeName(String name) {
        return name != null && !".".equals(name) && !name.contains("..") && SAFE_NAME.matcher(name).matches();
    }

    private String parseFileName(Uri uri) {
        Context context = getContext();
        if (context == null || uri == null) throw new SecurityException("无效的传输文件");
        String path = uri.getEncodedPath();
        String name = path != null && path.startsWith("/") ? path.substring(1) : null;
        if (!"content".equals(uri.getScheme()) || !authority(context).equals(uri.getAuthority())
                || uri.getEncodedQuery() != null || uri.getEncodedFragment() != null
                || !isSafeName(name)) {
            throw new SecurityException("无效的传输文件");
        }
        return name;
    }

    private File resolveFile(String fileName) throws FileNotFoundException {
        Context context = getContext();
        if (context == null) throw new FileNotFoundException("传输服务不可用");
        try {
            File dir = new File(context.getCacheDir().getCanonicalFile(), CACHE_DIR);
            File file = new File(dir, fileName);
            if (!META.containsKey(fileName) || !file.getCanonicalFile().equals(file) || !file.isFile()) {
                throw new FileNotFoundException("传输文件已过期");
            }
            return file;
        } catch (FileNotFoundException e) {
            throw e;
        } catch (IOException e) {
            throw new FileNotFoundException("传输文件不可用");
        }
    }

    @Override public String getType(Uri uri) {
        String name = parseFileName(uri);
        FileMeta meta = META.get(name);
        return meta != null ? meta.mimeType : TransferPolicy.mimeForFileName(name);
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection,
                                  String[] selectionArgs, String sortOrder) {
        String name = parseFileName(uri);
        String[] columns = projection == null
                ? new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE} : projection;
        MatrixCursor cursor = new MatrixCursor(columns, 1);
        try {
            File file = resolveFile(name);
            FileMeta meta = META.get(name);
            String display = meta != null ? meta.displayName : name;
            Object[] row = new Object[columns.length];
            for (int i = 0; i < columns.length; i++) {
                if (OpenableColumns.DISPLAY_NAME.equals(columns[i])) row[i] = display;
                else if (OpenableColumns.SIZE.equals(columns[i])) row[i] = file.length();
            }
            cursor.addRow(row);
        } catch (FileNotFoundException ignored) {}
        return cursor;
    }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!"r".equals(mode)) throw new SecurityException("传输文件仅允许只读访问");
        return ParcelFileDescriptor.open(resolveFile(parseFileName(uri)), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException();
    }

    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) {
        throw new UnsupportedOperationException();
    }

    @Override public int delete(Uri uri, String selection, String[] args) {
        throw new UnsupportedOperationException();
    }
}
