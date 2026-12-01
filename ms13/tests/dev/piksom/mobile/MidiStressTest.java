package dev.piksom.mobile;

import java.io.*;

/** Validates exact note coverage and loading under a deliberately tiny Java heap. */
public final class MidiStressTest {
    private static void v(OutputStream out,int n)throws IOException {
        int b=n&127;
        while((n>>>=7)!=0){b<<=8;b|=(n&127)|128;}
        while(true){out.write(b&255);if((b&128)!=0)b>>>=8;else break;}
    }
    private static void track(DataOutputStream d,int notes,int offset)throws IOException {
        d.writeBytes("MTrk");d.writeInt(notes*8+4);
        for(int i=0;i<notes;i++){
            v(d,i==0?offset:0);d.writeByte(0x90);d.writeByte(48+i%36);d.writeByte(80);
            v(d,2);d.writeByte(0x80);d.writeByte(48+i%36);d.writeByte(0);
        }
        d.write(new byte[]{0,(byte)0xff,0x2f,0});
    }
    public static void main(String[] args)throws Exception {
        int n=args.length>0?Integer.parseInt(args[0]):350000;
        File data=File.createTempFile("piksom-stress",".mid");
        try(DataOutputStream d=new DataOutputStream(new BufferedOutputStream(new FileOutputStream(data),65536))){
            d.writeBytes("MThd");d.writeInt(6);d.writeShort(1);d.writeShort(2);d.writeShort(480);
            track(d,n,0);track(d,n,1);
        }
        long begin=System.nanoTime();MidiSong song=null;
        try(InputStream in=new BufferedInputStream(new FileInputStream(data),65536)){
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
            System.out.printf("PASS: %,d notes, %d tracks; loaded and merged in %.2fs with 96MB heap%n",
                song.count,song.trackCount,(System.nanoTime()-begin)/1e9);
        }finally{
            if(song!=null)song.close();if(!data.delete())data.deleteOnExit();
        }
    }
}
