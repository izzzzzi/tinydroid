package demo.check;
import android.app.Activity;
import android.app.job.*;
import android.content.*;
import android.content.res.Resources;
import android.graphics.*;
import android.graphics.text.*;
import android.os.*;
import android.util.Log;
import android.widget.TextView;
import java.util.Arrays;
import java.util.concurrent.*;
public final class MainActivity extends Activity {
    static void report(String s) {
        Log.i("WHBENCH", "WHBENCH " + s);
        if (s.startsWith("FINISHED") || s.startsWith("FAILED")) Log.i("Suite", "done");
    }
    static void check(boolean b) { if (!b) throw new AssertionError(); }
    static long us(long start) {return (System.nanoTime() - start) / 1000;}
    void frames() {
        Bitmap screen=Bitmap.createBitmap(720,1280,Bitmap.Config.ARGB_8888);
        Bitmap square=Bitmap.createBitmap(80,80,Bitmap.Config.ARGB_8888);
        square.eraseColor(0xff987654);
        Canvas c=new Canvas(screen);
        Paint paint=new Paint();
        paint.setColor(0xff345678);
        for(int rep=-1;rep<5;rep++){
            long start=System.nanoTime();
            for(int frame=0;frame<10;frame++) {
                c.drawColor(0xffeeeeee);
                for(int row=0; row<12; row++){
                    int y=row*105+frame;
                    c.drawBitmap(square,8,y,null);
                    c.drawRect(115,y+8,655,y+24,paint);
                    c.drawRect(115,y+35,410,y+43,paint);
                }
            }
            long cost=us(start);
            check(screen.getPixel(719,1279)==0xffeeeeee);
            check(screen.getPixel(50,55)==0xff987654);
            check(screen.getPixel(215,20)==0xff345678);
            report("frames rep="+rep+" us="+cost+" frames=10 width=720 height=1280");
        }
        screen.recycle();square.recycle();
    }
    void layout(int n) {
        char[] chars = new char[n];
        Arrays.fill(chars, 'n');
        Paint p = new Paint(); p.setTextSize(20); p.setTypeface(Typeface.MONOSPACE);
        MeasuredText mt = new MeasuredText.Builder(chars).appendStyleRun(p, n, false).build();
        LineBreaker.ParagraphConstraints w = new LineBreaker.ParagraphConstraints();
        w.setWidth(mt.getWidth(0, 48));
        LineBreaker breaker = new LineBreaker.Builder().setBreakStrategy(LineBreaker.BREAK_STRATEGY_SIMPLE)
            .setHyphenationFrequency(LineBreaker.HYPHENATION_FREQUENCY_NORMAL).build();
        int expected = new LineBreaker.Builder().setBreakStrategy(LineBreaker.BREAK_STRATEGY_SIMPLE).build().computeLineBreaks(mt, w, 0).getLineCount();
        for (int rep=-1; rep<5; rep++) {
            long start = System.nanoTime();
            LineBreaker.Result result = breaker.computeLineBreaks(mt,w,0);
            long cost = us(start);
            int k = result.getLineCount();
            check(k == expected && result.getLineBreakOffset(k - 1) == n);
            int sum = 0;
            for (int j=0;j<k;j++) sum = sum*31 + result.getLineBreakOffset(j);
            report("layout n="+n+" rep="+rep+" us="+cost+" lines="+k+" hash="+sum);
        }
    }
    void ids() {
        Resources r = getResources();
        String[] keys = new String[128];
        for (int i=0; i<128; i++) keys[i] = r.getResourceEntryName(0x01040000+i);
        check(r.getIdentifier("title", "attr", "android")==0x010101e1);
        check(r.getIdentifier("title", "id", "android")==0x01020016);
        for (int q=0;q<3;q++) for(int rep=-1;rep<5;rep++){
            int sum=0;
            long start=System.nanoTime();
            for(int i=0;i<128;i++) {
                int k=r.getIdentifier(q==2?"no_such_demo_resource":q==1?keys[127]:keys[i], "string","android");
                check(k == (q==2?0:0x01040000+(q==1?127:i)));
                sum+=k;
            }
            report("names q="+q+" n=128 rep="+rep+" us="+us(start)+" sum="+sum);
        }
    }
    static volatile CountDownLatch done, ready;
    static volatile int expect;
    static volatile Throwable failure;
    public static final class Later extends JobService {
        @Override public boolean onStartJob(JobParameters p){
            new Thread(()->{
                try {
                    check(ready.await(180,TimeUnit.SECONDS));
                    int n=0;
                    long start=System.nanoTime();
                    for(JobWorkItem item;(item=p.dequeueWork())!=null;){
                        check(item.getIntent().getIntExtra("i",-1)==n);
                        n++;
                        p.completeWork(item);
                    }
                    report("drain n="+n+" us="+us(start));
                    check(n==expect);
                }catch(Throwable e){failure=e;}
                done.countDown();
            }).start();
            return true;
        }
        @Override public boolean onStopJob(JobParameters p){return false;}
    }
    void jobs(int n) throws Exception {
        JobScheduler js=getSystemService(JobScheduler.class);
        JobInfo j=new JobInfo.Builder(n, new ComponentName(this,Later.class)).setMinimumLatency(5).build();
        done=new CountDownLatch(1);
        ready=new CountDownLatch(1);
        expect=n;
        long start=System.nanoTime();
        for(int i=0;i<n;i++) check(js.enqueue(j,new JobWorkItem(new Intent("demo.work").putExtra("i",i))) == JobScheduler.RESULT_SUCCESS);
        report("enqueue n="+n+" us="+us(start));
        ready.countDown();
        check(done.await(180,TimeUnit.SECONDS));
        if(failure!=null) throw new AssertionError(failure);
    }
    @Override public void onCreate(Bundle b) {
        super.onCreate(b);
        TextView v=new TextView(this);v.setText("Measuring runtime");setContentView(v);
        v.postDelayed(()->new Thread(()->{
            try {
                report("started");
                frames();
                ids();
                layout(1024);
                layout(8192);
                layout(32768);
                jobs(4);jobs(100);jobs(1000);jobs(5000);
                report("FINISHED");
                runOnUiThread(()->v.setText("Runtime checks passed"));
            } catch(Throwable e){ report("FAILED "+Log.getStackTraceString(e)); }
        }).start(),900);
    }
}
