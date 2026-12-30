package io.github.hvieira512.tacho.alerts;

import io.github.hvieira512.tacho.domain.Matching.Filters;
import io.github.hvieira512.tacho.events.WorkMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.LocalTime;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The part of {@code me.profile} the alerts read, as saved now. Read again for every event and every send, so a
 * save in Settings applies to the next alert.
 *
 * @param quietStart Europe/Lisbon; a start after the end runs over midnight, and a start equal to the end means none
 */
record AlertProfile(int version, Filters filters, Set<String> mutedCompanyIds, LocalTime quietStart,
                    LocalTime quietEnd, Duration mergeWindow) {

    static AlertProfile load(JdbcClient db) {
        return db.sql("""
                        select version, title_keywords, excluded_keywords, work_modes, places, muted_company_ids,
                               quiet_hours_start, quiet_hours_end, merge_window_minutes
                        from me.profile""")
                .query((rs, row) -> new AlertProfile(
                        rs.getInt("version"),
                        new Filters(list(rs, "title_keywords"), list(rs, "excluded_keywords"),
                                list(rs, "work_modes").stream().map(WorkMode::fromWireName).collect(Collectors.toSet()),
                                list(rs, "places")),
                        Set.copyOf(list(rs, "muted_company_ids")),
                        rs.getObject("quiet_hours_start", LocalTime.class),
                        rs.getObject("quiet_hours_end", LocalTime.class),
                        Duration.ofMinutes(rs.getInt("merge_window_minutes"))))
                .single();
    }

    private static List<String> list(ResultSet rs, String column) throws SQLException {
        return Arrays.asList((String[]) rs.getArray(column).getArray());
    }
}
