package org.cs7is3;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

import org.apache.lucene.index.IndexReader;
import org.apache.lucene.index.Term;
import org.apache.lucene.index.TermVectors;
import org.apache.lucene.index.Terms;
import org.apache.lucene.index.TermsEnum;
import org.apache.lucene.util.BytesRef;
import org.apache.lucene.util.BytesRefHash;

/**
 * Score regularisation (Diaz 2005, "Regularizing ad hoc retrieval scores").
 *
 * Idea: the cluster hypothesis says relevant documents tend to resemble each other. A relevant
 * document that the query happens to match weakly is usually very similar to other, highly
 * scored relevant documents, while a non-relevant document that matches the query words by
 * accident is not. So each document's score is smoothed with the scores of its nearest neighbours.
 *
 * Algorithm, for the top `topN` documents of a topic:
 *   1. Represent each document as a tf-idf vector, (1 + log tf) * log(N / (df + 1)), read from the
 *      stored term vectors, normalised to unit length.
 *   2. Find each document's k most similar documents among the top N (cosine similarity).
 *   3. With scores min-max normalised within the topic:
 *        final(d) = (1 - alpha) * score(d) + alpha * sum_j sim(d,j) score(j) / sum_j sim(d,j)
 * Documents below the top N keep their order and stay below the re-scored ones.
 */
final class ScoreRegularizer {

    private ScoreRegularizer() {}

    static List<Searcher.Hit> regularize(List<Searcher.Hit> hits, IndexReader reader, int topN, int k, float alpha)
            throws IOException {
        int n = Math.min(topN, hits.size());
        if (n <= k || alpha <= 0) return hits;

        // 1. Sparse unit-length tf-idf vectors over term ids that are local to this topic.
        TermVectors termVectors = reader.termVectors();
        double numDocs = reader.numDocs();
        BytesRefHash termIds = new BytesRefHash();
        double[] idf = new double[1024];
        int[][] ids = new int[n][];
        float[][] weights = new float[n][];
        for (int i = 0; i < n; i++) {
            Terms vector = termVectors.get(hits.get(i).doc(), Indexer.CONTENT);
            long[] packed = new long[vector == null ? 0 : (int) Math.max(16, vector.size())];
            int m = 0;
            if (vector != null) {
                TermsEnum it = vector.iterator();
                BytesRef term;
                while ((term = it.next()) != null) {
                    int id = termIds.add(term);
                    if (id >= 0) {   // first time this term is seen for this topic
                        if (id >= idf.length) idf = Arrays.copyOf(idf, idf.length * 2);
                        idf[id] = Math.log(numDocs / (reader.docFreq(new Term(Indexer.CONTENT, term)) + 1.0));
                    } else {
                        id = -id - 1;
                    }
                    if (idf[id] <= 0) continue;
                    float w = (float) ((1 + Math.log(it.totalTermFreq())) * idf[id]);
                    // Pack (term id, weight) into one long so sorting by id needs no boxing.
                    if (m == packed.length) packed = Arrays.copyOf(packed, packed.length * 2);
                    packed[m++] = ((long) id << 32) | (Float.floatToIntBits(w) & 0xffffffffL);
                }
            }
            Arrays.sort(packed, 0, m);
            ids[i] = new int[m];
            weights[i] = new float[m];
            double norm = 0;
            for (int j = 0; j < m; j++) {
                ids[i][j] = (int) (packed[j] >>> 32);
                weights[i][j] = Float.intBitsToFloat((int) packed[j]);
                norm += weights[i][j] * weights[i][j];
            }
            float inv = norm > 0 ? (float) (1 / Math.sqrt(norm)) : 0f;
            for (int j = 0; j < m; j++) weights[i][j] *= inv;
        }

        // 2. Pairwise cosine similarities (merge join of the id-sorted vectors).
        float[][] sim = new float[n][n];
        for (int i = 0; i < n; i++) {
            for (int j = i + 1; j < n; j++) {
                sim[i][j] = sim[j][i] = dot(ids[i], weights[i], ids[j], weights[j]);
            }
        }

        // 3. Mix each normalised score with the similarity-weighted mean of its k nearest neighbours.
        float lo = Float.MAX_VALUE, hi = -Float.MAX_VALUE;
        for (int i = 0; i < n; i++) { lo = Math.min(lo, hits.get(i).score()); hi = Math.max(hi, hits.get(i).score()); }
        float[] f = new float[n];
        for (int i = 0; i < n; i++) f[i] = hi > lo ? (hits.get(i).score() - lo) / (hi - lo) : 0f;

        List<Searcher.Hit> out = new ArrayList<>(hits.size());
        int[] nb = new int[k];
        for (int i = 0; i < n; i++) {
            int found = nearest(sim[i], i, nb);
            double wSum = 0, acc = 0;
            for (int t = 0; t < found; t++) { wSum += sim[i][nb[t]]; acc += sim[i][nb[t]] * f[nb[t]]; }
            double smoothed = wSum > 0 ? acc / wSum : f[i];
            // +1 keeps every re-scored document above the tail, whose normalised scores are at most 1.
            out.add(new Searcher.Hit(hits.get(i).docno(), hits.get(i).doc(),
                    (float) (1 + (1 - alpha) * f[i] + alpha * smoothed)));
        }
        out.sort(Comparator.comparing(Searcher.Hit::score).reversed().thenComparing(Searcher.Hit::docno));
        for (int i = n; i < hits.size(); i++) {
            Searcher.Hit h = hits.get(i);
            out.add(new Searcher.Hit(h.docno(), h.doc(), hi > lo ? Math.min(1f, (h.score() - lo) / (hi - lo)) : 0f));
        }
        return out;
    }

    private static float dot(int[] a, float[] wa, int[] b, float[] wb) {
        double d = 0;
        int x = 0, y = 0;
        while (x < a.length && y < b.length) {
            if (a[x] == b[y]) d += wa[x++] * wb[y++];
            else if (a[x] < b[y]) x++;
            else y++;
        }
        return (float) d;
    }

    /** Fills nb with the indexes of the (up to nb.length) largest values in row, skipping self; returns how many. */
    private static int nearest(float[] row, int self, int[] nb) {
        int found = 0;
        for (int j = 0; j < row.length; j++) {
            if (j == self || row[j] <= 0) continue;
            if (found < nb.length) {
                nb[found++] = j;
            } else if (row[j] > row[nb[found - 1]]) {
                nb[found - 1] = j;
            } else {
                continue;
            }
            // Keep nb sorted by similarity, largest first (insertion step).
            for (int t = found - 1; t > 0 && row[nb[t]] > row[nb[t - 1]]; t--) {
                int tmp = nb[t]; nb[t] = nb[t - 1]; nb[t - 1] = tmp;
            }
        }
        return found;
    }
}
