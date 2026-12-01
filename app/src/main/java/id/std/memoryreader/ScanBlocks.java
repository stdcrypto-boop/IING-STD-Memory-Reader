package id.std.memoryreader;

import java.io.IOException;
import java.util.Arrays;

/** Sequential read-ahead for carving. An unreadable batch is retried as individual sectors. */
final class ScanBlocks {
    private final BlockDevice disk;
    private final long limit;
    private long first = -1;
    private int count;
    private byte[] cached;

    ScanBlocks(BlockDevice disk, long lastExclusive) {
        this.disk = disk;
        limit = lastExclusive;
    }

    byte[] read(long sector) throws IOException {
        if (sector < 0 || sector >= limit) throw new IOException("Sektor pemindaian di luar kartu");
        CopyIntegrity.checkCancelled();
        if (sector < first || sector >= first + count) {
            first = sector;
            count = (int) Math.min(16384 / disk.blockSize(), limit - sector);
            cached = null;
            if (count > 1) {
                try { cached = disk.read(first, count); }
                catch (BlockDevice.UnreadableSector bad) { /* Isolate the failing sectors within this window. */ }
            }
        }
        if (cached == null) return disk.read(sector, 1);
        int offset = (int) (sector - first) * disk.blockSize();
        return Arrays.copyOfRange(cached, offset, offset + disk.blockSize());
    }
}
