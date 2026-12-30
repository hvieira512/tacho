package io.github.hvieira512.tacho.readers;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import okhttp3.HttpUrl;

/**
 * A hash of a job description that changes when the words or links change, and not when only markup, tracking
 * parameters or spacing do. The text itself is never kept.
 */
final class DescriptionFingerprint {

    private static final Pattern LINK =
            Pattern.compile("<a\\s[^>]*?href\\s*=\\s*[\"']([^\"']*)[\"'][^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern TAG = Pattern.compile("<[^>]*>");
    private static final Pattern URL = Pattern.compile("https?://\\S+");
    // ponytail: only the entities job boards actually use; any other stays as written, which keeps the hash stable.
    private static final Pattern ENTITY =
            Pattern.compile("&(#\\d{1,7}|#[xX]\\p{XDigit}{1,6}|amp|lt|gt|quot|apos|nbsp);");
    private static final Set<String> TRACKING = Set.of("gh_src", "gclid", "fbclid");

    private DescriptionFingerprint() {}

    /** @param html a description as HTML; link targets count, tags don't */
    static String of(String html) {
        String text = TAG.matcher(LINK.matcher(html).replaceAll(" $1 ")).replaceAll(" ");
        text = unescape(text);
        text = URL.matcher(text).replaceAll(url -> Matcher.quoteReplacement(withoutTracking(url.group())));
        text = text.replace('\u00A0', ' ').replaceAll("\\s+", " ").strip();
        return "sha256:" + HexFormat.of().formatHex(sha256(text));
    }

    static String unescape(String html) {
        return ENTITY.matcher(html).replaceAll(entity -> Matcher.quoteReplacement(decode(entity.group(1))));
    }

    private static String decode(String entity) {
        return switch (entity) {
            case "amp" -> "&";
            case "lt" -> "<";
            case "gt" -> ">";
            case "quot" -> "\"";
            case "apos" -> "'";
            case "nbsp" -> "\u00A0";
            default -> {
                boolean hex = entity.charAt(1) == 'x' || entity.charAt(1) == 'X';
                int codePoint = Integer.parseInt(entity.substring(hex ? 2 : 1), hex ? 16 : 10);
                yield Character.isValidCodePoint(codePoint) ? Character.toString(codePoint) : "\uFFFD";
            }
        };
    }

    private static String withoutTracking(String url) {
        HttpUrl parsed = HttpUrl.parse(url);
        if (parsed == null) {
            return url;
        }
        HttpUrl.Builder cleaned = parsed.newBuilder();
        for (String name : parsed.queryParameterNames()) {
            if (name.startsWith("utm_") || TRACKING.contains(name)) {
                cleaned.removeAllQueryParameters(name);
            }
        }
        return cleaned.build().toString();
    }

    private static byte[] sha256(String text) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("every JDK has SHA-256", e);
        }
    }
}
