package org.cs7is3;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.FieldType;
import org.apache.lucene.document.StringField;
import org.apache.lucene.document.TextField;
import org.apache.lucene.index.IndexOptions;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.search.similarities.BM25Similarity;
import org.apache.lucene.store.FSDirectory;

/**
 * Builds the Lucene indexes from the "Assignment Two" collection, inside the --index folder:
 *   main/      one Lucene document per article (used for retrieval and RM3)
 *   passages/  each article split into overlapping 150-word passages (used for best-passage evidence)
 *
 * Fields per document:
 *   docno   - exact identifier (not tokenized), stored so it can be written to the run file.
 *   title   - headline only, searched with a small extra weight.
 *   content - headline + body. The main search field. Term vectors are stored so RM3 can
 *             read the term frequencies of the top-ranked documents.
 */
public class Indexer {

    public static final String DOCNO = "docno";
    public static final String TITLE = "title";
    public static final String CONTENT = "content";
    /** Key under which the analyzer name is stored in the index, so search uses the same one. */
    public static final String ANALYZER_KEY = "analyzer";
    /** Porter stemming plus British -> American spelling normalisation (see TrecAnalyzer, DialectFilter). */
    public static final String DEFAULT_ANALYZER = "porter-us";
    public static final String MAIN_DIR = "main";
    public static final String PASSAGE_DIR = "passages";
    public static final int PASSAGE_SIZE = 150;   // words; consecutive passages overlap by half

    /** Tokenized, positions indexed (for phrase queries), term vectors stored (for RM3), text not stored. */
    static final FieldType CONTENT_TYPE = new FieldType();
    static {
        CONTENT_TYPE.setIndexOptions(IndexOptions.DOCS_AND_FREQS_AND_POSITIONS);
        CONTENT_TYPE.setTokenized(true);
        CONTENT_TYPE.setStored(false);
        CONTENT_TYPE.setStoreTermVectors(true);
        CONTENT_TYPE.freeze();
    }

    public void buildIndex(Path docsPath, Path indexPath) throws IOException {
        buildIndex(docsPath, indexPath.resolve(MAIN_DIR), DEFAULT_ANALYZER, 0);
        buildIndex(docsPath, indexPath.resolve(PASSAGE_DIR), DEFAULT_ANALYZER, PASSAGE_SIZE);
    }

    /** passageSize 0 = one Lucene document per article; otherwise one per passage of that many words. */
    public void buildIndex(Path docsPath, Path indexPath, String analyzerName, int passageSize) throws IOException {
        List<Path> files;
        try (Stream<Path> walk = Files.walk(docsPath)) {
            files = walk.filter(Files::isRegularFile).filter(Indexer::isDataFile).sorted().toList();
        }
        System.out.printf("Found %d data files under %s, analyzer=%s, building %s%n", files.size(), docsPath,
                analyzerName, passageSize > 0 ? passageSize + "-word passage index" : "document index");

        IndexWriterConfig cfg = new IndexWriterConfig(new TrecAnalyzer(analyzerName));
        cfg.setOpenMode(IndexWriterConfig.OpenMode.CREATE);
        cfg.setRAMBufferSizeMB(256);
        // Only affects how document length is encoded; BM25 and LM similarities share the
        // encoding, so the model can still be switched at search time.
        cfg.setSimilarity(new BM25Similarity());

        AtomicLong docs = new AtomicLong();
        AtomicLong failedFiles = new AtomicLong();

        try (FSDirectory dir = FSDirectory.open(indexPath);
             IndexWriter writer = new IndexWriter(dir, cfg)) {

            // IndexWriter is thread-safe, so files are parsed and added in parallel.
            files.parallelStream().forEach(file -> {
                try {
                    for (TrecDocParser.TrecDoc d : TrecDocParser.parseFile(file)) {
                        if (passageSize > 0) {
                            for (String p : passages(d.body(), passageSize)) writer.addDocument(toPassage(d, p));
                        } else {
                            writer.addDocument(toLucene(d));
                        }
                        long n = docs.incrementAndGet();
                        if (n % 100_000 == 0) System.out.printf("  %,d docs indexed%n", n);
                    }
                } catch (Exception e) {
                    // One unreadable file should not stop the whole run.
                    failedFiles.incrementAndGet();
                    System.err.println("Skipping " + file + ": " + e);
                }
            });

            writer.setLiveCommitData(Map.of(ANALYZER_KEY, analyzerName).entrySet());
            writer.forceMerge(1);
        }

        System.out.printf("Indexed %,d documents (%d files skipped) -> %s%n", docs.get(), failedFiles.get(), indexPath);
    }

    private static Document toLucene(TrecDocParser.TrecDoc d) {
        Document doc = new Document();
        doc.add(new StringField(DOCNO, d.docno(), Field.Store.YES));
        doc.add(new TextField(TITLE, d.title(), Field.Store.NO));
        doc.add(new Field(CONTENT, d.title() + "\n" + d.body(), CONTENT_TYPE));
        return doc;
    }

    /** Overlapping windows of `size` words, each starting size/2 words after the previous one. */
    static List<String> passages(String body, int size) {
        String[] words = body.split(" ");
        List<String> out = new ArrayList<>();
        int stride = Math.max(1, size / 2);
        for (int start = 0; ; start += stride) {
            out.add(String.join(" ", Arrays.copyOfRange(words, start, Math.min(words.length, start + size))));
            if (start + size >= words.length) break;
        }
        return out;
    }

    /** A passage keeps its article's docno and headline; no term vectors are needed here. */
    private static Document toPassage(TrecDocParser.TrecDoc d, String passage) {
        Document doc = new Document();
        doc.add(new StringField(DOCNO, d.docno(), Field.Store.YES));
        doc.add(new TextField(TITLE, d.title(), Field.Store.NO));
        doc.add(new TextField(CONTENT, d.title() + "\n" + passage, Field.Store.NO));
        return doc;
    }

    /** Skips the collection's read-me files, DTDs and hidden files. */
    static boolean isDataFile(Path p) {
        String name = p.getFileName().toString().toLowerCase();
        String parent = p.getParent() == null ? "" : p.getParent().getFileName().toString().toLowerCase();
        return !name.startsWith(".")
                && !name.startsWith("read")
                && !name.endsWith(".dtd")
                && !name.endsWith(".pdf")
                && !parent.equals("dtds");
    }
}
