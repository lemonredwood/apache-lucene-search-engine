package org.cs7is3;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/**
 * Command-line entry point. The grader runs exactly these two commands:
 *
 *   java -jar target/cs7is3-search-1.0.0.jar index  --docs "Assignment Two" --index index
 *   java -jar target/cs7is3-search-1.0.0.jar search --index index --topics topics \
 *        --output runs/student.run --numDocs 1000
 *
 * The grader may pass different paths (for example --docs /data), so never
 * hard-code them. You can add your own options, but keep these working.
 */
public class App {

    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            usage("missing command");
        }
        String command = args[0];
        Map<String, String> opts = parseOptions(args);

        switch (command) {
            case "index" -> {
                Path docs = Path.of(required(opts, "docs"));
                Path index = Path.of(required(opts, "index"));
                if (!Files.isDirectory(docs)) {
                    usage("--docs folder not found: " + docs);
                }
                Files.createDirectories(index);
                long start = System.currentTimeMillis();
                new Indexer().buildIndex(docs, index);
                System.out.printf("Indexing finished in %.1fs%n", (System.currentTimeMillis() - start) / 1000.0);
            }
            case "search" -> {
                Path index = Path.of(required(opts, "index"));
                Path topics = Path.of(required(opts, "topics"));
                Path output = Path.of(required(opts, "output"));
                int numDocs = Integer.parseInt(opts.getOrDefault("numDocs", "1000"));
                if (output.getParent() != null) {
                    Files.createDirectories(output.getParent());
                }
                long start = System.currentTimeMillis();
                new Searcher().searchTopics(index, topics, output, numDocs);
                System.out.printf("Search finished in %.1fs%n", (System.currentTimeMillis() - start) / 1000.0);
            }
            default -> usage("unknown command: " + command);
        }
    }

    private static Map<String, String> parseOptions(String[] args) {
        Map<String, String> opts = new HashMap<>();
        for (int i = 1; i < args.length; i++) {
            if (!args[i].startsWith("--")) {
                usage("unexpected argument: " + args[i]);
            }
            if (i + 1 >= args.length) {
                usage("missing value for " + args[i]);
            }
            opts.put(args[i].substring(2), args[++i]);
        }
        return opts;
    }

    private static String required(Map<String, String> opts, String name) {
        String value = opts.get(name);
        if (value == null || value.isBlank()) {
            usage("missing --" + name);
        }
        return value;
    }

    private static void usage(String problem) {
        System.err.println("Error: " + problem);
        System.err.println("Usage:");
        System.err.println("  index  --docs <dataset folder> --index <index folder>");
        System.err.println("  search --index <index folder> --topics <topics file> --output <run file> [--numDocs 1000]");
        System.exit(2);
    }
}
