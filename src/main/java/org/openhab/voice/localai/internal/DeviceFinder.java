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

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * Finds the Items that a spoken phrase such as "kitchen lights" means. It compares the words with the labels, names,
 * synonyms and tags of the Items and of the groups around them, so nothing has to be trained when Items change.
 * <p>
 * Every word of the phrase has to be found. Doors, locks and gates are never returned as something to switch.
 *
 * @author Uli Jörgens - Initial contribution
 */
@NonNullByDefault
class DeviceFinder {
    /** What a found Item has to be able to do. */
    enum Ability {
        SWITCH("Switch", "Color", "Dimmer"),
        LEVEL("Dimmer", "Color", "Rollershutter"),
        COLOR("Color"),
        SETPOINT("Number"),
        MOVE("Rollershutter"),
        PLAY("Player"),
        READ_SWITCH("Switch", "Dimmer", "Color"),
        READ_CONTACT("Contact"),
        READ_NUMBER("Number", "Dimmer");

        /** the Item types, the one to prefer if a device has several first */
        final List<String> types;

        Ability(String... types) {
            this.types = List.of(types);
        }

        boolean reads() {
            return name().startsWith("READ");
        }
    }

    /**
     * @param items the Items, one per device
     * @param guessed whether a word was not found and replaced by a similar one
     */
    record Result(List<ItemInfo> items, boolean guessed) {
    }

    private static final Set<String> FILLERS = Set.of("the", "a", "an", "my", "our", "of", "in", "on", "at", "this",
            "that", "these", "those", "all", "every", "room", "and", "here", "inside");
    private static final Set<String> LIGHT_WORDS = Set.of("light", "spot", "lightstrip", "chandelier");
    private static final Set<String> LIGHT_TAGS = Set.of("lightbulb", "lightstripe", "light", "lightstrip",
            "accentlight", "chandelier", "downlight", "floodlight", "lamp", "pendant", "sconce", "spotlight",
            "tracklight", "walllight", "alllights");
    /** appliances that are not lights, even if they are tagged or grouped as such by mistake */
    private static final Set<String> APPLIANCE_WORDS = Set.of("coffee", "coffeemaker", "coffeemachine", "espresso",
            "kettle", "toaster", "oven", "microwave", "dishwasher", "dryer", "washing", "fridge", "freezer", "tv",
            "printer", "pump", "heater", "vacuum");
    private static final Set<String> SETPOINT_WORDS = Set.of("heating", "temperature", "setpoint", "ac",
            "airconditioning", "air", "conditioning", "target");
    private static final Set<String> PLAYER_WORDS = Set.of("volume", "song", "track", "title", "playback", "station",
            "chapter", "speaker", "movie", "radio", "playing");
    private static final Set<String> ACCESS_WORDS = Set.of("lock", "locking", "unlock", "door", "gate", "nuki",
            "opener", "doorlock", "dooropener", "garagedoor", "frontdoor", "backdoor", "cellardoor", "sidedoor");
    /** words in labels that do not tell one device from another */
    private static final Set<String> NOISE = Set.of("switch", "power", "color", "brightness", "level", "dimmer",
            "control", "binary", "state", "status", "on", "off", "intensity", "relay", "output", "channel", "value",
            "group", "all", "g", "hue", "socket", "plug", "occupied", "setpoint", "dimming", "media", "module",
            "target", "current", "measured", "sensor", "ff", "is", "the");
    /** words that mark settings and side functions of a device, which are only used if they are asked for */
    private static final Set<String> SECONDARY = Set.of("temperature", "colortemperature", "gradient", "only", "xy",
            "effect", "alert", "volume", "speed", "timer", "schedule", "alarm", "error", "reset", "update", "firmware",
            "identify", "calibration", "sensitivity", "lock", "child", "detection", "detect", "motion", "auto",
            "automatic", "enabled", "enable", "startup", "mode", "test", "indicator", "boost", "trigger",
            "notification", "rule", "debug", "ack", "snooze", "mute", "loudness", "precondition", "battery",
            "occupancy", "signal", "record", "recording", "snapshot", "limit", "minimum", "maximum", "min", "max",
            "unoccupied", "cooling", "away", "eco", "offset", "request", "charging", "privacy", "sleep", "scene",
            "frost", "raw", "total", "average", "yesterday", "tilt", "bas", "treble", "chip", "device", "internal",
            "count", "outlier", "forecast");
    private static final Set<String> COMMANDABLE = Set.of("Switch", "Dimmer", "Color", "Rollershutter");

    private static class Entry {
        final ItemInfo item;
        final List<String> label;
        final Set<String> own = new HashSet<>();
        final Set<String> place = new HashSet<>();
        /** the words that name the rooms and floors around it, without those of devices */
        final Set<String> rooms = new HashSet<>();
        final List<List<String>> parents = new ArrayList<>();
        String equipment = "";
        /** names of the innermost locations around it */
        final Set<String> locations = new HashSet<>();
        boolean light;
        /** whether it belongs to a group that switches lights together */
        boolean inLightGroup;
        boolean access;

        Entry(ItemInfo item) {
            this.item = item;
            this.label = Words.of(item.label());
        }
    }

    private final Map<String, ItemInfo> items = new HashMap<>();
    private final List<Entry> entries = new ArrayList<>();
    private final Map<String, List<String>> members = new HashMap<>();
    private final Set<String> vocabulary = new HashSet<>();
    private final Map<Set<String>, String> places = new HashMap<>();

    DeviceFinder(Collection<ItemInfo> all) {
        Map<String, Set<String>> wordsOfGroups = new HashMap<>();
        for (ItemInfo item : all) {
            items.put(item.name(), item);
            for (String group : item.groups()) {
                members.computeIfAbsent(group, key -> new ArrayList<>()).add(item.name());
            }
        }
        for (ItemInfo item : all) {
            if (item.group() && isPlace(item)) {
                places.putIfAbsent(new HashSet<>(Words.of(item.label())), item.name());
            }
        }
        for (ItemInfo item : all) {
            if (!item.group()) {
                entries.add(createEntry(item, wordsOfGroups));
            }
        }
    }

    private Entry createEntry(ItemInfo item, Map<String, Set<String>> wordsOfGroups) {
        Entry entry = new Entry(item);
        entry.own.addAll(allWords(item));
        Set<String> tags = new HashSet<>(lastParts(item.tags()));
        for (String name : item.groups()) {
            ItemInfo group = items.get(name);
            if (group != null && "Group".equals(group.type()) && !isPlace(group)) {
                entry.own.addAll(allWords(group));
                entry.parents.add(Words.of(group.label()));
                tags.addAll(lastParts(group.tags()));
                if (entry.equipment.isEmpty()) {
                    entry.equipment = name;
                }
            }
        }
        Deque<String> pending = new ArrayDeque<>(item.groups());
        Set<String> visited = new HashSet<>();
        while (!pending.isEmpty()) {
            String name = pending.removeFirst();
            ItemInfo group = items.get(name);
            if (group == null || !visited.add(name)) {
                continue;
            }
            Set<String> words = wordsOfGroups.computeIfAbsent(name, key -> allWords(group));
            entry.place.addAll(words);
            if (isPlace(group)) {
                entry.rooms.addAll(words);
                entry.locations.add(name);
            }
            if (COMMANDABLE.contains(group.type()) && words.contains("light")) {
                entry.inLightGroup = true;
                // "Kitchen Lights" is often not linked to the kitchen, but tells the room and so the floor
                Set<String> room = new HashSet<>(Words.of(group.label()));
                room.removeIf(word -> "light".equals(word) || NOISE.contains(word));
                String place = places.get(room);
                if (place != null) {
                    pending.add(place);
                }
            }
            pending.addAll(group.groups());
        }
        for (String location : List.copyOf(entry.locations)) {
            entry.locations.removeAll(ancestors(location));
        }
        boolean switchable = Ability.SWITCH.types.contains(item.type());
        boolean appliance = Words.of(item.label() + " " + item.name()).stream().anyMatch(APPLIANCE_WORDS::contains)
                && Collections.disjoint(entry.label, LIGHT_WORDS);
        entry.light = switchable && !appliance && (entry.inLightGroup || !Collections.disjoint(tags, LIGHT_TAGS)
                || !Collections.disjoint(entry.own, LIGHT_WORDS) || "Color".equals(item.type()));
        entry.access = !entry.light
                && (!Collections.disjoint(entry.own, ACCESS_WORDS) || !Collections.disjoint(tags, ACCESS_WORDS));
        vocabulary.addAll(entry.own);
        vocabulary.addAll(entry.place);
        return entry;
    }

    /** The groups around a group, without itself. */
    private Set<String> ancestors(String name) {
        Set<String> found = new HashSet<>();
        Deque<String> pending = new ArrayDeque<>(List.of(name));
        while (!pending.isEmpty()) {
            ItemInfo group = items.get(pending.removeFirst());
            if (group != null) {
                group.groups().stream().filter(found::add).forEach(pending::add);
            }
        }
        found.remove(name);
        return found;
    }

    private static Set<String> allWords(ItemInfo item) {
        Set<String> words = new HashSet<>(Words.of(item.label()));
        words.addAll(Words.of(item.name()));
        for (String synonym : item.synonyms()) {
            words.addAll(Words.of(synonym));
        }
        if (item.group()) {
            for (String tag : item.tags()) {
                words.addAll(Words.of(tag.substring(tag.lastIndexOf('_') + 1)));
            }
        }
        return words;
    }

    private static Set<String> lastParts(Set<String> tags) {
        Set<String> parts = new HashSet<>();
        for (String tag : tags) {
            parts.add(tag.substring(tag.lastIndexOf('_') + 1).toLowerCase(Locale.ROOT));
        }
        return parts;
    }

    private static final Set<String> PLACE_TAGS = Set.of("location", "indoor", "apartment", "building", "garage",
            "house", "shed", "summerhouse", "corridor", "floor", "attic", "basement", "firstfloor", "groundfloor",
            "secondfloor", "thirdfloor", "room", "bathroom", "bedroom", "boilerroom", "cellar", "diningroom", "entry",
            "familyroom", "guestroom", "kitchen", "laundryroom", "livingroom", "office", "veranda", "outdoor",
            "carport", "driveway", "garden", "patio", "porch", "terrace");

    private static final Set<String> OUTDOOR_WORDS = Set.of("outdoor", "outdoors", "outside", "carport", "driveway",
            "garden", "patio", "porch", "terrace", "courtyard");

    private static boolean isPlace(ItemInfo group) {
        return !Collections.disjoint(lastParts(group.tags()), PLACE_TAGS);
    }

    /** Returns whether all these Items are lights. */
    boolean areLights(List<ItemInfo> found) {
        Set<String> lights = new HashSet<>();
        entries.stream().filter(entry -> entry.light).forEach(entry -> lights.add(entry.item.name()));
        return found.stream().allMatch(item -> lights.contains(item.name()));
    }

    /**
     * Returns the lights in use in a room, or in the whole house without the outdoor ones. If a room has light groups,
     * the lights in use are the ones in these groups and the reserved ones, otherwise all of them. This is decided for
     * every room on its own.
     *
     * @param room the words that name the room, empty for the whole house
     * @param reserved whether an Item is a light that only codes may switch
     */
    List<ItemInfo> lightsIn(List<String> room, Predicate<ItemInfo> reserved) {
        Set<String> words = new HashSet<>(Words.normalize(room));
        words.removeAll(FILLERS);
        List<Entry> lights = new ArrayList<>();
        for (Entry entry : entries) {
            boolean inside = words.isEmpty() ? Collections.disjoint(entry.rooms, OUTDOOR_WORDS)
                    : words.stream().allMatch(word -> entry.place.contains(word) || entry.own.contains(word));
            if (inside && entry.light && isAble(entry, Set.of("light"), Ability.SWITCH)) {
                lights.add(entry);
            }
        }
        List<Entry> grouped = lights.stream().filter(light -> light.inLightGroup && !reserved.test(light.item))
                .toList();
        Set<String> groupedRooms = new HashSet<>();
        grouped.forEach(light -> groupedRooms.addAll(light.locations));
        // a light without a room is often another channel of a grouped one, so it only counts if there are no groups
        Set<Entry> others = new HashSet<>(onePerDevice(lights.stream().filter(light -> !light.inLightGroup
                && (light.locations.isEmpty() ? grouped.isEmpty() : !groupedRooms.containsAll(light.locations)))
                .toList(), Set.of("light"), Ability.SWITCH));
        lights.removeIf(light -> !light.inLightGroup && !reserved.test(light.item) && !others.contains(light));
        return toItems(lights);
    }

    /**
     * Returns whether the phrase names the room or floor of all these Items, or they are in the light group of one room.
     * Otherwise they only happen to have the same name, such as the ceiling lights of several rooms.
     */
    boolean areTogether(List<ItemInfo> found, List<String> named) {
        Set<String> rooms = new HashSet<>(Words.normalize(named));
        rooms.removeAll(FILLERS);
        rooms.removeAll(LIGHT_WORDS);
        rooms.removeAll(NOISE);
        // a floor lamp is not a floor; "first" and "ground" remain
        rooms.remove("floor");
        Set<String> names = new HashSet<>(found.stream().map(ItemInfo::name).toList());
        entries.stream().filter(entry -> names.contains(entry.item.name()))
                .forEach(entry -> rooms.retainAll(entry.rooms));
        if (!rooms.isEmpty()) {
            return true;
        }
        Set<String> groups = new HashSet<>(items.keySet());
        found.forEach(item -> groups.retainAll(item.groups()));
        return groups.stream().anyMatch(this::isLightGroupOfOneRoom);
    }

    /** A group that shares lights with a smaller light group is not one room, even if it does not have it as a member. */
    private boolean isLightGroupOfOneRoom(String name) {
        Set<String> lights = Set.copyOf(members.getOrDefault(name, List.of()));
        return isLightGroup(items.get(name))
                && lights.stream().map(items::get).noneMatch(member -> member != null && member.group())
                && items.values().stream().filter(this::isLightGroup)
                        .map(group -> members.getOrDefault(group.name(), List.of()))
                        .noneMatch(other -> other.size() < lights.size() && other.stream().anyMatch(lights::contains));
    }

    private boolean isLightGroup(@Nullable ItemInfo group) {
        return group != null && group.group() && COMMANDABLE.contains(group.type())
                && allWords(group).contains("light");
    }

    /** Returns whether the phrase says only which room's lights are meant, and nothing about this light itself. */
    boolean namesOnlyRoomOf(ItemInfo light, List<String> named) {
        Set<String> words = new HashSet<>(Words.normalize(named));
        words.removeAll(FILLERS);
        words.removeAll(Set.of("light", "lamp"));
        return wordsWithoutRoom(light, words).isEmpty();
    }

    /**
     * Returns whether the label of this Item itself has the words of the phrase that do not name its room, so that it
     * is meant and not only similar.
     */
    boolean isNamedByLabel(ItemInfo item, List<String> named) {
        Set<String> words = new HashSet<>(Words.normalize(named));
        words.removeAll(FILLERS);
        words.removeAll(Set.of("light", "lamp"));
        Set<String> telling = wordsWithoutRoom(item, words);
        return !telling.isEmpty() && Words.of(item.label()).containsAll(telling);
    }

    /** Removes the words that name the room of the Item, also if only "dining" is said for the dining room. */
    private Set<String> wordsWithoutRoom(ItemInfo item, Set<String> words) {
        Set<String> rest = new HashSet<>(words);
        entries.stream().filter(entry -> entry.item.name().equals(item.name()))
                .forEach(entry -> rest.removeIf(word -> entry.rooms.contains(word) || entry.rooms.contains(word + "room")));
        return rest;
    }

    static boolean namesLight(Collection<String> words) {
        return !Collections.disjoint(words, LIGHT_WORDS);
    }

    static boolean namesAccess(Collection<String> phrase) {
        List<String> words = Words.normalize(List.copyOf(phrase));
        return words.stream().anyMatch(ACCESS_WORDS::contains) && Collections.disjoint(words, LIGHT_WORDS)
                && !words.contains("camera") && !words.contains("cam");
    }

    /**
     * Finds the Items for a phrase.
     *
     * @param target the words that name the device
     * @param named the words that name the device or the room, in the order of the sentence
     * @param all whether the sentence says "all"
     * @param ability what the Items have to be able to do
     */
    Result find(List<String> target, List<String> named, boolean all, Ability ability) {
        boolean plural = all || target.stream().anyMatch(word -> !Words.singular(word).equals(word));
        Set<String> phrase = new LinkedHashSet<>(Words.normalize(named));
        phrase.removeAll(FILLERS);
        if (ability == Ability.PLAY) {
            phrase.removeAll(PLAYER_WORDS);
        } else if (phrase.isEmpty()) {
            return new Result(List.of(), false);
        }
        List<ItemInfo> found = search(phrase, target, plural, all, ability);
        if (!found.isEmpty()) {
            return new Result(found, false);
        }
        Set<String> corrected = new LinkedHashSet<>();
        for (String word : phrase) {
            if (vocabulary.contains(word) || LIGHT_WORDS.contains(word) || SETPOINT_WORDS.contains(word)) {
                corrected.add(word);
                continue;
            }
            List<String> similar = vocabulary.stream().filter(known -> Words.similar(word, known)).toList();
            if (similar.size() != 1) {
                return new Result(List.of(), false);
            }
            corrected.add(similar.get(0));
        }
        return corrected.equals(phrase) ? new Result(List.of(), false)
                : new Result(search(corrected, target, plural, all, ability), true);
    }

    private List<ItemInfo> search(Set<String> phrase, List<String> target, boolean plural, boolean all, Ability ability) {
        List<Entry> candidates = new ArrayList<>();
        for (Entry entry : entries) {
            if (isAble(entry, phrase, ability) && matches(entry, phrase, ability)) {
                candidates.add(entry);
            }
        }
        if (!ability.reads() && candidates.stream().allMatch(entry -> entry.light)
                && candidates.stream().anyMatch(entry -> entry.inLightGroup)) {
            // the lights that the user has grouped are the ones in use
            candidates.removeIf(entry -> !entry.inLightGroup);
        }
        candidates = onePerDevice(candidates, phrase, ability);
        boolean saysLamp = target.stream().anyMatch(word -> "lamp".equals(Words.singular(word)));
        List<Entry> exact = candidates.stream().filter(entry -> extras(entry, phrase, ability) == 0
                && (saysLamp || !entry.item.label().toLowerCase(Locale.ROOT).contains("lamp"))).toList();
        if (ability.reads() && exact.size() > 1) {
            // "Bedroom Temperature" fits better than the temperature of a remote control in the bedroom
            int best = exact.stream().mapToInt(entry -> named(entry, phrase)).max().orElse(0);
            exact = exact.stream().filter(entry -> named(entry, phrase) == best).toList();
        }
        if (!plural && !exact.isEmpty() || ability.reads()) {
            return toItems(exact);
        }
        List<ItemInfo> group = groupMembers(phrase, ability);
        if (!group.isEmpty()) {
            return group;
        }
        return toItems(!all && !exact.isEmpty() ? exact : candidates);
    }

    private static int named(Entry entry, Set<String> phrase) {
        return (int) phrase.stream().filter(entry.label::contains).count();
    }

    private static List<ItemInfo> toItems(List<Entry> entries) {
        return entries.stream().map(entry -> entry.item).toList();
    }

    private static boolean isAble(Entry entry, Set<String> phrase, Ability ability) {
        ItemInfo item = entry.item;
        if (!ability.types.contains(item.type()) || !ability.reads() && (item.readOnly() || entry.access)) {
            return false;
        }
        if (ability == Ability.SETPOINT && !entry.own.contains("setpoint")
                && !lastParts(item.tags()).contains("setpoint")) {
            return false;
        }
        if (ability == Ability.READ_NUMBER && !phrase.contains("setpoint") && (entry.own.contains("setpoint")
                || "Dimmer".equals(item.type()) && !phrase.contains("volume"))) {
            return false;
        }
        if (entry.label.contains("color") && entry.label.contains("temperature") && !phrase.contains("color")) {
            return false;
        }
        return entry.label.stream()
                .noneMatch(word -> SECONDARY.contains(word) && !phrase.contains(word) && !(ability == Ability.SETPOINT
                        && "temperature".equals(word)))
                && (!entry.label.isEmpty() || Words.of(item.name()).stream()
                        .noneMatch(word -> SECONDARY.contains(word) && !phrase.contains(word)));
    }

    private static boolean matches(Entry entry, Set<String> phrase, Ability ability) {
        for (String word : phrase) {
            boolean matched = "light".equals(word) ? entry.light
                    : entry.own.contains(word) || entry.place.contains(word)
                            || ability == Ability.SETPOINT && SETPOINT_WORDS.contains(word);
            if (!matched) {
                return false;
            }
        }
        // the phrase has to name the device and not only its room
        return ability == Ability.PLAY || phrase.contains("light") || ability == Ability.SETPOINT
                || phrase.stream().anyMatch(entry.own::contains);
    }

    /** Keeps one Item of those that control the same thing, such as the switch and the color of one lamp. */
    private static List<Entry> onePerDevice(List<Entry> candidates, Set<String> phrase, Ability ability) {
        Map<String, Entry> devices = new LinkedHashMap<>();
        for (Entry entry : candidates) {
            List<String> name = new ArrayList<>(entry.label);
            name.removeIf(word -> NOISE.contains(word) || phrase.contains(word));
            String key = entry.equipment.isEmpty() ? entry.item.name() : entry.equipment + name;
            Entry other = devices.get(key);
            if (other != null && other.item.type().equals(entry.item.type()) && !ability.reads()) {
                // two channels of one module, not two sides of one lamp
                devices.put(key + entry.item.name(), entry);
            } else if (other == null || ability.types.indexOf(entry.item.type()) < ability.types
                    .indexOf(other.item.type())) {
                devices.put(key, entry);
            }
        }
        return new ArrayList<>(devices.values());
    }

    /** Counts the words in the name of a device that the phrase does not mention. */
    private static int extras(Entry entry, Set<String> phrase, Ability ability) {
        int extras = extras(entry.label, entry, phrase, ability);
        boolean telling = entry.label.stream().anyMatch(word -> !isNoise(word, phrase, ability));
        if (!telling) {
            extras = entry.parents.stream().mapToInt(parent -> extras(parent, entry, phrase, ability)).min()
                    .orElse(entry.label.isEmpty() ? 1 : extras);
        }
        return extras;
    }

    private static int extras(List<String> name, Entry entry, Set<String> phrase, Ability ability) {
        return (int) name.stream().distinct().filter(word -> !phrase.contains(word) && !isNoise(word, phrase, ability)
                && !isRoomOf(entry, word)).count();
    }

    private static boolean isRoomOf(Entry entry, String word) {
        // words of the equipment group also count as place, so only accept what the label adds to the own words
        return !LIGHT_WORDS.contains(word) && entry.place.contains(word) && entry.parents.stream().noneMatch(parent -> parent.contains(word));
    }

    private static boolean isNoise(String word, Set<String> phrase, Ability ability) {
        return NOISE.contains(word) || word.chars().allMatch(Character::isDigit)
                || ability == Ability.SETPOINT && SETPOINT_WORDS.contains(word);
    }

    /** Returns the members of a group such as "Kitchen Lights" whose name is exactly the phrase. */
    private List<ItemInfo> groupMembers(Set<String> phrase, Ability ability) {
        for (ItemInfo group : items.values()) {
            if (group.group() && COMMANDABLE.contains(group.type()) && ability.types.contains(group.type())
                    && (isNamed(group.label(), phrase) || isNamed(group.name(), phrase)
                            || group.synonyms().stream().anyMatch(synonym -> isNamed(synonym, phrase)))) {
                List<ItemInfo> found = collect(group.name(), new HashSet<>(),
                        item -> ability.types.contains(item.type()) && !item.readOnly());
                Set<String> unsafe = new HashSet<>();
                Set<String> lights = new HashSet<>();
                for (Entry entry : entries) {
                    if (entry.access) {
                        unsafe.add(entry.item.name());
                    }
                    if (entry.light) {
                        lights.add(entry.item.name());
                    }
                }
                if (phrase.contains("light")) {
                    found.removeIf(item -> !lights.contains(item.name()));
                }
                if (!found.isEmpty() && found.stream().noneMatch(item -> unsafe.contains(item.name()))) {
                    return found;
                }
            }
        }
        return List.of();
    }

    private static boolean isNamed(@Nullable String name, Set<String> phrase) {
        if (name == null) {
            return false;
        }
        Set<String> words = new HashSet<>(Words.of(name));
        words.removeIf(word -> NOISE.contains(word) && !phrase.contains(word));
        return words.equals(phrase);
    }

    private List<ItemInfo> collect(String group, Set<String> visited, Predicate<ItemInfo> filter) {
        List<ItemInfo> result = new ArrayList<>();
        for (String name : members.getOrDefault(group, List.of())) {
            ItemInfo item = items.get(name);
            if (item == null || !visited.add(name)) {
                continue;
            }
            if (item.group()) {
                result.addAll(collect(name, visited, filter));
            } else if (filter.test(item)) {
                result.add(item);
            }
        }
        return result;
    }

    /**
     * Returns a name to say for an Item: its label, or that of its device if the label is a technical one such as
     * "Power" or "Occupied Heating Setpoint".
     */
    String speakableName(ItemInfo item) {
        for (Entry entry : entries) {
            ItemInfo parent = items.get(entry.equipment);
            if (entry.item.name().equals(item.name()) && parent != null && !parent.label().isBlank()) {
                Set<String> telling = new HashSet<>(entry.label);
                telling.removeIf(word -> NOISE.contains(word) || word.chars().allMatch(Character::isDigit));
                if (telling.size() < entry.label.size() && Words.of(parent.label()).containsAll(telling)) {
                    return parent.label();
                }
                if (entry.label.size() == 1 && SECONDARY.containsAll(entry.label)) {
                    return parent.label() + " " + item.label();
                }
            }
        }
        return item.label().isBlank() ? String.join(" ", Words.of(item.name())) : item.label();
    }
}
