package io.weave.client.ui;

import java.util.Arrays;

/** Desktop JVM CPU proxy for the three decorative threads, not a renderer or a frame-rate test. */
public class GhostWaveBench {
    static final float TAU = (float) (Math.PI * 2);
    static final float[] cycles = {.8f, 1.5f, 2.4f};
    static volatile double sink;
    static double run(int frames, boolean cached, float w, float step) {
        float start = -w * .03f;
        GhostWaveBasis[] b = new GhostWaveBasis[3];
        for (int g=0; g<3; g++) b[g] = new GhostWaveBasis(start, w-start, step, TAU*cycles[g]/w);
        double sum = 0;
        for (int f=0; f<frames; f++) for(int g=0; g<3; g++) {
            float phase = f * -.005f + g, k = TAU*cycles[g]/w;
            if (cached) {
                float sp = (float)Math.sin(phase), cp=(float)Math.cos(phase);
                for(int i=0; i<b[g].size(); i++) sum += b[g].sample(i,sp,cp);
            } else {
                float x=start;
                for (;;) {
                    sum += (float)Math.sin(k*x+phase);
                    if (!(x<w-start)) break;
                    x += step;
                }
            }
        }
        return sum;
    }
    public static void main(String[] args) {
        int checked=0;
        for(float width:new float[]{1,393,1080,1440,2048}) for(float step:new float[]{4,8,10.5f,16}) for(float c:cycles) {
            float k=TAU*c/width, start=-.03f*width;
            GhostWaveBasis b=new GhostWaveBasis(start,width-start,step,k);
            for(float phase:new float[]{0,.2f,-1f,100f,-500f,10000f}) {
                int i=0; float x=start;
                for(;;) {
                    float y=b.sample(i++,(float)Math.sin(phase),(float)Math.cos(phase));
                    double reference=Math.sin((double)(k*x)+phase);
                    if (Math.abs(y-reference)>2e-7 || Math.abs(y-Math.sin(k*x+phase))>5e-4) throw new AssertionError("coordinate");
                    checked++;
                    if (!(x<width-start)) break;
                    x+=step;
                }
                if(i!=b.size()) throw new AssertionError("endpoint");
            }
        }
        long[][] ns = new long[2][11];
        for(int n=-6;n<11;n++) for(int j=0;j<2;j++){
            int mode=(j+n+6)%2;
            long start=System.nanoTime();
            sink=run(12000,mode!=0,1080,12);
            if(n>=0) ns[mode][n]=System.nanoTime()-start;
        }
        for(long[] a:ns) Arrays.sort(a);
        System.out.printf("coordinates=%d baseline=%.3fms cached=%.3fms speedup=%.2fx%n",checked,ns[0][5]/1e6,ns[1][5]/1e6,1.*ns[0][5]/ns[1][5]);
    }
}
