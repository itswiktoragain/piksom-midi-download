package dev.piksom.mobile;

import android.content.*;
import android.graphics.*;
import android.view.*;
import java.util.*;

/** Hardware accelerated Android canvas player. Every visible note contributes to a batch. */
final class RollView extends View {
    static final int[] COLORS={0xFFE26780,0xFF58BDAA,0xFFEBB647,0xFF74A2EA,0xFFAF83DD,0xFFFF9C58,
      0xFF6DBFA1,0xFFD575AE,0xFFB4B349,0xFF6DCECF,0xFFC47CCC,0xFFEA8667,0xFF53B1E9,0xFFCCAA67,0xFF8CD37A,0xFFD585B2};
    static final class Batch {
        long[] keys=new long[16384];int[] count=new int[16384];int size=0;
        static long mix(long n){n^=n>>>33;n*=0xff51afd7ed558ccdL;n^=n>>>33;n*=0xc4ceb9fe1a85ec53L;return n^(n>>>33);}
        void clear(){Arrays.fill(keys,0);size=0;}
        void add(long k){
            k++;if(size*3>keys.length*2)grow();
            int mask=keys.length-1,i=(int)mix(k)&mask;
            while(keys[i]!=0){if(keys[i]==k){count[i]++;return;}i=(i+1)&mask;}
            keys[i]=k;count[i]=1;size++;
        }
        void grow(){
            long[] oldK=keys;int[] oldC=count;keys=new long[oldK.length*2];count=new int[keys.length];size=0;
            for(int i=0;i<oldK.length;i++)if(oldK[i]!=0){
                long k=oldK[i];int mask=keys.length-1,at=(int)mix(k)&mask;
                while(keys[at]!=0)at=(at+1)&mask;
                keys[at]=k;count[at]=oldC[i];size++;
            }
        }
    }
    final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    final Path path=new Path();
    final Batch batch=new Batch();
    final int[] pressed=new int[128];
    MidiSong song;
    MidiAudio audio;
    boolean dark=true,threeD=false,showAll=false,velocityColors=false;
    float yaw=.10f,pitch=.35f,depth=.28f,zoom=1.0f;
    float fallSeconds=5;
    float keyHeight=116;
    int whiteCount,minKey,maxKey;
    float whiteWidth;
    RollView(Context context){super(context);/* Use default GPU compositing: forced full-screen hardware layers crashed or exhausted memory on some Android GPU drivers. */}
    void connect(MidiSong s,MidiAudio a){song=s;audio=a;invalidate();}
    void options(boolean darkMode,boolean view3d,boolean all,boolean vel,double fall,
                 float cameraYaw,float cameraPitch,float cameraDepth,float cameraZoom){
        dark=darkMode;threeD=view3d;showAll=all;velocityColors=vel;
        fallSeconds=(float)Math.max(.25,Math.min(15,fall));
        yaw=cameraYaw;pitch=cameraPitch;depth=cameraDepth;zoom=cameraZoom;invalidate();
    }
    static boolean black(int key){switch(key%12){case 1:case 3:case 6:case 8:case 10:return true;default:return false;}}
    private void geometry(float width){
        minKey=showAll?0:21;maxKey=showAll?127:108;
        whiteCount=0;for(int k=minKey;k<=maxKey;k++)if(!black(k))whiteCount++;
        whiteWidth=width/whiteCount;
    }
    private float xFor(int key){
        int n=0;for(int k=minKey;k<key;k++)if(!black(k))n++;
        return (black(key)?n-.29f:n)*whiteWidth;
    }
    private float widthFor(int key){return whiteWidth*(black(key)?.58f:1.0f);}
    private void color(int c){paint.setColor(c);paint.setStyle(Paint.Style.FILL);paint.setStrokeWidth(1);}
    private static int shaded(int c,boolean shortNote,int duplicate){
        double mult=shortNote?.55:1.;
        if(duplicate>1)mult=Math.min(1.22,mult+.09*Math.log(duplicate+1));
        int r=Math.min(255,(int)(((c>>16)&255)*mult));
        int g=Math.min(255,(int)(((c>>8)&255)*mult));
        int b=Math.min(255,(int)((c&255)*mult));
        return Color.rgb(r,g,b);
    }
    private void quad(Canvas canvas,float x1,float x2,float yTop,float yBottom,float rollHeight){
        float[] a=project(x1,yTop,rollHeight),b=project(x2,yTop,rollHeight);
        float[] c=project(x2,yBottom,rollHeight),d=project(x1,yBottom,rollHeight);
        path.reset();path.moveTo(a[0],a[1]);path.lineTo(b[0],b[1]);path.lineTo(c[0],c[1]);path.lineTo(d[0],d[1]);path.close();
        canvas.drawPath(path,paint);
    }
    private float[] project(float x,float y,float h){
        float z=Math.max(0,Math.min(1,1-y/Math.max(1,h)));
        float horizon=(float)(1-depth*z);
        float xx=getWidth()/2f+(x-getWidth()/2f)*horizon*zoom+yaw*z*getWidth()*.27f;
        float yy=h-(h-y)*(1-pitch*.55f);
        return new float[]{xx,yy};
    }
    @Override protected void onDraw(Canvas c){
        super.onDraw(c);
        int W=getWidth(),H=getHeight();if(W<16||H<16)return;
        keyHeight=Math.max(76,Math.min(144,H*.2f));
        float rollH=H-keyHeight;
        geometry(W);
        color(dark?0xFF0B111B:0xFFF3F5F8);c.drawRect(0,0,W,rollH,paint);
        color(dark?0xFF1F2939:0xFFD9DEE7);
        paint.setStrokeWidth(1);
        for(int k=minKey;k<=maxKey;k++)if(!black(k)){
            float x=xFor(k);c.drawLine(x,0,x,rollH,paint);
        }
        for(int k=1;k<=8;k++)c.drawLine(0,rollH*k/8f,W,rollH*k/8f,paint);
        Arrays.fill(pressed,-1);
        MidiSong s=song;
        if(s!=null && audio!=null){
            long time=audio.positionUs,fall=(long)(Math.max(.25,fallSeconds)*1_000_000);
            int first=s.startIndex(time),last=s.lastStartIndex(time+fall);
            batch.clear();
            for(int i=first;i<last;i++){
                long on=s.start[i],off=s.end[i];
                if(off<=time)continue;
                int key=MidiSong.key(s.data[i]);if(key<minKey||key>maxKey)continue;
                int group=velocityColors?(MidiSong.velocity(s.data[i])>>>3):((s.track[i]&65535)%16);
                if(on<=time && time<off)pressed[key]=COLORS[group];
                float px=rollH/(float)fall;
                int top=Math.max(0,Math.min((int)rollH,(int)(rollH-(off-time)*px)));
                int bottom=Math.max(0,Math.min((int)rollH,(int)(rollH-(on-time)*px)));
                if(bottom<=top)bottom=Math.min((int)rollH,top+2);
                if(bottom<=top)continue;
                int shortFlag=(off-on)<125000?1:0;
                long keyCode=((long)key<<48)|((long)group<<44)|((long)top<<22)|((long)bottom<<6)|((long)shortFlag<<5);
                batch.add(keyCode);
            }
            for(int i=0;i<batch.keys.length;i++){
                if(batch.keys[i]==0)continue;
                long b=batch.keys[i]-1;
                int key=(int)(b>>>48)&127,group=(int)(b>>>44)&15;
                int top=(int)(b>>>22)&65535,bottom=(int)(b>>>6)&65535;
                boolean shortNote=((b>>>5)&1)!=0;
                color(shaded(COLORS[group],shortNote,batch.count[i]));
                float x=xFor(key),width=widthFor(key);
                if(threeD)quad(c,x,x+width,top,bottom,rollH);
                else c.drawRect(x,top,x+width,bottom,paint);
            }
        }
        // Physical key geometry: white keys first, then raised and narrower black keys.
        color(dark?0xFF141A22:0xFFB7BCC6);c.drawRect(0,rollH,W,H,paint);
        for(int k=minKey;k<=maxKey;k++){
            if(black(k))continue;
            float x=xFor(k),w=whiteWidth;
            color(pressed[k]>=0?pressed[k]:(dark?0xFFE9EBF0:0xFFFDFDFD));
            c.drawRoundRect(x+1,rollH+2,x+w-1,H-2,2,2,paint);
            color(dark?0xFF525969:0xFFADB4C1);
            c.drawRect(x+w-1,rollH+4,x+w,H-4,paint);
            if(k%12==0){
                paint.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
                paint.setTextSize(Math.max(8,w*.42f));color(dark?0xFF686F7D:0xFF7D8490);
                c.drawText("C"+(k/12-1),x+3,H-9,paint);
            }
        }
        for(int k=minKey;k<=maxKey;k++){
            if(!black(k))continue;
            float x=xFor(k),w=widthFor(k);
            color(pressed[k]>=0?pressed[k]:(dark?0xFF06080D:0xFF1B2028));
            c.drawRoundRect(x,rollH+1,x+w,rollH+keyHeight*.64f,2,2,paint);
            color(pressed[k]>=0?0x55FFFFFF:0xFF39404B);
            c.drawRect(x+2,rollH+3,x+w-2,rollH+7,paint);
        }
        color(0xFFE44A67);c.drawRect(0,rollH-2,W,rollH+1,paint);
        if(s==null){
            color(dark?0xFF768397:0xFF687282);
            paint.setTextAlign(Paint.Align.CENTER);paint.setTextSize(16);
            c.drawText("Open a MIDI file with the folder button",W/2f,rollH/2f,paint);
            paint.setTextAlign(Paint.Align.LEFT);
        }
        if(audio!=null&&audio.playing)postInvalidateDelayed(32);
    }
}
