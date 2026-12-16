package org.cs7is3;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.CharArraySet;
import org.apache.lucene.analysis.LowerCaseFilter;
import org.apache.lucene.analysis.StopFilter;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.Tokenizer;
import org.apache.lucene.analysis.en.EnglishAnalyzer;
import org.apache.lucene.analysis.en.EnglishMinimalStemFilter;
import org.apache.lucene.analysis.en.EnglishPossessiveFilter;
import org.apache.lucene.analysis.en.KStemFilter;
import org.apache.lucene.analysis.en.PorterStemFilter;
import org.apache.lucene.analysis.miscellaneous.ASCIIFoldingFilter;
import org.apache.lucene.analysis.snowball.SnowballFilter;
import org.apache.lucene.analysis.standard.StandardTokenizer;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.tartarus.snowball.ext.EnglishStemmer;

/**
 * The text-processing pipeline used for BOTH documents and queries.
 * Using the same pipeline on both sides is essential: a query term only
 * matches if it is turned into exactly the same token as in the index.
 *
 * Pipeline:  "The Minister's Talks were DELAYED"
 *   StandardTokenizer   -> [The] [Minister's] [Talks] [were] [DELAYED]
 *   EnglishPossessive   -> [The] [Minister] [Talks] [were] [DELAYED]
 *   LowerCase           -> [the] [minister] [talks] [were] [delayed]
 *   ASCIIFolding        -> é -> e, etc. (FBIS has many transliterated foreign names)
 *   StopFilter          -> [minister] [talks] [delayed]
 *   Stemmer             -> porter: [minist] [talk] [delai]   kstem: [minister] [talk] [delay]
 *
 * Variants are chosen by name ("porter", "kstem", ...). The name is saved in the
 * index (see Indexer), so searching always uses the analyzer the index was built with.
 *
 *   porter         SMART stop list + Porter       (aggressive stemmer, classic default)
 *   kstem          SMART stop list + Krovetz      (dictionary-based; conservative, keeps real words)
 *   snowball       SMART stop list + Snowball/Porter2 (Porter's improved version)
 *   minimal        SMART stop list + plural-only stemmer
 *   nostem         SMART stop list, no stemming
 *   english        Lucene's 33-word stop list + Porter (≈ Lucene's EnglishAnalyzer)
 *   porter-nostop  no stop words + Porter
 *
 * Adding the suffix "-us" to any variant (e.g. "porter-us") also rewrites British spellings to
 * American ones before stop words and stemming (see DialectFilter).
 */
public class TrecAnalyzer extends Analyzer {

    public static final List<String> VARIANTS =
            List.of("porter", "kstem", "snowball", "minimal", "nostem", "english", "porter-nostop");
    public static final String US_SUFFIX = "-us";

    private final String name;
    private final String stemmer;
    private final CharArraySet stopWords;   // null = no stop filter
    private final boolean dialect;          // British -> American spelling

    public TrecAnalyzer() { this("porter"); }

    public TrecAnalyzer(String fullName) {
        this.name = fullName;
        this.dialect = fullName.endsWith(US_SUFFIX);
        String name = dialect ? fullName.substring(0, fullName.length() - US_SUFFIX.length()) : fullName;
        switch (name) {
            case "porter", "kstem", "snowball", "minimal", "nostem" -> { stemmer = name; stopWords = loadSmartStopWords(); }
            case "english"       -> { stemmer = "porter"; stopWords = EnglishAnalyzer.ENGLISH_STOP_WORDS_SET; }
            case "porter-nostop" -> { stemmer = "porter"; stopWords = null; }
            default -> throw new IllegalArgumentException("Unknown analyzer '" + name + "'. Options: " + VARIANTS);
        }
    }

    public String name() { return name; }

    @Override
    protected TokenStreamComponents createComponents(String fieldName) {
        Tokenizer source = new StandardTokenizer();
        TokenStream ts = new EnglishPossessiveFilter(source);
        ts = new LowerCaseFilter(ts);
        ts = new ASCIIFoldingFilter(ts);
        if (dialect) ts = new DialectFilter(ts);
        if (stopWords != null) ts = new StopFilter(ts, stopWords);
        ts = switch (stemmer) {
            case "porter"   -> new PorterStemFilter(ts);
            case "kstem"    -> new KStemFilter(ts);
            case "snowball" -> new SnowballFilter(ts, new EnglishStemmer());
            case "minimal"  -> new EnglishMinimalStemFilter(ts);
            default         -> ts;   // nostem
        };
        return new TokenStreamComponents(source, ts);
    }

    /** Runs text through the analyzer and returns the resulting tokens (in order). */
    public List<String> analyze(String field, String text) {
        List<String> tokens = new ArrayList<>();
        try (TokenStream ts = tokenStream(field, text)) {
            CharTermAttribute term = ts.addAttribute(CharTermAttribute.class);
            ts.reset();                       // required by the TokenStream contract
            while (ts.incrementToken()) tokens.add(term.toString());
            ts.end();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return tokens;
    }

    private static CharArraySet loadSmartStopWords() {
        CharArraySet set = new CharArraySet(600, true);
        try (InputStream in = TrecAnalyzer.class.getResourceAsStream("/stopwords.txt");
             BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                line = line.trim();
                if (!line.isEmpty() && !line.startsWith("#")) set.add(line);
            }
        } catch (IOException | NullPointerException e) {
            throw new IllegalStateException("Could not load stopwords.txt from the classpath", e);
        }
        return set;
    }
}
