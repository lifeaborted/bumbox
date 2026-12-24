package com.customdiscs.audio;

final class Spectrum {
    private static final int N = 1024;
    private static final double[] WINDOW = new double[N];
    static {
        for (int i=0;i<N;i++) WINDOW[i] = 0.5 - 0.5*Math.cos(2*Math.PI*i/(N-1));
    }

    // Goertzel filters spaced logarithmically across the audible range.
    static void measure(short[] pcm, int rate, double time, float[] bars) {
        int start = Math.max(0,(int)(time*rate)-N/2);
        int count = Math.min(N, pcm.length-start);
        for (int b=0;b<bars.length;b++) {
            double hz = 65*Math.pow(Math.min(12000,rate*.44)/65, b/(bars.length-1.0));
            double k = 2*Math.cos(2*Math.PI*hz/rate), a=0, c=0;
            for (int i=0;i<count;i++) {
                double next = pcm[start+i]*WINDOW[i] + k*a - c;
                c=a;
                a=next;
            }
            double magnitude = Math.sqrt(Math.max(0,a*a+c*c-k*a*c))/(N*8192.0);
            float level = (float)Math.min(1,Math.log1p(500*magnitude)/5);
            bars[b] = Math.max(level,bars[b]*.83f);
        }
    }
}
