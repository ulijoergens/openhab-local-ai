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

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openhab.core.events.EventPublisher;
import org.openhab.core.items.GenericItem;
import org.openhab.core.items.Item;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.items.MetadataRegistry;
import org.openhab.core.items.events.ItemCommandEvent;
import org.openhab.core.library.items.SwitchItem;
import org.openhab.core.voice.security.ItemPermission;
import org.openhab.core.voice.security.ItemPermissionResolver;
import org.openhab.core.voice.text.InterpretationException;
import org.openhab.core.voice.text.InterpreterContext;
import org.openhab.core.voice.text.UnrecoverableInterpretationException;
import org.openhab.core.voice.text.conversation.Conversation;
import org.openhab.core.voice.text.conversation.ConversationRole;

class InterpreterTest {
    private final List<String> sent = new ArrayList<>();
    private ItemPermission permission = ItemPermission.READ_WRITE;
    private LocalCommandInterpreter interpreter;

    @SuppressWarnings("unchecked")
    private static <T> T stub(Class<T> type, java.util.function.BiFunction<String, Object[], Object> answers) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type },
                (proxy, method, args) -> answers.apply(method.getName(), args));
    }

    private static Item light(String name, String label) {
        GenericItem item = new SwitchItem(name);
        item.setLabel(label);
        return item;
    }

    @BeforeEach
    void setUp() throws IOException {
        List<Item> items = List.of(light("Hallway_Light", "Hallway Light"),
                light("Kitchen_Window", "Kitchen Window Light"), light("Kitchen_Wall", "Kitchen Wall Light"));
        ItemRegistry registry = stub(ItemRegistry.class, (method, args) -> switch (method) {
            case "getAll" -> items;
            case "get" -> items.stream().filter(item -> item.getName().equals(args[0])).findAny().orElse(null);
            default -> null;
        });
        interpreter = create(registry, Map.of());
    }

    private LocalCommandInterpreter create(ItemRegistry registry, Map<String, Object> config) throws IOException {
        return new LocalCommandInterpreter(registry, stub(MetadataRegistry.class, (method, args) -> null),
                stub(ItemPermissionResolver.class,
                        (method, args) -> "getPermission".equals(method) ? permission : (Object) true),
                stub(EventPublisher.class, (method, args) -> {
                    ItemCommandEvent event = (ItemCommandEvent) args[0];
                    sent.add(event.getItemName() + " " + event.getItemCommand());
                    return null;
                }), config);
    }

    private String say(String text) throws InterpretationException {
        return interpreter.interpret(Locale.ENGLISH, text);
    }

    @Test
    void sendsACommandAndRecordsTheAnswer() throws Exception {
        Conversation conversation = new Conversation("test");
        conversation.addMessage(ConversationRole.USER, "Turn on the hallway light");
        String answer = interpreter.interpret(Locale.ENGLISH,
                new InterpreterContext(conversation, List.of(), null, null));
        assertEquals(List.of("Hallway_Light ON"), sent);
        assertEquals(answer, conversation.getLastMessage().content());
    }

    @Test
    void sendsSeveralCommandsOnlyAfterAYes() throws Exception {
        assertTrue(say("Turn on the kitchen lights").contains("2 devices"));
        assertEquals(List.of(), sent);
        say("Yes.");
        assertEquals(List.of("Kitchen_Wall ON", "Kitchen_Window ON"), sent.stream().sorted().toList());
        // the confirmation is used up
        assertThrows(InterpretationException.class, () -> say("Yes."));
        assertEquals(2, sent.size());
    }

    @Test
    void forgetsTheQuestionAfterANo() throws Exception {
        say("Turn on the kitchen lights");
        say("No");
        assertThrows(InterpretationException.class, () -> say("Yes"));
        assertEquals(List.of(), sent);
    }

    @ParameterizedTest
    @ValueSource(strings = { "Yes.", "Yes. Please go ahead.", "Please go ahead.", "Yeah, sure.", "Yes please",
            "Okay, do it", "Of course", "Yes, yes", "Sure, thank you", "All right" })
    void understandsManyWaysToSayYes(String reply) throws Exception {
        say("Turn on the kitchen lights");
        say(reply);
        assertEquals(2, sent.size());
    }

    @ParameterizedTest
    @ValueSource(strings = { "No.", "No, thank you.", "No, don't do it", "Please don't", "Do not do that", "Never mind",
            "Yes, but not the window one", "Okay, how late is it?", "Go ahead and tell me a joke", "Thank you",
            "Not now", "Yes. No.", "Stop" })
    void doesNotTakeOtherRepliesForAYes(String reply) throws Exception {
        say("Turn on the kitchen lights");
        try {
            say(reply);
        } catch (InterpretationException e) {
            // passed on
        }
        assertThrows(InterpretationException.class, () -> say("Yes"));
        assertEquals(List.of(), sent);
    }

    @Test
    void dropsTheQuestionWhenSwitchedToDryRun() throws Exception {
        say("Turn on the kitchen lights");
        interpreter.modified(Map.of("dryRun", true));
        assertThrows(InterpretationException.class, () -> say("Yes"));
        interpreter.modified(Map.of("dryRun", false));
        assertThrows(InterpretationException.class, () -> say("Yes"));
        assertEquals(List.of(), sent);
    }

    @Test
    void leavesTheRequestToTheNextInterpreterAfterACrash() throws Exception {
        interpreter = create(stub(ItemRegistry.class, (method, args) -> {
            throw new IllegalStateException("broken");
        }), Map.of());
        InterpretationException exception = assertThrows(InterpretationException.class,
                () -> say("Turn on the hallway light"));
        assertFalse(exception instanceof UnrecoverableInterpretationException);
    }

    @Test
    void acceptsANarrowerReply() throws Exception {
        say("Turn on the kitchen lights");
        say("Only the hallway light.");
        assertEquals(List.of("Hallway_Light ON"), sent);
    }

    @Test
    void doesNotAskTheNextInterpreterToOpenDoors() {
        assertThrows(UnrecoverableInterpretationException.class, () -> say("Please open up!"));
        InterpretationException other = assertThrows(InterpretationException.class, () -> say("How late is it?"));
        assertFalse(other instanceof UnrecoverableInterpretationException);
    }

    @Test
    void respectsReadOnlyPermission() {
        permission = ItemPermission.READ_ONLY;
        assertThrows(InterpretationException.class, () -> say("Turn on the hallway light"));
        assertEquals(List.of(), sent);
    }

    @Test
    void onlyACodeSwitchesReservedLightsWithoutPermission() throws Exception {
        permission = ItemPermission.READ_ONLY;
        interpreter.modified(Map.of("codes", "kitchen dark=kitchen", "reservedLights", "Kitchen_Window"));
        assertTrue(say("Turn off the kitchen window light").contains("motion sensor"));
        assertEquals(List.of(), sent);
        say("Kitchen dark.");
        // the wall light is read-only, but not reserved for the code
        assertEquals(List.of("Kitchen_Window OFF"), sent);
    }

    @Test
    void sendsNothingInADryRun() throws Exception {
        interpreter.modified(Map.of("dryRun", true));
        InterpretationException exception = assertThrows(InterpretationException.class,
                () -> say("Turn on the hallway light"));
        assertFalse(exception instanceof UnrecoverableInterpretationException);
        assertEquals(List.of(), sent);
    }
}
