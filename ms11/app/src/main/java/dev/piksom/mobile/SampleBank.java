package dev.piksom.mobile;

import android.content.res.AssetManager;
import java.io.*;
import java.nio.*;
import java.util.*;

/** SoundFont 2 parser for Android: sampled instruments without Java Sound. */
final class SampleBank {
    static final class Sample {
        final int start,end,loopStart,loopEnd,rate,root,correction;
        Sample(int a,int b,int c,int d,int e,int f,int g){
            start=a;end=b;loopStart=c;loopEnd=d;rate=e;root=f;correction=g;
        }
    }
    static final class Region {
        int lo,hi,velLo,velHi,sample,root,mode,tune;
        double gain,pan,attack,release;
        Region(int l,int h,int vl,int vh,int s,int r,int m,int t,double g,double p,double a,double rel){
            lo=l;hi=h;velLo=vl;velHi=vh;sample=s;root=r;mode=m;tune=t;gain=g;pan=p;attack=a;release=rel;
        }
    }
    private static final class Zone {
        int lo=0,hi=127,vl=0,vh=127,sample=-1,instrument=-1,root=-1,mode=0,tune=0;
        double gain=1,pan=0,attack=.002,release=.2;
        Zone copy(){
            Zone z=new Zone();z.lo=lo;z.hi=hi;z.vl=vl;z.vh=vh;z.sample=sample;z.instrument=instrument;
            z.root=root;z.mode=mode;z.tune=tune;z.gain=gain;z.pan=pan;z.attack=attack;z.release=release;return z;
        }
        void apply(int op,int val){
            int s=(short)val;
            switch(op){
                case 17: pan=Math.max(-1,Math.min(1,s/500.));break;
                case 34: attack=Math.max(.002,Math.min(1,Math.pow(2,s/1200.)));break;
                case 38: release=Math.max(.025,Math.min(2.,Math.pow(2,s/1200.)));break;
                case 41: instrument=val;break;
                case 43: lo=val&255;hi=(val>>>8)&255;break;
                case 44: vl=val&255;vh=(val>>>8)&255;break;
                case 48: gain=Math.pow(10.,-Math.max(0,s)/200.);break;
                case 51: tune+=s*100;break;
                case 52: tune+=s;break;
                case 53: sample=val;break;
                case 54: mode=val&3;break;
                case 58: root=val;break;
            }
        }
    }
    final short[] pcm;
    final Sample[] samples;
    @SuppressWarnings("unchecked")
    final List<Region>[] programs=new List[128];
    final List<Region> drums=new ArrayList<>();

    private static int u16(ByteBuffer b){return b.getShort()&65535;}
    private static long u32(ByteBuffer b){return b.getInt()&0xffffffffL;}
    private static ByteBuffer le(byte[] data,int start,int size){return ByteBuffer.wrap(data,start,size).slice().order(ByteOrder.LITTLE_ENDIAN);}
    private static String four(ByteBuffer b){byte[] x=new byte[4];b.get(x);return new String(x,java.nio.charset.StandardCharsets.US_ASCII);}
    private static ByteBuffer need(Map<String,ByteBuffer> m,String key)throws IOException {
        ByteBuffer b=m.get(key);if(b==null)throw new IOException("SoundFont missing "+key);return b;
    }
    private static int[][] gen(ByteBuffer b){
        int[][] v=new int[b.remaining()/4][2];for(int i=0;i<v.length;i++){v[i][0]=u16(b);v[i][1]=u16(b);}return v;
    }
    SampleBank(byte[] data)throws IOException{
        if(data.length<16)throw new IOException("SoundFont too small");
        ByteBuffer header=le(data,0,data.length);
        if(!four(header).equals("RIFF"))throw new IOException("Missing SoundFont RIFF header");
        header.getInt();if(!four(header).equals("sfbk"))throw new IOException("Not SoundFont 2");
        Map<String,ByteBuffer> chunks=new HashMap<>();
        for(int pos=12;pos+8<=data.length;){
            ByteBuffer cb=le(data,pos,data.length-pos);
            String type=four(cb);int len=cb.getInt();
            if(len<0 || (long)pos+8+len>data.length)break;
            if(type.equals("LIST") && len>=4) {
                String subtype=new String(data,pos+8,4,java.nio.charset.StandardCharsets.US_ASCII);
                if(subtype.equals("pdta")||subtype.equals("sdta")){
                    int off=pos+12,stop=pos+8+len;
                    while(off+8<=stop){
                        ByteBuffer c=le(data,off,stop-off);String tag=four(c);int size=c.getInt();
                        if(size<0 || (long)off+8+size>stop)break;
                        chunks.put(tag,le(data,off+8,size));off+=8+size+(size&1);
                    }
                }
            }
            pos+=8+len+(len&1);
        }
        ByteBuffer s=need(chunks,"smpl");pcm=new short[s.remaining()/2];for(int i=0;i<pcm.length;i++)pcm[i]=s.getShort();
        ByteBuffer sh=need(chunks,"shdr");samples=new Sample[sh.remaining()/46];
        for(int i=0;i<samples.length;i++){
            sh.position(sh.position()+20);
            int start=(int)u32(sh),end=(int)u32(sh),ls=(int)u32(sh),le=(int)u32(sh),rate=(int)u32(sh);
            int root=sh.get()&255,correction=sh.get();sh.getShort();sh.getShort();
            samples[i]=new Sample(start,end,ls,le,rate,root,correction);
        }
        ByteBuffer ib=need(chunks,"ibag");int[] ibStart=new int[ib.remaining()/4];
        for(int i=0;i<ibStart.length;i++){ibStart[i]=u16(ib);ib.getShort();}
        int[][] ig=gen(need(chunks,"igen"));
        ByteBuffer ins=need(chunks,"inst");int[] starts=new int[ins.remaining()/22];
        for(int i=0;i<starts.length;i++){ins.position(ins.position()+20);starts[i]=u16(ins);}
        ArrayList<List<Zone>> instruments=new ArrayList<>();
        for(int i=0;i+1<starts.length;i++){
            ArrayList<Zone> zones=new ArrayList<>();Zone global=new Zone();
            for(int j=starts[i];j<starts[i+1] && j+1<ibStart.length;j++){
                Zone z=global.copy();
                for(int k=ibStart[j];k<ibStart[j+1] && k<ig.length;k++)z.apply(ig[k][0],ig[k][1]);
                if(z.sample<0)global=z;else zones.add(z);
            }
            instruments.add(zones);
        }
        ByteBuffer pb=need(chunks,"pbag");int[] pbStart=new int[pb.remaining()/4];
        for(int i=0;i<pbStart.length;i++){pbStart[i]=u16(pb);pb.getShort();}
        int[][] pg=gen(need(chunks,"pgen"));
        ByteBuffer ph=need(chunks,"phdr");
        int phCount=ph.remaining()/38;
        int[] bags=new int[phCount],numbers=new int[phCount],banks=new int[phCount];
        for(int i=0;i<phCount;i++){
            ph.position(ph.position()+20);numbers[i]=u16(ph);banks[i]=u16(ph);bags[i]=u16(ph);ph.position(ph.position()+12);
        }
        for(int i=0;i+1<phCount;i++){
            int program=numbers[i],bank=banks[i];if((bank!=0&&bank!=128)||program>127)continue;
            List<Region> out=bank==128?drums:(programs[program]==null?new ArrayList<>():programs[program]);
            Zone global=new Zone();
            for(int j=bags[i];j<bags[i+1] && j+1<pbStart.length;j++){
                Zone p=global.copy();
                for(int k=pbStart[j];k<pbStart[j+1] && k<pg.length;k++)p.apply(pg[k][0],pg[k][1]);
                if(p.instrument<0){global=p;continue;}
                if(p.instrument>=instruments.size())continue;
                for(Zone z:instruments.get(p.instrument)){
                    int lo=Math.max(p.lo,z.lo),hi=Math.min(p.hi,z.hi);
                    if(lo>hi || z.sample<0 || z.sample>=samples.length)continue;
                    out.add(new Region(lo,hi,Math.max(p.vl,z.vl),Math.min(p.vh,z.vh),z.sample,
                        z.root>=0?z.root:p.root,z.mode,z.tune+p.tune,z.gain*p.gain,z.pan+p.pan,z.attack,z.release));
                }
            }
            if(bank==0)programs[program]=out;
        }
        if(programs[0]==null || programs[0].isEmpty())throw new IOException("No piano preset in bank");
    }
    List<Region> regions(int program,int channel){
        List<Region> v=channel==9?drums:programs[Math.max(0,Math.min(127,program))];
        if(v==null || v.isEmpty())v=programs[0];return v;
    }
    static SampleBank bundled(AssetManager assets)throws IOException {
        try(InputStream in=assets.open("TimGM6mb.sf2");ByteArrayOutputStream out=new ByteArrayOutputStream()){
            byte[] chunk=new byte[65536];int n;
            while((n=in.read(chunk))!=-1)out.write(chunk,0,n);
            return new SampleBank(out.toByteArray());
        }
    }
}
