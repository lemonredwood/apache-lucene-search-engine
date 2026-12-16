package org.cs7is3;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses the TREC Disk 4 & 5 SGML files into (docno, title, body) records.
 *
 * Every file contains many documents of the form
 * <pre>
 *   &lt;DOC&gt;
 *   &lt;DOCNO&gt; FT911-1 &lt;/DOCNO&gt;
 *   ...source-specific tags...
 *   &lt;TEXT&gt; the article &lt;/TEXT&gt;
 *   &lt;/DOC&gt;
 * </pre>
 * The four sources use different tags for the title:
 * <ul>
 *   <li>Financial Times:  &lt;HEADLINE&gt;</li>
 *   <li>LA Times:         &lt;HEADLINE&gt; (wrapped in &lt;P&gt; tags)</li>
 *   <li>FBIS:             &lt;TI&gt; inside &lt;HEADER&gt;</li>
 *   <li>Federal Register: &lt;DOCTITLE&gt; (inside &lt;TEXT&gt;)</li>
 * </ul>
 * The SGML is not strictly well-formed (FR94 has unclosed tags, HTML-like
 * comments and entities such as &amp;hyph;), so a forgiving regex parser
 * is used instead of an XML parser.
 *
 * Fields deliberately ignored: dates, bylines, page numbers, PROFILE codes,
 * FBIS header codes, FR94 agency/CFR codes. They add noise words such as
 * "FT 14 MAY 91" that never appear in topics.
 */
public final class TrecDocParser {

    public record TrecDoc(String docno, String title, String body) {}

    // (?s) = DOTALL so "." also matches newlines; "*?" = non-greedy, stops at the first closing tag.
    private static final Pattern DOC      = Pattern.compile("(?s)<DOC>(.*?)</DOC>");
    private static final Pattern DOCNO    = Pattern.compile("(?s)<DOCNO>(.*?)</DOCNO>");
    private static final Pattern HEADLINE = Pattern.compile("(?s)<HEADLINE>(.*?)</HEADLINE>");
    private static final Pattern TI       = Pattern.compile("(?s)<TI>(.*?)</TI>");
    private static final Pattern DOCTITLE = Pattern.compile("(?s)<DOCTITLE>(.*?)</DOCTITLE>");
    private static final Pattern TEXT     = Pattern.compile("(?s)<TEXT>(.*?)</TEXT>");

    // FBIS bodies start with "Language: <F P=105> English </F> Article Type:<F P=106> BFN </F>".
    // Without this, "english"/"language" appear in ~130k docs and pollute RM3 expansion terms.
    private static final Pattern FBIS_META = Pattern.compile("(?s)(Language|Article Type):\\s*<F P=\\d+>.*?</F>");
    private static final Pattern COMMENT  =Pattern.compile("(?s)<!--.*?-->");  // FR94 "<!-- PJG ... -->" layout codes
    private static final Pattern TAG      = Pattern.compile("<[^>]*>");          // any remaining tag
    private static final Pattern ENTITY   = Pattern.compile("&[a-zA-Z0-9]+;");   // &hyph; &amp; &blank; ...
    private static final Pattern SPACES   = Pattern.compile("\\s+");

    private TrecDocParser() {}

    public static List<TrecDoc> parseFile(Path file) throws IOException {
        // The collection predates UTF-8; ISO-8859-1 maps every byte to a char, so it never fails.
        String content = Files.readString(file, StandardCharsets.ISO_8859_1);
        List<TrecDoc> docs = new ArrayList<>();

        Matcher m = DOC.matcher(content);
        while (m.find()) {
            String raw = m.group(1);
            String docno = first(DOCNO, raw);
            if (docno == null || docno.isBlank()) continue;

            String title = first(HEADLINE, raw);
            if (title == null) title = first(TI, raw);
            if (title == null) title = first(DOCTITLE, raw);

            docs.add(new TrecDoc(docno.trim(), clean(title), clean(all(TEXT, raw))));
        }
        return docs;
    }

    /** Content of the first match of a tag, or null. */
    private static String first(Pattern p, String s) {
        Matcher m = p.matcher(s);
        return m.find() ? m.group(1) : null;
    }

    /** Content of every match of a tag, joined (some docs have several TEXT blocks). */
    private static String all(Pattern p, String s) {
        StringBuilder sb = new StringBuilder();
        Matcher m = p.matcher(s);
        while (m.find()) sb.append(m.group(1)).append(' ');
        return sb.toString();
    }

    /** Strips comments, tags and entities, and collapses whitespace. */
    static String clean(String s) {
        if (s == null) return "";
        s = FBIS_META.matcher(s).replaceAll(" ");
        s = COMMENT.matcher(s).replaceAll(" ");
        s = TAG.matcher(s).replaceAll(" ");
        s = ENTITY.matcher(s).replaceAll(" ");
        return SPACES.matcher(s).replaceAll(" ").trim();
    }
}
