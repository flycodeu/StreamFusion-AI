package com.streamfusion.platform.algorithm.result;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class ResultOutputTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void acceptsTheSameSceneOutputAsTheWorkerAndAgent() throws Exception {
        var cases =
                json.readTree(Path.of("../contracts/tests/fixtures/result-output.json").toFile());
        for (var sample : cases)
            assertThat(ResultOutput.valid(sample.get("output")))
                    .as(sample.get("name").asText())
                    .isEqualTo(sample.get("valid").asBoolean());
    }

    @Test
    void measuresTheWholeOutputInUtf8Bytes() {
        var output = json.createObjectNode().put("schemaVersion", 1);
        var data = output.putObject("data").put("value", "");
        String exact = "中".repeat(2700) + "X".repeat(8192 - 8100 - output.toString().length());
        assertThat(ResultOutput.valid(output)).isTrue();
        data.put("value", exact);
        assertThat(ResultOutput.valid(output)).isTrue();
        data.put("value", exact + "x");
        assertThat(ResultOutput.valid(output)).isFalse();
        data.put("value", Double.POSITIVE_INFINITY);
        assertThat(ResultOutput.valid(output)).isFalse();
    }
}
