package jp.xz.music;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.media.audiofx.Visualizer;
import android.view.View;

final class Spectrum extends View implements Runnable {
    private final Paint paint = new Paint();
    private final float[] peaks = new float[16];
    private Visualizer effect;
    private byte[] fft;
    private boolean paused;
    private final float idleBarHeight;

    private final int interval;
    private final float peakDecay;
    private final double referenceDecay;
    private double referencePower;
    Spectrum(Context context,int fps) {
        super(context);
        idleBarHeight=2*getResources().getDisplayMetrics().density;
        interval=Math.round(1000f/Math.max(1,fps));
        peakDecay=(float)Math.pow(.72,interval/100.0);
        referenceDecay=Math.pow(.5,interval/1500.0);
        paint.setColor(Home.PINK);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    float[] copyPeaks() { return peaks.clone(); }

    void restorePeaks(float[] previous,boolean paused) {
        this.paused=paused;
        if(previous!=null) System.arraycopy(previous,0,peaks,0,peaks.length);
    }

    boolean start(Visualizer analyzer) {
        if(analyzer==null) return false;
        effect=analyzer;
        fft=new byte[effect.getCaptureSize()];
        post(this);
        return true;
    }

    public void run() {
        if (effect == null) return;
        try {
            if (effect.getFft(fft) != Visualizer.SUCCESS) { stop(); return; }
            int bins = fft.length / 2 - 1;
            int framePeak = 0;
            for (int bin=1; bin<=bins; bin++) {
                int re=fft[2*bin], im=fft[2*bin+1];
                framePeak=Math.max(framePeak,re*re+im*im);
            }
            // Keep recent louder frames as a reference so quieter frames can drop.
            referencePower=Math.max(framePeak,referencePower*referenceDecay);
            double reference=referencePower*1.6;
            int first=1;
            for (int bar = 0; bar < peaks.length; bar++) {
                int max = 0;
                int end=Math.max(first+1,(int)Math.round(Math.pow(bins+1,(bar+1.0)/peaks.length)));
                for (int bin=first; bin<end; bin++) {
                    int re = fft[2*bin], im = fft[2*bin+1];
                    max = Math.max(max, re*re + im*im);
                }
                double fraction=framePeak>8 && max>4 ? max/reference : 0;
                double level=Math.max(0,1+Math.log10(Math.max(0.0001,fraction))/3);
                peaks[bar] = Math.max(peaks[bar]*peakDecay, (float)level);
                if(peaks[bar]*getHeight()<1) peaks[bar]=0;
                first=end;
            }
            invalidate();
            postDelayed(this, interval);
        } catch (RuntimeException unavailable) { stop(); }
    }

    protected void onDraw(Canvas canvas) {
        float step = (float)getWidth()/peaks.length;
        for (int i=0; i<peaks.length; i++) {
            float height=Math.max(paused?idleBarHeight:0,peaks[i]*getHeight());
            canvas.drawRect(i*step, getHeight()-height, (i+.75f)*step, getHeight(), paint);
        }
    }

    void suspend() {
        removeCallbacks(this);
        effect=null;
    }

    void stop() {
        suspend();
        referencePower=0;
        java.util.Arrays.fill(peaks,0);
        invalidate();
    }
    protected void onDetachedFromWindow() { stop(); super.onDetachedFromWindow(); }
}
