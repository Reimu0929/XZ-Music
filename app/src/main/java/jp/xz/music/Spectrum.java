package jp.xz.music;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.media.audiofx.Visualizer;
import android.view.View;

final class Spectrum extends View implements Runnable {
    private final Paint paint = new Paint();
    private final Paint peakPaint = new Paint();
    private final float[] peaks = new float[16];
    private final float[] peakHeights = new float[peaks.length];
    private final int[] ends=new int[peaks.length], power=new int[peaks.length];
    private byte[] fft;
    private boolean paused;
    private final float idleBarHeight;

    private final int interval;
    private float peakDecay;
    private double referenceDecay;
    private double referencePower;

    // Keep one effect across player screen rebuilds so Visualizer.setEnabled(true)
    // -- which briefly pauses some outputs -- is only called when the audio session changes.
    private static Visualizer sharedEffect;
    private static int sharedSession;
    private static int sharedCaptureSize;
    private static boolean sharedEnabled;

    Spectrum(Context context,int fps,float decayFactor) {
        super(context);
        idleBarHeight=2*getResources().getDisplayMetrics().density;
        interval=Math.round(1000f/Math.max(1,fps));
        peakDecay=(float)Math.pow(decayFactor,interval/100.0);
        referenceDecay=Math.pow(.5,interval/1500.0);
        paint.setColor(Home.PINK);
        peakPaint.setColor(Home.WHITE);
        peakPaint.setAlpha(200);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    float[] copyPeaks() { return peaks.clone(); }

    void restorePeaks(float[] previous,boolean paused) {
        this.paused=paused;
        if(previous!=null) System.arraycopy(previous,0,peaks,0,peaks.length);
    }

    // Only a visible, playing spectrum needs an audio effect.
    boolean start(int session) {
        if(session<=0 || getContext().checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                !=android.content.pm.PackageManager.PERMISSION_GRANTED) return false;
        try {
            attachEffect(session);
            fft=new byte[sharedCaptureSize];
        } catch(RuntimeException unavailable) {
            detachEffect();
            return false;
        }
        int bins=fft.length/2-1;
        int first=1;
        for(int bar=0;bar<ends.length;bar++) {
            ends[bar]=Math.min(bins+1,Math.max(first+1,(int)Math.round(Math.pow(bins+1,(bar+1.0)/ends.length))));
            first=ends[bar];
        }
        post(this);
        return true;
    }

    private void attachEffect(int session) {
        if(sharedEffect!=null && sharedSession==session && sharedEnabled) {
            return;
        }
        detachEffect();
        Visualizer effect=new Visualizer(session);
        int[] range=Visualizer.getCaptureSizeRange();
        int captureSize=Math.max(range[0],Math.min(range[1],1024));
        effect.setCaptureSize(captureSize);
        effect.setScalingMode(Visualizer.SCALING_MODE_NORMALIZED);
        if(effect.setEnabled(true)!=Visualizer.SUCCESS) {
            effect.release();
            throw new RuntimeException("Visualizer unavailable");
        }
        sharedEffect=effect;
        sharedSession=session;
        sharedCaptureSize=captureSize;
        sharedEnabled=true;
    }

    private void detachEffect() {
        if(sharedEffect!=null) {
            try { sharedEffect.setEnabled(false); } catch(RuntimeException ignored) {}
            sharedEffect.release();
            sharedEffect=null;
        }
        sharedSession=0;
        sharedCaptureSize=0;
        sharedEnabled=false;
    }

    public void run() {
        if (sharedEffect == null) return;
        try {
            if (sharedEffect.getFft(fft) != Visualizer.SUCCESS) { stop(); return; }
            int framePeak=0, bin=1;
            for(int bar=0;bar<ends.length;bar++) {
                int max=0;
                for(;bin<ends[bar];bin++) {
                    int re=fft[2*bin], im=fft[2*bin+1];
                    max=Math.max(max,re*re+im*im);
                }
                power[bar]=max;
                framePeak=Math.max(framePeak,max);
            }
            // Keep recent louder frames as a reference so quieter frames can drop.
            referencePower=Math.max(framePeak,referencePower*referenceDecay);
            double reference=referencePower*1.6;
            for(int bar=0;bar<peaks.length;bar++) {
                int max=power[bar];
                double fraction=framePeak>8 && max>4 ? max/reference : 0;
                double level=Math.max(0,1+Math.log10(Math.max(0.0001,fraction))/3);
                peaks[bar] = Math.max(peaks[bar]*peakDecay, (float)level);
                if(peaks[bar]*getHeight()<1) peaks[bar]=0;
                // Peak holds the recent maximum and decays slightly slower than the bar.
                peakHeights[bar] = Math.max(peakHeights[bar]*peakDecay*peakDecay, peaks[bar]);
            }
            invalidate();
            postDelayed(this, interval);
        } catch (RuntimeException unavailable) { stop(); }
    }

    protected void onDraw(Canvas canvas) {
        float step = (float)getWidth()/peaks.length;
        float barWidth = step*.75f;
        float peakHeight = Math.max(idleBarHeight, dp(4));
        for (int i=0; i<peaks.length; i++) {
            float height=Math.max(paused?idleBarHeight:0,peaks[i]*getHeight());
            float left=i*step;
            float right=left+barWidth;
            float bottom=getHeight();
            float top=bottom-height;
            canvas.drawRect(left, top, right, bottom, paint);
            // Draw a small peak cap above the current bar.
            float peak=Math.max(paused?idleBarHeight:0,peakHeights[i]*getHeight());
            if(peak>height+peakHeight) {
                canvas.drawRect(left, bottom-peak-peakHeight, right, bottom-peak, peakPaint);
            }
        }
    }

    private float dp(float n) { return getResources().getDisplayMetrics().density*n; }

    // Suspend only the UI updates; the shared effect stays alive.
    void setDecayFactor(float factor) {
        peakDecay=(float)Math.pow(factor,interval/100.0);
        referenceDecay=Math.pow(.5,interval/1500.0);
    }
    void suspend() {
        removeCallbacks(this);
    }

    // Stop the shared effect and clear peaks.
    void stop() {
        suspend();
        detachEffect();
        referencePower=0;
        java.util.Arrays.fill(peaks,0);
        java.util.Arrays.fill(peakHeights,0);
        invalidate();
    }
    protected void onDetachedFromWindow() { suspend(); super.onDetachedFromWindow(); }
}
