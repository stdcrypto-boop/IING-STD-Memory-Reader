package id.std.memoryreader;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.CRC32;
import org.junit.Test;
import static org.junit.Assert.*;

public class DiskFixtureTest {
    private static final class Image implements BlockDevice {
        final Map<Long, byte[]> sectors = new HashMap<>();
        final long length;
        Image(long length) { this.length = length; }
        public int blockSize() { return 512; }
        public long blockCount() { return length; }
        byte[] sector(long id) { return sectors.computeIfAbsent(id, ignored -> new byte[512]); }
        void write(long sector, byte[] data) {
            for (int i = 0; i < data.length; i += 512)
                System.arraycopy(data, i, sector(sector + i / 512), 0, Math.min(512, data.length - i));
        }
        public byte[] read(long from, int count) throws IOException {
            if (count < 1 || count > 32 || from < 0 || from > length - count) throw new IOException("out of range");
            byte[] data = new byte[count * 512];
            for (int i=0;i<count;i++) {
                byte[] sector = sectors.get(from + i);
                if (sector != null) System.arraycopy(sector, 0, data, i * 512, 512);
            }
            return data;
        }
    }

    private static ByteBuffer le(byte[] data) { return ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN); }
    private static void signature(byte[] data) { le(data).putShort(510,(short)0xaa55); }
    private static void ascii(byte[] data, int at, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(bytes,0,data,at,bytes.length);
    }

    private void assertExport(Image image, String type, long start, String name, byte[] expected) throws IOException {
        FatFiles files = FatFiles.discover(image);
        assertEquals(type, files.type());
        assertEquals(start, files.start());
        ArrayList<FatFiles.Entry> entries = new ArrayList<>();
        files.list(0, entries::add);
        assertEquals(1, entries.size());
        assertEquals(name, entries.get(0).name);
        ByteArrayOutputStream destination = new ByteArrayOutputStream();
        try (CopyIntegrity copy = new CopyIntegrity(destination, expected.length, (done, total) -> {})) {
            files.copy(entries.get(0), copy);
            copy.verify(new ByteArrayInputStream(destination.toByteArray()));
        }
        assertArrayEquals(expected, destination.toByteArray());
    }

    private void fat(Image disk, long at, int version, boolean mirror) {
        int total = version == 12 ? 2880 : version == 16 ? 6000 : 70000;
        int fat = version == 12 ? 9 : version == 16 ? 24 : 550;
        int reserved = version == 32 ? 32 : 1;
        int copies = mirror ? 2 : 1;
        byte[] boot = disk.sector(at);
        signature(boot);
        le(boot).putShort(11,(short)512).put(13,(byte)1).putShort(14,(short)reserved).put(16,(byte)copies);
        if (version == 32) le(boot).putInt(32,total).putInt(36,fat).putInt(44,2);
        else le(boot).putShort(17,(short)16).putShort(19,(short)total).putShort(22,(short)fat);
        long root=at+reserved+copies*fat;
        byte[] directory=disk.sector(root);
        int file=version==32?3:2;
        ascii(directory,0,"KENANGANJPG");
        le(directory).put(11,(byte)32).putShort(26,(short)file).putInt(28,mirror?513:4);
        long contents=root+1;
        ascii(disk.sector(contents),0,"foto");
        if (mirror) {
            le(disk.sector(at+reserved)).putShort(4,(short)0xffff);
            le(disk.sector(at+reserved+fat)).putShort(4,(short)3);
            disk.sector(contents+1)[0]=42;
        }
    }

    @Test public void fat12Disk() throws IOException {
        Image disk=new Image(2880);fat(disk,0,12,false);
        assertExport(disk,"FAT12",0,"KENANGAN.JPG",new byte[]{102,111,116,111});
    }

    @Test public void fat16DiskWithBackupChain() throws IOException {
        Image disk=new Image(6000);fat(disk,0,16,true);
        byte[] expected=new byte[513];ascii(expected,0,"foto");expected[512]=42;
        assertExport(disk,"FAT16",0,"KENANGAN.JPG",expected);
    }

    @Test public void fat32InsideGptWithCrc() throws IOException {
        Image disk=new Image(73000);
        byte[] mbr=disk.sector(0);signature(mbr);
        le(mbr).put(450,(byte)0xee).putInt(454,1).putInt(458,72999);
        byte[] entries=disk.sector(2);
        le(entries).putLong(0,1).putLong(32,2048).putLong(40,72047);
        CRC32 crc=new CRC32();crc.update(entries);
        byte[] header=disk.sector(1);ascii(header,0,"EFI PART");
        le(header).putInt(8,0x10000).putInt(12,92).putLong(24,1).putLong(32,72999)
                .putLong(40,34).putLong(48,72960).putLong(72,2).putInt(80,4).putInt(84,128).putInt(88,(int)crc.getValue());
        crc.reset();crc.update(header,0,92);le(header).putInt(16,(int)crc.getValue());
        fat(disk,2048,32,false);
        assertEquals(Long.valueOf(70000),Partitions.discover(disk,mbr).get(2048L));
        assertExport(disk,"FAT32",2048,"KENANGAN.JPG",new byte[]{102,111,116,111});
        entries[0]=0;
        assertTrue(Partitions.discover(disk,mbr).isEmpty());
    }

    @Test public void exFatContiguousFileAndZeroFill() throws IOException {
        Image disk=new Image(200);
        byte[] boot=disk.sector(0);signature(boot);ascii(boot,3,"EXFAT   ");
        le(boot).putLong(72,200).putInt(80,24).putInt(84,2).putInt(88,26)
                .putInt(92,174).putInt(96,2).put(108,(byte)9).put(110,(byte)1);
        int bootChecksum=0;
        for(int sector=0;sector<11;sector++){
            for(int i=0;i<512;i++){
                if(sector==0&&(i==106||i==107||i==112))continue;
                bootChecksum=Integer.rotateRight(bootChecksum,1)+(disk.sector(sector)[i]&255);
            }
        }
        for(int i=0;i<512;i+=4)le(disk.sector(11)).putInt(i,bootChecksum);
        byte[] set=new byte[96];set[0]=(byte)0x85;set[1]=2;set[32]=(byte)0xc0;set[33]=2;
        String name="foto.png";
        set[35]=(byte)name.length();set[64]=(byte)0xc1;
        le(set).putLong(40,3).putInt(52,3).putLong(56,5);
        for(int i=0;i<name.length();i++)le(set).putChar(66+i*2,name.charAt(i));
        int sum=0;for(int i=0;i<set.length;i++)if(i!=2&&i!=3)sum=((sum>>>1)|((sum&1)<<15))+(set[i]&255)&65535;
        le(set).putShort(2,(short)sum);
        disk.write(26,set);ascii(disk.sector(27),0,"png");
        assertExport(disk,"exFAT",0,name,new byte[]{112,110,103,0,0});
    }

    @Test public void ntfsReadsResidentAndFragmentedStreams() throws IOException {
        Image disk=new Image(160);
        byte[] boot=disk.sector(0);signature(boot);ascii(boot,3,"NTFS    ");
        le(boot).putShort(11,(short)512).put(13,(byte)1).putLong(40,160).putLong(48,8).put(64,(byte)-10);
        byte[] mft=record();
        nonresident(mft,56,0x80,18*1024,18*1024,new byte[]{0x11,36,8,0});
        sealRecord(mft,128);disk.write(8,mft);
        byte[] file=record();int next=name(file,56,"resident.jpg",4);
        le(file).putInt(next,0x80).putInt(next+4,32).putInt(next+16,4).putShort(next+20,(short)24);
        ascii(file,next+24,"foto");sealRecord(file,next+32);disk.write(40,file);
        byte[] other=record();next=name(other,56,"clip.avi",700);
        nonresident(other,next,0x80,700,700,new byte[]{0x11,1,70,0x11,1,5,0});
        sealRecord(other,next+72);disk.write(42,other);
        java.util.Arrays.fill(disk.sector(70),(byte)17);java.util.Arrays.fill(disk.sector(75),(byte)33);
        FatFiles files=FatFiles.discover(disk);assertEquals("NTFS",files.type());
        ArrayList<FatFiles.Entry> list=new ArrayList<>();files.list(0,list::add);
        assertEquals(2,list.size());
        ByteArrayOutputStream out=new ByteArrayOutputStream();files.copy(list.get(0),out);
        assertEquals("foto",out.toString("US-ASCII"));
        out.reset();files.copy(list.get(1),out);
        byte[] expected=new byte[700];java.util.Arrays.fill(expected,0,512,(byte)17);
        java.util.Arrays.fill(expected,512,700,(byte)33);assertArrayEquals(expected,out.toByteArray());
    }

    private static byte[] record() {
        byte[] b=new byte[1024];ascii(b,0,"FILE");
        le(b).putShort(4,(short)48).putShort(6,(short)3).putShort(20,(short)56).putShort(22,(short)1);
        return b;
    }
    private static void sealRecord(byte[] raw,int end) {
        le(raw).putInt(24,end+8).putInt(end,-1).putShort(48,(short)0xa1b2);
        for(int i=1;i<=2;i++){
            le(raw).putShort(48+i*2,le(raw).getShort(i*512-2)).putShort(i*512-2,(short)0xa1b2);
        }
    }
    private static int name(byte[] raw,int at,String name,long size) {
        byte[] text=name.getBytes(StandardCharsets.UTF_16LE);
        int len=(24+66+text.length+7)&~7;
        le(raw).putInt(at,0x30).putInt(at+4,len).putInt(at+16,66+text.length).putShort(at+20,(short)24)
                .putLong(at+24,5).putLong(at+24+48,size).put(at+24+64,(byte)name.length()).put(at+24+65,(byte)1);
        System.arraycopy(text,0,raw,at+24+66,text.length);
        return at+len;
    }
    private static void nonresident(byte[] raw,int at,int type,long size,long init,byte[] runs) {
        le(raw).putInt(at,type).putInt(at+4,72).put(at+8,(byte)1).putShort(at+32,(short)64)
                .putLong(at+48,size).putLong(at+56,init);
        System.arraycopy(runs,0,raw,at+64,runs.length);
    }

    @Test public void scanIsolatesBadSectorsAndDoesNotRetryTheWholeFailedBatch() throws Exception {
        int[] calls = {0,0};
        BlockDevice disk = new BlockDevice() {
            public int blockSize(){return 512;}
            public long blockCount(){return 40;}
            public byte[] read(long sector,int count)throws IOException {
                if(count>1)calls[0]++;else calls[1]++;
                if(sector<=4&&sector+count>4)throw new UnreadableSector(4,null);
                byte[] data=new byte[count*512];data[0]=(byte)sector;return data;
            }
        };
        ScanBlocks blocks=new ScanBlocks(disk,40);
        int skipped=0;
        for(long sector=0;sector<32;sector++){
            try{assertEquals((byte)sector,blocks.read(sector)[0]);}
            catch(BlockDevice.UnreadableSector expected){assertEquals(4L,sector);skipped++;}
        }
        assertEquals(1,skipped);
        assertEquals(1,calls[0]);
        assertEquals(32,calls[1]);
    }

    @Test(expected=IOException.class) public void rejectsSameSizeCorruption() throws IOException {
        CopyIntegrity copy=new CopyIntegrity(new ByteArrayOutputStream(),3,(done,total)->{});
        copy.write(new byte[]{1,2,3},0,3);
        copy.verify(new ByteArrayInputStream(new byte[]{1,4,3}));
    }

    @Test(expected=IOException.class) public void rejectsTruncatedReadBack() throws IOException {
        CopyIntegrity copy=new CopyIntegrity(new ByteArrayOutputStream(),3,(done,total)->{});
        copy.write(new byte[]{1,2,3},0,3);
        copy.verify(new ByteArrayInputStream(new byte[]{1,2}));
    }
}
