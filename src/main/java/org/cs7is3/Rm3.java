package org.cs7is3;

import java.io.IOException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

import org.apache.lucene.index.IndexReader;
import org.apache.lucene.index.Terms;
import org.apache.lucene.index.TermsEnum;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.ScoreDoc;
import org.apache.lucene.search.TopDocs;
import org.apache.lucene.util.BytesRef;

/**
 * RM3 pseudo-relevance feedback (Lavrenko &amp; Croft 2001; Abdul-Jaleel et al. 2004).
 *
 * Idea: assume the top-ranked documents of the first search are relevant, find
 * the words that are frequent in them, and add those words to the query. This
 * fixes vocabulary mismatch: a topic about "behavioral genetics" gains terms like
 * "gene", "trait", "twin" that relevant documents use but the topic does not.
 *
 * Algorithm:
 *   1. Run the original query, take the top fbDocs documents D.
 *   2. Relevance model:  P(w|R) = sum over d in D of  P(w|d) * P(d|q)
 *        P(w|d) = tf(w,d) / |d|              (read from the stored term vector)
 *        P(d|q) = score(d) / sum of scores   (normalised retrieval score)
 *   3. Keep the fbTerms most probable words and normalise their weights to sum to 1.
 *   4. Normalise the original query weights to sum to 1 and interpolate:
 *        final(w) = origWeight * Q(w) + (1 - origWeight) * P(w|R)
 *      Interpolating with the original query ("RM3" rather than "RM1") keeps the
 *      query anchored to the topic if the feedback documents drift off-topic.
 */
public final class Rm3 {

    private final int fbDocs;
    private final int fbTerms;
    private final float origWeight;

    public Rm3(int fbDocs, int fbTerms, float origWeight) {
        this.fbDocs = fbDocs;
        this.fbTerms = fbTerms;
        this.origWeight = origWeight;
    }

    public Map<String, Float> expand(Map<String, Float> original, Query firstPass, IndexSearcher searcher)
            throws IOException {
        TopDocs top = searcher.search(firstPass, fbDocs);
        if (top.scoreDocs.length == 0) return original;

        double scoreSum = 0;
        for (ScoreDoc sd : top.scoreDocs) scoreSum += sd.score;

        IndexReader reader = searcher.getIndexReader();
        var termVectors = reader.termVectors();
        Map<String, Double> relevanceModel = new HashMap<>();

        for (ScoreDoc sd : top.scoreDocs) {
            Terms vector = termVectors.get(sd.doc, Indexer.CONTENT);
            if (vector == null) continue;

            // First pass over the vector: document length |d|.
            Map<String, Long> tf = new HashMap<>();
            long docLen = 0;
            TermsEnum it = vector.iterator();
            BytesRef br;
            while ((br = it.next()) != null) {
                long freq = it.totalTermFreq();   // in a term vector this is the frequency within this doc
                docLen += freq;
                String term = br.utf8ToString();
                if (isUsefulTerm(term)) tf.put(term, freq);
            }
            if (docLen == 0) continue;

            double docWeight = sd.score / scoreSum;
            for (Map.Entry<String, Long> e : tf.entrySet()) {
                relevanceModel.merge(e.getKey(), (e.getValue() / (double) docLen) * docWeight, Double::sum);
            }
        }

        // Top fbTerms words of the relevance model, normalised.
        Map<String, Double> expansion = new LinkedHashMap<>();
        relevanceModel.entrySet().stream()
                .sorted(Map.Entry.<String, Double>comparingByValue().reversed())
                .limit(fbTerms)
                .forEach(e -> expansion.put(e.getKey(), e.getValue()));
        double expSum = expansion.values().stream().mapToDouble(Double::doubleValue).sum();
        double origSum = original.values().stream().mapToDouble(Float::doubleValue).sum();

        Map<String, Float> combined = new LinkedHashMap<>();
        original.forEach((t, w) -> combined.merge(t, (float) (origWeight * w / origSum), Float::sum));
        expansion.forEach((t, w) -> combined.merge(t, (float) ((1 - origWeight) * w / expSum), Float::sum));
        return combined;
    }

    /** Ignores pure numbers and 1-2 letter fragments, which are rarely good expansion terms. */
    private static boolean isUsefulTerm(String t) {
        return t.length() > 2 && !t.chars().allMatch(c -> Character.isDigit(c) || c == '.' || c == ',');
    }
}
