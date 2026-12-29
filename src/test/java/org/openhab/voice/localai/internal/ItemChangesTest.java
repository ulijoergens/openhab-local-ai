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
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import java.util.stream.IntStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openhab.core.common.registry.RegistryChangeListener;
import org.openhab.core.events.EventPublisher;
import org.openhab.core.items.GenericItem;
import org.openhab.core.items.Item;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.items.Metadata;
import org.openhab.core.items.MetadataKey;
import org.openhab.core.items.MetadataRegistry;
import org.openhab.core.items.events.ItemCommandEvent;
import org.openhab.core.library.items.DimmerItem;
import org.openhab.core.library.items.SwitchItem;
import org.openhab.core.library.types.PercentType;
import org.openhab.core.voice.security.ItemPermission;
import org.openhab.core.voice.security.ItemPermissionResolver;
import org.openhab.core.voice.text.InterpretationException;

/** The Items are kept between two commands. Checks that every change is noticed. */
class ItemChangesTest {
    private final Map<String, Item> items = new ConcurrentHashMap<>();
    private final Map<String, ItemPermission> permissions = new ConcurrentHashMap<>();
    private final Map<MetadataKey, Metadata> metadata = new ConcurrentHashMap<>();
    private final Set<Runnable> accessListeners = ConcurrentHashMap.newKeySet();
    private final Set<RegistryChangeListener<Metadata>> metadataListeners = ConcurrentHashMap.newKeySet();
    private final List<String> sent = new CopyOnWriteArrayList<>();
    /** how often the whole Item list was read */
    private final AtomicInteger reads = new AtomicInteger();
    private Runnable whileReading = () -> {
    };
    private long now;
    private LocalCommandInterpreter interpreter;

    @SuppressWarnings("unchecked")
    private static <T> T stub(Class<T> type, BiFunction<String, Object[], Object> answers) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type },
                (proxy, method, args) -> answers.apply(method.getName(), args));
    }

    private void put(GenericItem item, String label) {
        item.setLabel(label);
        items.put(item.getName(), item);
        accessListeners.forEach(Runnable::run);
    }

    private void remove(String name) {
        items.remove(name);
        accessListeners.forEach(Runnable::run);
    }

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() throws IOException {
        put(new SwitchItem("Desk"), "Desk Light");
        put(new DimmerItem("Shelf"), "Shelf Light");
        ItemRegistry itemRegistry = stub(ItemRegistry.class, (method, args) -> switch (method) {
            case "getAll" -> {
                reads.incrementAndGet();
                Collection<Item> all = List.copyOf(items.values());
                whileReading.run();
                yield all;
            }
            case "get" -> items.get(args[0]);
            default -> null;
        });
        MetadataRegistry metadataRegistry = stub(MetadataRegistry.class, (method, args) -> switch (method) {
            case "get" -> metadata.get(args[0]);
            case "addRegistryChangeListener" -> metadataListeners.add((RegistryChangeListener<Metadata>) args[0]);
            case "removeRegistryChangeListener" -> metadataListeners.remove(args[0]);
            default -> null;
        });
        ItemPermissionResolver resolver = stub(ItemPermissionResolver.class, (method, args) -> switch (method) {
            case "addItemAccessChangeListener" -> accessListeners.add((Runnable) args[0]);
            case "removeItemAccessChangeListener" -> accessListeners.remove(args[0]);
            case "getPermission" ->
                permissions.getOrDefault(((Item) args[0]).getName(), ItemPermission.READ_WRITE);
            default -> true;
        });
        EventPublisher publisher = stub(EventPublisher.class, (method, args) -> {
            ItemCommandEvent event = (ItemCommandEvent) args[0];
            sent.add(event.getItemName() + " " + event.getItemCommand());
            return null;
        });
        interpreter = new LocalCommandInterpreter(itemRegistry, metadataRegistry, resolver, publisher, Map.of());
        interpreter.clock = () -> now;
        sent.clear();
        reads.set(0);
    }

    private String say(String text) throws InterpretationException {
        return interpreter.interpret(Locale.ENGLISH, text);
    }

    private void assertNotUnderstood(String text) {
        assertThrows(InterpretationException.class, () -> say(text));
    }

    @Test
    void readsTheItemsOnlyOnce() throws Exception {
        say("Turn on the desk light");
        say("Turn off the desk light");
        assertNotUnderstood("How late is it?");
        assertEquals(List.of("Desk ON", "Desk OFF"), sent);
        assertEquals(1, reads.get());
    }

    @Test
    void readsNoItemsForOtherRequests() {
        assertNotUnderstood("How late is it?");
        assertEquals(0, reads.get());
    }

    @Test
    void readsStatesFresh() throws Exception {
        ((GenericItem) items.get("Shelf")).setState(new PercentType(30));
        say("Dim the shelf light by 10 percent");
        ((GenericItem) items.get("Shelf")).setState(new PercentType(80));
        say("Dim the shelf light by 10 percent");
        assertEquals(List.of("Shelf 20", "Shelf 70"), sent);
        assertEquals(1, reads.get());
    }

    @Test
    void noticesARenamedItem() throws Exception {
        say("Turn on the desk light");
        put(new SwitchItem("Desk"), "Piano Light");
        put(new SwitchItem("Other"), "Desk Light");
        say("Turn on the piano light");
        say("Turn off the desk light");
        assertEquals(List.of("Desk ON", "Desk ON", "Other OFF"), sent);
    }

    @Test
    void noticesANewItem() throws Exception {
        assertNotUnderstood("Turn on the piano light");
        put(new SwitchItem("Piano"), "Piano Light");
        say("Turn on the piano light");
        assertEquals(List.of("Piano ON"), sent);
    }

    @Test
    void noticesARemovedItem() throws Exception {
        say("Turn on the desk light");
        remove("Desk");
        assertNotUnderstood("Turn off the desk light");
        assertEquals(List.of("Desk ON"), sent);
    }

    @Test
    void sendsNothingIfAKeptItemIsGoneWithoutAnEvent() throws Exception {
        say("Turn on the desk light");
        items.remove("Desk");
        assertNotUnderstood("Turn off the desk light");
        assertEquals(List.of("Desk ON"), sent);
        assertEquals(1, reads.get());
    }

    @Test
    void noticesAChangedPermission() throws Exception {
        say("Turn on the desk light");
        permissions.put("Desk", ItemPermission.READ_ONLY);
        // even without an event
        assertNotUnderstood("Turn off the desk light");
        accessListeners.forEach(Runnable::run);
        assertNotUnderstood("Turn off the desk light");
        permissions.clear();
        accessListeners.forEach(Runnable::run);
        say("Turn off the desk light");
        assertEquals(List.of("Desk ON", "Desk OFF"), sent);
    }

    @Test
    void aCodeChecksThePermissionOfLightsThatAreNotReserved() throws Exception {
        interpreter.modified(Map.of("codes", "house dark=*", "reservedLights", "Shelf"));
        permissions.put("Shelf", ItemPermission.READ_ONLY);
        say("House dark");
        assertEquals(Set.of("Desk OFF", "Shelf OFF"), Set.copyOf(sent));
        sent.clear();
        permissions.put("Desk", ItemPermission.READ_ONLY);
        assertNotUnderstood("House dark");
        assertEquals(List.of(), sent);
    }

    @Test
    void noticesASynonym() throws Exception {
        assertNotUnderstood("Turn on the piano light");
        MetadataKey key = new MetadataKey("synonyms", "Desk");
        Metadata synonym = new Metadata(key, "Piano Light", Map.of());
        metadata.put(key, synonym);
        metadataListeners.forEach(listener -> listener.added(synonym));
        say("Turn on the piano light");
        metadata.clear();
        metadataListeners.forEach(listener -> listener.removed(synonym));
        assertNotUnderstood("Turn off the piano light");
        assertEquals(List.of("Desk ON"), sent);
    }

    @Test
    void keepsTheItemsWhenOtherMetadataChanges() throws Exception {
        say("Turn on the desk light");
        Metadata other = new Metadata(new MetadataKey("widget", "Desk"), "x", Map.of());
        metadataListeners.forEach(listener -> listener.updated(other, other));
        say("Turn off the desk light");
        assertEquals(1, reads.get());
    }

    @Test
    void noticesChangedSettings() throws Exception {
        say("Turn on the desk light");
        interpreter.modified(Map.of("reservedLights", "Desk"));
        assertTrue(say("Turn off the desk light").contains("motion sensor"));
        assertEquals(List.of("Desk ON"), sent);
    }

    @Test
    void readsTheItemsAgainAfterFiveMinutes() throws Exception {
        say("Turn on the desk light");
        now += LocalCommandInterpreter.DEVICES_TIME.toNanos() - 1;
        say("Turn on the desk light");
        assertEquals(1, reads.get());
        now++;
        say("Turn on the desk light");
        assertEquals(2, reads.get());
    }

    @Test
    void doesNotKeepItemsThatChangedWhileTheyWereRead() throws Exception {
        whileReading = () -> {
            whileReading = () -> {
            };
            put(new SwitchItem("Piano"), "Piano Light");
        };
        say("Turn on the desk light");
        say("Turn on the piano light");
        assertEquals(List.of("Desk ON", "Piano ON"), sent);
    }

    @Test
    void removesItsListeners() throws Exception {
        accessListeners.clear();
        metadataListeners.clear();
        setUp();
        assertEquals(1, accessListeners.size());
        assertEquals(1, metadataListeners.size());
        interpreter.deactivate();
        assertEquals(Set.of(), accessListeners);
        assertEquals(Set.of(), metadataListeners);
    }

    @Test
    void worksWithSeveralRequestsAndChangesAtOnce() throws Exception {
        ExecutorService threads = Executors.newFixedThreadPool(8);
        try {
            List<Callable<Integer>> tasks = IntStream.range(0, 400).mapToObj(i -> (Callable<Integer>) () -> {
                if (i % 5 == 0) {
                    put(new SwitchItem("New_" + i), "New " + i + " Pump");
                } else {
                    say("Turn on the desk light");
                }
                return i;
            }).toList();
            for (Future<Integer> future : threads.invokeAll(tasks)) {
                future.get();
            }
        } finally {
            threads.shutdownNow();
        }
        assertEquals(320, sent.size());
        assertEquals(Set.of("Desk ON"), Set.copyOf(sent));
        // the last state is known, whatever the order was
        put(new SwitchItem("Piano"), "Piano Light");
        say("Turn on the piano light");
        assertTrue(sent.contains("Piano ON"));
    }
}
