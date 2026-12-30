package io.github.hvieira512.tacho.readers;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Recorded feeds keep only their structure: no email addresses, every description replaced with the filler. */
class RecordingsTest {

    private static final Pattern EMAIL = Pattern.compile("[\\w.+-]+@[\\w-]+\\.[\\w.-]+");
    // Greenhouse escapes its HTML, so the filler is stored escaped too.
    private static final String FILLER = "&lt;p&gt;Filler text for tests.&lt;/p&gt;";

    @Test
    void recordingsHoldNoEmailAddressesOrLongTexts() throws IOException, URISyntaxException {
        Path folder = Path.of(RecordingsTest.class.getResource("/recordings").toURI());
        List<Path> recordings;
        try (Stream<Path> files = Files.list(folder)) {
            recordings = files.toList();
        }
        assertFalse(recordings.isEmpty());
        for (Path recording : recordings) {
            String text = Files.readString(recording);
            assertFalse(EMAIL.matcher(text).find(), recording + " contains an email address");
            for (JsonNode job : JsonMapper.builder().build().readTree(text).path("jobs")) {
                assertEquals(FILLER, job.path("content").asString(), recording + " has a description that isn't the filler");
            }
        }
    }
}
