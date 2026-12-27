package dev.russell.yagi.core.adskip;

import androidx.annotation.NonNull;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.Arrays;

/**
 * A small BERT-style encoder that tags the words of a transcript, run in plain Java so that the
 * app needs no machine-learning library. It is a stock uncased BERT with two extra input
 * embeddings (the pause before a word, and whether the show notes name it) and three outputs per
 * token: how much it reads like an ad, like the first word of one, and like the first word after
 * one.
 *
 * <p>The word embeddings, most of the file, have 8 bits per weight and stay in that form; the other
 * weights have 16 bits, which keeps the scores the same as in training, and are expanded to floats
 * once. Every matrix row has its own scale. The matrix products are written
 * as sums of scaled rows, every row an array of its own read from index 0: only that form is sure
 * to become vector instructions, on Android as on the JVM.
 * Instances hold no state between calls; {@link #run} may be called from several threads.
 */
final class ReaderNet {

    static final int OUTPUTS = 3;
    static final int OUT_AD = 0;
    static final int OUT_START = 1;
    static final int OUT_END = 2;

    private static final int MAGIC = 0x59524452; // "YRDR"
    private static final int VERSION = 2;
    /** Attention below this is not worth adding up. */
    private static final float NEGLIGIBLE = 1e-6f;

    /** GELU by table: linear interpolation between points 1/64 apart is exact to about 1e-5. */
    private static final int GELU_STEPS = 64;
    private static final int GELU_RANGE = 8;
    private static final float[] GELU = new float[2 * GELU_RANGE * GELU_STEPS + 2];

    static {
        for (int i = 0; i < GELU.length; i++) {
            double x = (double) i / GELU_STEPS - GELU_RANGE;
            GELU[i] = (float) (x * 0.5 * (1 + erf(x / Math.sqrt(2))));
        }
    }

    /** A dense matrix as floats, one array per row. */
    private static final class Dense {
        final int rows;
        final int cols;
        final float[][] w;

        Dense(DataInputStream in, int rows, int cols) throws IOException {
            this.rows = rows;
            this.cols = cols;
            w = new float[rows][cols];
            ByteBuffer row = ByteBuffer.allocate(2 * cols);
            float[] scales = floats(in, rows);
            for (int r = 0; r < rows; r++) {
                in.readFully(row.array());
                for (int c = 0; c < cols; c++) {
                    w[r][c] = row.getShort(2 * c) * scales[r];
                }
            }
        }
    }

    /** One transformer layer. Weights are stored input-major: {@code y[j] += x[i] * w[i][j]}. */
    private static final class Layer {
        final Dense q;
        final Dense k;
        final Dense v;
        final Dense o;
        final Dense f1;
        final Dense f2;
        final float[] qb;
        final float[] kb;
        final float[] vb;
        final float[] ob;
        final float[] f1b;
        final float[] f2b;
        final float[] n1w;
        final float[] n1b;
        final float[] n2w;
        final float[] n2b;

        Layer(DataInputStream in, int d, int ff) throws IOException {
            q = new Dense(in, d, d);
            qb = floats(in, d);
            k = new Dense(in, d, d);
            kb = floats(in, d);
            v = new Dense(in, d, d);
            vb = floats(in, d);
            o = new Dense(in, d, d);
            ob = floats(in, d);
            n1w = floats(in, d);
            n1b = floats(in, d);
            f1 = new Dense(in, d, ff);
            f1b = floats(in, ff);
            f2 = new Dense(in, ff, d);
            f2b = floats(in, d);
            n2w = floats(in, d);
            n2b = floats(in, d);
        }
    }

    private final int embedding;
    private final int width;
    private final int heads;
    private final int hidden;
    /** Longest input the position embeddings cover. */
    final int maxTokens;
    private final byte[] wordRows;
    private final float[] wordScales;
    private final Dense positions;
    private final Dense gaps;
    private final Dense marks;
    private final float[] inW;
    private final float[] inB;
    private final Dense projection;
    private final float[] projectionBias;
    private final Layer[] layers;
    private final Dense head;
    private final float[] headBias;

    /** Reads the weights written by {@code export.py}; does not close the stream. */
    ReaderNet(@NonNull InputStream stream) throws IOException {
        DataInputStream in = new DataInputStream(stream);
        if (in.readInt() != MAGIC || in.readInt() != VERSION) {
            throw new IOException("not a reader model");
        }
        int vocabulary = in.readInt();
        embedding = in.readInt();
        width = in.readInt();
        heads = in.readInt();
        hidden = in.readInt();
        int depth = in.readInt();
        maxTokens = in.readInt();
        int gapKinds = in.readInt();
        int markKinds = in.readInt();
        wordScales = floats(in, vocabulary);
        wordRows = new byte[vocabulary * embedding];
        in.readFully(wordRows);
        positions = new Dense(in, maxTokens, embedding);
        gaps = new Dense(in, gapKinds, embedding);
        marks = new Dense(in, markKinds, embedding);
        inW = floats(in, embedding);
        inB = floats(in, embedding);
        if (embedding != width) {
            projection = new Dense(in, embedding, width);
            projectionBias = floats(in, width);
        } else {
            projection = null;
            projectionBias = null;
        }
        layers = new Layer[depth];
        for (int i = 0; i < depth; i++) {
            layers[i] = new Layer(in, width, hidden);
        }
        head = new Dense(in, width, OUTPUTS);
        headBias = floats(in, OUTPUTS);
    }

    private static float[] floats(DataInputStream in, int n) throws IOException {
        float[] out = new float[n];
        for (int i = 0; i < n; i++) {
            out[i] = in.readFloat();
        }
        return out;
    }

    /**
     * The raw scores of each token, {@code [token][output]}.
     *
     * @param gap  per token the pause class before its word (0 inside a word)
     * @param mark per token how the show notes know its word
     */
    @NonNull
    float[][] run(@NonNull int[] ids, @NonNull int[] gap, @NonNull int[] mark) {
        int n = ids.length;
        if (n > maxTokens) {
            throw new IllegalArgumentException("too long: " + n);
        }
        float[][] x = new float[n][embedding];
        for (int t = 0; t < n; t++) {
            int row = ids[t] * embedding;
            float scale = wordScales[ids[t]];
            for (int j = 0; j < embedding; j++) {
                x[t][j] = wordRows[row + j] * scale + positions.w[t][j] + gaps.w[gap[t]][j]
                        + marks.w[mark[t]][j];
            }
        }
        normalize(x, inW, inB);
        if (projection != null) {
            float[][] wide = new float[n][width];
            multiply(x, projection, projectionBias, wide);
            x = wide;
        }
        float[][] q = new float[n][width];
        float[][] k = new float[n][width];
        float[][] v = new float[n][width];
        float[][] mixed = new float[n][width];
        float[][] out = new float[n][width];
        float[][] inner = new float[n][hidden];
        for (Layer layer : layers) {
            multiply(x, layer.q, layer.qb, q);
            multiply(x, layer.k, layer.kb, k);
            multiply(x, layer.v, layer.vb, v);
            attend(q, k, v, mixed);
            multiply(mixed, layer.o, layer.ob, out);
            add(x, out);
            normalize(x, layer.n1w, layer.n1b);
            multiply(x, layer.f1, layer.f1b, inner);
            for (float[] token : inner) {
                gelu(token);
            }
            multiply(inner, layer.f2, layer.f2b, out);
            add(x, out);
            normalize(x, layer.n2w, layer.n2b);
        }
        float[][] scores = new float[n][OUTPUTS];
        multiply(x, head, headBias, scores);
        return scores;
    }

    private static void add(float[][] x, float[][] y) {
        for (int t = 0; t < x.length; t++) {
            float[] to = x[t];
            float[] from = y[t];
            for (int j = 0; j < to.length; j++) {
                to[j] += from[j];
            }
        }
    }

    private static void normalize(float[][] x, float[] weight, float[] bias) {
        for (float[] token : x) {
            float sum = 0;
            for (float value : token) {
                sum += value;
            }
            float mean = sum / token.length;
            float squares = 0;
            for (float value : token) {
                squares += (value - mean) * (value - mean);
            }
            float scale = (float) (1 / Math.sqrt(squares / token.length + 1e-12));
            for (int j = 0; j < token.length; j++) {
                token[j] = (token[j] - mean) * scale * weight[j] + bias[j];
            }
        }
    }

    /**
     * {@code out[t] = bias + sum_i x[t][i] * m[i]}. Four rows of the matrix are used up for all
     * tokens before the next four, so that they stay in the processor's cache.
     */
    private static void multiply(float[][] x, Dense m, float[] bias, float[][] out) {
        for (float[] row : out) {
            System.arraycopy(bias, 0, row, 0, m.cols);
        }
        int i = 0;
        for (; i + 3 < m.rows; i += 4) {
            for (int t = 0; t < x.length; t++) {
                float[] token = x[t];
                addRows(token[i], m.w[i], token[i + 1], m.w[i + 1], token[i + 2], m.w[i + 2],
                        token[i + 3], m.w[i + 3], out[t]);
            }
        }
        for (; i < m.rows; i++) {
            for (int t = 0; t < x.length; t++) {
                addRow(x[t][i], m.w[i], out[t]);
            }
        }
    }

    private static void addRows(float a, float[] x, float b, float[] y, float c, float[] z,
                                float d, float[] w, float[] to) {
        int n = to.length;
        for (int j = 0; j < n; j++) {
            to[j] += a * x[j] + b * y[j] + c * z[j] + d * w[j];
        }
    }

    private static void addRow(float a, float[] x, float[] to) {
        int n = to.length;
        for (int j = 0; j < n; j++) {
            to[j] += a * x[j];
        }
    }

    /** Multi-head attention of every token over every other. */
    private void attend(float[][] q, float[][] k, float[][] v, float[][] out) {
        int n = q.length;
        int size = width / heads;
        float scale = (float) (1 / Math.sqrt(size));
        // One array per dimension, so that a query scores all tokens in vector steps.
        float[][] keys = new float[size][n];
        float[][] values = new float[n][size];
        float[] row = new float[n];
        float[] sum = new float[size];
        for (int h = 0; h < heads; h++) {
            int shift = h * size;
            for (int t = 0; t < n; t++) {
                for (int j = 0; j < size; j++) {
                    keys[j][t] = k[t][shift + j] * scale;
                }
                System.arraycopy(v[t], shift, values[t], 0, size);
            }
            for (int t = 0; t < n; t++) {
                Arrays.fill(row, 0);
                float[] query = q[t];
                int j = 0;
                for (; j + 3 < size; j += 4) {
                    addRows(query[shift + j], keys[j], query[shift + j + 1], keys[j + 1],
                            query[shift + j + 2], keys[j + 2], query[shift + j + 3], keys[j + 3],
                            row);
                }
                for (; j < size; j++) {
                    addRow(query[shift + j], keys[j], row);
                }
                softmax(row);
                Arrays.fill(sum, 0);
                int u = 0;
                for (; u + 3 < n; u += 4) {
                    if (row[u] + row[u + 1] + row[u + 2] + row[u + 3] > NEGLIGIBLE) {
                        addRows(row[u], values[u], row[u + 1], values[u + 1], row[u + 2],
                                values[u + 2], row[u + 3], values[u + 3], sum);
                    }
                }
                for (; u < n; u++) {
                    addRow(row[u], values[u], sum);
                }
                System.arraycopy(sum, 0, out[t], shift, size);
            }
        }
    }

    private static void softmax(float[] row) {
        float max = Float.NEGATIVE_INFINITY;
        for (float value : row) {
            max = Math.max(max, value);
        }
        float total = 0;
        for (int u = 0; u < row.length; u++) {
            float p = row[u] - max < -16 ? 0 : (float) Math.exp(row[u] - max);
            row[u] = p;
            total += p;
        }
        for (int u = 0; u < row.length; u++) {
            row[u] /= total;
        }
    }

    private static void gelu(float[] x) {
        for (int i = 0; i < x.length; i++) {
            float v = x[i];
            if (v <= -GELU_RANGE) {
                x[i] = 0;
            } else if (v < GELU_RANGE) {
                float at = (v + GELU_RANGE) * GELU_STEPS;
                int cell = (int) at;
                float low = GELU[cell];
                x[i] = low + (at - cell) * (GELU[cell + 1] - low);
            }
        }
    }

    /** The error function, by its series or continued fraction; only used to fill the table. */
    private static double erf(double x) {
        double a = Math.abs(x);
        double result;
        if (a < 2.5) {
            double term = a;
            double sum = a;
            for (int i = 1; i < 80; i++) {
                term *= -a * a / i;
                sum += term / (2 * i + 1);
            }
            result = sum * 2 / Math.sqrt(Math.PI);
        } else {
            double f = 0;
            for (int i = 60; i > 0; i--) {
                f = i / 2.0 / (a + f);
            }
            result = 1 - Math.exp(-a * a) / Math.sqrt(Math.PI) / (a + f);
        }
        return x < 0 ? -result : result;
    }
}
