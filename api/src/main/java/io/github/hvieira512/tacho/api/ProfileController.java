package io.github.hvieira512.tacho.api;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** The one profile in {@code me.profile}. The API is the only writer of {@code me}. */
@RestController
class ProfileController {

    private static final String COLUMNS = """
            version, title_keywords, excluded_keywords, work_modes, places, muted_company_ids,
            to_char(quiet_hours_start, 'HH24:MI') as quiet_start, to_char(quiet_hours_end, 'HH24:MI') as quiet_end,
            merge_window_minutes""";

    private final JdbcClient db;

    ProfileController(JdbcClient db) {
        this.db = db;
    }

    @GetMapping("/api/profile")
    Profile profile() {
        return current(db);
    }

    /**
     * Saves only if nobody saved since the version the edit started from: the check and the write are one
     * statement, so two saves can't both win. Otherwise 409, and the client reads the profile again.
     */
    @PutMapping("/api/profile")
    ResponseEntity<Profile> save(@RequestBody Profile edit) {
        return db.sql("""
                        update me.profile
                        set title_keywords = ?, excluded_keywords = ?, work_modes = ?, places = ?,
                            muted_company_ids = ?, quiet_hours_start = ?::time, quiet_hours_end = ?::time,
                            merge_window_minutes = ?, version = version + 1
                        where version = ?
                        returning\s""" + COLUMNS)
                .params(array(edit.titleKeywords()), array(edit.excludedKeywords()), array(edit.workModes()),
                        array(edit.places()), array(edit.mutedCompanyIds()), edit.quietHours().start(),
                        edit.quietHours().end(), edit.mergeWindowMinutes(), edit.version())
                .query((rs, row) -> profile(rs))
                .optional()
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.status(HttpStatus.CONFLICT).build());
    }

    /** The profile as saved now. The migration inserts the row, so it is always there. */
    static Profile current(JdbcClient db) {
        return db.sql("select " + COLUMNS + " from me.profile").query((rs, row) -> profile(rs)).single();
    }

    private static Profile profile(ResultSet rs) throws SQLException {
        return new Profile(
                rs.getInt("version"),
                list(rs, "title_keywords"),
                list(rs, "excluded_keywords"),
                list(rs, "work_modes"),
                list(rs, "places"),
                list(rs, "muted_company_ids"),
                new Profile.QuietHours(rs.getString("quiet_start"), rs.getString("quiet_end")),
                rs.getInt("merge_window_minutes"));
    }

    private static List<String> list(ResultSet rs, String column) throws SQLException {
        return List.of((String[]) rs.getArray(column).getArray());
    }

    // The PostgreSQL driver sends a String[] as text[].
    private static String[] array(List<String> list) {
        return list.toArray(String[]::new);
    }
}
