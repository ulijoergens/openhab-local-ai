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

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

import org.openhab.voice.localai.internal.CommandPlanner.Plan;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Shows what the interpreter would do with sentences and an Item list saved from the REST API. It has no connection
 * to openHAB. Arguments: Item list (JSON), sentences (one per line), corrections, codes and reserved lights (optional).
 */
class DryRun {
    public static void main(String[] args) throws IOException {
        List<ItemInfo> items = new ArrayList<>();
        Map<String, String> states = new HashMap<>();
        try (Reader reader = Files.newBufferedReader(Path.of(args[0]))) {
            for (JsonElement element : JsonParser.parseReader(reader).getAsJsonArray()) {
                JsonObject json = element.getAsJsonObject();
                boolean group = "Group".equals(text(json, "type"));
                JsonObject description = json.getAsJsonObject("stateDescription");
                JsonObject metadata = json.getAsJsonObject("metadata");
                JsonObject synonyms = metadata == null ? null : metadata.getAsJsonObject("synonyms");
                items.add(new ItemInfo(text(json, "name"),
                        ItemInfo.baseType(group ? json.has("groupType") ? text(json, "groupType") : null
                                : text(json, "type")),
                        group, text(json, "label"), new HashSet<>(strings(json, "tags")), strings(json, "groupNames"),
                        synonyms == null ? List.of() : List.of(text(synonyms, "value").split("\\s*,\\s*")),
                        description != null && description.has("readOnly")
                                && description.get("readOnly").getAsBoolean()));
                String state = text(json, "state");
                if (!"NULL".equals(state) && !"UNDEF".equals(state) && state.length() < 100) {
                    states.put(text(json, "name"), state);
                }
            }
        }
        CommandPlanner planner = LocalCommandInterpreter.createPlanner(args.length > 2 ? args[2] : "",
                args.length > 3 ? args[3] : "", args.length > 4 ? args[4] : "");
        List<String> sentences = Files.readAllLines(Path.of(args[1]));
        sentences.forEach(sentence -> planner.plan(sentence, items, states::get, List.of()));
        for (String sentence : sentences) {
            if (sentence.isBlank() || sentence.startsWith("#")) {
                continue;
            }
            long start = System.nanoTime();
            Plan plan = planner.plan(sentence, items, states::get, List.of());
            System.out.printf("%-45s %-8s %3d ms  %s%n", sentence, plan.action(), (System.nanoTime() - start) / 1000000,
                    plan.text());
            plan.commands().forEach((item, command) -> System.out.println("      " + item + " " + command));
        }
    }

    private static String text(JsonObject json, String key) {
        JsonElement value = json.get(key);
        return value == null || value.isJsonNull() ? "" : value.getAsString();
    }

    private static List<String> strings(JsonObject json, String key) {
        List<String> result = new ArrayList<>();
        JsonArray array = json.getAsJsonArray(key);
        if (array != null) {
            array.forEach(element -> result.add(element.getAsString()));
        }
        return result;
    }
}
