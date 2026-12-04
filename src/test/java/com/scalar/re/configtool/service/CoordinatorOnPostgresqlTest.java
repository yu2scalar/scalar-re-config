/*
 * Copyright 2026 Scalar Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.scalar.re.configtool.service;

import com.scalar.re.configtool.model.ValidationError;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The modified ScalarDB (3.20.2-re.x) keeps the Coordinator table, which RE places on the default
 * storage, only on PostgreSQL through JDBC, and sizes its slot ring from the Coordinator retention.
 * ConfigTool rejects a non-PostgreSQL default storage and an out-of-range retention, and passes
 * the retention through to the generated ScalarDB properties.
 */
class CoordinatorOnPostgresqlTest {

    private final ValidatorService validator = new ValidatorService();
    private final GeneratorService generator = new GeneratorService();

    private static Map<String, Object> storage(String type, String driver) {
        Map<String, Object> st = new LinkedHashMap<>();
        st.put("type", type);
        if (driver != null) {
            st.put("driver", driver);
        }
        st.put("host", "db.example.com");
        st.put("username", "u");
        st.put("password", "p");
        return st;
    }

    private static Map<String, Object> config(String defaultStorage, Object retention) {
        Map<String, Object> storages = new LinkedHashMap<>();
        storages.put("pg", storage("jdbc", "postgresql"));
        storages.put("my", storage("jdbc", "mysql"));
        storages.put("nodriver", storage("jdbc", null));
        Map<String, Object> dynamo = new LinkedHashMap<>();
        dynamo.put("type", "dynamo");
        dynamo.put("region", "r");
        storages.put("dy", dynamo);

        Map<String, Object> scalardb = new LinkedHashMap<>();
        scalardb.put("transaction-manager", "consensus-commit");
        scalardb.put("default-storage", defaultStorage);
        if (retention != null) {
            scalardb.put("coordinator-retention-slots", retention);
        }

        Map<String, Object> config = new LinkedHashMap<>();
        config.put("scalardb", scalardb);
        config.put("storages", storages);
        config.put("namespaces", new LinkedHashMap<>());
        return config;
    }

    private List<String> errorsAt(Map<String, Object> config, String path) {
        return validator.validate(config).errors().stream()
                .filter(e -> e.path().equals(path))
                .map(ValidationError::message)
                .toList();
    }

    // ---- default storage --------------------------------------------------------------------

    @Test
    void postgresqlDefaultStorage_isAccepted() {
        assertThat(errorsAt(config("pg", null), "scalardb.default-storage")).isEmpty();
    }

    @Test
    void mysqlDefaultStorage_isRejected() {
        assertThat(errorsAt(config("my", null), "scalardb.default-storage"))
                .singleElement().asString().contains("must be PostgreSQL");
    }

    @Test
    void dynamoDefaultStorage_isRejected() {
        assertThat(errorsAt(config("dy", null), "scalardb.default-storage"))
                .singleElement().asString().contains("type 'dynamo'");
    }

    @Test
    void jdbcWithoutDriver_isRejected() {
        assertThat(errorsAt(config("nodriver", null), "scalardb.default-storage"))
                .singleElement().asString().contains("driver ''");
    }

    @Test
    void undefinedDefaultStorage_keepsTheExistingErrorOnly() {
        assertThat(errorsAt(config("nowhere", null), "scalardb.default-storage"))
                .singleElement().asString().contains("is not defined");
    }

    @Test
    void missingDefaultStorage_keepsTheExistingErrorOnly() {
        assertThat(errorsAt(config("", null), "scalardb.default-storage"))
                .singleElement().asString().contains("is required");
    }

    // ---- retention ----------------------------------------------------------------------------

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 24, 167, 168})
    void retentionWithinBounds_isAccepted_andGenerated(int slots) {
        Map<String, Object> config = config("pg", slots);

        assertThat(errorsAt(config, "scalardb.coordinator-retention-slots")).isEmpty();
        assertThat(generator.toScalarDbProperties(config))
                .contains("scalar.db.consensus_commit.coordinator.gc.retention_slots=" + slots);
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 0, 169})
    void retentionOutOfBounds_isRejected(int slots) {
        assertThat(errorsAt(config("pg", slots), "scalardb.coordinator-retention-slots"))
                .singleElement().asString().contains("between 1 and 168");
    }

    @Test
    void retentionNotANumber_isRejected() {
        assertThat(errorsAt(config("pg", "one-day"), "scalardb.coordinator-retention-slots"))
                .singleElement().asString().contains("must be an integer");
    }

    @Test
    void retentionFromEnvPlaceholder_isNotJudgedAtEditTime() {
        assertThat(errorsAt(config("pg", "${RETENTION:48}"), "scalardb.coordinator-retention-slots")).isEmpty();
    }

    @Test
    void retentionAbsentOrBlank_generatesNoProperty() {
        assertThat(generator.toScalarDbProperties(config("pg", null))).doesNotContain("retention_slots");
        assertThat(generator.toScalarDbProperties(config("pg", ""))).doesNotContain("retention_slots");
    }
}
