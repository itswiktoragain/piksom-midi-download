package dev.piksom.mobile;

import android.content.Context;
import android.graphics.*;
import android.view.*;
import java.util.*;

/**
 * Native screen-resolution MIDI compositor.
 * Each visible note contributes its full duration and color via a difference
 * array. No note sampling, no frame-shape cap, no accidental pitch occlusion.
 * Separate pitch lanes prevent the key alignment / z-overlap in ms11-ms12.
 */
final class RollView extends View {
    static final int SCARLET=0xffe44b69;
    static final int[] COLORS={
        0xffe26780,0xff58bdaa,0xffebb647,0xff74a2ea,
        0xffaf83dd,0xffff9c58,0xff6dbfa1,0xffd575ae,
        0xffb4b349,0xff6dcecf,0xffc47ccc,0xffea8667,
        0xff53b1e9,0xffccaa67,0xff8cd37a,0xffd585b2
    };
    private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path=new Path();
    private final int[] pressed=new int[128];
    private final long[] lastPress=new long[128];
    private final int[] left=new int[128],right=new int[128],noteLeft=new int[128],noteRight=new int[128];
    private final float[] xLeft=new float[128],xRight=new float[128];
    private long[] deltaR=new long[0],deltaG=new long[0],deltaB=new long[0];
    private int[] deltaCount=new int[0],rowColors=new int[0],pixelBuffer=new int[0];
    private Bitmap bitmap;
    private int bufferHeight=-1,bufferWidth=-1,stride;
    private MidiSong song;
    private MidiAudio audio;
    boolean dark=true,threeD=false,showAll=false,velocityColors=false;
    float yaw=.10f,pitch=.35f,depth=.28f,zoom=1.0f;
    float fallSeconds=5;
    private int rangeLo=21,rangeHi=108,span=60,low=36,high=95,whiteCount;
    private float whiteWidth;
    private int keyboardHeight;
    private float touchX, pinchStartDistance;
    private int pinchStartSpan,panStartLow;
    private boolean pinching;
    private final ArrayList<Bar> bars=new ArrayList<>(1024);

    RollView(Context context){
        super(context);
        setFocusable(true);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        setContentDescription("Piksom MIDI piano-roll visualizer. Swipe horizontally to move through pitches, pinch to zoom.");
    }
    void connect(MidiSong s,MidiAudio a){song=s;audio=a;postInvalidate();}
    void options(boolean darkMode,boolean view3d,boolean all,boolean vel,double fall,
                 float cameraYaw,float cameraPitch,float cameraDepth,float cameraZoom){
        boolean rangeChanged=showAll!=all;
        dark=darkMode;threeD=view3d;showAll=all;velocityColors=vel;
        fallSeconds=(float)Math.max(.25,Math.min(30,fall));
        yaw=cameraYaw;pitch=cameraPitch;depth=cameraDepth;zoom=cameraZoom;
        rangeLo=showAll?0:21;rangeHi=showAll?127:108;
        if(rangeChanged) {span=Math.min(60,rangeHi-rangeLo+1);low=Math.max(rangeLo,(rangeLo+rangeHi-span+1)/2);}
        clampRange();postInvalidate();
    }
    private void clampRange(){
        span=Math.max(16,Math.min(rangeHi-rangeLo+1,span));
        low=Math.max(rangeLo,Math.min(rangeHi-span+1,low));
        high=low+span-1;
    }
    void fitRange(){span=rangeHi-rangeLo+1;low=rangeLo;clampRange();invalidate();}
    void resetZoom(){span=Math.min(60,rangeHi-rangeLo+1);low=(rangeLo+rangeHi-span+1)/2;clampRange();invalidate();}
    boolean isFit(){return span==rangeHi-rangeLo+1;}
    static boolean black(int key){
        switch(Math.floorMod(key,12)){
            case 1:case 3:case 6:case 8:case 10:return true;
            default:return false;
        }
    }
    private void geometry(int width){
        whiteCount=0;
        for(int k=low;k<=high;k++)if(!black(k))whiteCount++;
        whiteWidth=width/(float)Math.max(1,whiteCount);
        int white=0;
        for(int k=low;k<=high;k++){
            if(!black(k)){
                left[k]=Math.round(white*whiteWidth);
                right[k]=Math.round((white+1)*whiteWidth);
                white++;
            } else {
                int center=Math.round(white*whiteWidth),w=Math.max(2,Math.round(whiteWidth*.61f));
                left[k]=center-w/2;right[k]=left[k]+w;
            }
            left[k]=Math.max(0,Math.min(width,left[k]));
            right[k]=Math.max(left[k]+1,Math.min(width,right[k]));
            xLeft[k]=left[k];xRight[k]=right[k];
        }
        // Every MIDI pitch gets its own disjoint display lane.
        noteLeft[low]=0;
        for(int k=low;k<high;k++){
            int center1=(left[k]+right[k])/2,center2=(left[k+1]+right[k+1])/2;
            int seam=Math.max(noteLeft[k]+1,Math.min(width,(center1+center2+1)/2));
            noteRight[k]=seam;noteLeft[k+1]=seam;
        }
        noteRight[high]=width;
    }
    private void buffers(int width,int height){
        if(width==bufferWidth&&height==bufferHeight)return;
        bufferWidth=width;bufferHeight=height;stride=height+1;
        int n=128*stride;
        deltaR=new long[n];deltaG=new long[n];deltaB=new long[n];
        deltaCount=new int[n];
        rowColors=new int[128*height];
        pixelBuffer=new int[width*height];
        if(bitmap!=null){bitmap.recycle();}
        bitmap=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);
    }
    private static int shaded(int color,long micros){
        double seconds=Math.max(0,micros/1e6);
        double factor=.42+.58*Math.sqrt(Math.min(1.,seconds/.55));
        return Color.rgb((int)(((color>>>16)&255)*factor),
                         (int)(((color>>>8)&255)*factor),
                         (int)((color&255)*factor));
    }
    private void accumulate(int key,int y0,int y1,int rgb,int amount){
        int a=key*stride+y0,b=key*stride+y1;
        deltaCount[a]+=amount;deltaCount[b]-=amount;
        int r=(rgb>>>16)&255,g=(rgb>>>8)&255,blue=rgb&255;
        deltaR[a]+=(long)r*amount;deltaR[b]-=(long)r*amount;
        deltaG[a]+=(long)g*amount;deltaG[b]-=(long)g*amount;
        deltaB[a]+=(long)blue*amount;deltaB[b]-=(long)blue*amount;
    }
    /** Compute the exact screen projection of every visible MIDI note. */
    private void accumulateNotes(int height){
        Arrays.fill(deltaCount,0);
        Arrays.fill(deltaR,0);Arrays.fill(deltaG,0);Arrays.fill(deltaB,0);
        Arrays.fill(pressed,-1);Arrays.fill(lastPress,Long.MIN_VALUE);
        MidiSong s=song;
        if(s==null||audio==null)return;
        long now=audio.positionUs;
        long fall=Math.max(1,(long)(fallSeconds*1_000_000L));
        int first=s.visualStartIndex(now),last=s.visualLastStartIndex(now+fall);
        for(int i=first;i<last;i++){
            long start=s.visualStart(i),end=s.visualEnd(i);
            if(end<=now)continue;
            int data=s.visualData(i),key=MidiSong.key(data);
            if(key<low||key>high)continue;
            int group=velocityColors?MidiSong.velocity(data)>>>3:s.visualTrack(i)%16;
            int base=COLORS[group&15];
            if(start<=now&&end>now&&start>=lastPress[key]){
                lastPress[key]=start;pressed[key]=base;
            }
            int color=shaded(base,end-start);
            double scale=height/(double)fall;
            int top=(int)Math.floor(height-(end-now)*scale);
            int bottom=(int)Math.ceil(height-(start-now)*scale);
            if(top<0)top=0;if(top>height)top=height;
            if(bottom<0)bottom=0;if(bottom>height)bottom=height;
            if(bottom<=top)bottom=Math.min(height,top+1);
            if(bottom<=top)continue;
            accumulate(key,top,bottom,color,s.visualMultiplicity(i));
        }
    }
    /** O(128 * visible screen height) regardless of Black MIDI overlap density. */
    private void composite(int width,int height){
        Arrays.fill(pixelBuffer,0);
        Arrays.fill(rowColors,0);
        for(int key=low;key<=high;key++){
            int x0=Math.max(0,Math.min(width,noteLeft[key]));
            int x1=Math.max(x0,Math.min(width,noteRight[key]));
            if(x1<=x0)continue;
            int offset=key*stride;
            int count=0;long r=0,g=0,b=0;
            for(int y=0;y<height;y++){
                int at=offset+y;
                count+=deltaCount[at];
                r+=deltaR[at];g+=deltaG[at];b+=deltaB[at];
                if(count<=0)continue;
                int boost=Math.min(18,Math.max(0,32-Integer.numberOfLeadingZeros(count))*2);
                int cr=Math.min(255,(int)(r/count)+boost);
                int cg=Math.min(255,(int)(g/count)+boost);
                int cb=Math.min(255,(int)(b/count)+boost);
                int color=Color.rgb(cr,cg,cb);
                rowColors[key*height+y]=color;
                Arrays.fill(pixelBuffer,y*width+x0,y*width+x1,color);
            }
        }
        bitmap.setPixels(pixelBuffer,0,width,0,0,width,height);
    }
    private void fill(int color){p.setColor(color);p.setStyle(Paint.Style.FILL);p.setStrokeWidth(1);}
    private void line(int color,float width){p.setColor(color);p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(width);}

    private void drawFlat(Canvas c,int w,int h,int floor){
        fill(dark?0xff0a1018:0xfff1f3f6);c.drawRect(0,0,w,floor,p);
        for(int k=low;k<=high;k++)if(!black(k)){
            line(k%12==0?(dark?0xff263141:0xffcfd5dc):(dark?0xff172332:0xffe1e5eb),1);
            c.drawLine(left[k],0,left[k],floor,p);
        }
        for(int step=1;step<=8;step++){
            line(dark?0xff1a2532:0xffdfe3e9,1);
            float y=floor*step/8f;c.drawLine(0,y,w,y,p);
        }
        p.setStyle(Paint.Style.FILL);
        if(bitmap!=null)c.drawBitmap(bitmap,0,0,p);
        drawKeyboard(c,w,h,floor);
    }
    private void drawKeyboard(Canvas c,int w,int h,int floor){
        int kh=h-floor;
        fill(dark?0xff171e27:0xffc7ccd5);
        c.drawRect(0,floor,w,h,p);
        for(int key=low;key<=high;key++)if(!black(key)){
            float x0=left[key],x1=right[key];
            int color=pressed[key]>=0?pressed[key]:(dark?0xffe2e8ef:0xfffafcff);
            fill(color);
            c.drawRoundRect(x0+.6f,floor+1,x1-.8f,h-1,2.4f,2.4f,p);
            fill(pressed[key]>=0?0x66ffffff:(dark?0xff6a7480:0xffb6bec7));
            c.drawRect(x1-1,floor+2,x1,h-2,p);
            if(key%12==0&&x1-x0>11){
                p.setTextSize(Math.max(8,Math.min(13,(x1-x0)*.45f)));
                p.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
                fill(pressed[key]>=0?0xeeffffff:0xff7c8490);
                c.drawText("C"+(key/12-1),x0+2,h-9,p);
            }
        }
        for(int key=low;key<=high;key++)if(black(key)){
            float x0=left[key],x1=right[key],bh=kh*.63f;
            fill(pressed[key]>=0?pressed[key]:0xff13171e);
            c.drawRoundRect(x0,floor+1,x1,floor+bh,2.4f,2.4f,p);
            if(x1-x0>=4){
                fill(pressed[key]>=0?0x66ffffff:0xff353e49);
                c.drawRect(x0+1,floor+2,x1-1,floor+5,p);
            }
        }
        fill(SCARLET);
        c.drawRect(0,floor-2,w,floor+1,p);
    }

    /** 3D color bins merge all contributing pixels; no source note is dropped. */
    private static final class Bar {
        double x0,x1,y0,y1,z0,z1,depth;
        int color;
    }
    private static int blend(int colorA,int colorB){
        return Color.rgb((((colorA>>>16)&255)+((colorB>>>16)&255))/2,
                         (((colorA>>>8)&255)+((colorB>>>8)&255))/2,
                         ((colorA&255)+(colorB&255))/2);
    }
    private void draw3d(Canvas c,int w,int h,int floor,long timeUs){
        fill(Color.BLACK);c.drawRect(0,0,w,h,p);
        float spanWorld=3.0f;
        double orbit=yaw*1.2 + timeUs/1e6*.28;
        double elevation=.30+pitch*.85;
        double scale=Math.min(w*1.42,h*.98)*zoom;
        double cx=w*.50,cy=h*.81;

        bars.clear();
        // Fixed 72 slices: every note contributes before the visual 3D texture is downscaled.
        final int steps=Math.min(72,Math.max(24,floor/5));
        for(int key=low;key<=high;key++){
            double x0=spanWorld*(noteLeft[key]/(double)w-.5);
            double x1=spanWorld*(noteRight[key]/(double)w-.5);
            int row=key*floor;
            int currentColor=0,fromStep=-1;
            for(int step=0;step<=steps;step++){
                int color=0;
                if(step<steps){
                    long rr=0,gg=0,bb=0,co=0;
                    int from=step*floor/steps,to=(step+1)*floor/steps;
                    for(int y=from;y<to;y++){
                        int rgb=rowColors[row+y];
                        if(rgb==0)continue;
                        rr+=(rgb>>>16)&255;gg+=(rgb>>>8)&255;bb+=rgb&255;co++;
                    }
                    if(co>0)color=Color.rgb((int)(rr/co),(int)(gg/co),(int)(bb/co));
                }
                // Neighboring bins with similar average colors become continuous bars.
                boolean similar=currentColor!=0&&color!=0&&colorDistance(currentColor,color)<28;
                if(fromStep>=0&&(step==steps||color==0||!similar)){
                    double yTop=3.0-(fromStep/(double)steps)*3.0;
                    double yBottom=3.0-(step/(double)steps)*3.0;
                    Bar bar=new Bar();
                    bar.x0=x0;bar.x1=x1;bar.y0=yBottom;bar.y1=yTop;
                    bar.z0=.08;bar.z1=.14;
                    bar.color=currentColor;
                    bar.depth=(x0+x1)*.5*Math.sin(orbit)+bar.z0*Math.cos(orbit);
                    bars.add(bar);
                    fromStep=-1;
                }
                if(color!=0&&fromStep<0){fromStep=step;currentColor=color;}
                else if(similar)currentColor=blend(currentColor,color);
            }
        }
        // Back-to-front painter order prevents co-planar faces from flickering.
        bars.sort((a,b)->Double.compare(b.depth,a.depth));
        // Piano keyboard is a separate foreground plane, not at the same z-depth as note bars.
        draw3dKeyboard(c,w,h,orbit,elevation,scale,cx,cy,spanWorld);
        for(Bar b:bars)drawPrism(c,b,orbit,elevation,scale,cx,cy);
    }
    private static int colorDistance(int a,int b){
        return Math.abs(((a>>>16)&255)-((b>>>16)&255))
             +Math.abs(((a>>>8)&255)-((b>>>8)&255))
             +Math.abs((a&255)-(b&255));
    }
    private void draw3dKeyboard(Canvas c,int w,int h,double orbit,double elevation,double scale,
                                double cx,double cy,double worldWidth){
        // White and black piano keys drawn with distinct heights and depth. No z-fighting.
        for(int k=low;k<=high;k++)if(!black(k)){
            double x0=worldWidth*(left[k]/(double)w-.5);
            double x1=worldWidth*(right[k]/(double)w-.5);
            int color=pressed[k]>=0?pressed[k]:0xfff3f4f6;
            polygon(c,orbit,elevation,scale,cx,cy,
                new double[][]{{x0,-.04,.01},{x1,-.04,.01},{x1,-.04,.36},{x0,-.04,.36}},color);
            polygon(c,orbit,elevation,scale,cx,cy,
                new double[][]{{x0,-.04,.36},{x1,-.04,.36},{x1,-.15,.36},{x0,-.15,.36}},0xffb0b6c0);
        }
        for(int k=low;k<=high;k++)if(black(k)){
            double x0=worldWidth*(left[k]/(double)w-.5);
            double x1=worldWidth*(right[k]/(double)w-.5);
            int color=pressed[k]>=0?pressed[k]:0xff171b22;
            polygon(c,orbit,elevation,scale,cx,cy,
                new double[][]{{x0,.01,.10},{x1,.01,.10},{x1,.01,.33},{x0,.01,.33}},color);
        }
    }
    private void drawPrism(Canvas c,Bar b,double orbit,double elevation,double scale,double cx,double cy){
        int face=b.color,side=shade(face,.68),top=shade(face,1.15);
        polygon(c,orbit,elevation,scale,cx,cy,
            new double[][]{{b.x0,b.y0,b.z0},{b.x1,b.y0,b.z0},{b.x1,b.y1,b.z0},{b.x0,b.y1,b.z0}},face);
        polygon(c,orbit,elevation,scale,cx,cy,
            new double[][]{{b.x1,b.y0,b.z0},{b.x1,b.y0,b.z1},{b.x1,b.y1,b.z1},{b.x1,b.y1,b.z0}},side);
        polygon(c,orbit,elevation,scale,cx,cy,
            new double[][]{{b.x0,b.y1,b.z0},{b.x1,b.y1,b.z0},{b.x1,b.y1,b.z1},{b.x0,b.y1,b.z1}},top);
    }
    private static int shade(int c,double mult){
        return Color.rgb((int)Math.min(255,((c>>>16)&255)*mult),
                         (int)Math.min(255,((c>>>8)&255)*mult),
                         (int)Math.min(255,(c&255)*mult));
    }
    private void polygon(Canvas c,double orbit,double elev,double scale,double cx,double cy,
                         double[][] world,int color){
        path.reset();
        for(int i=0;i<world.length;i++){
            double x=world[i][0],y=world[i][1],z=world[i][2];
            double xr=x*Math.cos(orbit)-z*Math.sin(orbit);
            double zr=x*Math.sin(orbit)+z*Math.cos(orbit);
            double yr=y*Math.cos(elev)-zr*Math.sin(elev);
            double depth=y*Math.sin(elev)+zr*Math.cos(elev);
            double perspective=scale/(4.+Math.max(-2.,depth));
            float xx=(float)(cx+xr*perspective),yy=(float)(cy-yr*perspective);
            if(i==0)path.moveTo(xx,yy);else path.lineTo(xx,yy);
        }
        path.close();fill(color);c.drawPath(path,p);
    }

    @Override protected void onDraw(Canvas c){
        super.onDraw(c);
        int w=getWidth(),h=getHeight();
        if(w<=8||h<=8)return;
        keyboardHeight=Math.max(64,Math.min(142,Math.round(h*.16f)));
        int floor=h-keyboardHeight;
        geometry(w);buffers(w,floor);
        accumulateNotes(floor);
        composite(w,floor);
        if(threeD)draw3d(c,w,h,floor,audio==null?0:audio.positionUs);
        else drawFlat(c,w,h,floor);
        if(audio!=null&&audio.playing)postInvalidateDelayed(33);
    }
    @Override public boolean onTouchEvent(MotionEvent event){
        switch(event.getActionMasked()){
            case MotionEvent.ACTION_DOWN:
                touchX=event.getX();pinching=false;
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
                if(event.getPointerCount()>=2){
                    pinchStartDistance=Math.abs(event.getX(0)-event.getX(1));
                    if(pinchStartDistance<1)pinchStartDistance=1;
                    pinchStartSpan=span;panStartLow=low;pinching=true;
                }
                return true;
            case MotionEvent.ACTION_MOVE:
                if(pinching&&event.getPointerCount()>=2){
                    float distance=Math.abs(event.getX(0)-event.getX(1));
                    span=Math.max(16,Math.min(rangeHi-rangeLo+1,Math.round(pinchStartSpan*pinchStartDistance/Math.max(10,distance))));
                    low=panStartLow+(pinchStartSpan-span)/2;
                    clampRange();invalidate();
                } else if(!pinching){
                    float dx=event.getX()-touchX;
                    int keys=Math.round(-dx/Math.max(3,whiteWidth*.72f));
                    if(keys!=0){low+=keys;clampRange();touchX=event.getX();invalidate();}
                }
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                pinching=false;performClick();return true;
            case MotionEvent.ACTION_POINTER_UP:
                pinching=false;return true;
        }
        return true;
    }
    @Override public boolean performClick(){super.performClick();return true;}
}
