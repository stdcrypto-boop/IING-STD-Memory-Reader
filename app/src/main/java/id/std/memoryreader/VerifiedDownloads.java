package id.std.memoryreader;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.net.Uri;
import android.provider.MediaStore;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/** Pending internal Downloads row. Exposes a file only after a full read-back. */
final class VerifiedDownloads implements AutoCloseable {
    interface Source { void copy(OutputStream to) throws IOException; }
    private final ContentResolver resolver;
    final Uri uri;
    private CopyIntegrity stream;
    private boolean published;

    VerifiedDownloads(ContentResolver resolver, String path, String name, String mime) throws IOException {
        this.resolver = resolver;
        ContentValues row = new ContentValues();
        row.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        row.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        row.put(MediaStore.MediaColumns.RELATIVE_PATH, path + "/");
        row.put(MediaStore.MediaColumns.IS_PENDING, 1);
        uri = resolver.insert(MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), row);
        if (uri == null) throw new IOException("Penyimpanan Download tidak tersedia");
    }

    CopyIntegrity open(long expected, CopyIntegrity.Progress progress) throws IOException {
        OutputStream output = resolver.openOutputStream(uri, "w");
        if (output == null) throw new IOException("File tujuan tidak bisa dibuka");
        stream = new CopyIntegrity(output, expected, progress);
        return stream;
    }

    Uri publish() throws IOException {
        try (InputStream input = resolver.openInputStream(uri)) {
            stream.verify(input);
        }
        CopyIntegrity.checkCancelled();
        ContentValues row = new ContentValues();
        row.put(MediaStore.MediaColumns.IS_PENDING, 0);
        if (resolver.update(uri, row, null, null) != 1) throw new IOException("Gagal menampilkan file di Download");
        published = true;
        return uri;
    }

    @Override public void close() {
        if (!published) resolver.delete(uri, null, null);
    }
}
