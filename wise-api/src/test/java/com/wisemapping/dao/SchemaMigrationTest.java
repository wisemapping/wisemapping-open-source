/*
 *    Copyright [2007-2025] [wisemapping]
 *
 *   Licensed under WiseMapping Public License, Version 1.0 (the "License").
 *   It is basically the Apache License, Version 2.0 (the "License") plus the
 *   "powered by wisemapping" text requirement on every single page;
 *   you may not use this file except in compliance with the License.
 *   You may obtain a copy of the license at
 *
 *       https://github.com/wisemapping/wisemapping-open-source/blob/main/LICENSE.md
 *
 *   Unless required by applicable law or agreed to in writing, software
 *   distributed under the License is distributed on an "AS IS" BASIS,
 *   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *   See the License for the specific language governing permissions and
 *   limitations under the License.
 */

package com.wisemapping.dao;

import com.wisemapping.model.MapHash;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.jdbc.DataSourceBuilder;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.HashSet;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** The scripts of {@code db/migration}, on databases of each age. */
class SchemaMigrationTest {

    private JdbcTemplate jdbc;

    @BeforeEach
    void createDatabase() {
        jdbc = new JdbcTemplate(DataSourceBuilder.create()
                .url("jdbc:hsqldb:mem:migration-" + UUID.randomUUID() + ";sql.names=false;sql.regular_names=false")
                .username("sa").password("").build());
    }

    @Test
    void newDatabaseGetsEveryScript() {
        assertEquals(6, flyway().load().migrate().migrationsExecuted);
    }

    @Test
    void databaseFromBeforeFlywayKeepsItsMapsAndGetsTheirHashes() {
        flyway().target("1").skipDefaultCallbacks(true).load().migrate();
        jdbc.execute("DROP TABLE \"flyway_schema_history\"");
        addMap("first");
        addMap("second");

        assertEquals(5, flyway().load().migrate().migrationsExecuted, "Only what came after Flyway");

        assertMapsHaveTheirHash(2);
    }

    /** The version before the hash works on the new schema, and its maps are complete when the new one is back. */
    @Test
    void versionBeforeTheHashCanBeRolledBackTo() {
        flyway().load().migrate();
        addMap("while rolled back");
        addMap("another");

        flyway().load().migrate();

        assertMapsHaveTheirHash(2);
        final List<String> hashes = hashes();
        flyway().load().migrate();
        assertEquals(hashes, hashes(), "A hash never changes");
    }

    @Test
    void migratedDatabaseIsLeftAsItIs() {
        flyway().load().migrate();

        assertEquals(0, flyway().load().migrate().migrationsExecuted);
    }

    /** As application.yml sets it up. */
    private FluentConfiguration flyway() {
        return Flyway.configure().dataSource(jdbc.getDataSource()).locations("classpath:db/migration/hsqldb")
                .baselineOnMigrate(true).baselineVersion("1");
    }

    private List<String> hashes() {
        return jdbc.queryForList("SELECT map_hash FROM mindmap ORDER BY id", String.class);
    }

    /** Each its own, and the links with their id still open them. */
    private void assertMapsHaveTheirHash(int count) {
        final List<String> hashes = hashes();
        assertEquals(count, new HashSet<>(hashes).size());
        assertTrue(hashes.stream().allMatch(hash -> hash != null && MapHash.isValid(hash)), hashes::toString);
        assertEquals(count, jdbc.queryForObject("SELECT COUNT(*) FROM mindmap WHERE legacy_id = TRUE", Integer.class));
    }

    /** As the version before the hash does: it does not know its columns. */
    private void addMap(String title) {
        jdbc.execute("INSERT INTO collaborator (id, email) VALUES (DEFAULT, '" + title + "@example.org')");
        final Integer owner = jdbc.queryForObject("SELECT MAX(id) FROM collaborator", Integer.class);
        jdbc.execute("INSERT INTO account (collaborator_id, firstname, lastname, password, activation_code, "
                + "allow_send_email, authentication_type) VALUES (" + owner + ", 'A', 'B', 'x', 1, TRUE, 'D')");
        jdbc.execute("INSERT INTO mindmap (title, creator_id, last_editor_id) VALUES ('" + title + "', " + owner
                + ", " + owner + ")");
    }
}
