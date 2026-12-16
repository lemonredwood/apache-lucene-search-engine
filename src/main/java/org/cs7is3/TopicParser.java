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
 * Reads the TREC topics file. Each topic looks like:
 * <pre>
 *   &lt;top&gt;
 *   &lt;num&gt; Number: 401
 *   &lt;title&gt; foreign minorities, Germany
 *   &lt;desc&gt; Description: What language and cultural differences ...
 *   &lt;narr&gt; Narrative: A relevant document will focus on ...
 *   &lt;/top&gt;
 * </pre>
 * Note the tags are not closed; each field runs until the next tag.
 */
public final class TopicParser {

    public record Topic(String number, String title, String description, String narrative) {}

    private static final Pattern TOP   = Pattern.compile("(?s)<top>(.*?)</top>");
    private static final Pattern NUM   = Pattern.compile("(?s)<num>\\s*Number:\\s*(\\d+)");
    private static final Pattern TITLE = Pattern.compile("(?s)<title>(.*?)(?=<desc>)");
    private static final Pattern DESC  = Pattern.compile("(?s)<desc>\\s*Description:(.*?)(?=<narr>)");
    private static final Pattern NARR  = Pattern.compile("(?s)<narr>\\s*Narrative:(.*)");

    private TopicParser() {}

    public static List<Topic> parse(Path file) throws IOException {
        String text = Files.readString(file, StandardCharsets.ISO_8859_1);
        List<Topic> topics = new ArrayList<>();
        Matcher m = TOP.matcher(text);
        while (m.find()) {
            String t = m.group(1);
            topics.add(new Topic(grab(NUM, t), grab(TITLE, t), grab(DESC, t), grab(NARR, t)));
        }
        return topics;
    }

    private static String grab(Pattern p, String s) {
        Matcher m = p.matcher(s);
        return m.find() ? m.group(1).replaceAll("\\s+", " ").trim() : "";
    }
}
