package io.github.hvieira512.tacho.readers;

import io.github.hvieira512.tacho.events.BoardSnapshot;
import io.github.hvieira512.tacho.events.JobFacts;
import io.github.hvieira512.tacho.events.WorkMode;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import okhttp3.HttpUrl;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Reads a Greenhouse job board through its public Job Board API. */
public final class GreenhouseReader implements FeedReader {

    private static final HttpUrl API = HttpUrl.get("https://boards-api.greenhouse.io/");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final PoliteHttpClient http;
    private final HttpUrl api;
    // Kept only after a complete read, so a 304 always means "same as a list we trusted".
    private final Map<String, String> etagBySlug = new ConcurrentHashMap<>();

    public GreenhouseReader(PoliteHttpClient http) {
        this(http, API);
    }

    /** For tests, pointing at a fake server. */
    GreenhouseReader(PoliteHttpClient http, HttpUrl api) {
        this.http = http;
        this.api = api;
    }

    @Override
    public Outcome read(String slug) {
        HttpUrl url = api.newBuilder()
                .addPathSegments("v1/boards")
                .addPathSegment(slug)
                .addPathSegment("jobs")
                .addQueryParameter("content", "true")
                .build();
        String sentEtag = etagBySlug.get(slug);
        PoliteHttpClient.Response response;
        try {
            response = http.get(url, sentEtag);
        } catch (IOException e) {
            return new Outcome.Failed(e.getMessage());
        }
        if (response.code() == 304) {
            return sentEtag != null ? new Outcome.Unchanged() : new Outcome.Failed("304 though no ETag was sent");
        }
        if (response.code() != 200) {
            return new Outcome.Failed("HTTP " + response.code() + " from " + url);
        }
        if (response.contentType() == null || !response.contentType().contains("json")) {
            return new Outcome.Failed("expected JSON, got " + response.contentType());
        }
        Outcome outcome = parse(response.body());
        if (outcome instanceof Outcome.Complete) {
            if (response.etag() == null) {
                etagBySlug.remove(slug);
            } else {
                etagBySlug.put(slug, response.etag());
            }
        }
        return outcome;
    }

    @Override
    public void forget(String slug) {
        etagBySlug.remove(slug);
    }

    private static Outcome parse(String body) {
        JsonNode root;
        try {
            root = JSON.readTree(body);
        } catch (JacksonException e) {
            return new Outcome.Failed("unreadable JSON: " + e.getOriginalMessage());
        }
        JsonNode jobs = root.path("jobs");
        if (!jobs.isArray()) {
            return new Outcome.Failed("no jobs array");
        }
        List<BoardSnapshot.Job> mapped = new ArrayList<>();
        int unreadable = 0;
        for (JsonNode job : jobs) {
            String id = job.path("id").isIntegralNumber() ? job.path("id").asString() : null;
            String title = text(job.path("title"));
            String url = text(job.path("absolute_url"));
            // Only http(s) links: the page links out to this, so a javascript: URL must never get through.
            if (id == null || title == null || url == null || HttpUrl.parse(url) == null) {
                unreadable++;
                continue;
            }
            List<String> locations = locations(text(job.path("location").path("name")));
            mapped.add(new BoardSnapshot.Job(
                    text(job.path("first_published")),
                    new JobFacts(id, title, url, locations, workMode(locations), fingerprint(job))));
        }
        JsonNode total = root.path("meta").path("total");
        if (!total.isIntegralNumber() || total.asLong() != jobs.size()) {
            return new Outcome.Incomplete(mapped, "meta.total is " + total + " but " + jobs.size() + " jobs arrived");
        }
        if (unreadable > 0) {
            return new Outcome.Incomplete(mapped, unreadable + " jobs without an id, a title or a web link");
        }
        return new Outcome.Complete(mapped);
    }

    /** Greenhouse joins several places into one name with semicolons. */
    private static List<String> locations(String name) {
        if (name == null) {
            return List.of();
        }
        return Arrays.stream(name.split(";")).map(String::strip).filter(s -> !s.isEmpty()).toList();
    }

    // Milestone 1 trusts only the word "Remote" in a place name; anything else is unknown, not guessed.
    private static WorkMode workMode(List<String> locations) {
        return locations.stream().anyMatch(l -> l.toLowerCase(Locale.ROOT).contains("remote"))
                ? WorkMode.REMOTE
                : WorkMode.UNKNOWN;
    }

    // Greenhouse escapes the description's HTML once more for transport, so it is unescaped before reading.
    private static String fingerprint(JsonNode job) {
        String content = text(job.path("content"));
        return DescriptionFingerprint.of(DescriptionFingerprint.unescape(content == null ? "" : content));
    }

    /** @return the string value, or null when missing, not a string, or blank */
    private static String text(JsonNode node) {
        return node.isString() && !node.asString().isBlank() ? node.asString() : null;
    }
}
