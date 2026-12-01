package dev.piksom.mobile;

import java.io.*;
import java.nio.*;
import java.util.*;

/** Compact Standard MIDI File reader; independent of javax.sound.midi (not on Android). */
final class MidiSong {
    static final int BLOCK=256;
    long[] start=new long[4096],end=new long[4096];
    int[] data=new int[4096],link=new int[4096];
    short[] track=new short[4096];
    int count=0,trackCount=0,division=480;
    long duration=0;
    long[] prefixMaxEnd=new long[0];
    String name="Untitled";

    static int key(int d){return d&127;}
    static int velocity(int d){return (d>>>7)&127;}
    static int channel(int d){return (d>>>14)&15;}
    static int program(int d){return (d>>>18)&127;}

    private void ensure(int needed) {
        if(needed<=start.length)return;
        int n=Math.max(needed,start.length+(start.length>>1));
        start=Arrays.copyOf(start,n);end=Arrays.copyOf(end,n);data=Arrays.copyOf(data,n);
        link=Arrays.copyOf(link,n);track=Arrays.copyOf(track,n);
    }
    private int put(long tick,int ch,int key,int vel,int program,int tr,int previous){
        ensure(count+1);int n=count++;
        start[n]=tick;end[n]=-1;data[n]=(key&127)|((vel&127)<<7)|((ch&15)<<14)|((program&127)<<18);
        track[n]=(short)tr;link[n]=previous;return n;
    }
    private static int var(ByteBuffer b,int limit)throws IOException{
        int value=0;
        for(int i=0;i<4;i++){
            if(b.position()>=limit)throw new EOFException("Truncated MIDI variable integer");
            int x=b.get()&255;value=(value<<7)|(x&127);if((x&128)==0)return value;
        }
        return value;
    }
    private static void skip(ByteBuffer b,int len,int limit)throws IOException{
        if(len<0 || len>limit-b.position())throw new EOFException("Truncated MIDI data");
        b.position(b.position()+len);
    }
    private static int u8(ByteBuffer b,int limit)throws IOException{
        if(b.position()>=limit)throw new EOFException("Unexpected end of MIDI track");
        return b.get()&255;
    }
    /** Reuse the read buffer directly: toByteArray() would duplicate an entire Black MIDI in the Android heap. */
    private static final class SourceBuffer extends ByteArrayOutputStream {
        SourceBuffer(){super(1024*1024);}
        byte[] backing(){return buf;}
        int length(){return count;}
    }
    static MidiSong read(InputStream input,String filename)throws IOException{
        SourceBuffer output=new SourceBuffer();
        byte[] buf=new byte[65536];int r;
        while((r=input.read(buf))!=-1){output.write(buf,0,r);if(output.size()>350_000_000)throw new IOException("MIDI file exceeds 350 MB");}
        ByteBuffer b=ByteBuffer.wrap(output.backing(),0,output.length()).order(ByteOrder.BIG_ENDIAN);
        if(b.remaining()<14 || b.getInt()!=0x4d546864)throw new IOException("Not a Standard MIDI File (MThd)");
        int headerLength=b.getInt();
        if(headerLength<6 || b.remaining()<headerLength)throw new IOException("Invalid MIDI header");
        int format=b.getShort()&65535,tracks=b.getShort()&65535,division=b.getShort()&65535;
        if((division&0x8000)!=0)throw new IOException("SMPTE time division is not supported yet");
        if(division==0)throw new IOException("Invalid MIDI PPQ");
        b.position(8+headerLength);
        MidiSong song=new MidiSong();song.name=filename; song.division=division;
        TreeMap<Long,Integer> tempo=new TreeMap<>();tempo.put(0L,500000);
        int maxTracks=Math.min(16384,tracks);
        for(int t=0;t<maxTracks && b.remaining()>=8;t++){
            int tag=b.getInt(),len=b.getInt();
            if(len<0 || len>b.remaining())throw new IOException("Truncated track");
            int limit=b.position()+len;
            if(tag!=0x4d54726b){b.position(limit);continue;}
            song.trackCount++;
            int[][] head=new int[16][128];for(int[] line:head)Arrays.fill(line,-1);
            int[] programs=new int[16];
            long tick=0;int running=0;
            while(b.position()<limit){
                tick+=var(b,limit);
                int first=u8(b,limit);
                int status;
                if(first>=128){status=first;if(status<0xF0)running=status;}
                else {if(running==0)throw new IOException("Missing running MIDI status");status=running;b.position(b.position()-1);}
                if(status==0xFF){
                    int type=u8(b,limit),size=var(b,limit);
                    if(size>limit-b.position())throw new EOFException("Truncated meta event");
                    if(type==0x51 && size==3){
                        int us=(u8(b,limit)<<16)|(u8(b,limit)<<8)|u8(b,limit);
                        if(us>0)tempo.put(tick,us);
                    } else skip(b,size,limit);
                    continue;
                }
                if(status==0xF0 || status==0xF7){skip(b,var(b,limit),limit);running=0;continue;}
                if(status>=0xF0){
                    int size=(status==0xF1||status==0xF3)?1:(status==0xF2?2:0);
                    skip(b,size,limit);running=0;continue;
                }
                int cmd=status&0xF0,ch=status&15;
                int a=u8(b,limit),v=(cmd==0xC0||cmd==0xD0)?0:u8(b,limit);
                if(cmd==0xC0)programs[ch]=a;
                if(cmd==0x90 && v!=0){
                    int n=song.put(tick,ch,a,v,programs[ch],t,head[ch][a]);
                    head[ch][a]=n;
                } else if(cmd==0x80 || (cmd==0x90 && v==0)){
                    int n=head[ch][a];
                    if(n>=0){head[ch][a]=song.link[n];song.end[n]=Math.max(tick,song.start[n]+1);}
                }
            }
            for(int ch=0;ch<16;ch++)for(int k=0;k<128;k++){
                int n=head[ch][k];
                while(n>=0){song.end[n]=Math.max(tick,song.start[n]+1);n=song.link[n];}
            }
            b.position(limit);
        }
        // Tempo map, with cumulative microsecond anchors.
        int size=tempo.size();long[] tempoTick=new long[size],anchor=new long[size];int[] mpq=new int[size];
        int j=0,prevTempo=500000;long prevTick=0,elapsed=0;
        for(Map.Entry<Long,Integer> e:tempo.entrySet()){
            long tt=e.getKey();
            elapsed+=(tt-prevTick)*(long)prevTempo/division;
            tempoTick[j]=tt;anchor[j]=elapsed;mpq[j]=e.getValue();
            prevTick=tt;prevTempo=e.getValue();j++;
        }
        for(int i=0;i<song.count;i++){
            long tick=song.start[i],stop=Math.max(tick+1,song.end[i]);
            song.start[i]=time(tick,tempoTick,anchor,mpq,division);
            song.end[i]=Math.max(song.start[i]+1000,time(stop,tempoTick,anchor,mpq,division));
            song.duration=Math.max(song.duration,song.end[i]);
        }
        song.sort();
        song.link=new int[0];
        song.start=Arrays.copyOf(song.start,song.count);
        song.end=Arrays.copyOf(song.end,song.count);
        song.data=Arrays.copyOf(song.data,song.count);
        song.track=Arrays.copyOf(song.track,song.count);
        song.buildIndex();
        return song;
    }
    private static long time(long tick,long[] tempos,long[] at,int[] mpq,int div) {
        int i=Arrays.binarySearch(tempos,tick);
        if(i<0)i=-i-2;if(i<0)i=0;
        return at[i]+(tick-tempos[i])*(long)mpq[i]/div;
    }
    private void swap(int a,int b){
        long t=start[a];start[a]=start[b];start[b]=t;
        t=end[a];end[a]=end[b];end[b]=t;
        int x=data[a];data[a]=data[b];data[b]=x;
        short y=track[a];track[a]=track[b];track[b]=y;
    }
    private void sort(){if(count>1)quick(0,count-1);}
    private void quick(int lo,int hi){
        while(lo<hi){
            long pivot=start[(lo+hi)>>>1];int i=lo,j=hi;
            while(i<=j){
                while(start[i]<pivot)i++;
                while(start[j]>pivot)j--;
                if(i<=j){swap(i,j);i++;j--;}
            }
            if(j-lo<hi-i){if(lo<j)quick(lo,j);lo=i;}
            else {if(i<hi)quick(i,hi);hi=j;}
        }
    }
    private void buildIndex(){
        prefixMaxEnd=new long[(count+BLOCK-1)/BLOCK];long high=0;
        for(int i=0;i<count;i++){high=Math.max(high,end[i]);if(i%BLOCK==BLOCK-1 || i==count-1)prefixMaxEnd[i/BLOCK]=high;}
    }
    int startIndex(long now){
        int a=0,b=prefixMaxEnd.length;
        while(a<b){int m=(a+b)>>>1;if(prefixMaxEnd[m]<now)a=m+1;else b=m;}
        return Math.min(count,a*BLOCK);
    }
    int lastStartIndex(long us){
        int l=0,r=count;while(l<r){int mid=(l+r)>>>1;if(start[mid]<=us)l=mid+1;else r=mid;}return l;
    }
}
