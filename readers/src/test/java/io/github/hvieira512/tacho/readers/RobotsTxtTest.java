package io.github.hvieira512.tacho.readers;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class RobotsTxtTest {

    @Test
    void greenhouseAllowsTheApiButNotEmbeds() {
        RobotsTxt robots = RobotsTxt.parse("# comment\nUser-agent: *\nDisallow: /embed/\n");

        assertTrue(robots.allows("/v1/boards/acme/jobs?content=true"));
        assertFalse(robots.allows("/embed/job_board"));
    }

    @Test
    void tachosOwnGroupWinsOverTheStarGroup() {
        RobotsTxt robots = RobotsTxt.parse("User-agent: *\nDisallow: /\n\nUser-agent: Tacho\nDisallow: /private\n");

        assertTrue(robots.allows("/jobs"));
        assertFalse(robots.allows("/private/x"));
    }

    @Test
    void theLongestMatchWinsAndWildcardsWork() {
        RobotsTxt robots = RobotsTxt.parse("User-agent: *\nDisallow: /jobs\nAllow: /jobs/open\nDisallow: /*.pdf$\n");

        assertFalse(robots.allows("/jobs/closed"));
        assertTrue(robots.allows("/jobs/open/1"));
        assertFalse(robots.allows("/files/a.pdf"));
        assertTrue(robots.allows("/files/a.pdf?x=1"));
    }

    @Test
    void anEmptyDisallowAllowsEverything() {
        assertTrue(RobotsTxt.parse("User-agent: *\nDisallow:\n").allows("/anything"));
    }

    @Test
    void aByteOrderMarkAndAVersionInTheAgentAreIgnored() {
        RobotsTxt robots = RobotsTxt.parse("\uFEFFUser-agent: TACHO/0.1\nDisallow: /private\n");

        assertFalse(robots.allows("/private"));
    }
}
