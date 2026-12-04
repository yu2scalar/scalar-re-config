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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Bounds of {@code global.recovery.coordinator-*}, the same ones scalar-re checks at boot. */
class CoordinatorMaintenanceValidationTest {

    private final ValidatorService validator = new ValidatorService();

    private List<String> errorsAt(String key, Object value) {
        Map<String, Object> recovery = new LinkedHashMap<>();
        recovery.put(key, value);
        Map<String, Object> global = new LinkedHashMap<>();
        global.put("recovery", recovery);
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("global", global);
        return validator.validate(config).errors().stream()
                .filter(e -> e.path().equals("global.recovery." + key))
                .map(ValidationError::message)
                .toList();
    }

    @ParameterizedTest
    @CsvSource({
            "coordinator-finish-interval-ms, 99, true",
            "coordinator-finish-interval-ms, 100, false",
            "coordinator-finish-interval-ms, 101, false",
            "coordinator-finish-batch-size, 0, true",
            "coordinator-finish-batch-size, 1, false",
            "coordinator-finish-batch-size, 10000, false",
            "coordinator-finish-batch-size, 10001, true",
            "coordinator-truncate-interval-ms, 59999, true",
            "coordinator-truncate-interval-ms, 60000, false",
            "coordinator-truncate-interval-ms, 3600000, false",
            "coordinator-finish-interval-ms, abc, true",
            "coordinator-finish-interval-ms, '${X:50}', false",
    })
    void bounds(String key, String value, boolean rejected) {
        assertThat(errorsAt(key, value).isEmpty()).isEqualTo(!rejected);
    }
}
