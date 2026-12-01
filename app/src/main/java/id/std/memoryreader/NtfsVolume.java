package id.std.memoryreader;

import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Read-only NTFS fallback for plain resident and non-resident unnamed streams. */
final class NtfsVolume {
    static final int MAX_RECORDS = 200_000;
    final long start;
    private final BlockDevice disk;
    private final int sectorSize, clusterSize, recordSize;
    private final long clusters;
    private final Stream mft;
    private Map<Long, List<FatFiles.Entry>> children;
    private int skipped;

    NtfsVolume(BlockDevice disk, long start, long limit, byte[] boot) throws IOException {
        this.disk = disk;
        this.start = start;
        sectorSize = FatVolume.u16(boot, 11);
        int sectorsPerCluster = boot[13] & 255;
        long volumeSectors = i64(boot, 40), mftCluster = i64(boot, 48);
        if (sectorSize != disk.blockSize() || FatVolume.u16(boot, 510) != 0xaa55 ||
                sectorsPerCluster == 0 || (sectorsPerCluster & (sectorsPerCluster - 1)) != 0 ||
                volumeSectors <= 0 || volumeSectors > limit) throw new IOException("Geometri NTFS tidak valid");
        clusterSize = sectorSize * sectorsPerCluster;
        clusters = volumeSectors / sectorsPerCluster;
        int recordCode = boot[64];
        if (recordCode == 0 || recordCode < -16 || recordCode > 64) throw new IOException("Ukuran record NTFS tidak didukung");
        recordSize = recordCode < 0 ? 1 << -recordCode : recordCode * clusterSize;
        if (recordSize < sectorSize || recordSize > 65536 || recordSize % sectorSize != 0 ||
                mftCluster < 0 || mftCluster >= clusters) throw new IOException("Lokasi MFT NTFS tidak valid");
        byte[] first = physical(mftCluster * clusterSize, recordSize);
        if (!fixup(first)) throw new IOException("Record awal MFT NTFS rusak");
        Record parsed = parse(first);
        if (parsed.stream == null || parsed.stream.resident != null ||
                parsed.stream.runs.isEmpty() || parsed.stream.runs.get(0).diskOffset != mftCluster * clusterSize) {
            throw new IOException("Peta MFT NTFS tidak tersedia");
        }
        mft = parsed.stream;
    }

    String diagnostic() { return skipped == 0 ? "" : " • " + skipped + " record/stream dilewati"; }

    void list(long directory, FatFiles.Visitor visitor) throws IOException {
        index();
        List<FatFiles.Entry> entries = children.get(directory == 0 ? 5L : directory);
        if (entries != null) for (FatFiles.Entry entry : entries) visitor.accept(entry);
    }

    void copy(FatFiles.Entry entry, OutputStream output) throws IOException {
        Stream file = fileStream(entry);
        for (long pos = 0; pos < entry.size;) {
            CopyIntegrity.checkCancelled();
            int size = (int) Math.min(16384, entry.size - pos);
            output.write(read(file, pos, size));
            pos += size;
        }
    }

    MediaFile media(FatFiles.Entry entry) throws IOException {
        Stream stream = fileStream(entry);
        return new MediaFile(stream.size, (position, count) -> read(stream, position, count));
    }

    private Stream fileStream(FatFiles.Entry entry) throws IOException {
        byte[] raw = read(mft, entry.cluster * recordSize, recordSize);
        if (!fixup(raw)) throw new IOException("Record file NTFS rusak");
        Stream stream = parse(raw).stream;
        if (stream == null || stream.size != entry.size) {
            throw new IOException("Stream NTFS rusak, terenkripsi, terkompresi, atau memerlukan attribute list");
        }
        return stream;
    }

    private void index() throws IOException {
        if (children != null) return;
        Map<Long, List<FatFiles.Entry>> table = new HashMap<>();
        long count = mft.size / recordSize;
        if (count > MAX_RECORDS) throw new IOException("MFT NTFS melebihi batas " + MAX_RECORDS + " record");
        int batch = Math.max(1, 16384 / recordSize);
        int bad = 0;
        for (long n = 0; n < count;) {
            CopyIntegrity.checkCancelled();
            int records = (int) Math.min(batch, count - n);
            byte[] region = read(mft, n * recordSize, records * recordSize);
            for (int i = 0; i < records; i++) {
                long id = n + i;
                if (id < 16) continue; // System metadata, including the root.
                byte[] raw = java.util.Arrays.copyOfRange(region, i * recordSize, (i + 1) * recordSize);
                if (i32(raw, 0) != 0x454c4946 || (FatVolume.u16(raw, 22) & 1) == 0) continue;
                try {
                    if (!fixup(raw)) { bad++; continue; }
                    if (i64(raw, 32) != 0) continue; // Extension records.
                    Record entry = parse(raw);
                    if (entry.name == null || entry.parent == id) continue;
                    boolean dir = (FatVolume.u16(raw, 22) & 2) != 0;
                    long size = entry.stream == null ? entry.reportedSize : entry.stream.size;
                    table.computeIfAbsent(entry.parent, key -> new ArrayList<>())
                            .add(new FatFiles.Entry(entry.name, id, Math.max(0, size), dir));
                    if (!dir && entry.stream == null) bad++;
                } catch (IOException invalid) { bad++; }
            }
            n += records;
        }
        skipped = bad;
        children = table;
    }

    private static final class Record {
        String name;
        int namespace = -1;
        long parent, reportedSize;
        Stream stream;
    }

    private static final class Stream {
        final byte[] resident;
        final List<Run> runs;
        final long size, initialized;
        Stream(byte[] resident, List<Run> runs, long size, long initialized) {
            this.resident = resident; this.runs = runs; this.size = size; this.initialized = initialized;
        }
    }

    private static final class Run {
        final long logical, diskOffset, length;
        Run(long logical, long diskOffset, long length) {
            this.logical = logical; this.diskOffset = diskOffset; this.length = length;
        }
    }

    private boolean fixup(byte[] raw) {
        if (i32(raw, 0) != 0x454c4946) return false;
        int offset = FatVolume.u16(raw, 4), count = FatVolume.u16(raw, 6);
        if (offset < 8 || count != raw.length / sectorSize + 1 || offset > raw.length - count * 2) return false;
        int signature = FatVolume.u16(raw, offset);
        for (int i = 1; i < count; i++) {
            int end = i * sectorSize - 2;
            if (FatVolume.u16(raw, end) != signature) return false;
            raw[end] = raw[offset + 2 * i];
            raw[end + 1] = raw[offset + 2 * i + 1];
        }
        return true;
    }

    private Record parse(byte[] raw) throws IOException {
        Record record = new Record();
        boolean hasAttributeList = false;
        int used = i32(raw, 24);
        if (used < 48 || used > raw.length) throw new IOException("Ukuran record MFT rusak");
        int at = FatVolume.u16(raw, 20);
        if (at < 48 || at > used - 4) throw new IOException("Offset atribut MFT rusak");
        while (at <= used - 4 && i32(raw, at) != -1) {
            if (at > used - 16) throw new IOException("Header atribut NTFS terpotong");
            int type = i32(raw, at), length = i32(raw, at + 4);
            if (length < 24 || length > used - at) throw new IOException("Atribut NTFS terpotong");
            boolean resident = raw[at + 8] == 0;
            int flags = FatVolume.u16(raw, at + 12);
            if (type == 0x20) hasAttributeList = true;
            if (resident && (type == 0x30 || type == 0x80 && raw[at + 9] == 0)) {
                int size = i32(raw, at + 16), offset = FatVolume.u16(raw, at + 20);
                if (size < 0 || offset < 24 || offset > length - size) throw new IOException("Atribut resident rusak");
                int value = at + offset;
                if (type == 0x30 && size >= 66) {
                    int chars = raw[value + 64] & 255, namespace = raw[value + 65] & 255;
                    if (chars > 0 && chars * 2 <= size - 66 && namespace != 2 && namespace >= record.namespace) {
                        record.name = new String(raw, value + 66, chars * 2, StandardCharsets.UTF_16LE);
                        record.parent = i64(raw, value) & 0xffffffffffffL;
                        record.reportedSize = i64(raw, value + 48);
                        record.namespace = namespace;
                    }
                } else if (type == 0x80 && (flags & 0x4001) == 0) {
                    record.stream = new Stream(java.util.Arrays.copyOfRange(raw, value, value + size), null, size, size);
                }
            } else if (type == 0x80 && raw[at + 9] == 0 && length >= 64 &&
                    (flags & 0x4001) == 0 && i64(raw, at + 16) == 0) {
                long size = i64(raw, at + 48), init = i64(raw, at + 56);
                int offset = FatVolume.u16(raw, at + 32);
                if (size >= 0 && init >= 0 && init <= size && size <= clusters * clusterSize
                        && offset >= 64 && offset < length) {
                    record.stream = new Stream(null, runs(raw, at + offset, at + length, init), size, init);
                }
            }
            at += length;
        }
        if (hasAttributeList) record.stream = null;
        return record;
    }

    private List<Run> runs(byte[] raw, int pos, int end, long expected) throws IOException {
        List<Run> result = new ArrayList<>();
        long logical = 0, lcn = 0, total = clusters * clusterSize;
        while (pos < end && raw[pos] != 0) {
            int code = raw[pos++] & 255;
            int size = code & 15, offset = code >>> 4;
            if (size < 1 || size > 8 || offset > 8 || size + offset > end - pos) throw new IOException("Runlist NTFS rusak");
            long count = variable(raw, pos, size, false);
            pos += size;
            if (count <= 0 || count > (total - logical) / clusterSize) throw new IOException("Ukuran run NTFS rusak");
            long physical = -1;
            if (offset != 0) {
                long delta = variable(raw, pos, offset, true);
                if (delta < -lcn || delta > clusters - lcn || (lcn += delta) > clusters - count)
                    throw new IOException("Run NTFS di luar volume");
                physical = lcn * clusterSize;
            }
            pos += offset;
            long length = count * clusterSize;
            result.add(new Run(logical, physical, length));
            logical += length;
        }
        if (logical < expected) throw new EOFException("Runlist NTFS terpotong");
        return result;
    }

    private byte[] read(Stream stream, long position, int length) throws IOException {
        if (position < 0 || position > stream.size - length) throw new EOFException("Stream NTFS terpotong");
        if (stream.resident != null) return java.util.Arrays.copyOfRange(stream.resident, (int) position, (int) position + length);
        byte[] output = new byte[length];
        int needed = (int) Math.min(length, Math.max(0, stream.initialized - position));
        int done = 0, low = 0, high = stream.runs.size();
        while (low < high) {
            int middle = (low + high) >>> 1;
            Run run = stream.runs.get(middle);
            if (run.logical + run.length <= position) low = middle + 1; else high = middle;
        }
        for (int i = low; i < stream.runs.size() && done < needed; i++) {
            Run run = stream.runs.get(i);
            long within = position + done - run.logical;
            int count = (int) Math.min(needed - done, run.length - within);
            if (run.diskOffset >= 0) {
                byte[] bytes = physical(run.diskOffset + within, count);
                System.arraycopy(bytes, 0, output, done, count);
            }
            done += count;
        }
        if (done < needed) throw new EOFException("Run NTFS tidak lengkap");
        return output;
    }

    private byte[] physical(long offset, int length) throws IOException {
        byte[] output = new byte[length];
        for (int done = 0; done < length;) {
            CopyIntegrity.checkCancelled();
            int first = (int) (offset % sectorSize);
            int count = Math.min(16384 / sectorSize, (first + length - done + sectorSize - 1) / sectorSize);
            byte[] block = disk.read(start + offset / sectorSize, count);
            int copy = Math.min(length - done, block.length - first);
            System.arraycopy(block, first, output, done, copy);
            done += copy;
            offset += copy;
        }
        return output;
    }

    private static long variable(byte[] raw, int at, int length, boolean signed) {
        long answer = signed && raw[at + length - 1] < 0 ? -1L : 0L;
        for (int i = length - 1; i >= 0; i--) answer = (answer << 8) | (raw[at + i] & 255L);
        return answer;
    }
    private static int i32(byte[] raw, int offset) { return (int) FatVolume.u32(raw, offset); }
    private static long i64(byte[] raw, int offset) { return ByteBuffer.wrap(raw, offset, 8).order(ByteOrder.LITTLE_ENDIAN).getLong(); }
}
