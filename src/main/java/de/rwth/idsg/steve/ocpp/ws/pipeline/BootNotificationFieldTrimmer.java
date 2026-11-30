/*
 * SteVe - SteckdosenVerwaltung - https://github.com/steve-community/steve
 * Copyright (C) 2013-2026 SteVe Community Team
 * All Rights Reserved.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
package de.rwth.idsg.steve.ocpp.ws.pipeline;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeType;
import tools.jackson.databind.node.ObjectNode;

import java.util.Map;

/**
 * Own addition (branch production): stations in the field send a BootNotification whose text fields are longer
 * than OCPP allows (e.g. chargePointModel "Aramphi EV controller v1" = 24 characters, limit 20). Since bean
 * validation of incoming messages was enabled, such a BootNotification is rejected as a whole, and the station
 * never gets registered. Instead of rejecting, we shorten the offending fields to the allowed length and log it.
 *
 * Only BootNotification is treated this way: its fields are descriptive only. All other messages stay strict.
 */
@Slf4j
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class BootNotificationFieldTrimmer {

    public static final String ACTION = "BootNotification";

    /**
     * Maximum lengths of the BootNotification.req fields (identical in OCPP 1.2, 1.5 and 1.6).
     */
    private static final Map<String, Integer> MAX_LENGTHS = Map.of(
        "chargePointVendor", 20,
        "chargePointModel", 20,
        "chargePointSerialNumber", 25,
        "chargeBoxSerialNumber", 25,
        "firmwareVersion", 50,
        "iccid", 20,
        "imsi", 20,
        "meterType", 25,
        "meterSerialNumber", 25
    );

    public static void trim(String chargeBoxId, String action, JsonNode payload) {
        if (!ACTION.equals(action) || !(payload instanceof ObjectNode obj)) {
            return;
        }

        for (Map.Entry<String, Integer> entry : MAX_LENGTHS.entrySet()) {
            String field = entry.getKey();
            int max = entry.getValue();

            JsonNode value = obj.get(field);
            if (value == null || value.getNodeType() != JsonNodeType.STRING) {
                continue;
            }

            String text = value.asString();
            if (text.length() > max) {
                String shortened = text.substring(0, max).trim();
                log.warn("[chargeBoxId={}] BootNotification field '{}' is too long ({} > {} characters): "
                    + "shortened '{}' to '{}'", chargeBoxId, field, text.length(), max, text, shortened);
                obj.put(field, shortened);
            }
        }
    }
}
