package io.github.hvieira512.tacho.readers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class DescriptionFingerprintTest {

    private static final String PLAIN =
            "Build things &amp; ship them. Apply at <a href=\"https://example.com/apply?id=3\">our page</a>.";

    @Test
    void markupTrackingParametersAndSpacingDontChangeIt() {
        String dressedUp = "<div><p><strong>Build  things</strong> &amp;\n ship&nbsp;them.</p>\n<p>Apply at "
                + "<a class=\"btn\" href='https://example.com/apply?utm_source=linkedin&amp;id=3&amp;gh_src=abc'>"
                + "our <em>page</em></a>.</p></div>";

        assertEquals(DescriptionFingerprint.of(PLAIN), DescriptionFingerprint.of(dressedUp));
    }

    @Test
    void changedWordsOrLinksChangeIt() {
        assertNotEquals(DescriptionFingerprint.of(PLAIN), DescriptionFingerprint.of(PLAIN.replace("ship", "sell")));
        assertNotEquals(DescriptionFingerprint.of(PLAIN), DescriptionFingerprint.of(PLAIN.replace("id=3", "id=4")));
    }

    @Test
    void itIsALabelledSha256() {
        assertTrue(DescriptionFingerprint.of(PLAIN).matches("sha256:[0-9a-f]{64}"));
    }

    @Test
    void greenhousesEscapedHtmlUnescapesOnce() {
        assertEquals("<p>A &amp; B</p>", DescriptionFingerprint.unescape("&lt;p&gt;A &amp;amp; B&lt;/p&gt;"));
        assertEquals("é \uFFFD", DescriptionFingerprint.unescape("&#xE9; &#9999999;"));
    }
}
