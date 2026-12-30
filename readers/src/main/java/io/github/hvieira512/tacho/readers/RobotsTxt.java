package io.github.hvieira512.tacho.readers;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** The rules a site's robots.txt sets for Tacho (RFC 9309): its own group if it has one, else the {@code *} group. */
record RobotsTxt(List<Rule> rules) {

    static final RobotsTxt ALLOW_ALL = new RobotsTxt(List.of());

    record Rule(boolean allow, String pattern) {

        boolean matches(String path) {
            boolean anchored = pattern.endsWith("$");
            String body = anchored ? pattern.substring(0, pattern.length() - 1) : pattern;
            StringBuilder regex = new StringBuilder();
            for (String part : body.split("\\*", -1)) {
                regex.append(regex.isEmpty() ? "" : ".*").append(Pattern.quote(part));
            }
            var matcher = Pattern.compile(regex.toString()).matcher(path);
            return anchored ? matcher.matches() : matcher.lookingAt();
        }
    }

    RobotsTxt {
        rules = List.copyOf(rules);
    }

    static RobotsTxt parse(String text) {
        Map<String, List<Rule>> groups = new HashMap<>();
        List<String> agents = new ArrayList<>();
        boolean inRules = false;
        // A byte order mark would otherwise hide the first line.
        String body = text.startsWith("\uFEFF") ? text.substring(1) : text;
        for (String rawLine : body.split("\\R")) {
            String line = rawLine.replaceFirst("#.*", "").strip();
            int colon = line.indexOf(':');
            if (colon < 0) {
                continue;
            }
            String key = line.substring(0, colon).strip().toLowerCase(Locale.ROOT);
            String value = line.substring(colon + 1).strip();
            if (key.equals("user-agent")) {
                if (inRules) {
                    agents = new ArrayList<>();
                    inRules = false;
                }
                // "Tacho/0.1" names the same robot as "tacho".
                String agent = value.split("/", 2)[0].strip().toLowerCase(Locale.ROOT);
                agents.add(agent);
                groups.computeIfAbsent(agent, a -> new ArrayList<>());
            } else if (key.equals("allow") || key.equals("disallow")) {
                inRules = true;
                if (!value.isEmpty()) {
                    for (String agent : agents) {
                        groups.get(agent).add(new Rule(key.equals("allow"), value));
                    }
                }
            }
        }
        return new RobotsTxt(groups.getOrDefault("tacho", groups.getOrDefault("*", List.of())));
    }

    /** The longest matching rule wins; on a tie, allow wins; no match means allowed. */
    boolean allows(String path) {
        Rule best = null;
        for (Rule rule : rules) {
            if (rule.matches(path)
                    && (best == null
                            || rule.pattern().length() > best.pattern().length()
                            || (rule.pattern().length() == best.pattern().length() && rule.allow()))) {
                best = rule;
            }
        }
        return best == null || best.allow();
    }
}
