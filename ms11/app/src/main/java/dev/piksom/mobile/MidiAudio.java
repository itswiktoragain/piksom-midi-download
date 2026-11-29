package dev.piksom.mobile;

import android.media.*;
import java.util.*;

/** Android AudioTrack player with sampled SF2 voices and a non-sine fallback. */
final class MidiAudio {
    static final int RATE=44100;
    private static final class Voice {
        int key,channel;
        long end;
        SampleBank.Sample sample;
        SampleBank.Region region;
        double position,step,volume,left,right,releaseLevel=1,releaseStep,phase;
        int age=0;
        boolean releasing=false;
        Voice(MidiSong song,int index,SampleBank bank,SampleBank.Region r){
            key=MidiSong.key(song.data[index]);channel=MidiSong.channel(song.data[index]);end=song.end[index];
            int vel=MidiSong.velocity(song.data[index]);
            region=r;sample=bank==null?null:bank.samples[r.sample];
            int root=sample==null?60:(r.root>=0?r.root:sample.root);
            step=sample==null?2*Math.PI*440.*Math.pow(2.,(key-69)/12.)/RATE:
                sample.rate/(double)RATE*Math.pow(2.,(key-root+(sample.correction+r.tune)/100.)/12.);
            position=sample==null?0:sample.start;
            volume=(vel/127.)*(vel/127.)*(r==null?1:r.gain)*.8;
            double pan=r==null?0:Math.max(-1,Math.min(1,r.pan));
            left=Math.sqrt((1-pan)*.5);right=Math.sqrt((1+pan)*.5);
            double releaseSec=r==null?.25:Math.max(.045,Math.min(2.,r.release));
            releaseStep=Math.exp(Math.log(.00001)/(RATE*releaseSec));
        }
        Voice(MidiSong song,int i){key=MidiSong.key(song.data[i]);channel=MidiSong.channel(song.data[i]);
            end=song.end[i];step=2*Math.PI*440.*Math.pow(2.,(key-69)/12.)/RATE;
            int vel=MidiSong.velocity(song.data[i]);volume=.36*Math.pow(vel/127.,1.7);
            left=right=.7071;releaseStep=Math.exp(Math.log(.00001)/(.25*RATE));
        }
    }
    private final ArrayList<Voice> voices=new ArrayList<>();
    private final SampleBank bank;
    volatile MidiSong song;
    volatile boolean playing=false;
    volatile long positionUs=0;
    volatile int volume=85,minVelocity=8,maxVoices=160,bufferFrames=512;
    volatile double speed=1.0;
    private volatile boolean alive=false;
    private Thread thread;
    private AudioTrack output;
    private int nextIndex=0;
    private double clock=0;

    MidiAudio(SampleBank soundbank){bank=soundbank;}
    synchronized void load(MidiSong newSong){
        song=newSong;positionUs=0;clock=0;nextIndex=0;voices.clear();playing=false;
    }
    synchronized void seek(long us){
        MidiSong s=song;if(s==null)return;
        clock=Math.max(0,Math.min(s.duration,us));positionUs=(long)clock;
        nextIndex=s.lastStartIndex(positionUs);voices.clear();
        if(output!=null){output.pause();output.flush();if(playing)output.play();}
    }
    synchronized void stop(){playing=false;seek(0);}
    synchronized void pause(){playing=false;if(output!=null)output.pause();}
    synchronized void play(){
        if(song==null)return;
        if(positionUs>=song.duration)seek(0);
        playing=true;
        if(output!=null)output.play();
        if(!alive)start();
    }
    private void start(){
        alive=true;
        thread=new Thread(()->{
            try {
                int min=Math.max(2048,AudioTrack.getMinBufferSize(RATE,AudioFormat.CHANNEL_OUT_STEREO,AudioFormat.ENCODING_PCM_16BIT));
                output=new AudioTrack.Builder()
                  .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                  .setAudioFormat(new AudioFormat.Builder().setSampleRate(RATE)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
                  .setBufferSizeInBytes(Math.max(min,bufferFrames*4*4))
                  .setTransferMode(AudioTrack.MODE_STREAM).build();
                output.play();
                short[] block=new short[2048];
                while(alive){
                    if(!playing){Thread.sleep(12);continue;}
                    int frames=Math.max(128,Math.min(1024,bufferFrames));
                    if(block.length!=frames*2)block=new short[frames*2];
                    boolean active=render(block,frames);
                    output.write(block,0,frames*2,AudioTrack.WRITE_BLOCKING);
                    if(!active){playing=false;output.pause();}
                }
            }catch(Exception ignored){} finally {
                if(output!=null){try{output.stop();}catch(Exception ignored){}output.release();output=null;}
            }
        },"Piksom audio");
        thread.setDaemon(true);thread.start();
    }
    void close(){alive=false;playing=false;Thread t=thread;if(t!=null)t.interrupt();}
    private void note(MidiSong s,int i){
        if(MidiSong.velocity(s.data[i])<minVelocity)return;
        int ch=MidiSong.channel(s.data[i]),key=MidiSong.key(s.data[i]),vel=MidiSong.velocity(s.data[i]);
        int prog=MidiSong.program(s.data[i]);
        if(bank!=null){
            for(SampleBank.Region r:bank.regions(prog,ch)){
                if(key<r.lo||key>r.hi||vel<r.velLo||vel>r.velHi)continue;
                if(voices.size()>=maxVoices)voices.remove(0);
                voices.add(new Voice(s,i,bank,r));
            }
        } else {
            if(voices.size()>=maxVoices)voices.remove(0);
            voices.add(new Voice(s,i));
        }
    }
    /** Returns true while song still has events or active voices. */
    synchronized boolean render(short[] out,int frames){
        Arrays.fill(out,(short)0);MidiSong s=song;if(s==null)return false;
        short[] samples=bank==null?null:bank.pcm;
        double inc=1_000_000. * speed/RATE;
        for(int f=0;f<frames;f++){
            long time=(long)clock;
            while(nextIndex<s.count && s.start[nextIndex]<=time)note(s,nextIndex++);
            double l=0,r=0;
            for(int i=voices.size()-1;i>=0;i--){
                Voice v=voices.get(i);
                if(!v.releasing && time>=v.end)v.releasing=true;
                double level;
                if(samples!=null && v.sample!=null){
                    SampleBank.Sample sm=v.sample;
                    int ix=(int)v.position;
                    if(ix<0||ix+1>=sm.end||ix+1>=samples.length){voices.remove(i);continue;}
                    double frac=v.position-ix;
                    level=(samples[ix]+(samples[ix+1]-samples[ix])*frac)/32768.;
                    v.position+=v.step;
                    if((v.region.mode==1 || (v.region.mode==3 && !v.releasing))
                        && sm.loopEnd>sm.loopStart+8 && v.position>=sm.loopEnd)
                        v.position=sm.loopStart+(v.position-sm.loopEnd) % (sm.loopEnd-sm.loopStart);
                } else {
                    double p=v.phase;
                    // Piano-like hammer transient, detuned string beating and non-sinusoidal harmonics.
                    double t=v.age/(double)RATE;
                    level=(Math.sin(p)+.37*Math.sin(2*p+.08)+.20*Math.sin(3*p+.2)
                           +.13*Math.sin(4.02*p)+.09*Math.sin(5.03*p))
                          *(.82+.18*Math.sin(.00091*v.age))*Math.exp(-t*.38)
                          + Math.sin(9.3*p)*.045*Math.exp(-t*45);
                    v.phase+=v.step;
                }
                double attack=Math.min(1.,v.age/(double)Math.max(1,(int)((v.region==null?.004:v.region.attack)*RATE)));
                double amp=level*v.volume*attack*v.releaseLevel;
                l+=amp*v.left;r+=amp*v.right;
                v.age++;
                if(v.releasing){v.releaseLevel*=v.releaseStep;if(v.releaseLevel<.00012){voices.remove(i);continue;}}
            }
            double gain=Math.max(0,Math.min(1,volume/100.));
            out[f*2]=(short)(32767*Math.tanh(l*gain*1.15));
            out[f*2+1]=(short)(32767*Math.tanh(r*gain*1.15));
            clock+=inc;
        }
        positionUs=(long)clock;
        return clock<s.duration || !voices.isEmpty();
    }
    synchronized void renderAtStart(MidiSong s){load(s);speed=1;}
    static void wavHeader(java.io.OutputStream stream,long frames)throws java.io.IOException{
        long size=Math.min(0xFFFFFFFFL,frames*4),riff=Math.min(0xFFFFFFFFL,size+36);
        java.io.DataOutputStream d=new java.io.DataOutputStream(stream);
        d.writeBytes("RIFF");le32(d,(int)riff);d.writeBytes("WAVEfmt ");
        le32(d,16);le16(d,1);le16(d,2);le32(d,RATE);le32(d,RATE*4);le16(d,4);le16(d,16);
        d.writeBytes("data");le32(d,(int)size);
    }
    static void le16(java.io.DataOutputStream d,int n)throws java.io.IOException{d.writeByte(n);d.writeByte(n>>8);}
    static void le32(java.io.DataOutputStream d,int n)throws java.io.IOException{d.writeByte(n);d.writeByte(n>>8);d.writeByte(n>>16);d.writeByte(n>>24);}
}
