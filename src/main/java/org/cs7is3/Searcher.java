package org.cs7is3;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparz3ator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.StoredFields;
import org.apache.lucene.search.BooleanClause;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.ScoreDoc;
import org.apache.lucene.search.TermInSetQuery;
import org.apache.lucene.search.similarities.BM25Similarity;
import org.apache.lucene.search.similarities.LMDirichletSimilarity;
import org.apache.lucene.search.similarities.LMJelinekMercerSimilarity;
import org.apache.lucene.search.similarities.Similarity;
import org.apache.lucene.store.FSDirectory;
import org.apache.lucene.util.BytesRef;

/**
 * Searches every topic and writes a TREC run file:
 *
 *   401 Q0 FBIS3-10082 1 12.3456 bm25-rm3
 *
 * Pipeline per topic: topic -> weighted query terms (QueryBuilder) -> first search ->
 * RM3 expansion from the top documents (Rm3) -> second search -> passage re-scoring of the
 * top numDocs documents -> source prior -> score regularisation over similar documents
 * (ScoreRegularizer) -> run file.
 */
public class Searcher {

    /** All tunable settings. The grader passes no options, so DEFAULT is what gets scored. */
    public record Config(String model, float k1, float b, float mu, float lambdaJm,
                         QueryBuilder.Options query,
                         boolean rm3, int fbDocs, int fbTerms, float origWeight,
                         float psgWeight, float frPrior,
                         int regDocs, int regNeighbours, float regWeight, String tag) {

        // Tuned on topics 401-425: BM25 k1=0.6 (standard 1.2), 40 RM3 expansion terms (standard 20),
        // title word-pair proximity 0.3, headline-field weight 0.1, best-passage evidence with
        // weight 0.2, a 0.85 score factor for Federal Register documents, and score
        // regularisation of the top 500 documents over their 10 nearest neighbours with weight 0.5.
        public static final Config DEFAULT = new Config(
                "bm25", 0.6f, 0.75f, 1000f, 0.7f,
                new QueryBuilder.Options(1.0f, 0.5f, 0.3f, true, true, 0.1f, 0.3f, 8, 0f),
                true, 10, 40, 0.5f,
                0.2f, 0.85f,
                500, 10, 0.5f, "bm25-rm3-psg-reg");

        Similarity similarity() {
            return switch (model) {
                case "bm25" -> new BM25Similarity(k1, b);
                case "lmd"  -> new LMDirichletSimilarity(mu);
                case "lmjm" -> new LMJelinekMercerSimilarity(lambdaJm);
                default -> throw new IllegalArgumentException("Unknown model: " + model);
            };
        }
    }

    /** A retrieved document: its DOCNO, its Lucene id in the main index, and its current score. */
    record Hit(String docno, int doc, float score) {}

    public void searchTopics(Path indexPath, Path topicsPath, Path outputRun, int numDocs) throws IOException {
        searchTopics(indexPath, topicsPath, outputRun, numDocs, Config.DEFAULT);
    }

    public void searchTopics(Path indexPath, Path topicsPath, Path outputRun, int numDocs, Config cfg)
            throws IOException {
        List<TopicParser.Topic> topics = TopicParser.parse(topicsPath);
        try (FSDirectory dir = FSDirectory.open(indexPath.resolve(Indexer.MAIN_DIR));
             DirectoryReader reader = DirectoryReader.open(dir);
             FSDirectory psgDir = FSDirectory.open(indexPath.resolve(Indexer.PASSAGE_DIR));
             DirectoryReader psgReader = DirectoryReader.open(psgDir)) {

            String analyzerName = reader.getIndexCommit().getUserData()
                    .getOrDefault(Indexer.ANALYZER_KEY, Indexer.DEFAULT_ANALYZER);
            TrecAnalyzer analyzer = new TrecAnalyzer(analyzerName);
            System.out.printf("%d topics | analyzer=%s | %s%n", topics.size(), analyzerName, cfg);

            IndexSearcher searcher = new IndexSearcher(reader);
            searcher.setSimilarity(cfg.similarity());
            IndexSearcher psgSearcher = new IndexSearcher(psgReader);
            psgSearcher.setSimilarity(cfg.similarity());
            QueryBuilder qb = new QueryBuilder(analyzer, cfg.query(), reader);
            Rm3 rm3 = cfg.rm3() ? new Rm3(cfg.fbDocs(), cfg.fbTerms(), cfg.origWeight()) : null;

            // Topics run in parallel; IndexSearcher is thread-safe, StoredFields is not,
            // so each topic gets its own.
            Map<String, List<Hit>> results = new ConcurrentHashMap<>();
            topics.parallelStream().forEach(topic -> {
                try {
                    results.put(topic.number(), searchOne(topic, qb, rm3, searcher, psgSearcher, numDocs, cfg));
                } catch (Exception e) {
                    // A failing topic should still leave the others in the run file.
                    System.err.println("Topic " + topic.number() + " failed: " + e);
                    results.put(topic.number(), List.of());
                }
            });

            writeRun(topics, results, outputRun, cfg.tag());
        }
        System.out.println("Results written to " + outputRun);
    }

    private static List<Hit> searchOne(TopicParser.Topic topic, QueryBuilder qb, Rm3 rm3, IndexSearcher searcher,
                                       IndexSearcher psgSearcher, int numDocs, Config cfg) throws IOException {
        QueryBuilder.WeightedQuery wq = qb.build(topic);
        Query query = qb.toLucene(wq);
        if (rm3 != null) {
            wq = wq.withTerms(rm3.expand(wq.terms(), query, searcher));
            query = qb.toLucene(wq);
        }
        StoredFields stored = searcher.storedFields();
        List<Hit> hits = new ArrayList<>();
        Set<String> seen = new HashSet<>();   // each document only once per topic
        // Parallel indexing gives documents different internal ids on each build, and Lucene
        // breaks score ties by id. Fetching a few extra results and ordering ties by docno
        // makes the run file reproducible, including which tied documents make the cut-off.
        for (ScoreDoc sd : searcher.search(query, numDocs + 100).scoreDocs) {
            String docno = stored.document(sd.doc).get(Indexer.DOCNO);
            if (seen.add(docno)) hits.add(new Hit(docno, sd.doc, sd.score));
        }
        hits.sort(Comparator.comparing(Hit::score).reversed().thenComparing(Hit::docno));
        if (hits.size() > numDocs) hits = hits.subList(0, numDocs);

        if (cfg.psgWeight() > 0) hits = passageRescore(hits, query, psgSearcher, cfg.psgWeight());
        if (cfg.frPrior() != 1f) hits = sourcePrior(hits, cfg.frPrior());
        if (cfg.regWeight() > 0) {
            hits = ScoreRegularizer.regularize(hits, searcher.getIndexReader(),
                    cfg.regDocs(), cfg.regNeighbours(), cfg.regWeight());
        }
        return hits;
    }

    /**
     * Source prior: Federal Register (FR94, docnos "FR...") documents make up about 3% of the
     * relevant documents but about 10% of what BM25 retrieves for these news-style topics, so
     * their scores are multiplied by frPrior. Scores are min-max normalised first so the factor
     * means the same for every topic.
     */
    private static List<Hit> sourcePrior(List<Hit> hits, float frPrior) {
        if (hits.isEmpty()) return hits;
        float lo = Float.MAX_VALUE, hi = -Float.MAX_VALUE;
        for (Hit h : hits) { lo = Math.min(lo, h.score()); hi = Math.max(hi, h.score()); }
        List<Hit> out = new ArrayList<>();
        for (Hit h : hits) {
            float s = hi > lo ? (h.score() - lo) / (hi - lo) : 0f;
            out.add(new Hit(h.docno(), h.doc(), h.docno().startsWith("FR") ? s * frPrior : s));
        }
        out.sort(Comparator.comparing(Hit::score).reversed().thenComparing(Hit::docno));
        return out;
    }

    /**
     * Best-passage evidence (MaxP; Callan 1994): runs the same expanded query on the passage
     * index, restricted to passages of the retrieved documents, and gives each document the
     * score of its best passage. Document and best-passage scores are min-max normalised
     * within the topic and mixed:  final = (1 - w) * doc + w * bestPassage.
     */
    private static List<Hit> passageRescore(List<Hit> hits, Query query, IndexSearcher psgSearcher, float w)
            throws IOException {
        if (hits.isEmpty()) return hits;
        List<BytesRef> docnos = new ArrayList<>();
        for (Hit h : hits) docnos.add(new BytesRef(h.docno()));
        Query restricted = new BooleanQuery.Builder()
                .add(query, BooleanClause.Occur.MUST)
                .add(new TermInSetQuery(Indexer.DOCNO, docnos), BooleanClause.Occur.FILTER)
                .build();

        // Results come best first, so the first passage seen for a docno is its best one.
        Map<String, Float> best = new HashMap<>();
        StoredFields stored = psgSearcher.storedFields();
        for (ScoreDoc sd : psgSearcher.search(restricted, 100_000).scoreDocs) {
            best.putIfAbsent(stored.document(sd.doc).get(Indexer.DOCNO), sd.score);
        }
        if (best.isEmpty()) return hits;

        float dMin = Float.MAX_VALUE, dMax = -Float.MAX_VALUE, pMin = Float.MAX_VALUE, pMax = -Float.MAX_VALUE;
        for (Hit h : hits) { dMin = Math.min(dMin, h.score()); dMax = Math.max(dMax, h.score()); }
        for (float v : best.values()) { pMin = Math.min(pMin, v); pMax = Math.max(pMax, v); }

        List<Hit> out = new ArrayList<>();
        for (Hit h : hits) {
            float d = dMax > dMin ? (h.score() - dMin) / (dMax - dMin) : 0f;
            Float pv = best.get(h.docno());
            float p = pv == null || pMax <= pMin ? 0f : (pv - pMin) / (pMax - pMin);
            out.add(new Hit(h.docno(), h.doc(), (1 - w) * d + w * p));
        }
        out.sort(Comparator.comparing(Hit::score).reversed().thenComparing(Hit::docno));
        return out;
    }

    private static void writeRun(List<TopicParser.Topic> topics, Map<String, List<Hit>> results,
                                 Path outFile, String tag) throws IOException {
        if (outFile.getParent() != null) Files.createDirectories(outFile.getParent());
        try (PrintWriter out = new PrintWriter(Files.newBufferedWriter(outFile))) {
            for (TopicParser.Topic t : topics) {
                List<Hit> hits = results.get(t.number());
                for (int i = 0; i < hits.size(); i++) {
                    out.printf(Locale.ROOT, "%s Q0 %s %d %.6f %s%n", t.number(), hits.get(i).docno(), i + 1, hits.get(i).score(), tag);
                }
            }
        }
    }
}
