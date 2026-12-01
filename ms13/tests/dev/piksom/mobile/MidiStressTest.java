package dev.piksom.mobile;

import java.io.*;

/** Low-heap regression: source MIDI + parsed notes must not be copied into heap. */
public final class MidiStressTest {
    private static void v(OutputStream out,int n)throws IOException {
        int b=n&127;
        while((n>>>=7)!=0){b<<=8;b|=(n&127)|128;}
        while(true){out.write(b&255);if((b&128)!=0)b>>>=8;else break;}
    }
    private static byte[] track(int notes,int offset)throws IOException {
        ByteArrayOutputStream out=new ByteArrayOutputStream(notes*8+32);
        for(int i=0;i<notes;i++){
            v(out,i==0?offset:0);out.write(0x90);out.write(48+i%36);out.write(80);
            v(out,2);out.write(0x80);out.write(48+i%36);out.write(0);
        }
        out.write(new byte[]{0,(byte)0xff,0x2f,0});
        return out.toByteArray();
    }
    private static void int32(DataOutputStream d,int x)throws IOException{d.writeInt(x);}
    public static void main(String[] args)throws Exception {
        int n=350000;
        File data=File.createTempFile("piksom-stress",".mid");
        try(DataOutputStream d=new DataOutputStream(new BufferedOutputStream(new FileOutputStream(data)))){
            d.writeBytes("MThd");int32(d,6);d.writeShort(1);d.writeShort(2);d.writeShort(480);
            for(int t=0;t<2;t++){
                byte[] bytes=track(n,t==0?0:1);
                d.writeBytes("MTrk");int32(d,bytes.length);d.write(bytes);
            }
        }
        long begin=System.nanoTime();
        MidiSong song=null;
        try(InputStream in=new FileInputStream(data)){
            song=MidiSong.read(in,"stress.mid",data.getParentFile());
            if(song.count!=2*n)throw new AssertionError("Count "+song.count);
            if(song.trackCount!=2)throw new AssertionError("Tracks "+song.trackCount);
            if(song.start(0)>song.start(1))throw new AssertionError("Sort failure");
            if(song.end(song.count-1)<song.start(song.count-1))throw new AssertionError("End before start");
            for(int i=1;i<song.count;i++)if(song.start(i)<song.start(i-1))
                throw new AssertionError("Out of order at "+i);
            long now=song.start(song.count/2);
            int beginAt=song.startIndex(now),finish=song.lastStartIndex(now+200000);
            if(beginAt<0||beginAt>=song.count||finish<beginAt)throw new AssertionError("Bad range");
            System.out.printf("PASS: %,d notes, %,d tracks, heap cap %s MB, %.1f s%n",
                song.count,song.trackCount,System.getProperty("test.heap","96"),
                (System.nanoTime()-begin)/1e9);
        }finally{
            if(song!=null)song.close();
            if(!data.delete())data.deleteOnExit();
        }
    }
}
