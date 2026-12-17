package org.postfly;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What {@code docs/api.md} says, for the tests that hold the guide to the API: the requests in its
 * tables, the errors that it lists and the fields that it explains.
 */
public final class ApiGuide {

    /** Where the guide is, seen from the folder that the tests run in. */
    public static final Path FILE = Path.of("..", "docs", "api.md");

    private static final Pattern REQUEST =
            Pattern.compile("^\\| `([A-Z]+ /api/[^`]*)` \\|", Pattern.MULTILINE);
    private static final Pattern ERROR =
            Pattern.compile("^\\| `(\\d{3})` \\| `([a-z_]+)` \\|", Pattern.MULTILINE);
    private static final Pattern ROW = Pattern.compile("^\\| `([^`]+)` \\| (.*) \\|$");
    private static final Pattern HEADING = Pattern.compile("^(#{1,6}) ", Pattern.MULTILINE);

    private final String text;

    private ApiGuide(String text) {
        this.text = text;
    }

    public static ApiGuide of(String text) {
        return new ApiGuide(text);
    }

    /**
     * @return the guide, or empty where there is none: the tests run in a checkout of the
     *     repository, and a copy of the backend alone has no docs
     */
    public static Optional<ApiGuide> read() {
        if (!Files.exists(FILE)) {
            return Optional.empty();
        }
        try {
            return Optional.of(new ApiGuide(Files.readString(FILE)));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The requests of the tables, each as its method and its path: {@code GET /api/sources}. */
    public Set<String> requests() {
        Set<String> requests = new TreeSet<>();
        Matcher row = REQUEST.matcher(text);
        while (row.find()) {
            requests.add(row.group(1));
        }
        return requests;
    }

    /** The errors of the table of errors: the status of each code. */
    public Map<String, Integer> errors() {
        Map<String, Integer> errors = new LinkedHashMap<>();
        Matcher row = ERROR.matcher(section("## Errors"));
        while (row.find()) {
            errors.put(row.group(2), Integer.valueOf(row.group(1)));
        }
        return errors;
    }

    /**
     * What is wrong with an error that the API answered, or {@code null} if the guide lists it.
     *
     * @param status the status of the answer
     * @param code the code of the error in its body
     */
    public String problemWith(int status, String code) {
        Integer listed = errors().get(code);
        if (listed == null) {
            return "docs/api.md does not list the error %s (%d). Add it to the table of errors."
                    .formatted(code, status);
        }
        if (listed != status) {
            return "docs/api.md lists the error %s with the status %d, and the API answered %d."
                    .formatted(code, listed, status);
        }
        return null;
    }

    /**
     * The rows of the first table under a heading: what is in backticks in the first column, and
     * the text of the second column.
     *
     * @param heading the line of the heading, such as {@code ### The fields of a source}
     */
    public Map<String, String> table(String heading) {
        Map<String, String> rows = new LinkedHashMap<>();
        rows(heading).forEach((name, cells) -> rows.put(name, cells.get(0)));
        return rows;
    }

    /** As {@link #table}, with the text of the last column: what a row says its thing means. */
    public Map<String, String> meanings(String heading) {
        Map<String, String> rows = new LinkedHashMap<>();
        rows(heading).forEach((name, cells) -> rows.put(name, cells.get(cells.size() - 1)));
        return rows;
    }

    /** The cells of each row after the first one, by what the first one has in backticks. */
    private Map<String, List<String>> rows(String heading) {
        Map<String, List<String>> rows = new LinkedHashMap<>();
        boolean inTheTable = false;
        for (String line : section(heading).lines().toList()) {
            Matcher row = ROW.matcher(line);
            if (row.find()) {
                List<String> cells = new ArrayList<>();
                for (String cell : row.group(2).split(" \\| ")) {
                    cells.add(cell.strip());
                }
                rows.put(row.group(1), cells);
                inTheTable = true;
            } else if (inTheTable && !line.startsWith("|")) {
                break;
            }
        }
        return rows;
    }

    /**
     * The part under a heading, up to the next heading of its level or of a higher one.
     *
     * @throws AssertionError if the guide has no such heading
     */
    public String section(String heading) {
        int start = text.indexOf("\n" + heading + "\n");
        if (start < 0) {
            throw new AssertionError("docs/api.md has no heading: " + heading);
        }
        int level = heading.indexOf(' ');
        Matcher next = HEADING.matcher(text);
        int from = start + heading.length() + 2;
        while (next.find(from)) {
            if (next.group(1).length() <= level && !inACodeBlock(next.start())) {
                return text.substring(start + 1, next.start());
            }
            from = next.end();
        }
        return text.substring(start + 1);
    }

    /** The code blocks of a language under a heading, in their order. */
    public List<String> codeBlocks(String heading, String language) {
        List<String> blocks = new ArrayList<>();
        Matcher block =
                Pattern.compile("(?ms)^ *```" + language + "\\n(.*?)^ *```$")
                        .matcher(section(heading));
        while (block.find()) {
            blocks.add(block.group(1));
        }
        return blocks;
    }

    /** Whether a place of the text is between the fences of a code block. */
    private boolean inACodeBlock(int place) {
        int fences = 0;
        int at = text.indexOf("```");
        while (at >= 0 && at < place) {
            fences++;
            at = text.indexOf("```", at + 3);
        }
        return fences % 2 == 1;
    }
}
