package id.std.memoryreader;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.CRC32;

/** Bounded partition table discovery. Sector addresses always use the device's block size. */
final class Partitions {
    static Map<Long, Long> discover(BlockDevice disk, byte[] mbr) throws IOException {
        Map<Long, Long> found = new LinkedHashMap<>();
        if (FatVolume.u16(mbr, 510) != 0xaa55) return found;
        for (int i = 0; i < 4; i++) {
            int entry = 446 + i * 16;
            int type = mbr[entry + 4] & 255;
            long start = FatVolume.u32(mbr, entry + 8);
            long count = FatVolume.u32(mbr, entry + 12);
            if (type == 0xee) {
                Map<Long, Long> gpt = gpt(disk, 1);
                if (gpt.isEmpty()) gpt = gpt(disk, disk.blockCount() - 1);
                found.putAll(gpt);
            } else if (type != 0 && valid(disk, start, count)) {
                if (extended(type)) logical(disk, found, start, count);
                else found.put(start, count);
            }
        }
        return found;
    }

    private static boolean valid(BlockDevice disk, long start, long count) {
        return start > 0 && count > 0 && start <= disk.blockCount() - count;
    }

    private static boolean extended(int type) { return type == 5 || type == 15 || type == 0x85; }

    private static void logical(BlockDevice disk, Map<Long, Long> found, long base, long count)
            throws IOException {
        long current = base;
        for (int n = 0; n < 128; n++) {
            if (current < base || current >= base + count) break;
            byte[] ebr = disk.read(current, 1);
            if (FatVolume.u16(ebr, 510) != 0xaa55) break;
            long start = current + FatVolume.u32(ebr, 454), size = FatVolume.u32(ebr, 458);
            if (ebr[450] != 0 && start > current && valid(disk, start, size)
                    && start <= base + count - size) found.put(start, size);
            long next = base + FatVolume.u32(ebr, 470);
            if (!extended(ebr[466] & 255) || next <= current) break;
            current = next;
        }
    }

    private static Map<Long, Long> gpt(BlockDevice disk, long at) throws IOException {
        Map<Long, Long> found = new LinkedHashMap<>();
        if (at < 1 || at >= disk.blockCount()) return found;
        byte[] header = disk.read(at, 1);
        ByteBuffer h = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
        if (h.getLong(0) != 0x5452415020494645L || h.getLong(24) != at) return found;
        int length = h.getInt(12);
        long table = h.getLong(72);
        int entries = h.getInt(80), width = h.getInt(84);
        long low = h.getLong(40), high = h.getLong(48);
        if (length < 92 || length > header.length || entries < 1 || entries > 4096
                || width < 128 || width > 4096 || (width & 7) != 0
                || low < 2 || high < low || high >= disk.blockCount()) return found;
        long expectedHeader = Integer.toUnsignedLong(h.getInt(16));
        h.putInt(16, 0);
        CRC32 crc = new CRC32();
        crc.update(header, 0, length);
        if (crc.getValue() != expectedHeader) return found;
        int total = entries * width;
        int bs = disk.blockSize(), blocks = (total + bs - 1) / bs;
        if (total > 1024 * 1024 || !valid(disk, table, blocks)) return found;
        byte[] data = new byte[blocks * bs];
        for (int i = 0; i < blocks;) {
            int batch = Math.min(blocks - i, 16384 / bs);
            byte[] bytes = disk.read(table + i, batch);
            System.arraycopy(bytes, 0, data, i * bs, bytes.length);
            i += batch;
        }
        crc.reset();
        crc.update(data, 0, total);
        if (crc.getValue() != Integer.toUnsignedLong(h.getInt(88))) return found;
        ByteBuffer records = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < total; i += width) {
            if ((records.getLong(i) | records.getLong(i + 8)) == 0) continue;
            long start = records.getLong(i + 32), last = records.getLong(i + 40);
            if (start >= low && last >= start && last <= high) found.put(start, last - start + 1);
        }
        return found;
    }
}
