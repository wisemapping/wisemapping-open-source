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

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.boot.jdbc.DataSourceBuilder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Testcontainers;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The scripts of {@code db/migration} on the databases that WiseMapping runs on in production, at the versions of
 * {@code distribution}: what {@link SchemaMigrationTest} checks on HSQLDB. Each test gets a database of its own.
 * Without Docker, it is skipped.
 */
@Testcontainers(disabledWithoutDocker = true)
class VendorSchemaMigrationTest {
    private static final String PASSWORD = "wisemapping";

    enum Vendor {
        POSTGRESQL("postgres:15-alpine", 5432, "postgresql"),
        MYSQL("mysql:8.4", 3306, "mysql"),
        MARIADB("mariadb:11.4", 3306, "mariadb");

        private final String image;
        private final int port;
        private final String folder;

        Vendor(@NotNull String image, int port, @NotNull String folder) {
            this.image = image;
            this.port = port;
            this.folder = folder;
        }
    }

    private static final Map<Vendor, GenericContainer<?>> servers = new EnumMap<>(Vendor.class);

    @AfterAll
    static void stopServers() {
        servers.values().forEach(GenericContainer::stop);
    }

    @ParameterizedTest
    @EnumSource(Vendor.class)
    void aNewDatabaseGetsEveryScriptAndWhereTheContentIs(@NotNull Vendor vendor) throws SQLException {
        final DataSource database = newDatabase(vendor);

        assertEquals(6, flyway(vendor, database).load().migrate().migrationsExecuted);

        assertColumns(database, "mindmap", "content_store", "content_store_changed_at");
        assertColumns(database, "mindmap_xml", "storage_key", "content_version");
        assertColumns(database, "mindmap_history", "storage_key", "content_version");
        assertColumns(database, "mindmap_inactive_user", "storage_key", "content_version", "content_store");
        assertColumns(database, "map_content_garbage", "storage_key", "since");
        assertIndex(database, "mindmap", "idx_mindmap_content_store");
        assertIndex(database, "mindmap_xml", "idx_mindmap_xml_storage_key");
        assertIndex(database, "mindmap_history", "idx_mindmap_history_storage_key");
        assertIndex(database, "mindmap_inactive_user", "idx_mindmap_inactive_user_storage_key");
    }

    /** As the deploy finds it: the maps of the last release keep their content, which stays in the database. */
    @ParameterizedTest
    @EnumSource(Vendor.class)
    void theMapsOfTheLastReleaseKeepTheirContent(@NotNull Vendor vendor) {
        final DataSource database = newDatabase(vendor);
        flyway(vendor, database).target("4").load().migrate();
        final JdbcTemplate jdbc = new JdbcTemplate(database);
        final int map = addMapAsTheLastRelease(jdbc, "before");

        assertEquals(2, flyway(vendor, database).load().migrate().migrationsExecuted);

        assertArrayEquals(content("before"), jdbc.queryForObject("SELECT xml FROM mindmap_xml WHERE mindmap_id = ?",
                byte[].class, map));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM mindmap WHERE id = ? AND content_store IS NULL",
                Integer.class, map));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM mindmap_xml WHERE storage_key IS NOT NULL "
                + "OR content_version IS NOT NULL", Integer.class));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM mindmap_history WHERE mindmap_id = ? "
                + "AND storage_key IS NULL", Integer.class, map));
    }

    /** The rollback: the last release saves, keeps history and deletes on the new schema, unaware of it. */
    @ParameterizedTest
    @EnumSource(Vendor.class)
    void theLastReleaseWorksOnTheNewSchema(@NotNull Vendor vendor) {
        final DataSource database = newDatabase(vendor);
        flyway(vendor, database).load().migrate();
        final JdbcTemplate jdbc = new JdbcTemplate(database);

        final int map = addMapAsTheLastRelease(jdbc, "rolled back");
        jdbc.update("UPDATE mindmap_xml SET xml = ? WHERE mindmap_id = ?", content("saved"), map);

        assertArrayEquals(content("saved"), jdbc.queryForObject("SELECT xml FROM mindmap_xml WHERE mindmap_id = ?",
                byte[].class, map));
        jdbc.update("DELETE FROM mindmap WHERE id = ?", map);
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM mindmap_history WHERE mindmap_id = ?",
                Integer.class, map), "Its history goes with it");
    }

    @ParameterizedTest
    @EnumSource(Vendor.class)
    void aMigratedDatabaseIsLeftAsItIs(@NotNull Vendor vendor) {
        final DataSource database = newDatabase(vendor);
        flyway(vendor, database).load().migrate();

        assertEquals(0, flyway(vendor, database).load().migrate().migrationsExecuted);
    }

    /** As application.yml sets it up, with the folder of the database. */
    @NotNull
    private static FluentConfiguration flyway(@NotNull Vendor vendor, @NotNull DataSource database) {
        return Flyway.configure().dataSource(database).locations("classpath:db/migration/" + vendor.folder)
                .baselineOnMigrate(true).baselineVersion("1");
    }

    /** What the release before this one writes: it does not know the new columns. */
    private static int addMapAsTheLastRelease(@NotNull JdbcTemplate jdbc, @NotNull String title) {
        jdbc.update("INSERT INTO collaborator (email) VALUES (?)", UUID.randomUUID() + "@example.org");
        final Integer owner = jdbc.queryForObject("SELECT MAX(id) FROM collaborator", Integer.class);
        jdbc.update("INSERT INTO account (collaborator_id, firstname, lastname, password, activation_code, "
                + "allow_send_email, authentication_type) VALUES (?, 'A', 'B', 'x', 1, TRUE, 'D')", owner);
        jdbc.update("INSERT INTO mindmap (title, creator_id, last_editor_id, map_hash, legacy_id) "
                + "VALUES (?, ?, ?, ?, FALSE)", title, owner, owner, UUID.randomUUID().toString().replace("-", ""));
        final Integer map = jdbc.queryForObject("SELECT MAX(id) FROM mindmap", Integer.class);
        jdbc.update("INSERT INTO mindmap_xml (mindmap_id, xml) VALUES (?, ?)", map, content(title));
        jdbc.update("INSERT INTO mindmap_history (xml, mindmap_id, creation_date, editor_id) "
                + "VALUES (?, ?, CURRENT_TIMESTAMP, ?)", content(title + " before"), map, owner);
        return map;
    }

    @NotNull
    private static byte[] content(@NotNull String text) {
        return ("<map name=\"1\" version=\"tango\"><topic central=\"true\" text=\"" + text + "\"/></map>").getBytes();
    }

    private static void assertColumns(@NotNull DataSource database, @NotNull String table, @NotNull String... columns)
            throws SQLException {
        final Set<String> found = new HashSet<>();
        try (Connection connection = database.getConnection()) {
            final DatabaseMetaData metadata = connection.getMetaData();
            try (ResultSet rows = metadata.getColumns(connection.getCatalog(), null, table, null)) {
                while (rows.next()) {
                    found.add(rows.getString("COLUMN_NAME").toLowerCase(Locale.ROOT));
                }
            }
        }
        for (String column : columns) {
            assertTrue(found.contains(column), table + " lacks " + column + ": " + found);
        }
    }

    private static void assertIndex(@NotNull DataSource database, @NotNull String table, @NotNull String index)
            throws SQLException {
        final Set<String> found = new HashSet<>();
        try (Connection connection = database.getConnection();
             ResultSet rows = connection.getMetaData().getIndexInfo(connection.getCatalog(), null, table, false,
                     false)) {
            while (rows.next()) {
                final String name = rows.getString("INDEX_NAME");
                if (name != null) {
                    found.add(name.toLowerCase(Locale.ROOT));
                }
            }
        }
        assertTrue(found.contains(index), table + " lacks " + index + ": " + found);
    }

    /** A database of its own, on the server of the vendor, started once for all the tests. */
    @NotNull
    private static DataSource newDatabase(@NotNull Vendor vendor) {
        final GenericContainer<?> server = servers.computeIfAbsent(vendor, VendorSchemaMigrationTest::start);
        final String name = "wm_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        final String host = server.getHost();
        final int port = server.getMappedPort(vendor.port);
        if (vendor == Vendor.POSTGRESQL) {
            new JdbcTemplate(source("jdbc:postgresql://" + host + ":" + port + "/postgres", "postgres"))
                    .execute("CREATE DATABASE " + name);
            return source("jdbc:postgresql://" + host + ":" + port + "/" + name, "postgres");
        }
        final String scheme = vendor == Vendor.MYSQL ? "jdbc:mysql://" : "jdbc:mariadb://";
        new JdbcTemplate(source(scheme + host + ":" + port + "/", "root"))
                .execute("CREATE DATABASE " + name + " CHARACTER SET utf8mb4");
        return source(scheme + host + ":" + port + "/" + name + (vendor == Vendor.MYSQL
                ? "?allowPublicKeyRetrieval=true&useSSL=false" : ""), "root");
    }

    @NotNull
    private static DataSource source(@NotNull String url, @NotNull String user) {
        final String withKey = url.startsWith("jdbc:mysql://") && !url.contains("?")
                ? url + "?allowPublicKeyRetrieval=true&useSSL=false" : url;
        return DataSourceBuilder.create().url(withKey).username(user).password(PASSWORD).build();
    }

    @NotNull
    private static GenericContainer<?> start(@NotNull Vendor vendor) {
        final GenericContainer<?> server = new GenericContainer<>(vendor.image).withExposedPorts(vendor.port);
        // Each logs it once for the server that initializes the database, and once for the one that stays.
        switch (vendor) {
            case POSTGRESQL -> server.withEnv("POSTGRES_PASSWORD", PASSWORD)
                    .waitingFor(Wait.forLogMessage(".*database system is ready to accept connections.*", 2)
                            .withStartupTimeout(Duration.ofMinutes(3)));
            case MYSQL -> server.withEnv("MYSQL_ROOT_PASSWORD", PASSWORD)
                    .waitingFor(Wait.forLogMessage(".*ready for connections.*port: 3306.*", 1)
                            .withStartupTimeout(Duration.ofMinutes(3)));
            case MARIADB -> server.withEnv("MARIADB_ROOT_PASSWORD", PASSWORD)
                    .waitingFor(Wait.forLogMessage(".*ready for connections.*", 2)
                            .withStartupTimeout(Duration.ofMinutes(3)));
        }
        server.start();
        return server;
    }
}
