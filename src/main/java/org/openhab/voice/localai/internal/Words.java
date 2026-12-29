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

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * Brings the words of sentences and Item names into the same form, so that they can be compared.
 *
 * @author Uli Jörgens - Initial contribution
 */
@NonNullByDefault
final class Words {
    private static final Map<String, String> SAME = Map.ofEntries(Map.entry("lamp", "light"),
            Map.entry("bulb", "light"), Map.entry("lighting", "light"), Map.entry("lightbulb", "light"),
            Map.entry("television", "tv"), Map.entry("shade", "blind"), Map.entry("shutter", "blind"),
            Map.entry("rollershutter", "blind"), Map.entry("curtain", "blind"), Map.entry("hallway", "hall"),
            Map.entry("corridor", "hall"), Map.entry("salon", "livingroom"), Map.entry("lounge", "livingroom"),
            Map.entry("buanderie", "laundry"), Map.entry("laundryroom", "laundry"), Map.entry("cuisine", "kitchen"),
            Map.entry("office", "study"), Map.entry("wc", "toilet"), Map.entry("ventilator", "fan"),
            Map.entry("outside", "outdoor"), Map.entry("outdoors", "outdoor"), Map.entry("music", "volume"),
            Map.entry("sound", "volume"), Map.entry("thermostat", "heating"), Map.entry("radiator", "heating"),
            Map.entry("xmas", "christmas"), Map.entry("spotlight", "spot"), Map.entry("lightstripe", "lightstrip"),
            Map.entry("cellar", "basement"), Map.entry("maker", "machine"));
    private static final Map<String, List<String>> PHRASES = Map.of("upstairs", List.of("first", "floor"),
            "downstairs", List.of("ground", "floor"));
    private static final Set<String> ENDS_IN_S = Set.of("christmas", "xmas", "sonos", "gas", "stairs",
            "upstairs", "downstairs", "always", "is", "this", "address", "access", "wireless", "press", "glass", "less");

    private Words() {
    }

    /** Splits a name or label at spaces, punctuation, digits and camel case and normalizes the words. */
    static List<String> of(String name) {
        List<String> parts = new ArrayList<>();
        for (String part : name.split("[^\\p{L}\\p{Nd}']+|(?<=\\p{Ll})(?=\\p{Lu})|(?<=\\p{L})(?=\\p{Nd})"
                + "|(?<=\\p{Lu})(?=\\p{Lu}\\p{Ll})")) {
            if (!part.isEmpty()) {
                parts.add(part.toLowerCase(Locale.ROOT));
            }
        }
        return normalize(parts);
    }

    /** Joins room names, removes plurals and possessives, and replaces words by their usual equivalent. */
    static List<String> normalize(List<String> words) {
        List<String> result = new ArrayList<>();
        for (int i = 0; i < words.size(); i++) {
            String word = words.get(i).replaceFirst("'s?$", "");
            String next = i + 1 < words.size() ? words.get(i + 1) : "";
            if ("room".equals(next) || "rooms".equals(next)) {
                word += "room";
                i++;
            } else if ("light".equals(word) && ("strip".equals(next) || "stripe".equals(next))
                    || "led".equals(word) && "strip".equals(next)) {
                word = "lightstrip";
                i++;
            }
            List<String> phrase = PHRASES.get(word);
            if (phrase != null) {
                result.addAll(phrase);
                continue;
            }
            word = singular(word);
            result.add(SAME.getOrDefault(word, word));
        }
        return result;
    }

    static String singular(String word) {
        if (word.length() < 4 || !word.endsWith("s") || word.endsWith("ss") || word.endsWith("us")
                || ENDS_IN_S.contains(word)) {
            return word;
        }
        return word.endsWith("ies") ? word.substring(0, word.length() - 3) + "y" : word.substring(0, word.length() - 1);
    }

    /** Returns whether two words of at least five letters differ by a single letter. */
    static boolean similar(String a, String b) {
        if (Math.min(a.length(), b.length()) < 5 || Math.abs(a.length() - b.length()) > 1) {
            return false;
        }
        int start = 0;
        while (start < Math.min(a.length(), b.length()) && a.charAt(start) == b.charAt(start)) {
            start++;
        }
        int endA = a.length();
        int endB = b.length();
        while (endA > start && endB > start && a.charAt(endA - 1) == b.charAt(endB - 1)) {
            endA--;
            endB--;
        }
        return Math.max(endA - start, endB - start) <= 1;
    }
}
