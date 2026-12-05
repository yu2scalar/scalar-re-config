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
 * W5 (re_completed partitioned by slot, modified ScalarDB 3.20.2-re.3): the namespace that holds
 * the RE tables (scalarre) must be on PostgreSQL; {@code global.completed-retention-slots} is 1-720;
 * {@code completed-ttl-seconds} is a removal warning; {@code recovery.completed-truncate-interval-ms}
 * is at least a minute.
 */
class CompletedRetentionAndReTablesOnPostgresqlTest {

    private final ValidatorService validator = new ValidatorService();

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

    private static Map<String, Object> config(String scalarreStorage, Map<String, Object> globalExtra) {
        Map<String, Object> storages = new LinkedHashMap<>();
        storages.put("pg", storage("jdbc", "postgresql"));
        storages.put("my", storage("jdbc", "mysql"));
        storages.put("nodriver", storage("jdbc", null));
        Map<String, Object> dynamo = new LinkedHashMap<>();
        dynamo.put("type", "dynamo");
        dynamo.put("region", "r");
        storages.put("dy", dynamo);

        Map<String, Object> namespaces = new LinkedHashMap<>();
        namespaces.put("scalarre", new LinkedHashMap<>(Map.of("storage", scalarreStorage)));
        namespaces.put("ns_a", new LinkedHashMap<>(Map.of("storage", "my")));

        Map<String, Object> reTables = new LinkedHashMap<>();
        for (String t : List.of("re_node_heartbeat", "re_completed", "re_queue", "re_subscription")) {
            reTables.put(t, new LinkedHashMap<>(Map.of("namespace", "scalarre")));
        }
        Map<String, Object> global = new LinkedHashMap<>();
        global.put("re-tables", reTables);
        global.put("auth", new LinkedHashMap<>(Map.of("api-key", "k")));
        global.putAll(globalExtra);

        Map<String, Object> scalardb = new LinkedHashMap<>();
        scalardb.put("transaction-manager", "consensus-commit");
        scalardb.put("default-storage", "pg");

        Map<String, Object> config = new LinkedHashMap<>();
        config.put("global", global);
        config.put("scalardb", scalardb);
        config.put("storages", storages);
        config.put("namespaces", namespaces);
        return config;
    }

    private List<String> errorsAt(Map<String, Object> config, String path) {
        return validator.validate(config).errors().stream()
                .filter(e -> e.path().equals(path) && e.level().equals("error"))
                .map(ValidationError::message).toList();
    }

    private List<String> warningsAt(Map<String, Object> config, String path) {
        return validator.validate(config).warnings().stream()
                .filter(e -> e.path().equals(path)).map(ValidationError::message).toList();
    }

    // ---- scalarre on PostgreSQL ----

    @Test
    void scalarreOnPostgresql_noError() {
        assertThat(errorsAt(config("pg", Map.of()), "namespaces.scalarre.storage")).isEmpty();
        // the business namespace on MySQL is not checked
        assertThat(errorsAt(config("pg", Map.of()), "namespaces.ns_a.storage")).isEmpty();
    }

    @ParameterizedTest(name = "scalarre on {0} is an error")
    @ValueSource(strings = {"my", "dy", "nodriver"})
    void scalarreNotOnPostgresql_error(String storage) {
        // one error per RE table in the namespace
        assertThat(errorsAt(config(storage, Map.of()), "namespaces.scalarre.storage")).hasSize(4)
                .allSatisfy(m -> assertThat(m).contains("must be on PostgreSQL").contains("storage '" + storage + "'"));
    }

    @Test
    void scalarreOnAnUndefinedStorage_onlyTheUndefinedError() {
        assertThat(errorsAt(config("nosuch", Map.of()), "namespaces.scalarre.storage"))
                .containsExactly("Storage 'nosuch' is not defined in storages section");
    }

    // ---- completed-retention-slots ----

    @ParameterizedTest(name = "retention {0} is accepted")
    @ValueSource(strings = {"1", "2", "168", "719", "720", "${SCALAR_RE_COMPLETED_RETENTION:168}", ""})
    void retention_inRange_orPlaceholderOrBlank_accepted(String value) {
        assertThat(errorsAt(config("pg", Map.of("completed-retention-slots", value)), "global.completed-retention-slots"))
                .isEmpty();
    }

    @ParameterizedTest(name = "retention {0} is rejected")
    @ValueSource(strings = {"0", "721", "-1"})
    void retention_outOfRange_error(String value) {
        assertThat(errorsAt(config("pg", Map.of("completed-retention-slots", value)), "global.completed-retention-slots"))
                .singleElement().asString().contains("between 1 and 720");
    }

    @Test
    void retention_notAnInteger_error() {
        assertThat(errorsAt(config("pg", Map.of("completed-retention-slots", "7d")), "global.completed-retention-slots"))
                .singleElement().asString().contains("must be an integer");
    }

    @Test
    void retention_absent_noError() {
        assertThat(errorsAt(config("pg", Map.of()), "global.completed-retention-slots")).isEmpty();
    }

    // ---- completed-ttl-seconds removed ----

    @Test
    void ttlSeconds_present_warning_absent_none() {
        assertThat(warningsAt(config("pg", Map.of("completed-ttl-seconds", 0)), "global.completed-ttl-seconds"))
                .singleElement().asString().startsWith("Removed");
        assertThat(warningsAt(config("pg", Map.of()), "global.completed-ttl-seconds")).isEmpty();
    }

    // ---- completed-truncate-interval-ms ----

    @ParameterizedTest(name = "interval {0}")
    @ValueSource(strings = {"59999", "60000", "60001"})
    void truncateInterval_atLeastAMinute(String value) {
        Map<String, Object> recovery = new LinkedHashMap<>(Map.of("completed-truncate-interval-ms", value));
        List<String> errors = errorsAt(config("pg", Map.of("recovery", recovery)), "global.recovery.completed-truncate-interval-ms");
        if (value.equals("59999")) {
            assertThat(errors).singleElement().asString().contains("at least 60000");
        } else {
            assertThat(errors).isEmpty();
        }
    }
}
