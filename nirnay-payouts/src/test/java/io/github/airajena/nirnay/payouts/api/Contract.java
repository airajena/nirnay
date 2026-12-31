package io.github.airajena.nirnay.payouts.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.networknt.schema.InputFormat;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.dialect.Dialects;
import java.net.http.HttpResponse;
import java.util.Locale;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.dataformat.yaml.YAMLMapper;

/** Compares real answers with {@code openapi.yaml}. */
final class Contract {

    private static final String FILE = "openapi.yaml";
    private static final Pattern PARAMETER = Pattern.compile("\\{[^}]+}");

    private final JsonNode document =
            new YAMLMapper().readTree(Contract.class.getClassLoader().getResourceAsStream(FILE));
    private final SchemaRegistry schemas = SchemaRegistry.withDialect(
            Dialects.getOpenApi31(),
            builder -> builder.schemaRegistryConfig(
                    SchemaRegistryConfig.builder().formatAssertionsEnabled(true).build()));

    /** Fails if the file does not describe this answer, or describes it differently. */
    void check(String method, String path, HttpResponse<String> response) {
        String status = Integer.toString(response.statusCode());
        String template = templateOf(path);
        String pointer = "/paths/" + template.replace("/", "~1") + "/" + method.toLowerCase(Locale.ROOT) + "/responses/"
                + status;
        JsonNode described = document.at(pointer);
        assertThat(described.isMissingNode())
                .as("%s %s with status %s is described", method, template, status)
                .isFalse();
        if (described.has("$ref")) {
            pointer = described.get("$ref").asString().substring(1);
        }
        String type = response.headers().firstValue("Content-Type").orElse("none");
        assertThat(document.at(pointer + "/content").propertyNames()).contains(type);
        assertValid(pointer + "/content/" + type.replace("/", "~1") + "/schema", response.body());
    }

    boolean acceptsRequest(String schemaName, String body) {
        return schema("/components/schemas/" + schemaName)
                .validate(body, InputFormat.JSON)
                .isEmpty();
    }

    private void assertValid(String pointer, String body) {
        assertThat(schema(pointer).validate(body, InputFormat.JSON)).as(body).isEmpty();
    }

    private Schema schema(String pointer) {
        return schemas.getSchema(SchemaLocation.of("classpath:" + FILE + "#" + pointer));
    }

    private String templateOf(String path) {
        return document.get("paths").propertyNames().stream()
                .filter(template -> path.matches(PARAMETER.matcher(template).replaceAll("[^/]+")))
                .findFirst()
                .orElseThrow(() -> new AssertionError(path + " is not described"));
    }
}
