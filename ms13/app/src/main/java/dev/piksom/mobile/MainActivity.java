package dev.piksom.mobile;

import android.app.*;
import android.os.*;
import android.content.*;
import android.database.Cursor;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;

/** Native Android activity, controls, settings, MIDI SAF picker and export. */
public final class MainActivity extends Activity {
    static final int SCARLET=0xFFE44B69;
    static final int OPEN=40,PNG=41,WAV=42;
    final Handler handler=new Handler(Looper.getMainLooper());
    LinearLayout root,toolbar,footer;
    RollView roll;
    MidiAudio audio;
    SampleBank soundbank;
    MidiSong song;
    SeekBar timeline;
    TextView clock,details,fileLabel,viewLabel,speedLabel;
    ProgressBar loadingSpinner;
    volatile boolean loadingMidi=false;
    PlayButton playButton;
    boolean dark=true,threeD=false,allKeys=false,velColors=false,sliderBusy=false;
    float fall=5,yaw=.10f,pitch=.35f,depth=.28f,zoom=1;
    int minVelocity=8,voices=160,barrel=512,volume=85;
    double speed=1;
    private final Runnable updater=new Runnable(){
        @Override public void run(){
            try {
                if(song!=null && audio!=null){
                    if(!sliderBusy && timeline!=null){
                        int value=(int)Math.min(10000,Math.max(0,audio.positionUs*10000L/Math.max(1,song.duration)));
                        timeline.setProgress(value);
                    }
                    if(clock!=null)clock.setText(format(audio.positionUs)+" / "+format(song.duration));
                    if(playButton!=null)playButton.invalidate();
                    if(roll!=null && !audio.playing)roll.invalidate();
                }
            }finally{handler.postDelayed(this,100);}
        }
    };
    static String format(long us){
        long s=Math.max(0,us/1_000_000);return String.format(java.util.Locale.US,"%02d:%02d:%02d",s/3600,(s/60)%60,s%60);
    }
    static int dp(Context c,float v){return (int)(v*c.getResources().getDisplayMetrics().density+.5f);}
    int bg(){return dark?0xFF111722:0xFFF5F6F9;}
    int panel(){return dark?0xFF1B2330:0xFFFFFFFF;}
    int fg(){return dark?0xFFF2F4F8:0xFF1F2530;}
    int muted(){return dark?0xFF98A4B5:0xFF667182;}
    GradientDrawable rounded(int color,float radius){
        GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(this,radius));return d;
    }
    // Load the native UI before decoding a large SoundFont. Decoding at launch
    // caused avoidable memory pressure on devices with smaller Java heaps.
    private volatile boolean loadingSoundbank=false;
    @Override public void onCreate(Bundle b){
        super.onCreate(b);
        getWindow().setStatusBarColor(0xFF10141E);
        getWindow().setNavigationBarColor(0xFF10141E);
        audio=new MidiAudio(null);
        render();
        handler.post(updater);
    }
    private void ensureSoundbank(){
        if(soundbank!=null || loadingSoundbank || isFinishing() || isDestroyed())return;
        loadingSoundbank=true;
        new Thread(()->{
            try{
                SampleBank bank=SampleBank.bundled(getAssets());
                runOnUiThread(()->{
                    loadingSoundbank=false;
                    if(isFinishing() || isDestroyed())return;
                    soundbank=bank;
                    MidiAudio old=audio;
                    if(old==null)return;
                    boolean wasPlaying=old.playing;
                    long at=old.positionUs;
                    old.pause();
                    old.close();
                    MidiAudio next=new MidiAudio(bank);
                    audio=next;
                    configureAudio();
                    if(song!=null){next.load(song);next.seek(at);if(wasPlaying)next.play();}
                    if(roll!=null)roll.connect(song,next);
                });
            }catch(Throwable failure){
                android.util.Log.e("Piksom","Sampled synth unavailable: falling back to Piksom synthesis",failure);
                runOnUiThread(()->loadingSoundbank=false);
            }
        },"Piksom SoundFont decoder").start();
    }
    private void configureAudio(){
        if(audio==null)return;
        audio.minVelocity=minVelocity;audio.maxVoices=voices;audio.bufferFrames=barrel;
        audio.volume=volume;audio.speed=speed;
    }
    private void configureRoll(){
        if(roll!=null)roll.options(dark,threeD,allKeys,velColors,fall,yaw,pitch,depth,zoom);
    }
    private void render(){
        getWindow().setStatusBarColor(dark?0xff0c1017:0xffe6e9ee);
        getWindow().setNavigationBarColor(dark?0xff0c1017:0xffe6e9ee);
        getWindow().getDecorView().setSystemUiVisibility(
            dark?0:(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR|View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR));
        root=new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(bg());
        setContentView(root);

        // Circular, vector-drawn native controls; no giant header or browser UI.
        toolbar=new LinearLayout(this);
        toolbar.setOrientation(LinearLayout.HORIZONTAL);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        toolbar.setPadding(dp(this,12),dp(this,4),dp(this,12),dp(this,4));
        toolbar.setBackgroundColor(bg());
        IconButton open=new IconButton(this,IconButton.FOLDER,()->pickMidi());
        toolbar.addView(open,new LinearLayout.LayoutParams(dp(this,46),dp(this,46)));
        LinearLayout.LayoutParams gap=new LinearLayout.LayoutParams(dp(this,8),1);
        loadingSpinner=new ProgressBar(this,null,android.R.attr.progressBarStyleSmall);
        loadingSpinner.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(SCARLET));
        loadingSpinner.setVisibility(loadingMidi?View.VISIBLE:View.GONE);
        LinearLayout.LayoutParams spinnerLayout=new LinearLayout.LayoutParams(dp(this,26),dp(this,26));
        spinnerLayout.leftMargin=dp(this,12);
        toolbar.addView(loadingSpinner,spinnerLayout);
        View space=new View(this);
        toolbar.addView(space,new LinearLayout.LayoutParams(0,1,1f));
        IconButton zoomButton=new IconButton(this,IconButton.ZOOM,()->{
            if(roll==null)return;
            if(roll.isFit())roll.resetZoom();else roll.fitRange();
        });
        toolbar.addView(zoomButton,new LinearLayout.LayoutParams(dp(this,46),dp(this,46)));
        IconButton viewButton=new IconButton(this,IconButton.VIEW3D,()->{
            threeD=!threeD;
            configureRoll();
            if(viewLabel!=null)viewLabel.setText(threeD?"3D VIEW":"2D VIEW");
        });
        LinearLayout.LayoutParams actionGap=new LinearLayout.LayoutParams(dp(this,46),dp(this,46));
        actionGap.leftMargin=dp(this,6);
        toolbar.addView(viewButton,actionGap);
        IconButton export=new IconButton(this,IconButton.EXPORT,()->exportOptions());
        LinearLayout.LayoutParams exportGap=new LinearLayout.LayoutParams(dp(this,46),dp(this,46));
        exportGap.leftMargin=dp(this,6);
        toolbar.addView(export,exportGap);
        IconButton settings=new IconButton(this,IconButton.GEAR,()->settings());
        LinearLayout.LayoutParams settingsGap=new LinearLayout.LayoutParams(dp(this,46),dp(this,46));
        settingsGap.leftMargin=dp(this,6);
        toolbar.addView(settings,settingsGap);
        root.addView(toolbar,new LinearLayout.LayoutParams(-1,dp(this,60)));

        roll=new RollView(this);
        roll.connect(song,audio);
        configureRoll();
        roll.setBackground(rounded(dark?0xff0a1018:0xfff1f3f6,14));
        roll.setClipToOutline(true);
        LinearLayout.LayoutParams screen=new LinearLayout.LayoutParams(-1,0,1f);
        screen.setMargins(dp(this,9),dp(this,3),dp(this,9),dp(this,9));
        root.addView(roll,screen);

        // Dedicated transport card, comfortably tappable in portrait mode.
        footer=new LinearLayout(this);
        footer.setOrientation(LinearLayout.VERTICAL);
        footer.setPadding(dp(this,16),dp(this,10),dp(this,16),dp(this,12));
        footer.setBackground(rounded(panel(),18));
        footer.setElevation(dp(this,3));
        LinearLayout.LayoutParams card=new LinearLayout.LayoutParams(-1,dp(this,170));
        card.setMargins(dp(this,9),0,dp(this,9),dp(this,10));
        root.addView(footer,card);

        LinearLayout labels=new LinearLayout(this);
        labels.setOrientation(LinearLayout.HORIZONTAL);
        labels.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout names=new LinearLayout(this);
        names.setOrientation(LinearLayout.VERTICAL);
        fileLabel=new TextView(this);
        fileLabel.setText(song==null?"Piksom":song.name);
        fileLabel.setTextSize(15);
        fileLabel.setTypeface(Typeface.create("sans-serif-medium",Typeface.BOLD));
        fileLabel.setTextColor(fg());
        fileLabel.setSingleLine(true);fileLabel.setEllipsize(android.text.TextUtils.TruncateAt.END);
        names.addView(fileLabel,new LinearLayout.LayoutParams(-1,dp(this,22)));
        details=new TextView(this);
        details.setText(song==null?"Mobile Scarlet · ms13":String.format(java.util.Locale.US,"%,d notes  ·  %d tracks",song.count,song.trackCount));
        details.setTextColor(muted());details.setTextSize(11);
        names.addView(details,new LinearLayout.LayoutParams(-1,dp(this,20)));
        labels.addView(names,new LinearLayout.LayoutParams(0,dp(this,43),1));
        viewLabel=new TextView(this);
        viewLabel.setText(threeD?"3D VIEW":"2D VIEW");
        viewLabel.setTextSize(10);viewLabel.setTypeface(Typeface.create("sans-serif-medium",Typeface.BOLD));
        viewLabel.setTextColor(SCARLET);
        viewLabel.setGravity(Gravity.CENTER);
        viewLabel.setPadding(dp(this,10),0,dp(this,10),0);
        viewLabel.setBackground(rounded(dark?0xff392631:0xffffe7ec,12));
        labels.addView(viewLabel,new LinearLayout.LayoutParams(-2,dp(this,27)));
        footer.addView(labels,new LinearLayout.LayoutParams(-1,dp(this,44)));

        timeline=new SeekBar(this);
        timeline.setMax(10000);
        timeline.setProgressTintList(android.content.res.ColorStateList.valueOf(SCARLET));
        timeline.setThumbTintList(android.content.res.ColorStateList.valueOf(SCARLET));
        timeline.setProgress(song!=null&&audio!=null?(int)(audio.positionUs*10000/Math.max(1,song.duration)):0);
        timeline.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onStartTrackingTouch(SeekBar s){sliderBusy=true;}
            public void onStopTrackingTouch(SeekBar s){
                sliderBusy=false;
                if(audio!=null&&song!=null)audio.seek(song.duration*s.getProgress()/10000L);
            }
            public void onProgressChanged(SeekBar s,int progress,boolean user){
                if(user&&song!=null&&clock!=null)
                    clock.setText(format(song.duration*progress/10000L)+" / "+format(song.duration));
            }
        });
        LinearLayout.LayoutParams seekParams=new LinearLayout.LayoutParams(-1,dp(this,36));
        seekParams.topMargin=dp(this,1);
        footer.addView(timeline,seekParams);

        LinearLayout transport=new LinearLayout(this);
        transport.setOrientation(LinearLayout.HORIZONTAL);
        transport.setGravity(Gravity.CENTER_VERTICAL);
        speedLabel=pill(String.format(java.util.Locale.US,"%.2f×",speed),()->{
            double[] cycle={.5,1.0,1.25,1.5,2.0};
            int next=0;
            for(int i=0;i<cycle.length;i++)if(Math.abs(cycle[i]-speed)<.02){next=(i+1)%cycle.length;break;}
            speed=cycle[next];configureAudio();
            speedLabel.setText(String.format(java.util.Locale.US,"%.2f×",speed));
        });
        transport.addView(speedLabel,new LinearLayout.LayoutParams(0,dp(this,42),1f));
        playButton=new PlayButton(this);
        LinearLayout.LayoutParams playParams=new LinearLayout.LayoutParams(dp(this,64),dp(this,64));
        playParams.leftMargin=dp(this,8);playParams.rightMargin=dp(this,8);
        transport.addView(playButton,playParams);
        clock=new TextView(this);
        clock.setText(song==null?"00:00 / 00:00":format(audio.positionUs)+" / "+format(song.duration));
        clock.setTextColor(fg());clock.setTextSize(11);
        clock.setGravity(Gravity.RIGHT|Gravity.CENTER_VERTICAL);
        clock.setTypeface(Typeface.create("sans-serif-medium",Typeface.BOLD));
        transport.addView(clock,new LinearLayout.LayoutParams(0,dp(this,42),1f));
        footer.addView(transport,new LinearLayout.LayoutParams(-1,dp(this,65)));
    }
    private TextView pill(String value,Runnable action){
        TextView t=new TextView(this);
        t.setText(value);t.setTextColor(fg());
        t.setTextSize(12);
        t.setGravity(Gravity.CENTER);
        t.setTypeface(Typeface.create("sans-serif-medium",Typeface.BOLD));
        t.setBackground(rounded(dark?0xff2a3444:0xffe8ebf0,14));
        t.setOnClickListener(v->action.run());
        return t;
    }
    private void pickMidi(){
        Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT);i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");i.putExtra(Intent.EXTRA_MIME_TYPES,new String[]{"audio/midi","audio/x-midi","application/x-midi","application/octet-stream"});
        startActivityForResult(i,OPEN);
    }
    private void exportOptions(){
        if(song==null){Toast.makeText(this,"Open a MIDI first",Toast.LENGTH_SHORT).show();return;}
        new AlertDialog.Builder(this).setTitle("Export").setItems(new String[]{"PNG frame","WAV audio"},(d,which)->{
            Intent i=new Intent(Intent.ACTION_CREATE_DOCUMENT);i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType(which==0?"image/png":"audio/wav");
            i.putExtra(Intent.EXTRA_TITLE,"Piksom-"+(which==0?"frame.png":"audio.wav"));
            startActivityForResult(i,which==0?PNG:WAV);
        }).setNegativeButton("Cancel",null).show();
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(result!=RESULT_OK||data==null||data.getData()==null)return;
        Uri uri=data.getData();
        if(request==OPEN)load(uri);
        if(request==PNG)savePng(uri);
        if(request==WAV)saveWav(uri);
    }
    private void load(Uri uri){
        String filename="MIDI";try(Cursor c=getContentResolver().query(uri,null,null,null,null)){
            if(c!=null && c.moveToFirst()){
                int i=c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if(i>=0)filename=c.getString(i);
            }
        }catch(Exception ignored){}
        final String name=filename;
        if(loadingMidi){Toast.makeText(this,"Already reading a MIDI",Toast.LENGTH_SHORT).show();return;}
        loadingMidi=true;
        if(loadingSpinner!=null)loadingSpinner.setVisibility(View.VISIBLE);
        Toast.makeText(this,"Loading "+filename,Toast.LENGTH_SHORT).show();
        new Thread(()->{
            try(InputStream in=getContentResolver().openInputStream(uri)){
                if(in==null)throw new IOException("Cannot read MIDI");
                MidiSong loaded=MidiSong.read(in,name,getCacheDir());
                runOnUiThread(()->{
                    MidiSong previous=song;
                    song=loaded;
                    audio.load(song);configureAudio();roll.connect(song,audio);
                    if(previous!=null&&previous!=song)previous.close();
                    if(fileLabel!=null)fileLabel.setText(name);
                    if(details!=null)details.setText(String.format(java.util.Locale.US,"%,d notes  ·  %d tracks",song.count,song.trackCount));
                    timeline.setProgress(0);clock.setText("00:00 / "+format(song.duration));
                    Toast.makeText(this,"Loaded "+song.count+" notes",Toast.LENGTH_SHORT).show();
                    ensureSoundbank();
                });
            }catch(OutOfMemoryError oom){
                android.util.Log.e("Piksom","MIDI import ran out of heap memory",oom);
                System.gc();
                runOnUiThread(()->new AlertDialog.Builder(this).setTitle("MIDI too large for this device")
                    .setMessage("Piksom ran out of available RAM while loading the MIDI. The app is still running; your previous project has been preserved.")
                    .setPositiveButton("OK",null).show());
            }catch(Exception e){runOnUiThread(()->error("MIDI import",e));}
            finally{runOnUiThread(()->{
                loadingMidi=false;
                if(loadingSpinner!=null)loadingSpinner.setVisibility(View.GONE);
            });}
        },"Piksom MIDI loader").start();
    }
    private void savePng(Uri uri){
        try(OutputStream out=getContentResolver().openOutputStream(uri)){
            int width=roll.getWidth(),height=roll.getHeight();
            if(width<=0||height<=0)throw new IOException("Renderer is not ready");
            Bitmap bmp=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);
            Canvas c=new Canvas(bmp);roll.draw(c);
            if(!bmp.compress(Bitmap.CompressFormat.PNG,100,out))throw new IOException("PNG encoder failed");
            bmp.recycle();Toast.makeText(this,"PNG saved",Toast.LENGTH_SHORT).show();
        }catch(Exception e){error("PNG export",e);}
    }
    private void saveWav(Uri uri){
        final MidiSong current= song;
        if(current==null)return;
        Toast.makeText(this,"Rendering WAV audio",Toast.LENGTH_SHORT).show();
        new Thread(()->{
            try(OutputStream out=getContentResolver().openOutputStream(uri)){
                if(out==null)throw new IOException("Cannot open WAV destination");
                long frames=Math.min(Integer.MAX_VALUE*256L,(current.duration+2_000_000L)*MidiAudio.RATE/1_000_000);
                MidiAudio renderer=new MidiAudio(soundbank);
                renderer.renderAtStart(current);renderer.volume=volume;renderer.minVelocity=minVelocity;renderer.maxVoices=voices;
                MidiAudio.wavHeader(out,frames);
                byte[] bytes=new byte[2048*4];short[] pcm=new short[2048];
                long remaining=frames;
                while(remaining>0){
                    int n=(int)Math.min(1024,remaining);
                    renderer.render(pcm,n);
                    for(int i=0;i<n*2;i++){int v=pcm[i];bytes[2*i]=(byte)v;bytes[2*i+1]=(byte)(v>>>8);}
                    out.write(bytes,0,n*4);remaining-=n;
                }
                runOnUiThread(()->Toast.makeText(this,"WAV saved",Toast.LENGTH_LONG).show());
            }catch(Exception e){runOnUiThread(()->error("WAV export",e));}
        },"Piksom WAV export").start();
    }
    private void error(String task,Exception ex){
        new AlertDialog.Builder(this,dark?android.R.style.Theme_Material_Dialog_Alert:android.R.style.Theme_Material_Light_Dialog_Alert).setTitle(task+" failed").setMessage(String.valueOf(ex.getMessage())).setPositiveButton("OK",null).show();
    }
    private TextView section(LinearLayout list,String heading){
        TextView t=new TextView(this);t.setText(heading.toUpperCase(java.util.Locale.ROOT));t.setTextColor(SCARLET);
        t.setTextSize(12);t.setTypeface(Typeface.create("sans-serif-medium",Typeface.BOLD));
        t.setPadding(0,dp(this,20),0,dp(this,6));list.addView(t);return t;
    }
    private void check(LinearLayout list,String label,boolean value,java.util.function.Consumer<Boolean> onChange){
        Switch s=new Switch(this);s.setText(label);s.setTextColor(fg());s.setTextSize(14);
        s.setChecked(value);s.setThumbTintList(android.content.res.ColorStateList.valueOf(SCARLET));
        s.setOnCheckedChangeListener((b,checked)->{onChange.accept(checked);configureRoll();});
        list.addView(s,new LinearLayout.LayoutParams(-1,dp(this,44)));
    }
    private void slider(LinearLayout list,String label,int value,int min,int max,java.util.function.IntConsumer set){
        TextView text=new TextView(this);text.setText(label+": "+value);text.setTextColor(fg());text.setTextSize(13);
        text.setPadding(0,dp(this,7),0,0);list.addView(text);
        SeekBar seek=new SeekBar(this);seek.setMax(max-min);seek.setProgress(value-min);
        seek.setProgressTintList(android.content.res.ColorStateList.valueOf(SCARLET));
        seek.setThumbTintList(android.content.res.ColorStateList.valueOf(SCARLET));
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onStartTrackingTouch(SeekBar s){}
            public void onStopTrackingTouch(SeekBar s){}
            public void onProgressChanged(SeekBar s,int n,boolean fromUser){
                if(!fromUser)return;int result=n+min;text.setText(label+": "+result);set.accept(result);
                configureAudio();configureRoll();
            }
        });
        list.addView(seek,new LinearLayout.LayoutParams(-1,dp(this,42)));
    }
    private void settings(){
        ScrollView scroll=new ScrollView(this);scroll.setFillViewport(true);
        LinearLayout content=new LinearLayout(this);content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(this,20),dp(this,2),dp(this,20),dp(this,20));
        content.setBackgroundColor(bg());scroll.addView(content);
        section(content,"Appearance");
        check(content,"Dark mode",dark,v->{dark=v;render();});
        section(content,"Visual");
        check(content,"3D perspective",threeD,v->threeD=v);
        check(content,"128 MIDI lanes",allKeys,v->allKeys=v);
        check(content,"Velocity colors",velColors,v->velColors=v);
        slider(content,"Fall time (tenths of second)",(int)(fall*10),3,150,v->fall=v/10f);
        slider(content,"Camera yaw",(int)((yaw+1)*100),0,200,v->yaw=v/100f-1);
        slider(content,"Camera pitch",(int)(pitch*100),0,100,v->pitch=v/100f);
        slider(content,"Camera depth",(int)(depth*100),0,80,v->depth=v/100f);
        slider(content,"Camera zoom",(int)(zoom*100),50,180,v->zoom=v/100f);
        section(content,"Audio");
        slider(content,"Volume",volume,0,100,v->volume=v);
        slider(content,"Speed",(int)(speed*100),25,300,v->speed=v/100.);
        slider(content,"Minimum velocity",minVelocity,0,127,v->minVelocity=v);
        section(content,"Piksom Synth");
        slider(content,"Maximum voices",voices,8,512,v->voices=v);
        slider(content,"Audio buffer frames",barrel,128,2048,v->barrel=v);
        TextView info=new TextView(this);
        info.setText(soundbank==null?"Piksom Synth · multi-harmonic fallback":"Piksom Synth · sampled General MIDI SoundFont");
        info.setTextSize(12);info.setTextColor(muted());info.setPadding(0,dp(this,12),0,0);content.addView(info);
        AlertDialog dialog=new AlertDialog.Builder(this,dark?android.R.style.Theme_Material_Dialog_Alert:android.R.style.Theme_Material_Light_Dialog_Alert).setTitle("Piksom settings")
            .setView(scroll).setPositiveButton("Done",(d,w)->{configureRoll();configureAudio();}).create();
        dialog.show();
        if(dialog.getWindow()!=null)dialog.getWindow().setLayout(-1,(int)(getResources().getDisplayMetrics().heightPixels*.83f));
    }
    @Override protected void onDestroy(){
        handler.removeCallbacks(updater);
        if(audio!=null)audio.close();
        if(song!=null)song.close();
        super.onDestroy();
    }

    final class PlayButton extends View{
        final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        long pressedAt=-1;
        boolean fired=false;
        PlayButton(Context c){super(c);setClickable(true);}
        @Override protected void onDraw(Canvas c){
            super.onDraw(c);float w=getWidth(),h=getHeight(),cx=w/2,cy=h/2,r=Math.min(w,h)*.40f;
            p.setStyle(Paint.Style.FILL);p.setColor(SCARLET);c.drawCircle(cx,cy,r,p);
            long held=pressedAt<0?0:SystemClock.uptimeMillis()-pressedAt;
            boolean stopping=pressedAt>=0 && held>=1000;
            p.setColor(Color.WHITE);
            if(stopping){
                c.drawRoundRect(cx-r*.32f,cy-r*.32f,cx+r*.32f,cy+r*.32f,dp(MainActivity.this,2),dp(MainActivity.this,2),p);
                p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(dp(MainActivity.this,3));p.setColor(0xFFFFFFFF);
                c.drawArc(cx-r-4,cy-r-4,cx+r+4,cy+r+4,-90,Math.min(360,(held-1000)*360/2000f),false,p);
                p.setStyle(Paint.Style.FILL);
            } else if(audio!=null&&audio.playing){
                float bw=r*.21f,bh=r*.53f;
                c.drawRoundRect(cx-r*.37f,cy-bh,cx-r*.37f+bw,cy+bh,2,2,p);
                c.drawRoundRect(cx+r*.16f,cy-bh,cx+r*.16f+bw,cy+bh,2,2,p);
            } else {
                Path arrow=new Path();arrow.moveTo(cx-r*.25f,cy-r*.5f);arrow.lineTo(cx+r*.52f,cy);
                arrow.lineTo(cx-r*.25f,cy+r*.5f);arrow.close();c.drawPath(arrow,p);
            }
            if(pressedAt>=0 && !fired){
                if(held>=3000){fired=true;if(audio!=null)audio.stop();}
                else postInvalidateDelayed(16);
            }
        }
        @Override public boolean onTouchEvent(android.view.MotionEvent event){
            switch(event.getActionMasked()){
                case MotionEvent.ACTION_DOWN:pressedAt=SystemClock.uptimeMillis();fired=false;invalidate();return true;
                case MotionEvent.ACTION_UP:
                    long time=SystemClock.uptimeMillis()-pressedAt;
                    if(!fired&&time<1000&&audio!=null){
                        if(audio.playing)audio.pause();else audio.play();
                    }
                    pressedAt=-1;invalidate();performClick();return true;
                case MotionEvent.ACTION_CANCEL:pressedAt=-1;invalidate();return true;
            }
            return true;
        }
        @Override public boolean performClick(){super.performClick();return true;}
    }
    final class IconButton extends View{
        static final int FOLDER=0,GEAR=1,EXPORT=2,ZOOM=3,VIEW3D=4;
        final int kind;final Runnable click;final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        IconButton(Context c,int type,Runnable action){super(c);kind=type;click=action;setOnClickListener(v->action.run());}
        @Override protected void onDraw(Canvas c){
            float cx=getWidth()/2f,cy=getHeight()/2f,scale=dp(MainActivity.this,1);
            p.setColor(dark?0xFF2A3342:0xFFECEEF2);p.setStyle(Paint.Style.FILL);
            c.drawCircle(cx,cy,Math.min(getWidth(),getHeight())*.46f,p);
            p.setColor(fg());p.setStrokeWidth(dp(MainActivity.this,2));p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);p.setStrokeJoin(Paint.Join.ROUND);
            if(kind==GEAR){
                // Mathematically symmetric 8-tooth gear. Uniform 45 degree tooth spacing.
                Path gear=new Path();float outer=dp(MainActivity.this,11),inner=dp(MainActivity.this,8.7f);
                for(int i=0;i<8;i++)for(int k=0;k<4;k++){
                    double a=(i*4+k)*Math.PI/16-Math.PI/2;
                    float rad=(k==0||k==3)?inner:outer;
                    float x=cx+(float)Math.cos(a)*rad,y=cy+(float)Math.sin(a)*rad;
                    if(i==0&&k==0)gear.moveTo(x,y);else gear.lineTo(x,y);
                }
                gear.close();c.drawPath(gear,p);
                c.drawCircle(cx,cy,dp(MainActivity.this,3.5f),p);
            }else if(kind==FOLDER){
                Path folder=new Path();float s=scale;
                folder.moveTo(cx-11*s,cy-6*s);folder.lineTo(cx-3*s,cy-6*s);
                folder.lineTo(cx,cy-3*s);folder.lineTo(cx+11*s,cy-3*s);
                folder.lineTo(cx+11*s,cy+8*s);folder.lineTo(cx-11*s,cy+8*s);folder.close();c.drawPath(folder,p);
            }else if(kind==ZOOM){
                c.drawRoundRect(cx-10*scale,cy-8*scale,cx+10*scale,cy+8*scale,2,2,p);
                c.drawLine(cx-5*scale,cy,cx+5*scale,cy,p);
                c.drawLine(cx,cy-5*scale,cx,cy+5*scale,p);
            }else if(kind==VIEW3D){
                Path cube=new Path();
                cube.moveTo(cx,cy-11*scale);
                cube.lineTo(cx+9*scale,cy-6*scale);
                cube.lineTo(cx+9*scale,cy+6*scale);
                cube.lineTo(cx,cy+11*scale);
                cube.lineTo(cx-9*scale,cy+6*scale);
                cube.lineTo(cx-9*scale,cy-6*scale);
                cube.close();c.drawPath(cube,p);
                c.drawLine(cx,cy, cx,cy+11*scale,p);
                c.drawLine(cx,cy,cx+9*scale,cy-6*scale,p);
                c.drawLine(cx,cy,cx-9*scale,cy-6*scale,p);
            }else{
                c.drawRoundRect(cx-10*scale,cy+3*scale,cx+10*scale,cy+10*scale,2,2,p);
                c.drawLine(cx,cy-10*scale,cx,cy+4*scale,p);
                c.drawLine(cx-5*scale,cy-1*scale,cx,cy+4*scale,p);
                c.drawLine(cx+5*scale,cy-1*scale,cx,cy+4*scale,p);
            }
            p.setStyle(Paint.Style.FILL);
        }
    }
}
