package com.commerce.orderprocessing;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The architecture rules read Java, not SQL. This test reads the SQL text blocks of each package and fails on the
 * schema of another module (lld.md, 2.4).
 */
class SqlSchemaNameTest {

    private static final Path APPLICATION_SOURCES = Path.of("src/main/java/com/commerce/orderprocessing");
    private static final Pattern TEXT_BLOCK = Pattern.compile("\"\"\"(.*?)\"\"\"", Pattern.DOTALL);
    private static final Pattern SCHEMA_NAME = Pattern.compile(
            "(?<![\\w.-])(ordering|inventory|payment|notification|devcatalog|devcustomer)\\s*\\.\\s*[a-z_]",
            Pattern.CASE_INSENSITIVE);

    @Test
    void noPackageReadsAnotherModulesSchema() {
        assertThat(violationsIn(APPLICATION_SOURCES)).isEmpty();
    }

    @Test
    void aStatementThatNamesAnotherSchemaIsReported(@TempDir Path sources) throws IOException {
        write(sources.resolve("ordering/Bad.java"), "SELECT * FROM payment.refund");
        write(sources.resolve("platform/Bad.java"), "SELECT * FROM Ordering.orders");
        write(sources.resolve("payment/Good.java"), "SELECT * FROM payment.refund");

        assertThat(violationsIn(sources))
                .containsExactlyInAnyOrder("ordering/Bad.java uses payment", "platform/Bad.java uses ordering");
    }

    private static void write(Path file, String sql) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, "class X { String SQL = \"\"\"\n        " + sql + "\n        \"\"\"; }\n");
    }

    private static List<String> violationsIn(Path sources) {
        try (Stream<Path> files = Files.walk(sources)) {
            return files.filter(file -> file.toString().endsWith(".java"))
                    .flatMap(file -> violationsOf(sources.relativize(file), read(file)))
                    .toList();
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    private static Stream<String> violationsOf(Path file, String source) {
        String owner = file.getName(0).toString();
        return TEXT_BLOCK
                .matcher(source)
                .results()
                .flatMap(block -> SCHEMA_NAME.matcher(block.group(1)).results())
                .map(match -> match.group(1).toLowerCase(Locale.ROOT))
                .filter(schema -> !schema.equals(owner))
                .map(schema -> file + " uses " + schema);
    }

    private static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }
}
