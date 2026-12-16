package org.cs7is3;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

import org.apache.lucene.analysis.CharArrayMap;
import org.apache.lucene.analysis.TokenFilter;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;

/**
 * Rewrites British spellings to American ones ("behaviour" -> "behavior", "tyres" -> "tires",
 * "organisation" -> "organization"), so both spellings become the same index term.
 *
 * Why: the Financial Times (about 40% of the collection) is written in British English, while the
 * LA Times, the Federal Register and most of FBIS, and the topics themselves, use American spelling.
 * The Porter stemmer does not unify the two (behaviour -> "behaviour" but behavior -> "behavior";
 * organisation -> "organis" but organization -> "organ"), so without this a topic about
 * "automobile tires" cannot match an FT article about "car tyres".
 *
 * The word list (uk2us.txt) expects lower-cased input, so this filter runs after LowerCaseFilter
 * and before the stop filter and stemmer.
 */
public final class DialectFilter extends TokenFilter {

    private static final CharArrayMap<String> UK_TO_US = load();

    private final CharTermAttribute term = addAttribute(CharTermAttribute.class);

    public DialectFilter(TokenStream in) {
        super(in);
    }

    @Override
    public boolean incrementToken() throws IOException {
        if (!input.incrementToken()) return false;
        String us = UK_TO_US.get(term.buffer(), 0, term.length());
        if (us != null) term.setEmpty().append(us);
        return true;
    }

    private static CharArrayMap<String> load() {
        CharArrayMap<String> map = new CharArrayMap<>(1200, false);
        try (InputStream in = DialectFilter.class.getResourceAsStream("/uk2us.txt");
             BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#")) continue;
                String[] pair = line.split("\\s+");
                if (pair.length == 2) map.put(pair[0], pair[1]);
            }
        } catch (IOException | NullPointerException e) {
            throw new IllegalStateException("Could not load uk2us.txt from the classpath", e);
        }
        return map;
    }
}
