package id.std.memoryreader;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

final class CopyIntegrity extends FilterOutputStream {
    interface Progress { void update(long bytes, long expected); }

    private final MessageDigest digest = sha256();
    private final long expected;
    private final Progress progress;
    private long written;

    CopyIntegrity(OutputStream stream, long expected, Progress progress) {
        super(stream);
        this.expected = expected;
        this.progress = progress;
    }

    @Override public void write(int value) throws IOException {
        byte[] one = {(byte) value};
        write(one, 0, 1);
    }

    @Override public void write(byte[] input, int offset, int length) throws IOException {
        checkCancelled();
        if (expected >= 0 && length > expected - written) throw new IOException("Sumber lebih panjang dari ukuran tercatat");
        out.write(input, offset, length);
        digest.update(input, offset, length);
        written += length;
        progress.update(written, expected);
    }

    long size() { return written; }

    void verify(InputStream saved) throws IOException {
        if (expected >= 0 && written != expected) throw new IOException("Ukuran sumber tidak cocok");
        if (saved == null) throw new IOException("Salinan tidak bisa dibaca ulang");
        byte[] buffer = new byte[64 * 1024];
        MessageDigest target = sha256();
        long size = 0;
        for (int n; (n = saved.read(buffer)) != -1;) {
            checkCancelled();
            size += n;
            if (size > written) throw new IOException("Ukuran salinan tidak cocok");
            target.update(buffer, 0, n);
        }
        if (size != written || !MessageDigest.isEqual(digest.digest(), target.digest())) {
            throw new IOException("Verifikasi ukuran atau SHA-256 gagal");
        }
    }

    static void checkCancelled() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Dibatalkan");
    }

    private static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
