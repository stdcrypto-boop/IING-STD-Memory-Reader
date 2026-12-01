package id.std.memoryreader;

import java.io.IOException;

interface BlockDevice {
    int blockSize();
    long blockCount();
    byte[] read(long sector, int count) throws IOException;

    final class UnreadableSector extends IOException {
        UnreadableSector(long sector, Throwable cause) {
            super("Sektor " + sector + " tidak terbaca (SCSI medium error)", cause);
        }
    }
}
