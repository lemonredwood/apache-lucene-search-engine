package org.cs7is3;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.lucene.index.IndexReader;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.BooleanClause;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.BoostQuery;
import org.apache.lucene.search.PhraseQuery;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.TermQuery;

/**
 * Turns a topic (title / description / narrative) into a weighted bag of terms,
 * and a weighted bag of terms into a Lucene query.
 *
 * Why a weighted bag of terms instead of QueryParser?
 *  - Topic text contains characters that QueryParser treats as syntax ( ? " : - ).
 *  - RM3 expansion naturally produces term -> weight maps, so representing the
 *    original query the same way lets the two be mixed with simple arithmetic.
 *
 * Steps (each can be switched off to measure its effect):
 *  1. negFilter:   drop narrative sentences describing what is NOT relevant. Their words
 *                  ("immigration problems unrelated to Germany") would otherwise pull in
 *                  exactly the documents the topic excludes.
 *  2. boilerplate: remove topic phrasing words that appear in nearly every topic but say
 *                  nothing about the information need ("documents", "relevant", "discuss").
 *  3. Analyze each part with the index analyzer; each occurrence of a term adds the weight
 *     of the part it came from (title most precise -> highest; narrative noisiest -> lowest).
 *  4. proximity (optional): for adjacent words inside a title phrase ("peace talks") add a
 *     sloppy phrase clause, rewarding documents where the words occur near each other.
 *     This is a simplified form of Metzler &amp; Croft's Sequential Dependence Model (2005).
 */
public final class QueryBuilder {

    /** Words common in topic phrasing but not in what the user is looking for. Removed from queries only. */
    static final Set<String> BOILERPLATE = Set.of(
            "document", "documents", "relevant", "relevance", "irrelevant", "discuss", "discusses",
            "discussing", "discussion", "describe", "describes", "describing", "description",
            "identify", "identifies", "identifying", "mention", "mentions", "mentioned",
            "information", "report", "reports", "reported", "reporting", "include", "includes",
            "including", "provide", "provides", "contain", "contains", "find", "pertaining",
            "concerning", "regarding", "specific", "specifically", "particular", "considered",
            "issue", "issues", "item", "items", "article", "articles", "example", "examples",
            "focus", "focuses", "interest", "interested", "useful", "cite", "cites", "refer",
            "refers", "reference", "addressed", "address", "addresses", "given", "will", "e.g", "i.e");

    /** A narrative sentence containing any of these describes non-relevant documents. */
    private static final Pattern NEGATIVE = Pattern.compile(
            "(?i)\\b(not relevant|irrelevant|non-relevant|nonrelevant|not of interest|not be relevant)\\b");

    private static final Pattern SENTENCE_SPLIT = Pattern.compile("(?<=[.;!?])\\s+");
    private static final Pattern WORD = Pattern.compile("[A-Za-z0-9][A-Za-z0-9.'-]*");

    /**
     * maxDf: description/narrative terms whose document frequency is above this fraction of the
     * collection are dropped (0 = off). Title terms are always kept.
     */
    public record Options(float titleW, float descW, float narrW,
                          boolean removeBoilerplate, boolean negFilter,
                          float titleFieldBoost, float proximityW, int proximitySlop,
                          float maxDf) {}

    /** What gets sent to Lucene: weighted single terms plus (optionally) title word pairs. */
    public record WeightedQuery(Map<String, Float> terms, List<String[]> titlePairs) {
        public WeightedQuery withTerms(Map<String, Float> newTerms) { return new WeightedQuery(newTerms, titlePairs); }
    }

    private final TrecAnalyzer analyzer;
    private final Options opt;
    private final IndexReader reader;   // for document frequencies (maxDf); may be null when maxDf is off

    public QueryBuilder(TrecAnalyzer analyzer, Options opt, IndexReader reader) {
        this.analyzer = analyzer;
        this.opt = opt;
        this.reader = reader;
    }

    public WeightedQuery build(TopicParser.Topic topic) {
        Map<String, Float> weights = new LinkedHashMap<>();
        addTerms(weights, topic.title(), opt.titleW());
        addTerms(weights, topic.description(), opt.descW());
        addTerms(weights, opt.negFilter() ? positiveNarrative(topic.narrative()) : topic.narrative(), opt.narrW());
        if (opt.maxDf() > 0 && reader != null) dropCommonTerms(weights, topic.title());
        return new WeightedQuery(weights, titlePairs(topic.title()));
    }

    /**
     * Removes description/narrative terms that occur in more than maxDf of all documents.
     * Such words ("new", "studi", "factor", "happen") are frequent across the whole collection,
     * so they match many documents while saying little about the topic. This is the
     * IDF-based query term selection idea; see e.g. Bendersky &amp; Croft (2008) on key concepts
     * in verbose queries. Title terms are kept even if common: the title is the user's own
     * short statement of the need.
     */
    private void dropCommonTerms(Map<String, Float> weights, String title) {
        Set<String> titleTerms = new java.util.HashSet<>(analyzer.analyze(Indexer.CONTENT, title));
        double n = reader.numDocs();
        weights.keySet().removeIf(t -> {
            if (titleTerms.contains(t)) return false;
            try {
                return reader.docFreq(new Term(Indexer.CONTENT, t)) / n > opt.maxDf();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }

    /** Keeps only narrative sentences that describe what IS relevant. */
    static String positiveNarrative(String narrative) {
        StringBuilder sb = new StringBuilder();
        for (String sentence : SENTENCE_SPLIT.split(narrative)) {
            if (!NEGATIVE.matcher(sentence).find()) sb.append(sentence).append(' ');
        }
        return sb.toString();
    }

    private void addTerms(Map<String, Float> weights, String text, float weight) {
        if (weight <= 0 || text.isBlank()) return;
        String filtered = opt.removeBoilerplate() ? removeBoilerplate(text) : text;
        for (String term : analyzer.analyze(Indexer.CONTENT, filtered)) {
            weights.merge(term, weight, Float::sum);
        }
    }

    private static String removeBoilerplate(String text) {
        StringBuilder sb = new StringBuilder();
        Matcher m = WORD.matcher(text);
        while (m.find()) {
            String w = m.group();
            // Strip a sentence-final or abbreviation dot so "i.e." and "documents." match the list.
            String key = w.toLowerCase().replaceAll("\\.+$", "");
            if (!BOILERPLATE.contains(key)) sb.append(w).append(' ');
        }
        return sb.toString();
    }

    /** Adjacent analyzed words within each comma-separated title phrase. "Ireland, peace talks" -> [peac, talk]. */
    private List<String[]> titlePairs(String title) {
        List<String[]> pairs = new ArrayList<>();
        for (String phrase : title.split("[,;]")) {
            List<String> toks = analyzer.analyze(Indexer.CONTENT, phrase);
            for (int i = 0; i + 1 < toks.size(); i++) pairs.add(new String[]{toks.get(i), toks.get(i + 1)});
        }
        return pairs;
    }

    /**
     * Builds: OR over terms of ( content:term^w + title:term^(w*titleFieldBoost) )
     *         + OR over title pairs of "a b"~slop ^ proximityW.
     * SHOULD clauses mean a document needs to match only some terms; its score is the
     * weighted sum of per-clause scores computed by the chosen Similarity (BM25 / LM).
     */
    public Query toLucene(WeightedQuery q) {
        BooleanQuery.Builder b = new BooleanQuery.Builder();
        for (Map.Entry<String, Float> e : q.terms().entrySet()) {
            String t = e.getKey();
            float w = e.getValue();
            b.add(new BoostQuery(new TermQuery(new Term(Indexer.CONTENT, t)), w), BooleanClause.Occur.SHOULD);
            if (opt.titleFieldBoost() > 0) {
                b.add(new BoostQuery(new TermQuery(new Term(Indexer.TITLE, t)), w * opt.titleFieldBoost()),
                        BooleanClause.Occur.SHOULD);
            }
        }
        if (opt.proximityW() > 0) {
            // Pair weights are relative to the total term weight so they scale like the rest of the query.
            float total = (float) q.terms().values().stream().mapToDouble(Float::doubleValue).sum();
            float w = opt.proximityW() * total / Math.max(1, q.terms().size());
            for (String[] p : q.titlePairs()) {
                Query phrase = new PhraseQuery(opt.proximitySlop(), Indexer.CONTENT, p[0], p[1]);
                b.add(new BoostQuery(phrase, w), BooleanClause.Occur.SHOULD);
            }
        }
        return b.build();
    }

    /** Debug helper: shows the query terms for a topic, heaviest first. */
    public static String describe(Map<String, Float> weights) {
        StringBuilder sb = new StringBuilder();
        weights.entrySet().stream()
                .sorted(Map.Entry.<String, Float>comparingByValue().reversed())
                .forEach(e -> sb.append(String.format("%s^%.2f ", e.getKey(), e.getValue())));
        return sb.toString().trim();
    }
}
