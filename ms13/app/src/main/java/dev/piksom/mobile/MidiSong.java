package dev.piksom.mobile;

import java.io.*;
import java.nio.*;
import java.nio.channels.FileChannel;
import java.util.*;

/**
 * Memory-bounded, Standard MIDI File reader for Black MIDI.
 *
 * Input and parsed notes use temporary memory-mapped files, not large Java
 * primitive arrays. Every note survives parsing and sorting. Per-track start
 * times are already ordered, so an O(N log tracks) merge replaces quicksorting
 * millions of on-heap objects. The heap usage stays approximately constant.
 */
final class MidiSong implements Closeable {
    static final int BLOCK=256;
    private static final long MAX_MIDI_BYTES=700_000_000L;
    private static final int MAX_NOTES=25_000_000;
    private NoteStore notes,visual;
    private long[] visualPrefixMaxEnd=new long[0];
    int count,trackCount,division=480;
    long duration;
    long[] prefixMaxEnd=new long[0];
    String name="Untitled";
    private final File cacheDir;

    static int key(int d){return d&127;}
    static int velocity(int d){return (d>>>7)&127;}
    static int channel(int d){return (d>>>14)&15;}
    static int program(int d){return (d>>>18)&127;}

    long start(int i){return notes.start(i);}
    long end(int i){return notes.end(i);}
    int data(int i){return notes.data(i);}
    int track(int i){return notes.track(i);}
    int visualCount(){return visual==null?count:visual.count;}
    long visualStart(int i){return visual==null?start(i):visual.start(i);}
    long visualEnd(int i){return visual==null?end(i):visual.end(i);}
    int visualData(int i){return visual==null?data(i):visual.data(i);}
    int visualTrack(int i){return visual==null?track(i):visual.track(i);}
    int visualMultiplicity(int i){return visual==null?1:visual.previous(i);}

    private MidiSong(File dir){cacheDir=dir;}

    static final class NoteStore implements Closeable {
        private static final int CHUNK_SHIFT=15, CHUNK_NOTES=1<<CHUNK_SHIFT;
        private static final int RECORD=32, CHUNK_BYTES=CHUNK_NOTES*RECORD;
        private final File temp;
        private final RandomAccessFile file;
        private final FileChannel channel;
        private final ArrayList<MappedByteBuffer> mapped=new ArrayList<>();
        int count;
        NoteStore(File directory)throws IOException {
            temp=File.createTempFile("piksom-notes-", ".tmp", directory);
            file=new RandomAccessFile(temp,"rw");
            channel=file.getChannel();
        }
        private void ensure(int index)throws IOException {
            if(index>=MAX_NOTES)throw new IOException("MIDI exceeds "+MAX_NOTES+" notes");
            while(index>>>CHUNK_SHIFT>=mapped.size()) {
                long offset=(long)mapped.size()*CHUNK_BYTES;
                file.setLength(offset+CHUNK_BYTES);
                mapped.add(channel.map(FileChannel.MapMode.READ_WRITE,offset,CHUNK_BYTES));
            }
        }
        private MappedByteBuffer chunk(int i){return mapped.get(i>>>CHUNK_SHIFT);}
        private int offset(int i){return (i&(CHUNK_NOTES-1))*RECORD;}
        int append(long on,long off,int meta,int track,int previous)throws IOException {
            ensure(count);int i=count++,p=offset(i);
            MappedByteBuffer b=chunk(i);
            b.putLong(p,on);b.putLong(p+8,off);b.putInt(p+16,meta);
            b.putShort(p+20,(short)track);b.putInt(p+24,previous);
            return i;
        }
        long start(int i){return chunk(i).getLong(offset(i));}
        long end(int i){return chunk(i).getLong(offset(i)+8);}
        int data(int i){return chunk(i).getInt(offset(i)+16);}
        int track(int i){return chunk(i).getShort(offset(i)+20)&65535;}
        int previous(int i){return chunk(i).getInt(offset(i)+24);}
        void previous(int i,int n){chunk(i).putInt(offset(i)+24,n);}
        void end(int i,long val){chunk(i).putLong(offset(i)+8,val);}
        void times(int i,long on,long off){
            MappedByteBuffer b=chunk(i);int p=offset(i);
            b.putLong(p,on);b.putLong(p+8,off);
        }
        @Override public void close()throws IOException {
            mapped.clear();
            channel.close();file.close();
            if(!temp.delete())temp.deleteOnExit();
        }
    }

    private static int var(ByteBuffer b,int limit)throws IOException{
        int value=0;
        for(int i=0;i<4;i++){
            if(b.position()>=limit)throw new EOFException("Truncated MIDI variable integer");
            int x=b.get()&255;value=(value<<7)|(x&127);
            if((x&128)==0)return value;
        }
        return value;
    }
    private static void skip(ByteBuffer b,int len,int limit)throws IOException{
        if(len<0||len>limit-b.position())throw new EOFException("Truncated MIDI data");
        b.position(b.position()+len);
    }
    private static int u8(ByteBuffer b,int limit)throws IOException{
        if(b.position()>=limit)throw new EOFException("Unexpected end of MIDI track");
        return b.get()&255;
    }

    static MidiSong read(InputStream input,String filename)throws IOException{
        return read(input,filename,new File(System.getProperty("java.io.tmpdir",".")));
    }
    static MidiSong read(InputStream input,String filename,File directory)throws IOException{
        if(!directory.isDirectory()&&!directory.mkdirs())
            throw new IOException("Cannot create Piksom cache directory");
        File raw=File.createTempFile("piksom-midi-", ".mid", directory);
        MidiSong song=new MidiSong(directory);
        NoteStore store=null;
        try {
            // Streaming SAF input: fixed 64 KiB Java buffer regardless of MIDI size.
            try(OutputStream out=new BufferedOutputStream(new FileOutputStream(raw),65536)){
                byte[] buf=new byte[65536];int r;long size=0;
                while((r=input.read(buf))!=-1) {
                    if(r==0)continue;
                    size+=r;if(size>MAX_MIDI_BYTES)throw new IOException("MIDI exceeds supported 700 MB input limit");
                    out.write(buf,0,r);
                }
            }
            try(RandomAccessFile midi=new RandomAccessFile(raw,"r");
                FileChannel channel=midi.getChannel()){
                long size=channel.size();
                if(size<14||size>Integer.MAX_VALUE)
                    throw new IOException("Unsupported MIDI size");
                ByteBuffer b=channel.map(FileChannel.MapMode.READ_ONLY,0,size).order(ByteOrder.BIG_ENDIAN);
                if(b.getInt()!=0x4d546864)throw new IOException("Not a Standard MIDI File (MThd)");
                int headerLength=b.getInt();
                if(headerLength<6||b.remaining()<headerLength)throw new IOException("Invalid MIDI header");
                int format=b.getShort()&65535,trackCount=b.getShort()&65535,division=b.getShort()&65535;
                if(format>2)throw new IOException("Unsupported MIDI format");
                if(format==2)throw new IOException("MIDI format 2 is not supported");
                if(division==0||(division&0x8000)!=0)throw new IOException("Unsupported MIDI timing division");
                song.division=division; song.name=filename;
                b.position(8+headerLength);
                store=new NoteStore(directory);
                TreeMap<Long,Integer> tempo=new TreeMap<>();
                tempo.put(0L,500000);
                int[] rangeStart=new int[trackCount],rangeEnd=new int[trackCount];
                Arrays.fill(rangeStart,-1);
                int validTrack=0;
                for(int t=0;t<trackCount;t++){
                    if(b.remaining()<8)throw new EOFException("Truncated MIDI track header");
                    int tag=b.getInt(),len=b.getInt();
                    if(len<0||len>b.remaining())throw new EOFException("Truncated MIDI track");
                    int limit=b.position()+len;
                    if(tag!=0x4d54726b){b.position(limit);continue;}
                    song.trackCount++;
                    int firstIndex=store.count;
                    rangeStart[t]=firstIndex;
                    int[][] head=new int[16][128];
                    for(int[] line:head)Arrays.fill(line,-1);
                    int[] programs=new int[16];
                    long tick=0;int running=0;
                    while(b.position()<limit){
                        tick+=var(b,limit);
                        int first=u8(b,limit),status;
                        if(first>=128){status=first;if(status<0xF0)running=status;}
                        else{
                            if(running==0)throw new IOException("Invalid MIDI running status");
                            status=running;b.position(b.position()-1);
                        }
                        if(status==0xff){
                            int type=u8(b,limit),n=var(b,limit);
                            if(n>limit-b.position())throw new EOFException("Truncated meta event");
                            if(type==0x51&&n==3){
                                int us=(u8(b,limit)<<16)|(u8(b,limit)<<8)|u8(b,limit);
                                if(us>0)tempo.put(tick,us);
                            }else skip(b,n,limit);
                            continue;
                        }
                        if(status==0xf0||status==0xf7){
                            skip(b,var(b,limit),limit);running=0;continue;
                        }
                        if(status>=0xf0){
                            int n=(status==0xf1||status==0xf3)?1:(status==0xf2?2:0);
                            skip(b,n,limit);running=0;continue;
                        }
                        int cmd=status&0xf0,ch=status&15;
                        int k=u8(b,limit),velocity=(cmd==0xc0||cmd==0xd0)?0:u8(b,limit);
                        if(k>127||velocity>127)throw new IOException("Invalid MIDI channel event");
                        if(cmd==0xc0)programs[ch]=k;
                        if(cmd==0x90&&velocity!=0){
                            int data=(k&127)|((velocity&127)<<7)|((ch&15)<<14)|((programs[ch]&127)<<18);
                            int idx=store.append(tick,-1L,data,t,head[ch][k]);
                            head[ch][k]=idx;
                        }else if(cmd==0x80||(cmd==0x90&&velocity==0)){
                            int idx=head[ch][k];
                            if(idx>=0){
                                head[ch][k]=store.previous(idx);
                                store.end(idx,Math.max(tick,store.start(idx)+1));
                            }
                        }
                    }
                    for(int ch=0;ch<16;ch++)for(int k=0;k<128;k++){
                        int idx=head[ch][k];
                        while(idx>=0){
                            store.end(idx,Math.max(tick,store.start(idx)+1));
                            idx=store.previous(idx);
                        }
                    }
                    rangeEnd[t]=store.count;
                    b.position(limit);
                    validTrack++;
                }
                // A compact tempo map uses O(tempo changes) Java heap, not O(notes).
                int n=tempo.size(),p=0,previousTempo=500000;
                long lastTick=0,elapsed=0;
                long[] ticks=new long[n],anchors=new long[n];
                int[] rates=new int[n];
                for(Map.Entry<Long,Integer> e:tempo.entrySet()){
                    long t=e.getKey();
                    elapsed+=(t-lastTick)*(long)previousTempo/division;
                    ticks[p]=t;anchors[p]=elapsed;rates[p]=e.getValue();
                    lastTick=t;previousTempo=e.getValue();p++;
                }
                for(int i=0;i<store.count;i++){
                    long oldStart=store.start(i),oldEnd=Math.max(oldStart+1,store.end(i));
                    long on=time(oldStart,ticks,anchors,rates,division);
                    long off=Math.max(on+1000,time(oldEnd,ticks,anchors,rates,division));
                    store.times(i,on,off);
                    song.duration=Math.max(song.duration,off);
                }
                if(song.trackCount>1&&store.count>0){
                    // Heap holds just one integer per active track, never one per note.
                    NoteStore sorted=new NoteStore(directory);
                    try {
                        int[] cursors=rangeStart.clone();
                        int[] heap=new int[trackCount];int hn=0;
                        for(int t=0;t<trackCount;t++)if(cursors[t]>=0&&cursors[t]<rangeEnd[t]){
                            heap[hn]=t;up(heap,hn++,cursors,store);
                        }
                        while(hn>0){
                            int tr=heap[0],i=cursors[tr]++;
                            sorted.append(store.start(i),store.end(i),store.data(i),store.track(i),-1);
                            if(cursors[tr]>=rangeEnd[tr]){
                                heap[0]=heap[--hn];
                            }
                            if(hn>0)down(heap,hn,cursors,store);
                        }
                    }catch(Throwable failure){
                        try{sorted.close();}catch(IOException ignored){}
                        throw failure;
                    }
                    store.close();store=sorted;
                }
                song.notes=store; song.count=store.count;
                song.buildIndex();
                song.buildVisualIndex();
                return song;
            }
        }finally{
            if(!raw.delete())raw.deleteOnExit();
            if(song.notes==null&&store!=null)try{store.close();}catch(IOException ignored){}
        }
    }
    private static long time(long tick,long[] ticks,long[] anchors,int[] rates,int ppq){
        int i=Arrays.binarySearch(ticks,tick);
        if(i<0)i=-i-2;if(i<0)i=0;
        return anchors[i]+(tick-ticks[i])*(long)rates[i]/ppq;
    }
    private static boolean less(int a,int b,int[] cursors,NoteStore store){
        long x=store.start(cursors[a]),y=store.start(cursors[b]);
        return x<y||(x==y&&a<b);
    }
    private static void up(int[] h,int at,int[] cursors,NoteStore store){
        while(at>0){
            int p=(at-1)>>>1;if(!less(h[at],h[p],cursors,store))break;
            int v=h[at];h[at]=h[p];h[p]=v;at=p;
        }
    }
    private static void down(int[] h,int n,int[] cursors,NoteStore store){
        int p=0;
        while(true){
            int l=p*2+1;if(l>=n)break;
            int r=l+1,m=(r<n&&less(h[r],h[l],cursors,store))?r:l;
            if(!less(h[m],h[p],cursors,store))break;
            int v=h[m];h[m]=h[p];h[p]=v;p=m;
        }
    }
    private void buildIndex(){
        int blocks=(count+BLOCK-1)/BLOCK;
        prefixMaxEnd=new long[blocks];
        long high=0;
        for(int i=0;i<count;i++){
            high=Math.max(high,end(i));
            if(i%BLOCK==BLOCK-1||i==count-1)prefixMaxEnd[i/BLOCK]=high;
        }
    }
    /** Exact source note count is unchanged; duplicates contribute multiplicity. */
    private static long hash(long x){
        x^=x>>>33;x*=0xff51afd7ed558ccdL;
        x^=x>>>33;x*=0xc4ceb9fe1a85ec53L;
        return x^(x>>>33);
    }
    private void buildVisualIndex(){
        if(count<100000)return;
        NoteStore batches=null;
        try{
            batches=new NoteStore(cacheDir);
            final int capacity=1<<15,mask=capacity-1;
            int[] stamps=new int[capacity],indices=new int[capacity];
            int epoch=1,used=0;
            long previousOn=Long.MIN_VALUE;
            for(int i=0;i<count;i++){
                long on=notes.start(i),off=notes.end(i);
                int meta=notes.data(i),tr=notes.track(i);
                if(on!=previousOn){
                    previousOn=on;epoch++;used=0;
                    if(epoch==Integer.MAX_VALUE){Arrays.fill(stamps,0);epoch=1;}
                }
                if(used>=capacity/2){epoch++;used=0;}
                long signature=hash(off ^ ((long)meta<<11) ^ ((long)tr<<43));
                int pos=(int)signature&mask,found=-1;
                while(stamps[pos]==epoch){
                    int j=indices[pos];
                    if(batches.end(j)==off && batches.data(j)==meta && batches.track(j)==tr){
                        found=j;break;
                    }
                    pos=(pos+1)&mask;
                }
                if(found>=0)batches.previous(found,batches.previous(found)+1);
                else{
                    int j=batches.append(on,off,meta,tr,1);
                    stamps[pos]=epoch;indices[pos]=j;used++;
                }
            }
            // Avoid retaining a second mapped project when duplicates are scarce.
            if(batches.count>=count*.95){
                batches.close();batches=null;return;
            }
            visual=batches;batches=null;
            int n=(visual.count+BLOCK-1)/BLOCK;
            visualPrefixMaxEnd=new long[n];
            long farthest=0;
            for(int i=0;i<visual.count;i++){
                farthest=Math.max(farthest,visual.end(i));
                if(i%BLOCK==BLOCK-1||i==visual.count-1)
                    visualPrefixMaxEnd[i/BLOCK]=farthest;
            }
        }catch(IOException failure){
            System.err.println("Piksom: visual batching unavailable, using complete original MIDI: "+failure);
        }finally{
            if(batches!=null)try{batches.close();}catch(IOException ignored){}
        }
    }
    int visualStartIndex(long now){
        if(visual==null)return startIndex(now);
        int a=0,b=visualPrefixMaxEnd.length;
        while(a<b){
            int m=(a+b)>>>1;
            if(visualPrefixMaxEnd[m]<now)a=m+1;else b=m;
        }
        return Math.min(visual.count,a*BLOCK);
    }
    int visualLastStartIndex(long us){
        if(visual==null)return lastStartIndex(us);
        int l=0,r=visual.count;
        while(l<r){
            int m=(l+r)>>>1;
            if(visual.start(m)<=us)l=m+1;else r=m;
        }
        return l;
    }

    int startIndex(long now){
        int a=0,b=prefixMaxEnd.length;
        while(a<b){
            int m=(a+b)>>>1;
            if(prefixMaxEnd[m]<now)a=m+1;else b=m;
        }
        return Math.min(count,a*BLOCK);
    }
    int lastStartIndex(long us){
        int l=0,r=count;
        while(l<r){
            int mid=(l+r)>>>1;
            if(start(mid)<=us)l=mid+1;else r=mid;
        }
        return l;
    }
    @Override public void close(){
        if(visual!=null){try{visual.close();}catch(IOException ignored){}visual=null;}
        if(notes!=null){try{notes.close();}catch(IOException ignored){}notes=null;}
    }
}
