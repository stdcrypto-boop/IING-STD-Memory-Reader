package id.std.memoryreader;

import android.media.MediaDataSource;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;

/** Seekable view over a file's disk extents. All reads stay within the file. */
final class MediaFile extends MediaDataSource {
    interface Reader { byte[] read(long position, int count) throws IOException; }

    private final long length;
    private final Reader reader;
    private volatile boolean closed;

    MediaFile(long length, Reader reader) {
        this.length = length;
        this.reader = reader;
    }

    @Override public int readAt(long position, byte[] buffer, int offset, int requested) throws IOException {
        if (closed) throw new IOException("Pratinjau sudah ditutup");
        if (position < 0) throw new IOException("Posisi file tidak valid");
        if (requested == 0) return 0;
        if (position >= length) return -1;
        CopyIntegrity.checkCancelled();
        int count = (int) Math.min(Math.min(requested, 16384), length - position);
        byte[] data = reader.read(position, count);
        if (data.length != count) throw new IOException("Blok file tidak lengkap");
        System.arraycopy(data, 0, buffer, offset, count);
        return count;
    }

    @Override public long getSize() { return length; }
    @Override public void close() { closed = true; }

    InputStream asStream() {
        return new InputStream() {
            private long position;
            private final byte[] one = new byte[1];
            @Override public int read() throws IOException {
                return read(one, 0, 1) < 0 ? -1 : one[0] & 255;
            }
            @Override public int read(byte[] b, int offset, int length) throws IOException {
                int size = readAt(position, b, offset, length);
                if (size > 0) position += size;
                return size;
            }
            @Override public long skip(long count) {
                long skipped = Math.max(0, Math.min(count, length - position));
                position += skipped;
                return skipped;
            }
        };
    }

    static final class Extents {
        private static final int LIMIT = 262144;
        private final BlockDevice disk;
        private final int bs;
        private final ArrayList<long[]> extents = new ArrayList<>();
        private long bytes;
        private long cachedStart = -1;
        private byte[] cache;

        Extents(BlockDevice disk) { this.disk = disk; bs = disk.blockSize(); }

        void add(long start, long byteCount) throws IOException {
            if (byteCount <= 0 || start < 0 || start > disk.blockCount() * bs - byteCount)
                throw new IOException("Extent file di luar kartu");
            long[] last = extents.isEmpty() ? null : extents.get(extents.size() - 1);
            if (last != null && last[1] + last[2] == start) last[2] += byteCount;
            else {
                if (extents.size() >= LIMIT) throw new IOException("File terlalu terfragmentasi untuk pratinjau");
                extents.add(new long[]{bytes, start, byteCount});
            }
            bytes += byteCount;
        }

        synchronized byte[] read(long position, int count) throws IOException {
            byte[] output = new byte[count];
            int low = 0, high = extents.size();
            while (low < high) {
                int middle = (low + high) >>> 1;
                long[] extent = extents.get(middle);
                if (extent[0] + extent[2] <= position) low = middle + 1; else high = middle;
            }
            int done = 0;
            for (int i = low; i < extents.size() && done < count; i++) {
                long[] extent = extents.get(i);
                long within = position + done - extent[0];
                int size = (int) Math.min(count - done, extent[2] - within);
                long at = extent[1] + within;
                int copied = 0;
                while (copied < size) {
                    if (cache == null || at < cachedStart || at >= cachedStart + cache.length) {
                        long lba = at / bs;
                        long end = (extent[1] + extent[2] + bs - 1) / bs;
                        int blocks = (int) Math.min(16384 / bs, end - lba);
                        cache = disk.read(lba, blocks);
                        cachedStart = lba * bs;
                    }
                    int offset = (int) (at - cachedStart);
                    int take = Math.min(size - copied, cache.length - offset);
                    System.arraycopy(cache, offset, output, done + copied, take);
                    copied += take;
                    at += take;
                }
                done += size;
            }
            return output; // Uninitialized exFAT bytes are defined to read as zero.
        }
    }
}
