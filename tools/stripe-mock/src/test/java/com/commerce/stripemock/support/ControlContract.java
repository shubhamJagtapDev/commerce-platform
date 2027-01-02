package com.commerce.stripemock.support;

import static org.assertj.core.api.Assertions.assertThat;

import com.networknt.schema.InputFormat;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.dialect.Dialects;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import tools.jackson.databind.JsonNode;
import tools.jackson.dataformat.yaml.YAMLMapper;

/** Checks bodies against {@code contracts/openapi/stripe-mock-control-v1.yaml} (T119-03). */
public final class ControlContract {

    /** Only a name. The registry gets the text below and loads nothing. */
    private static final String ID = "https://contracts.test/stripe-mock-control-v1.yaml";

    private final JsonNode document;
    private final SchemaRegistry schemas;

    private ControlContract(String yaml) {
        this.document = YAMLMapper.builder().build().readTree(yaml);
        this.schemas = SchemaRegistry.withDialect(
                Dialects.getOpenApi31(), registry -> registry.schemas(Map.of(ID, document.toString())));
    }

    public static ControlContract load() {
        // build.gradle.kts sets it.
        String file = Objects.requireNonNull(System.getProperty("stripe-mock.control-contract"));
        try {
            return new ControlContract(Files.readString(Path.of(file)));
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    /** What the contract says against this body of {@code POST /_control/faults}. Empty: the body is good. */
    public List<String> ruleBodyErrors(String json) {
        return errors("/components/schemas/FaultRuleRequest", json);
    }

    /** The operation must have this status, with this media type and a body that fits. */
    public void assertReply(String method, String path, HttpResponse<String> reply) {
        String operation = "/paths/" + escape(template(path)) + "/" + method.toLowerCase(Locale.ROOT);
        String response = operation + "/responses/" + reply.statusCode();
        JsonNode declared = document.at(response);
        assertThat(declared.isObject())
                .as("%s %s may answer %s: %s", method, path, reply.statusCode(), reply.body())
                .isTrue();
        if (declared.has("$ref")) {
            response = declared.path("$ref").asString("").substring(1);
            declared = document.at(response);
        }
        if (!declared.has("content")) {
            assertThat(reply.body()).isEmpty();
            return;
        }
        String mediaType = RawStripeHttp.header(reply, "Content-Type");
        assertThat(declared.path("content").propertyNames()).contains(mediaType);
        assertThat(errors(response + "/content/" + escape(mediaType) + "/schema", reply.body()))
                .as(reply.body())
                .isEmpty();
    }

    /** The path of the contract that fits, for example {@code /_control/faults/{id}}. */
    private String template(String path) {
        String withoutQuery = path.replaceFirst("\\?.*", "");
        return document.path("paths").propertyNames().stream()
                .filter(template -> withoutQuery.matches(template.replaceAll("\\{[^}]+}", "[^/]+")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("The contract has no path for " + path));
    }

    private List<String> errors(String pointer, String json) {
        String fragment = pointer.replace("{", "%7B").replace("}", "%7D");
        return schemas.getSchema(SchemaLocation.of(ID + "#" + fragment)).validate(json, InputFormat.JSON).stream()
                .map(Object::toString)
                .toList();
    }

    /** A name as one step of a JSON pointer. */
    private static String escape(String name) {
        return name.replace("~", "~0").replace("/", "~1");
    }
}
