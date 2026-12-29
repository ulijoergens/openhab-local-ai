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

import java.util.List;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * Reads the words that the model marked as the value of a command.
 *
 * @author Uli Jörgens - Initial contribution
 */
@NonNullByDefault
final class ValueParser {
    enum Unit {
        NONE,
        PERCENT,
        DEGREES,
        /** hue and saturation, separated by a comma */
        COLOR
    }

    record Value(double number, String color, Unit unit) {
    }

    private static final Map<String, Integer> NUMBERS = Map.ofEntries(Map.entry("zero", 0), Map.entry("one", 1),
            Map.entry("two", 2), Map.entry("three", 3), Map.entry("four", 4), Map.entry("five", 5),
            Map.entry("six", 6), Map.entry("seven", 7), Map.entry("eight", 8), Map.entry("nine", 9),
            Map.entry("ten", 10), Map.entry("eleven", 11), Map.entry("twelve", 12), Map.entry("thirteen", 13),
            Map.entry("fourteen", 14), Map.entry("fifteen", 15), Map.entry("sixteen", 16),
            Map.entry("seventeen", 17), Map.entry("eighteen", 18), Map.entry("nineteen", 19), Map.entry("twenty", 20),
            Map.entry("thirty", 30), Map.entry("forty", 40), Map.entry("fifty", 50), Map.entry("sixty", 60),
            Map.entry("seventy", 70), Map.entry("eighty", 80), Map.entry("ninety", 90));
    private static final Map<String, String> COLORS = Map.ofEntries(Map.entry("red", "0,100"),
            Map.entry("orange", "30,100"), Map.entry("amber", "40,100"), Map.entry("yellow", "55,100"),
            Map.entry("lime", "90,100"), Map.entry("green", "120,100"), Map.entry("turquoise", "175,90"),
            Map.entry("cyan", "180,100"), Map.entry("blue", "240,100"), Map.entry("purple", "275,100"),
            Map.entry("violet", "270,100"), Map.entry("magenta", "300,100"), Map.entry("pink", "330,70"));

    private ValueParser() {
    }

    /** Returns the value, or null if any of the words is not understood. */
    static @Nullable Value parse(List<String> words) {
        String color = words.size() == 1 ? COLORS.get(words.get(0)) : null;
        if (color != null) {
            return new Value(0, color, Unit.COLOR);
        }
        double number = 0;
        double decimals = 0;
        boolean found = false;
        boolean afterPoint = false;
        boolean mayAddOnes = false;
        Unit unit = Unit.NONE;
        for (String word : words) {
            Integer spoken = NUMBERS.get(word);
            if (Character.isDigit(word.charAt(0))) {
                if (found) {
                    return null;
                }
                number = Double.parseDouble(word.replace(',', '.'));
                found = true;
            } else if (spoken != null) {
                if (afterPoint && spoken < 10 && decimals == 0) {
                    decimals = spoken / 10.0;
                } else if (!found) {
                    number = spoken;
                    mayAddOnes = spoken >= 20;
                } else if (mayAddOnes && spoken > 0 && spoken < 10) {
                    number += spoken;
                    mayAddOnes = false;
                } else {
                    return null;
                }
                found = true;
            } else {
                switch (word) {
                    case "percent" -> unit = Unit.PERCENT;
                    case "degrees", "degree", "celsius" -> unit = Unit.DEGREES;
                    case "point" -> afterPoint = true;
                    case "a" -> {
                    }
                    case "hundred" -> {
                        if (found && number != 1) {
                            return null;
                        }
                        number = 100;
                        found = true;
                        mayAddOnes = false;
                    }
                    case "half", "halfway" -> {
                        if (found) {
                            return null;
                        }
                        number = 50;
                        found = true;
                        unit = Unit.PERCENT;
                    }
                    case "full", "maximum", "max" -> {
                        if (found) {
                            return null;
                        }
                        number = 100;
                        found = true;
                        unit = Unit.PERCENT;
                    }
                    case "brightness" -> {
                        if (unit != Unit.PERCENT) {
                            return null;
                        }
                    }
                    default -> {
                        return null;
                    }
                }
            }
        }
        return found ? new Value(number + decimals, "", unit) : null;
    }
}
