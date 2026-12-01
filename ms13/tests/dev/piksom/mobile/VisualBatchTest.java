package dev.piksom.mobile;

import java.io.*;

/** Verify exact visual multiplicity after lossless duplicate batching. */
public final class VisualBatchTest {
    private static void variable(OutputStream out,int v)throws IOException{
        int b=v&127;
        while((v>>>=7)!=0){b<<=8;b|=(v&127)|128;}
        do{out.write(b&255);if((b&128)==0)break;b>>>=8;}while(true);
    }
    public static void main(String[] args)throws Exception{
        final int notes=200000;
        File file=File.createTempFile("piksom-batched-", ".mid");
        try(DataOutputStream d=new DataOutputStream(new BufferedOutputStream(new FileOutputStream(file),65536))){
            d.writeBytes("MThd");d.writeInt(6);d.writeShort(0);d.writeShort(1);d.writeShort(480);
            // 4 bytes per on/off, except the first off delta (2 bytes).
            d.writeBytes("MTrk");d.writeInt(notes*8+5);
            for(int i=0;i<notes;i++){d.writeByte(0);d.writeByte(0x90);d.writeByte(60);d.writeByte(90);}
            variable(d,480);d.writeByte(0x80);d.writeByte(60);d.writeByte(0);
            for(int i=1;i<notes;i++){d.writeByte(0);d.writeByte(0x80);d.writeByte(60);d.writeByte(0);}
            d.write(new byte[]{0,(byte)0xff,0x2f,0});
        }
        try(InputStream in=new FileInputStream(file);MidiSong s=MidiSong.read(in,"duplicated.mid",file.getParentFile())){
            if(s.count!=notes)throw new AssertionError("MIDI source notes were lost: "+s.count);
            if(s.visualCount()!=1)throw new AssertionError("Expected 1 exact visual batch, got "+s.visualCount());
            if(s.visualMultiplicity(0)!=notes)throw new AssertionError("Multiplicity "+s.visualMultiplicity(0));
            if(s.visualStart(0)!=s.start(0)||s.visualEnd(0)!=s.end(0))
                throw new AssertionError("Visual timing diverged from source MIDI");
            System.out.printf("PASS: %,d source notes -> one visual batch with exact %,d contributions%n",
                notes,s.visualMultiplicity(0));
        }finally{if(!file.delete())file.deleteOnExit();}
    }
}
