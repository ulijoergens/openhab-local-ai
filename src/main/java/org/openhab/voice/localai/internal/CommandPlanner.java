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
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.voice.localai.internal.CommandModel.Intent;
import org.openhab.voice.localai.internal.CommandModel.Prediction;
import org.openhab.voice.localai.internal.CommandModel.Tag;
import org.openhab.voice.localai.internal.DeviceFinder.Ability;
import org.openhab.voice.localai.internal.DeviceFinder.Result;
import org.openhab.voice.localai.internal.ValueParser.Unit;
import org.openhab.voice.localai.internal.ValueParser.Value;

/**
 * Turns a sentence into Item commands or an answer, without sending anything. Whenever a sentence is not completely
 * understood, the plan is to pass it on to the next interpreter.
 *
 * @author Uli Jörgens - Initial contribution
 */
@NonNullByDefault
class CommandPlanner {
    enum Action {
        /** leave the sentence to the next interpreter */
        PASS_ON,
        /** only say something */
        ANSWER,
        /** never pass on, because it would open or unlock something */
        REFUSE,
        SEND,
        /** ask before sending */
        CONFIRM
    }

    /**
     * @param commands Item names and commands
     * @param text what to say; the reason if the sentence is passed on
     * @param done what to say after a confirmation
     * @param code whether a code was said, which may also switch reserved lights
     */
    record Plan(Action action, Map<String, String> commands, String text, String done, Intent intent, boolean code) {
        Plan(Action action, Map<String, String> commands, String text, String done, Intent intent) {
            this(action, commands, text, done, intent, false);
        }

        static Plan passOn(String reason) {
            return new Plan(Action.PASS_ON, Map.of(), reason, "", Intent.OTHER);
        }

        static Plan answer(String text) {
            return new Plan(Action.ANSWER, Map.of(), text, "", Intent.QUERY);
        }
    }

    /**
     * The searchable Items. It never changes, so it can be kept and shared between threads.
     *
     * @param normal treats the reserved lights as read-only
     * @param withReserved can also find the reserved lights
     */
    record Devices(DeviceFinder normal, DeviceFinder withReserved) {
    }

    static final String REFUSAL = "For safety, I don't open or unlock doors, locks and gates.";
    static final float MIN_CONFIDENCE = 0.8f;
    /** more lights than this are only switched after a "yes" */
    private static final int MAX_LIGHTS = 15;
    private static final int LISTED_DEVICES = 5;
    private static final int LEVEL_STEP = 20;
    private static final int VOLUME_STEP = 5;
    private static final double MIN_SETPOINT = 5;
    private static final double MAX_SETPOINT = 28;
    private static final Pattern NUMBER = Pattern.compile("(-?\\d+(?:\\.\\d+)?)(?:E(-?\\d+))?(?: (.+))?");

    /** Words of conditions, times, exceptions and negations, which a single command cannot express. */
    private static final Set<String> TOO_COMPLEX = Set.of("not", "never", "don't", "dont", "except", "but", "unless",
            "if", "when", "whenever", "until", "till", "after", "before", "while", "without", "tomorrow", "tonight",
            "yesterday", "minute", "minutes", "second", "seconds", "hour", "hours", "o'clock", "am", "pm", "timer",
            "then", "later", "every", "sunset", "sunrise", "morning", "evening", "instead", "other", "others", "only",
            "which", "who", "why", "where", "was", "were", "already", "flash", "blink");
    private static final Set<String> ALLOWED_DESPITE = Set.of("every");
    private static final Set<String> QUESTION_WORDS = Set.of("what", "what's", "how", "is", "are", "tell", "did", "do",
            "check", "give", "read", "status");

    private static final Set<String> OPENING_WORDS = Set.of("open", "unlock", "on", "off", "of", "release");

    /** Devices that affect the whole house or are costly to switch by mistake. */
    private static final Set<String> ESSENTIAL_WORDS = Set.of("heating", "heatpump", "boiler", "circuit", "freezer",
            "fridge", "refrigerator", "server", "router", "siren", "alarm", "wallbox", "charger", "ventilation",
            "dryer", "washing", "washer", "dishwasher", "holiday", "vacation", "away", "mode");

    private final CommandModel model;
    private final Set<String> knownWords;
    private final Map<Pattern, String> corrections;
    private final Map<String, String> codes;
    private final Set<String> reserved;

    /**
     * @param knownWords words that may be in a command without changing its meaning
     * @param corrections what speech recognition usually mishears, and what is meant
     * @param codes sentences that switch off all lights of a room, and the room, or "*" for the whole house
     * @param reserved names of lights, or of the groups they are in, that only codes may switch
     */
    CommandPlanner(CommandModel model, Set<String> knownWords, Map<String, String> corrections,
            Map<String, String> codes, Set<String> reserved) {
        this.model = model;
        this.knownWords = knownWords;
        this.corrections = new LinkedHashMap<>();
        this.codes = new HashMap<>();
        codes.forEach((code, room) -> this.codes.put(String.join(" ", CommandModel.tokenize(code)), room));
        this.reserved = Set.copyOf(reserved);
        corrections.forEach((heard, meant) -> this.corrections
                .put(Pattern.compile("\\b" + Pattern.quote(heard.toLowerCase(Locale.ROOT)) + "\\b"), meant));
    }

    /**
     * Plans what to do for a sentence.
     *
     * @param items all Items that may be used
     * @param states returns the state of an Item as text, or null if it has none
     * @param room words that name the room of the speaker, empty if unknown
     */
    Plan plan(String sentence, Collection<ItemInfo> items, Function<String, @Nullable String> states,
            List<String> room) {
        return plan(sentence, () -> devices(items), states, room);
    }

    /**
     * Plans what to do for a sentence.
     *
     * @param devices returns what {@link #devices} of this planner made; only called if the sentence needs it
     */
    Plan plan(String sentence, Supplier<Devices> devices, Function<String, @Nullable String> states,
            List<String> room) {
        String codeRoom = codes.get(String.join(" ", CommandModel.tokenize(sentence)));
        if (codeRoom != null) {
            return darken(codeRoom, devices.get().withReserved());
        }
        String text = sentence.toLowerCase(Locale.ROOT);
        for (Map.Entry<Pattern, String> correction : corrections.entrySet()) {
            text = correction.getKey().matcher(text).replaceAll(Matcher.quoteReplacement(correction.getValue()));
        }
        Prediction prediction = model.predict(text);
        Intent intent = prediction.intent();
        if (intent == Intent.OTHER) {
            return Plan.passOn("not a command");
        }
        // checked before anything else, so that an uncertain "open the door" is not passed on
        List<String> named = named(prediction);
        if (intent == Intent.UNLOCK
                || intent == Intent.OPEN && (prediction.words(Tag.TARGET).isEmpty() || opensAccess(named))) {
            return refuse();
        }
        if (prediction.confidence() < MIN_CONFIDENCE) {
            if (intent != Intent.QUERY && DeviceFinder.namesAccess(named)
                    && prediction.words().stream().anyMatch(OPENING_WORDS::contains)) {
                return refuse();
            }
            return Plan.passOn("not sure enough");
        }
        for (int i = 0; i < prediction.words().size(); i++) {
            String word = prediction.words().get(i);
            boolean plain = prediction.tags().get(i) == Tag.O;
            if (TOO_COMPLEX.contains(word) && !(ALLOWED_DESPITE.contains(word) && prediction.tags().get(i) == Tag.ALL)) {
                return Plan.passOn("contains '" + word + "'");
            }
            if (plain && !knownWords.contains(word)) {
                return Plan.passOn("unknown word '" + word + "'");
            }
        }
        if (prediction.words().contains("and")) {
            return Plan.passOn("more than one request");
        }
        return intent == Intent.QUERY ? answer(prediction, devices.get().normal(), states)
                : command(prediction, devices.get(), states, room);
    }

    /** Prepares the Items for the search, which takes much longer than the search itself. */
    Devices devices(Collection<ItemInfo> items) {
        DeviceFinder normal = finder(items, true);
        return new Devices(normal, reserved.isEmpty() ? normal : finder(items, false));
    }

    /** Returns whether only codes may switch this light. */
    boolean isReserved(String name, Collection<String> groups) {
        return reserved.contains(name) || groups.stream().anyMatch(reserved::contains);
    }

    private boolean isReserved(ItemInfo item) {
        return isReserved(item.name(), item.groups());
    }

    private DeviceFinder finder(Collection<ItemInfo> items, boolean protectReserved) {
        return new DeviceFinder(
                items.stream().map(item -> isReserved(item) ? item.withReadOnly(protectReserved) : item).toList());
    }

    /** Switches off all lights of a room, also the reserved ones, but none of the others that are read-only. */
    private Plan darken(String room, DeviceFinder finder) {
        List<String> words = "*".equals(room) ? List.of() : CommandModel.tokenize(room);
        Map<String, String> commands = new LinkedHashMap<>();
        for (ItemInfo light : finder.lightsIn(words, this::isReserved)) {
            commands.put(light.name(), Intent.OFF.name());
        }
        if (commands.isEmpty()) {
            return Plan.passOn("no lights for the code");
        }
        String place = words.isEmpty() ? "house" : String.join(" ", words);
        return new Plan(Action.SEND, commands, "Okay, the " + place + " is dark.", "", Intent.OFF, true);
    }

    /** Returns the words that name the device or the room, in the order of the sentence. */
    private static List<String> named(Prediction prediction) {
        List<String> named = new ArrayList<>();
        for (int i = 0; i < prediction.words().size(); i++) {
            if (Set.of(Tag.TARGET, Tag.LOCATION).contains(prediction.tags().get(i))) {
                named.add(prediction.words().get(i));
            }
        }
        return named;
    }

    private static boolean opensAccess(List<String> named) {
        return DeviceFinder.namesAccess(named) || named.contains("garage") || named.contains("car")
                || named.contains("entrance");
    }

    private static Plan refuse() {
        return new Plan(Action.REFUSE, Map.of(), REFUSAL, "", Intent.UNLOCK);
    }

    private Plan command(Prediction prediction, Devices devices, Function<String, @Nullable String> states,
            List<String> room) {
        DeviceFinder finder = devices.normal();
        Intent intent = prediction.intent();
        List<String> target = prediction.words(Tag.TARGET);
        List<String> location = prediction.words(Tag.LOCATION);
        List<String> valueWords = prediction.words(Tag.VALUE);
        boolean all = !prediction.words(Tag.ALL).isEmpty();
        boolean player = Set.of(Intent.PLAY, Intent.PAUSE, Intent.NEXT, Intent.PREVIOUS).contains(intent);
        if (target.isEmpty() && !player) {
            return Plan.passOn("no device named");
        }
        Value value = valueWords.isEmpty() ? null : ValueParser.parse(valueWords);
        if (value == null && (intent == Intent.SET || !valueWords.isEmpty())) {
            return Plan.passOn("value not understood");
        }
        if (value != null && !Set.of(Intent.SET, Intent.INCREASE, Intent.DECREASE).contains(intent)) {
            return Plan.passOn("unexpected value");
        }
        if (location.isEmpty() && !all && (player || Words.normalize(target).size() == 1)) {
            location = room;
        }
        List<String> named = named(prediction);
        if (prediction.words(Tag.LOCATION).isEmpty()) {
            named.addAll(location);
        }
        Result result = findFor(intent, value, finder, target, named, all);
        List<ItemInfo> found = result.items();
        boolean namedItself = !found.isEmpty() && found.stream().allMatch(item -> finder.isNamedByLabel(item, named));
        if (!reserved.isEmpty() && !player && !namedItself) {
            // without this, a command for a reserved light would switch another one with a similar name
            DeviceFinder unprotected = devices.withReserved();
            for (ItemInfo item : findFor(intent, value, unprotected, target, named, all).items()) {
                if (isReserved(item) && !unprotected.namesOnlyRoomOf(item, named)) {
                    return Plan.answer("A motion sensor controls " + unprotected.speakableName(item) + ", so I leave it alone.");
                }
            }
        }
        if (found.isEmpty() && DeviceFinder.namesAccess(target)
                && Set.of(Intent.ON, Intent.OFF, Intent.SET).contains(intent)) {
            return refuse();
        }
        if (player && found.size() > 1) {
            List<ItemInfo> playing = found.stream().filter(item -> "PLAY".equals(states.apply(item.name()))).toList();
            if (playing.size() != 1) {
                return Plan.passOn("several players");
            }
            found = playing;
        }
        if (found.isEmpty()) {
            return Plan.passOn("no device found");
        }
        if (found.size() > 1 && !all && location.isEmpty() && Words.normalize(target).size() == 1) {
            return Plan.passOn("no room named");
        }
        Map<String, String> commands = new LinkedHashMap<>();
        for (ItemInfo item : found) {
            String command = commandFor(intent, value, item, states.apply(item.name()));
            if (command == null) {
                return Plan.passOn("no command for " + item.name());
            }
            commands.put(item.name(), command);
        }
        String what = describe(intent, commands.values().iterator().next(), valueWords, value);
        List<String> names = found.stream().map(finder::speakableName)
                .map(label -> label.replaceFirst("(?i)\\s*\\b(on/off|onoff)$", "")).toList();
        // lights in one room are switched at once, but a misheard word must not switch the whole house
        if (commands.size() > 1 && !result.guessed() && finder.areLights(found) && finder.areTogether(found, named)
                && found.size() <= MAX_LIGHTS && found.stream().noneMatch(CommandPlanner::isEssential)) {
            String lights = commands.size() + " lights";
            return new Plan(Action.SEND, commands, switch (intent) {
                case ON -> lights + " are on.";
                case OFF -> lights + " are off.";
                case SET -> lights + " set to " + String.join(" ", valueWords) + ".";
                default -> "Okay, " + lights + ".";
            }, "", intent);
        }
        if (commands.size() > 1) {
            String list = names.size() <= LISTED_DEVICES ? ": " + String.join(", ", names) : "";
            return new Plan(Action.CONFIRM, commands,
                    "That is " + commands.size() + " devices" + list + ". Shall I " + what + "?",
                    "Okay, " + commands.size() + " devices done.", intent);
        }
        String name = names.get(0);
        if (result.guessed()) {
            return new Plan(Action.CONFIRM, commands, "Did you mean " + name + "? Shall I " + what + "?",
                    "Okay, " + name + ".", intent);
        }
        if ((intent == Intent.ON || intent == Intent.OFF) && isEssential(found.get(0))) {
            return new Plan(Action.CONFIRM, commands, "Shall I " + what + " " + name + "?", "Okay, " + name + ".",
                    intent);
        }
        String confirmation = switch (intent) {
            case ON -> name + " is on.";
            case OFF -> name + " is off.";
            case SET -> name + " set to " + String.join(" ", valueWords) + ".";
            default -> "Okay, " + name + ".";
        };
        return new Plan(Action.SEND, commands, confirmation, "", intent);
    }

    private static boolean isEssential(ItemInfo item) {
        List<String> words = Words.of(item.label() + " " + item.name());
        return words.stream().anyMatch(ESSENTIAL_WORDS::contains) && !DeviceFinder.namesLight(Words.of(item.label()));
    }

    private static Result findFor(Intent intent, @Nullable Value value, DeviceFinder finder, List<String> target,
            List<String> named, boolean all) {
        List<Ability> abilities = switch (intent) {
            case ON, OFF -> List.of(Ability.SWITCH);
            case OPEN, CLOSE, STOP -> List.of(Ability.MOVE);
            case PLAY, PAUSE, NEXT, PREVIOUS -> List.of(Ability.PLAY);
            case INCREASE, DECREASE -> value != null && value.unit() == Unit.DEGREES ? List.of(Ability.SETPOINT)
                    : List.of(Ability.LEVEL, Ability.SETPOINT);
            case SET -> value == null ? List.of() : switch (value.unit()) {
                case COLOR -> List.of(Ability.COLOR);
                case PERCENT -> List.of(Ability.LEVEL);
                case DEGREES -> List.of(Ability.SETPOINT);
                case NONE -> List.of(Ability.LEVEL, Ability.SETPOINT);
            };
            default -> List.of();
        };
        Result result = new Result(List.of(), false);
        for (Ability ability : abilities) {
            result = finder.find(target, named, all, ability);
            if (!result.items().isEmpty()) {
                break;
            }
        }
        return result;
    }

    private static @Nullable String commandFor(Intent intent, @Nullable Value value, ItemInfo item,
            @Nullable String state) {
        boolean cover = "Rollershutter".equals(item.type());
        switch (intent) {
            case ON, OFF:
                return intent.name();
            case OPEN, CLOSE:
                // opening an awning extends it, which is down
                if (Words.of(item.label() + " " + item.name()).stream()
                        .anyMatch(word -> "awning".equals(word) || "pergola".equals(word))) {
                    return null;
                }
                return intent == Intent.OPEN ? "UP" : "DOWN";
            case STOP:
                return "STOP";
            case PLAY, PAUSE, NEXT, PREVIOUS:
                return intent.name();
            case SET:
                if (value == null) {
                    return null;
                }
                if (value.unit() == Unit.COLOR) {
                    String[] parts = state == null ? new String[0] : state.split(",");
                    double brightness = parts.length == 3 ? Double.parseDouble(parts[2]) : 0;
                    return value.color() + "," + format(brightness > 0 ? brightness : 100);
                }
                return "Number".equals(item.type()) ? setpoint(value.number())
                        : value.number() >= 0 && value.number() <= 100 ? format(value.number()) : null;
            case INCREASE, DECREASE:
                Double current = cover ? null : number(state);
                if (current == null) {
                    return null;
                }
                int sign = intent == Intent.INCREASE ? 1 : -1;
                if ("Number".equals(item.type())) {
                    return setpoint(current + sign * (value == null ? 1 : value.number()));
                }
                double level = current + sign * (value != null ? value.number() : isVolume(item) ? VOLUME_STEP : LEVEL_STEP);
                // dimming down should not switch a light off
                return format(Math.max(Math.min(current, 1), Math.min(100, level)));
            default:
                return null;
        }
    }

    private static boolean isVolume(ItemInfo item) {
        return Words.of(item.label() + " " + item.name()).contains("volume");
    }

    private static @Nullable String setpoint(double degrees) {
        return degrees >= MIN_SETPOINT && degrees <= MAX_SETPOINT ? format(degrees) : null;
    }

    private static @Nullable Double number(@Nullable String state) {
        if (state == null) {
            return null;
        }
        String[] parts = state.split(",");
        Matcher matcher = NUMBER.matcher(parts[parts.length - 1]);
        return matcher.matches() ? Double.valueOf(matcher.group(1)
                + (matcher.group(2) == null ? "" : "E" + matcher.group(2))) : null;
    }

    private static String format(double number) {
        return number == Math.rint(number) ? String.valueOf((long) number)
                : String.format(Locale.ROOT, "%.1f", number);
    }

    private static String describe(Intent intent, String command, List<String> valueWords, @Nullable Value value) {
        return switch (intent) {
            case ON -> "switch on";
            case OFF -> "switch off";
            case OPEN -> "open";
            case CLOSE -> "close";
            case SET -> "set to " + String.join(" ", valueWords);
            case INCREASE -> "turn up";
            case DECREASE -> "turn down";
            default -> intent.name().toLowerCase(Locale.ROOT);
        };
    }

    private static Plan answer(Prediction prediction, DeviceFinder finder, Function<String, @Nullable String> states) {
        List<String> words = prediction.words();
        // "the kitchen light" on its own may be the reply to a question of the next interpreter
        if (words.stream().noneMatch(QUESTION_WORDS::contains) || !prediction.words(Tag.ALL).isEmpty()
                || !prediction.words(Tag.VALUE).isEmpty()) {
            return Plan.passOn("not a simple question");
        }
        List<String> target = new ArrayList<>(prediction.words(Tag.TARGET));
        List<String> location = prediction.words(Tag.LOCATION);
        Ability ability;
        if (words.contains("on") || words.contains("off") || words.contains("running")) {
            ability = Ability.READ_SWITCH;
        } else if (words.contains("open") || words.contains("closed")) {
            ability = Ability.READ_CONTACT;
        } else if (words.contains("locked")) {
            return Plan.passOn("question about a lock");
        } else {
            ability = Ability.READ_NUMBER;
            if (target.isEmpty() && (words.contains("warm") || words.contains("cold") || words.contains("hot"))) {
                target.add("temperature");
            }
        }
        if (target.isEmpty()) {
            return Plan.passOn("no device named");
        }
        List<String> named = named(prediction);
        if (prediction.words(Tag.TARGET).isEmpty()) {
            named.addAll(0, target);
        }
        Result result = finder.find(target, named, false, ability);
        if (result.items().size() != 1 || result.guessed()) {
            return Plan.passOn(result.items().size() + " Items for the question");
        }
        ItemInfo item = result.items().get(0);
        String state = states.apply(item.name());
        String name = finder.speakableName(item);
        if (state == null) {
            return Plan.passOn("no state");
        }
        if (ability == Ability.READ_CONTACT) {
            return Plan.answer(name + " is " + state.toLowerCase(Locale.ROOT) + ".");
        }
        Double number = number(state);
        if (ability == Ability.READ_SWITCH) {
            boolean on = number == null ? "ON".equals(state) : number > 0;
            return Plan.answer(name + " is " + (on ? "on" : "off") + ".");
        }
        if (number == null) {
            return Plan.passOn("no number");
        }
        Matcher matcher = NUMBER.matcher(state);
        String unit = matcher.matches() && matcher.group(3) != null ? matcher.group(3) : "";
        unit = switch (unit) {
            case "\u00b0C", "\u00b0F" -> " degrees";
            case "%" -> " percent";
            case "", "one" -> "Dimmer".equals(item.type()) ? " percent" : "";
            default -> " " + unit;
        };
        String place = location.isEmpty() || Words.of(name).containsAll(Words.normalize(location)) ? ""
                : " in the " + String.join(" ", location);
        return Plan.answer(name + place + ": " + format(Math.rint(number * 10) / 10) + unit + ".");
    }
}
