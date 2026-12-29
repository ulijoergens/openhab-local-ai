/*
 * Copyright (c) 2010-2026 Contributors to the openHAB project
 *
 * See the NOTICE file(s) distributed with this work for additional
 * information.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.openhab.voice.localai.internal;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.openhab.voice.localai.internal.CommandModel.Intent;

class CommandModelTest {
    @Test
    void recognizesHandWrittenSentences() throws IOException {
        CommandModel model = new CommandModel(LocalCommandInterpreter.resource("/command.model"));
        int total = 0;
        int right = 0;
        int falseCommands = 0;
        for (String line : Files.readAllLines(Path.of("training/test-sentences.txt"))) {
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            String[] parts = line.split("\\|");
            Intent expected = Intent.valueOf(parts[0].trim());
            Intent found = model.predict(parts[4]).intent();
            total++;
            right += expected == found ? 1 : 0;
            falseCommands += expected == Intent.OTHER && found != Intent.OTHER ? 1 : 0;
        }
        assertTrue(right >= 0.95 * total, right + " of " + total);
        assertTrue(falseCommands <= 1, falseCommands + " requests taken as a command");
    }
}
