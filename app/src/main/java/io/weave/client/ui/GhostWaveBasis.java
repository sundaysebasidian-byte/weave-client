package io.weave.client.ui;

/** Spatial part of sin(k*x + phase), reused until the drawing surface changes size. */
final class GhostWaveBasis {
    private final float[] sine;
    private final float[] cosine;

    GhostWaveBasis(float start, float end, float step, float k) {
        int count = 1;
        for (float x = start; x < end; x += step) count++;
        sine = new float[count];
        cosine = new float[count];
        float x = start;
        for (int i = 0; i < count; i++, x += step) {
            float spatial = k * x;
            sine[i] = (float) Math.sin(spatial);
            cosine[i] = (float) Math.cos(spatial);
        }
    }

    int size() { return sine.length; }

    float sample(int index, float sinPhase, float cosPhase) {
        return sine[index] * cosPhase + cosine[index] * sinPhase;
    }
}
