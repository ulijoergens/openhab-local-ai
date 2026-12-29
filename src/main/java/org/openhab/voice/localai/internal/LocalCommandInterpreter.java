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
import java.io.InputStream;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.common.registry.RegistryChangeListener;
import org.openhab.core.config.core.ConfigurableService;
import org.openhab.core.events.EventPublisher;
import org.openhab.core.items.GroupItem;
import org.openhab.core.items.Item;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.items.Metadata;
import org.openhab.core.items.MetadataKey;
import org.openhab.core.items.MetadataRegistry;
import org.openhab.core.items.events.ItemEventFactory;
import org.openhab.core.types.Command;
import org.openhab.core.types.State;
import org.openhab.core.types.StateDescription;
import org.openhab.core.types.TypeParser;
import org.openhab.core.types.UnDefType;
import org.openhab.core.voice.security.ItemPermission;
import org.openhab.core.voice.security.ItemPermissionResolver;
import org.openhab.core.voice.text.HumanLanguageInterpreter;
import org.openhab.core.voice.text.InterpretationException;
import org.openhab.core.voice.text.InterpreterContext;
import org.openhab.core.voice.text.UnrecoverableInterpretationException;
import org.openhab.core.voice.text.conversation.Conversation;
import org.openhab.core.voice.text.conversation.ConversationException;
import org.openhab.core.voice.text.conversation.ConversationRole;
import org.openhab.voice.localai.internal.CommandModel.Intent;
import org.openhab.voice.localai.internal.CommandPlanner.Devices;
import org.openhab.voice.localai.internal.CommandPlanner.Plan;
import org.osgi.framework.Constants;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Modified;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The {@link LocalCommandInterpreter} carries out simple commands without a cloud service. It is meant to be the first
 * of several default interpreters: for everything that it does not completely understand it throws an
 * {@link InterpretationException}, so that openHAB asks the next one.
 *
 * @author Uli Jörgens - Initial contribution
 */
@NonNullByDefault
@Component(service = HumanLanguageInterpreter.class, configurationPid = LocalCommandInterpreter.PID, property = Constants.SERVICE_PID
        + "=" + LocalCommandInterpreter.PID)
@ConfigurableService(category = "voice", label = "Local Command Interpreter", description_uri = "voice:localai")
public class LocalCommandInterpreter implements HumanLanguageInterpreter {
    static final String PID = "org.openhab.voice.localai";
    private static final String ID = "localai";
    private static final String SOURCE = "org.openhab.voice.localai";
    private static final Duration CONFIRMATION_TIME = Duration.ofMinutes(2);
    /** state descriptions can change without an event */
    static final Duration DEVICES_TIME = Duration.ofMinutes(5);
    /** the metadata that the search depends on; the permission resolver reports changes of its own */
    private static final Set<String> USED_METADATA = Set.of("synonyms", "stateDescription");
    private static final Pattern YES_PHRASES = Pattern
            .compile("\\b(go ahead|go for it|do it|do that|please do|of course|that's (right|correct)|all right)\\b");
    private static final Pattern NO_PHRASES = Pattern
            .compile("\\b(never mind|forget it|leave it|don't|do not|not now|stop it)\\b");
    private static final Set<String> YES_WORDS = Set.of("yes", "yeah", "yep", "yup", "sure", "ok", "okay", "correct",
            "exactly", "absolutely", "definitely", "certainly", "alright");
    private static final Set<String> NO_WORDS = Set.of("no", "nope", "cancel", "stop");
    private static final Set<String> POLITE_WORDS = Set.of("please", "thanks", "thank", "you", "claude", "hey", "just",
            "now", "then");

    private record Pending(Plan plan, Instant expiry) {
    }

    /** The prepared Items, for which planner, after which change and when. */
    private record Prepared(Devices devices, CommandPlanner planner, long change, long time) {
    }

    private class MetadataListener implements RegistryChangeListener<Metadata> {
        @Override
        public void added(Metadata metadata) {
            changed(metadata);
        }

        @Override
        public void removed(Metadata metadata) {
            changed(metadata);
        }

        @Override
        public void updated(Metadata oldMetadata, Metadata metadata) {
            changed(metadata);
        }

        private void changed(Metadata metadata) {
            if (USED_METADATA.contains(metadata.getUID().getNamespace())) {
                forgetDevices();
            }
        }
    }

    private final Logger logger = LoggerFactory.getLogger(LocalCommandInterpreter.class);
    private final ItemRegistry itemRegistry;
    private final MetadataRegistry metadataRegistry;
    private final ItemPermissionResolver permissionResolver;
    private final EventPublisher eventPublisher;
    private final CommandModel model;
    private final Set<String> knownWords;
    private final Map<String, Pending> pending = new HashMap<>();
    private final RegistryChangeListener<Metadata> metadataListener = new MetadataListener();
    private final Runnable accessListener = this::forgetDevices;
    /** counts the changes, so that Items read before a change are never kept after it */
    private final AtomicLong changes = new AtomicLong();
    private volatile @Nullable Prepared prepared;
    private volatile CommandPlanner planner;
    private volatile boolean dryRun;
    // replaced in tests
    LongSupplier clock = System::nanoTime;

    @Activate
    public LocalCommandInterpreter(final @Reference ItemRegistry itemRegistry,
            final @Reference MetadataRegistry metadataRegistry,
            final @Reference ItemPermissionResolver permissionResolver, final @Reference EventPublisher eventPublisher,
            Map<String, Object> config) throws IOException {
        this.itemRegistry = itemRegistry;
        this.metadataRegistry = metadataRegistry;
        this.permissionResolver = permissionResolver;
        this.eventPublisher = eventPublisher;
        this.model = new CommandModel(resource("/command.model"));
        this.knownWords = CommandModel.readWords(resource("/known-words.txt"));
        this.planner = createPlanner(config);
        this.dryRun = isDryRun(config);
        // also reports all changes of Items
        permissionResolver.addItemAccessChangeListener(accessListener);
        metadataRegistry.addRegistryChangeListener(metadataListener);
    }

    @Deactivate
    protected void deactivate() {
        permissionResolver.removeItemAccessChangeListener(accessListener);
        metadataRegistry.removeRegistryChangeListener(metadataListener);
        forgetDevices();
    }

    static InputStream resource(String name) throws IOException {
        InputStream stream = LocalCommandInterpreter.class.getResourceAsStream(name);
        if (stream == null) {
            throw new IOException("Missing resource " + name);
        }
        return stream;
    }

    @Modified
    protected void modified(Map<String, Object> config) {
        planner = createPlanner(config);
        forgetDevices();
        dryRun = isDryRun(config);
        synchronized (pending) {
            pending.clear();
        }
    }

    private static boolean isDryRun(Map<String, Object> config) {
        return Boolean.parseBoolean(String.valueOf(config.get("dryRun")));
    }

    private CommandPlanner createPlanner(Map<String, Object> config) {
        Object text = config.get("corrections");
        return new CommandPlanner(model, knownWords, parsePairs(text == null ? "" : text.toString()),
                parsePairs(String.valueOf(config.getOrDefault("codes", ""))),
                parseNames(String.valueOf(config.getOrDefault("reservedLights", ""))));
    }

    static Set<String> parseNames(String text) {
        return Pattern.compile("[,\\s]+").splitAsStream(text).filter(name -> !name.isBlank())
                .collect(Collectors.toSet());
    }

    static Map<String, String> parsePairs(String text) {
        Map<String, String> pairs = new LinkedHashMap<>();
        for (String entry : text.split("[,\n]")) {
            String[] sides = entry.split("=", 2);
            if (sides.length == 2 && !sides[0].isBlank()) {
                pairs.put(sides[0].trim(), sides[1].trim());
            }
        }
        return pairs;
    }

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public String getLabel(@Nullable Locale locale) {
        return "Local Command Interpreter";
    }

    @Override
    public String interpret(Locale locale, String text) throws InterpretationException {
        return interpret(text, "", null);
    }

    @Override
    public String interpret(Locale locale, InterpreterContext context) throws InterpretationException {
        Conversation conversation = context.conversation();
        Conversation.Message message = conversation.getLastMessage();
        if (message == null || message.role() != ConversationRole.USER) {
            throw new InterpretationException("Last conversation message is not a user message");
        }
        String response = interpret(message.content(), conversation.getId(), context.locationItem());
        try {
            conversation.addMessage(ConversationRole.OPENHAB, response);
        } catch (ConversationException e) {
            throw new UnrecoverableInterpretationException("The answer could not be added to the conversation", e);
        }
        return response;
    }

    private String interpret(String text, String conversation, @Nullable String locationItem)
            throws InterpretationException {
        String sentence = String.join(" ", CommandModel.tokenize(text));
        Pending held;
        synchronized (pending) {
            pending.values().removeIf(entry -> entry.expiry().isBefore(Instant.now()));
            held = dryRun ? null : pending.remove(conversation);
        }
        if (held != null) {
            if (isReply(sentence, YES_PHRASES, YES_WORDS)) {
                send(held.plan());
                return held.plan().done();
            }
            if (isReply(sentence, NO_PHRASES, NO_WORDS)) {
                return "Okay, I leave it.";
            }
            sentence = narrow(sentence, held.plan().intent());
        }
        CommandPlanner planner = this.planner;
        Plan plan;
        try {
            plan = planner.plan(sentence, () -> devices(planner), this::state, room(locationItem));
        } catch (RuntimeException e) {
            // nothing has been sent yet, so the next interpreter can still take over
            logger.warn("Planning '{}' failed", text, e);
            throw new InterpretationException("I could not work out that command.", e);
        }
        logger.debug("'{}': {} {} ({})", text, plan.action(), plan.commands(), plan.text());
        if (dryRun) {
            logger.info("Dry run for '{}': {} {} ({})", text, plan.action(), plan.commands(), plan.text());
            throw new InterpretationException("The local interpreter only listens.");
        }
        return switch (plan.action()) {
            case PASS_ON -> throw new InterpretationException("I did not understand that command.");
            case ANSWER -> plan.text();
            case REFUSE -> throw new UnrecoverableInterpretationException(plan.text());
            case SEND -> {
                send(plan);
                yield plan.text();
            }
            case CONFIRM -> {
                checkPermissions(plan);
                synchronized (pending) {
                    pending.put(conversation, new Pending(plan, Instant.now().plus(CONFIRMATION_TIME)));
                }
                yield plan.text();
            }
        };
    }

    /** Returns whether a reply says nothing else than yes, or nothing else than no. */
    private static boolean isReply(String sentence, Pattern phrases, Set<String> words) {
        List<String> reply = CommandModel.tokenize(phrases.matcher(sentence).replaceAll(words.iterator().next()));
        return reply.stream().anyMatch(words::contains)
                && reply.stream().allMatch(word -> words.contains(word) || POLITE_WORDS.contains(word));
    }

    /** Completes a reply such as "only the desk lamp" to the question whether to switch several devices. */
    static String narrow(String sentence, Intent intent) {
        if ((intent == Intent.ON || intent == Intent.OFF) && sentence.matches("((yes|no) )?(only|just) .+")) {
            return "turn " + intent.name().toLowerCase(Locale.ROOT) + " "
                    + sentence.replaceFirst("((yes|no) )?(only|just) ", "");
        }
        return sentence;
    }

    /** Sends all commands of the plan, or none if one of them is not allowed. */
    private void send(Plan plan) throws InterpretationException {
        Map<Item, Command> commands = checkPermissions(plan);
        commands.forEach((item, command) -> eventPublisher
                .post(ItemEventFactory.createCommandEvent(item.getName(), command, SOURCE)));
    }

    private Map<Item, Command> checkPermissions(Plan plan) throws InterpretationException {
        Map<Item, Command> commands = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : plan.commands().entrySet()) {
            Item item = itemRegistry.get(entry.getKey());
            Command command = item == null ? null
                    : TypeParser.parseCommand(item.getAcceptedCommandTypes(), entry.getValue());
            if (item == null || command == null || permissionResolver.getPermission(item) != ItemPermission.READ_WRITE
                    && !(plan.code() && planner.isReserved(item.getName(), item.getGroupNames()))) {
                throw new InterpretationException("I may not control " + entry.getKey());
            }
            commands.put(item, command);
        }
        return commands;
    }

    private @Nullable String state(String name) {
        Item item = itemRegistry.get(name);
        if (item == null || !permissionResolver.isAccessible(item)) {
            return null;
        }
        State state = item.getState();
        return state instanceof UnDefType ? null : state.toString();
    }

    private List<String> room(@Nullable String locationItem) {
        Item item = locationItem == null ? null : itemRegistry.get(locationItem);
        String label = item == null ? null : item.getLabel();
        return label == null ? List.of() : CommandModel.tokenize(label);
    }

    private void forgetDevices() {
        changes.incrementAndGet();
        prepared = null;
    }

    /** Returns the prepared Items, which are kept until something changes. No lock is held while openHAB is asked. */
    private Devices devices(CommandPlanner planner) {
        long change = changes.get();
        long now = clock.getAsLong();
        Prepared kept = prepared;
        if (kept != null && kept.planner() == planner && kept.change() == change
                && now - kept.time() < DEVICES_TIME.toNanos()) {
            return kept.devices();
        }
        Devices devices = planner.devices(items());
        // if something changed in the meantime, the number does not fit any more and it is not used again
        prepared = new Prepared(devices, planner, change, now);
        return devices;
    }

    private List<ItemInfo> items() {
        List<ItemInfo> result = new ArrayList<>();
        for (Item item : itemRegistry.getAll()) {
            String label = item.getLabel();
            StateDescription description = item.getStateDescription();
            String type = ItemInfo.baseType(item.getType());
            if (item instanceof GroupItem group) {
                Item base = group.getBaseItem();
                type = ItemInfo.baseType(base == null ? null : base.getType());
            }
            Metadata synonyms = metadataRegistry.get(new MetadataKey("synonyms", item.getName()));
            result.add(new ItemInfo(item.getName(), type, item instanceof GroupItem, label == null ? "" : label,
                    item.getTags(), item.getGroupNames(),
                    synonyms == null ? List.of() : List.of(synonyms.getValue().split("\\s*,\\s*")),
                    description != null && description.isReadOnly()
                            || permissionResolver.getPermission(item) != ItemPermission.READ_WRITE));
        }
        return result;
    }

    @Override
    public @Nullable String getGrammar(Locale locale, String format) {
        return null;
    }

    @Override
    public Set<Locale> getSupportedLocales() {
        return Set.of(Locale.ENGLISH);
    }

    @Override
    public Set<String> getSupportedGrammarFormats() {
        return Set.of();
    }

    // visible for tests
    static CommandPlanner createPlanner(String corrections) throws IOException {
        return createPlanner(corrections, "", "");
    }

    static CommandPlanner createPlanner(String corrections, String codes, String reservedLights) throws IOException {
        return new CommandPlanner(new CommandModel(resource("/command.model")),
                CommandModel.readWords(resource("/known-words.txt")), parsePairs(corrections),
                parsePairs(codes), parseNames(reservedLights));
    }
}
