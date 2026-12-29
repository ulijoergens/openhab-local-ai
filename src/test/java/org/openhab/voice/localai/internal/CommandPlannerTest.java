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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.openhab.voice.localai.internal.CommandModel.Intent;
import org.openhab.voice.localai.internal.CommandPlanner.Action;
import org.openhab.voice.localai.internal.CommandPlanner.Plan;

class CommandPlannerTest {
    private static final House HOUSE = new House();
    private static CommandPlanner planner;

    @BeforeAll
    static void load() throws IOException {
        planner = LocalCommandInterpreter.createPlanner("haul=hall, leaving room=living room");
    }

    private static Plan plan(String sentence, String... room) {
        return planner.plan(sentence, HOUSE.items, House::state, List.of(room));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            Switch on the hallway light.                          | Hallway_1                           | ON
            Switch the haul light off.                            | Hallway_1                           | OFF
            Switch off the hallway light upstairs.                | Hallway_1                           | OFF
            Hallway lights off please.                            | Hallway_1                           | OFF
            Switch on the desk lamp                               | Office_Lights_2                     | ON
            Please turn on the espresso machine                   | Kitchen_Counter_Espresso            | ON
            turn off the nursery fan                              | Nursery_Fan_Power                   | OFF
            turn on the fan in the nursery                        | Nursery_Fan_Power                   | ON
            turn on the nursery fan light                         | Nursery_Fan_Light                   | ON
            turn on the door light                                | Side_Door_Lamp_Color                | ON
            set the globe spot to 30%                             | LivingRoom_Globe_Color              | 30
            make the globe spot blue                              | LivingRoom_Globe_Color              | 240,100,50
            set the heating in the living room to 21.5            | LivingRoom_Heater_Occupied_Setpoint | 21.5
            set the living room thermostat to 19 degrees          | LivingRoom_Heater_Occupied_Setpoint | 19
            turn up the volume in the living room                 | LivingRoom_Stereo_Volume            | 35
            turn the volume in the living room down by 10 percent | LivingRoom_Stereo_Volume            | 20
            close the nursery blind                               | Nursery_Blind_Control               | DOWN
            open the blinds in the nursery                        | Nursery_Blind_Control               | UP
            turn on the lamp in the living room                   | LivingRoom_Switch_2                 | ON
            dim the family table to 30 percent                    | Family_Table_Dimmer_1               | 30
            turn off the family room lights                       | Family_Table_Dimmer_1               | OFF
            pause the music                                       | LivingRoom_Stereo_Control           | PAUSE
            """)
    void sendsSingleCommands(String sentence, String item, String command) {
        Plan plan = plan(sentence);
        assertEquals(Action.SEND, plan.action(), plan.toString());
        assertEquals(Map.of(item, command), plan.commands());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            Lights on in the living room.        | LivingRoom_Globe_Color,LivingRoom_Switch_1,LivingRoom_Switch_2
            Switch on the lounge lights.         | LivingRoom_Globe_Color,LivingRoom_Switch_1,LivingRoom_Switch_2
            Switch off the leaving room lights.  | LivingRoom_Globe_Color,LivingRoom_Switch_1,LivingRoom_Switch_2
            turn off the kitchen lights          | Kitchen_Island_Switch,Kitchen_Counter_Light
            turn on the light in the living room | LivingRoom_Globe_Color,LivingRoom_Switch_1,LivingRoom_Switch_2
            turn on the bathroom light           | Bath_Spots_Switch,Bath_Shower_Switch
            turn off all the lights upstairs     | Bath_Spots_Switch,Bath_Shower_Switch,Office_Lights_1,Office_Lights_2,Hallway_1,Nursery_Fan_Light
            turn on the kitchen light            | Kitchen_Island_Switch,Kitchen_Counter_Light
            """)
    void switchesTheLightsOfARoomAtOnce(String sentence, String items) {
        Plan plan = plan(sentence);
        assertEquals(Action.SEND, plan.action(), plan.toString());
        assertEquals(Set.of(items.split(",")), plan.commands().keySet());
    }

    @ParameterizedTest
    @ValueSource(strings = { "turn on the lights in the house", "turn off all spots", "turn off all lights",
            "turn on all lights at home" })
    void neverSwitchesTheWholeHouseAtOnce(String sentence) {
        assertNotEquals(Action.SEND, plan(sentence).action(), sentence);
    }

    @ParameterizedTest
    @ValueSource(strings = { "turn on the ceiling light", "turn on the ceiling lights", "turn off the fan light",
            "turn off the fan lights", "turn on the floor lights" })
    void asksIfLightsInSeveralRoomsHaveTheSameName(String sentence) {
        House house = new House();
        for (String room : List.of("Kitchen", "Office", "LivingRoom")) {
            for (String kind : List.of("Ceiling", "Fan", "Floor")) {
                house.items.add(new ItemInfo(room + "_" + kind + "_Light", "Switch", false, kind + " light",
                        Set.of("Point"), List.of(room, "Lights_" + room), List.of(), false));
            }
        }
        Plan plan = planner.plan(sentence, house.items, House::state, List.of());
        assertNotEquals(Action.SEND, plan.action(), plan.toString());
        assertTrue(plan.commands().isEmpty() || plan.commands().size() > 1, plan.toString());
    }

    @ParameterizedTest
    @ValueSource(strings = { "turn on the ceiling lights", "turn off the fan light" })
    void doesNotTakeTheGroupOfAllLightsForARoom(String sentence) {
        // all lights are direct members of one group, which does not contain the groups of the rooms
        List<ItemInfo> items = new ArrayList<>(List.of(lights("AllLights", "All Lights")));
        for (String room : List.of("Kitchen", "Office", "Nursery")) {
            items.add(new ItemInfo(room, "Group", true, room, Set.of(room), List.of(), List.of(), false));
            items.add(lights("Lights_" + room, room + " Lights"));
            for (String kind : List.of("Ceiling", "Fan", "Desk")) {
                items.add(new ItemInfo(room + "_" + kind + "_Light", "Switch", false, kind + " light",
                        Set.of("Point"), List.of(room, "AllLights", "Lights_" + room), List.of(), false));
            }
        }
        Plan plan = planner.plan(sentence, items, name -> "OFF", List.of());
        assertEquals(Action.CONFIRM, plan.action(), plan.toString());
        Plan room = planner.plan("turn on the office lights", items, name -> "OFF", List.of());
        assertEquals(Action.SEND, room.action(), room.toString());
    }

    private static ItemInfo lights(String name, String label) {
        return new ItemInfo(name, "Switch", true, label, Set.of(), List.of(), List.of(), false);
    }

    /** The globe spot is controlled by a motion sensor, and the kitchen spots by a rule. */
    private static Plan planWithCodes(String sentence) throws IOException {
        House house = new House();
        house.items.replaceAll(item -> item.withReadOnly(item.readOnly()
                || Set.of("LivingRoom_Globe_Color", "Kitchen_Island_Switch").contains(item.name())));
        house.items.add(new ItemInfo("Outdoor", "Group", true, "Outdoor", Set.of("Outdoor"), List.of("Home"), List.of(),
                false));
        house.items.add(new ItemInfo("Terrace_Light", "Switch", false, "Terrace light", Set.of("Point"),
                List.of("Outdoor", "AllLights"), List.of(), false));
        return LocalCommandInterpreter
                .createPlanner("leaving room=living room",
                        "living room dark=living room, leaving room dark=living room, family dark=family room, "
                                + "house dark=*",
                        "LivingRoom_Globe")
                .plan(sentence, house.items, House::state, List.of());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            Living room dark. | LivingRoom_Globe_Color,LivingRoom_Switch_1,LivingRoom_Switch_2
            leaving room dark | LivingRoom_Globe_Color,LivingRoom_Switch_1,LivingRoom_Switch_2
            Family dark!      | Family_Table_Dimmer_1
            House dark.       | LivingRoom_Globe_Color,LivingRoom_Switch_1,LivingRoom_Switch_2,Family_Table_Dimmer_1,Kitchen_Counter_Light,Office_Lights_1,Office_Lights_2,Hallway_1,Bath_Spots_Switch,Bath_Shower_Switch,Nursery_Fan_Light
            """)
    void aCodeSwitchesOffTheReservedLightsToo(String sentence, String items) throws IOException {
        Plan plan = planWithCodes(sentence);
        assertEquals(Action.SEND, plan.action(), plan.toString());
        assertEquals(Set.of(items.split(",")), plan.commands().keySet());
        assertEquals(Set.of("OFF"), Set.copyOf(plan.commands().values()));
        assertTrue(plan.code());
    }

    /** Two rooms with a ceiling and a floor light each, where only the kitchen can have a light group. */
    private static List<ItemInfo> smallHome(boolean kitchenGroup) {
        List<ItemInfo> items = new ArrayList<>();
        items.add(lights("Lights_Kitchen", "Kitchen Lights"));
        for (String room : List.of("Kitchen", "Office", "Garden")) {
            items.add(new ItemInfo(room, "Group", true, room, Set.of(room), List.of(), List.of(), false));
            for (String kind : List.of("Ceiling", "Floor")) {
                String lamp = room + "_" + kind;
                items.add(new ItemInfo(lamp, "Group", true, room + " " + kind + " Light", Set.of("Lightbulb"),
                        List.of(room), List.of(), false));
                boolean grouped = kitchenGroup && "Kitchen_Ceiling".equals(lamp);
                items.add(new ItemInfo(lamp + "_Light", "Switch", false, "Switch", Set.of("Point"),
                        grouped ? List.of(lamp, "Lights_Kitchen") : List.of(lamp), List.of(), false));
            }
        }
        return items;
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            false | office dark  |              | Office_Ceiling_Light,Office_Floor_Light
            false | office dark  | Office_Floor | Office_Ceiling_Light,Office_Floor_Light
            false | kitchen dark |              | Kitchen_Ceiling_Light,Kitchen_Floor_Light
            true  | kitchen dark |              | Kitchen_Ceiling_Light
            true  | kitchen dark | Kitchen_Floor | Kitchen_Ceiling_Light,Kitchen_Floor_Light
            true  | kitchen dark | Kitchen_Ceiling | Kitchen_Ceiling_Light,Kitchen_Floor_Light
            true  | house dark   |              | Kitchen_Ceiling_Light,Office_Ceiling_Light,Office_Floor_Light
            true  | house dark   | Office_Floor | Kitchen_Ceiling_Light,Office_Ceiling_Light,Office_Floor_Light
            false | house dark   |              | Kitchen_Ceiling_Light,Kitchen_Floor_Light,Office_Ceiling_Light,Office_Floor_Light
            """)
    void aCodeDecidesForEveryRoomWhetherItHasLightGroups(boolean kitchenGroup, String sentence, String reserved,
            String items) throws IOException {
        Plan plan = LocalCommandInterpreter
                .createPlanner("", "office dark=office, kitchen dark=kitchen, house dark=*",
                        reserved == null ? "" : reserved)
                .plan(sentence, smallHome(kitchenGroup), name -> "ON", List.of());
        assertEquals(Action.SEND, plan.action(), plan.toString());
        assertEquals(Set.of(items.split(",")), plan.commands().keySet());
    }

    @Test
    void aCodeForARoomWithoutLightsIsPassedOn() throws IOException {
        Plan plan = LocalCommandInterpreter.createPlanner("", "attic dark=attic", "Office_Floor").plan("attic dark",
                smallHome(true), name -> "ON", List.of());
        assertEquals(Action.PASS_ON, plan.action(), plan.toString());
    }

    @Test
    void aCodeUsesLightsWithoutARoomOnlyIfThereAreNoLightGroups() throws IOException {
        for (boolean groups : List.of(true, false)) {
            List<ItemInfo> items = smallHome(groups);
            items.add(new ItemInfo("Tree_Light", "Switch", false, "Tree light", Set.of("Point"), List.of(), List.of(),
                    false));
            Plan plan = LocalCommandInterpreter.createPlanner("", "house dark=*", "").plan("house dark", items,
                    name -> "ON", List.of());
            assertEquals(!groups, plan.commands().containsKey("Tree_Light"), plan.toString());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = { "Is the living room dark?", "Make the living room dark", "Living room", "dark",
            "The house is dark", "living room dark in ten minutes", "turn on the globe spot", "turn off the globe spot",
            "make the globe spot blue", "set the globe spot to 30%" })
    void onlyTheExactCodeSwitchesReservedLights(String sentence) throws IOException {
        Plan plan = planWithCodes(sentence);
        assertFalse(plan.code());
        assertFalse(plan.commands().containsKey("LivingRoom_Globe_Color"), plan.toString());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            turn on the globe spot         | ANSWER |
            turn on the globe light        | ANSWER |
            turn on the living room spot   | ANSWER |
            turn on the living room lights | SEND   | LivingRoom_Switch_1,LivingRoom_Switch_2
            turn on the shelf              | SEND   | LivingRoom_Switch_1
            """)
    void doesNotSwitchANeighbourOfAReservedLight(String sentence, Action action, String items) throws IOException {
        Plan plan = planWithCodes(sentence);
        assertEquals(action, plan.action(), plan.toString());
        assertEquals(items == null ? Set.of() : Set.of(items.split(",")), plan.commands().keySet());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            turn the family lights off            | SEND   | Family_Table_Dimmer_1
            turn the family room lights on        | SEND   | Family_Table_Dimmer_1
            turn on the family window light       | ANSWER |
            switch the living room shelf light on | SEND   | LivingRoom_Switch_1
            """)
    void aReservedLightDoesNotBlockItsRoomOrALightOfThatName(String sentence, Action action, String items)
            throws IOException {
        House house = new House();
        for (String[] spot : new String[][] { { "FamilyRoom_Window_Spot", "Family Window Spot", "FamilyRoom" },
                { "LivingRoom_Shelf_Spot", "Living Room Shelf Hue Spot", "LivingRoom" } }) {
            house.items.add(new ItemInfo(spot[0], "Group", true, spot[1], Set.of("Lightbulb"), List.of(spot[2]),
                    List.of(), false));
            house.items.add(new ItemInfo(spot[0] + "_Color", "Color", false, "Color", Set.of("Point"),
                    List.of(spot[0], "AllLights"), List.of(), true));
        }
        Plan plan = LocalCommandInterpreter
                .createPlanner("", "", "FamilyRoom_Window_Spot, LivingRoom_Shelf_Spot")
                .plan(sentence, house.items, House::state, List.of());
        assertEquals(action, plan.action(), plan.toString());
        assertEquals(items == null ? Set.of() : Set.of(items.split(",")), plan.commands().keySet());
    }

    @ParameterizedTest
    @ValueSource(strings = { "turn off the living room lights", "turn on all lights", "dim the living room lights",
            "turn off all the lights in the living room", "turn on the living room spots" })
    void normalCommandsLeaveOutReservedLights(String sentence) throws IOException {
        Plan plan = planWithCodes(sentence);
        assertTrue(plan.commands().keySet().stream().noneMatch(
                name -> name.startsWith("LivingRoom_Globe") || name.equals("Kitchen_Island_Switch")), plan.toString());
    }

    @ParameterizedTest
    @CsvSource({ "15, SEND", "16, CONFIRM" })
    void asksBeforeSwitchingMoreThanFifteenLights(int count, Action action) {
        House house = new House();
        house.items.removeIf(item -> item.groups().contains("Lights_Office"));
        for (int i = 0; i < count; i++) {
            house.items.add(new ItemInfo("Office_Light_" + i, "Switch", false, "Office light " + i, Set.of("Point"),
                    List.of("Office", "Lights_Office"), List.of(), false));
        }
        Plan plan = planner.plan("turn off the office lights", house.items, House::state, List.of());
        assertEquals(count, plan.commands().size(), plan.toString());
        assertEquals(action, plan.action(), plan.toString());
    }

    @ParameterizedTest
    @CsvSource({ "turn on the landing light, ON", "Turn the landing lights off., OFF",
            "switch on the light on the landing, ON", "Landing lights off, OFF",
            "turn off the landing light please, OFF" })
    void knowsTheLanding(String sentence, String command) {
        House house = new House();
        house.items.removeIf(item -> item.name().startsWith("Hallway"));
        house.items.add(new ItemInfo("Hallway", "Group", true, "Landing", Set.of("WallSwitch"), List.of("FirstFloor"),
                List.of(), false));
        house.items.add(new ItemInfo("Hallway_1", "Switch", false, "Landing Light", Set.of("Point"),
                List.of("Hallway", "Lights_Office"), List.of(), false));
        Plan plan = planner.plan(sentence, house.items, House::state, List.of());
        assertEquals(Action.SEND, plan.action(), plan.toString());
        assertEquals(Map.of("Hallway_1", command), plan.commands());
    }

    @Test
    void asksBeforeSwitchingSeveralOtherDevices() {
        House house = new House();
        house.items.add(new ItemInfo("Office_Blind", "Group", true, "Office Blind", Set.of("Blinds"), List.of("Office"),
                List.of(), false));
        house.items.add(new ItemInfo("Office_Blind_Control", "Rollershutter", false, "Control", Set.of("Point"),
                List.of("Office_Blind"), List.of(), false));
        Plan plan = planner.plan("close all the blinds", house.items, House::state, List.of());
        assertEquals(Action.CONFIRM, plan.action(), plan.toString());
    }

    @Test
    void asksBeforeSwitchingAllLights() {
        Plan plan = plan("Switch off all the lights.");
        assertEquals(Action.CONFIRM, plan.action(), plan.toString());
        assertEquals(12, plan.commands().size());
        assertTrue(plan.text().contains("12 devices"));
    }

    @ParameterizedTest
    @CsvSource({ "turn off the towel rail, Boiler_Circuit_1, Shall I switch off Towel rail?",
            "turn off the dryer, Dryer_Plug_Switch, Shall I switch off Dryer Plug?",
            "turn off the vacation mode, Vacation_Mode, Shall I switch off Vacation Mode?" })
    void asksBeforeSwitchingEssentialDevices(String sentence, String item, String question) {
        Plan plan = plan(sentence);
        assertEquals(Action.CONFIRM, plan.action(), plan.toString());
        assertEquals(Map.of(item, "OFF"), plan.commands());
        assertEquals(question, plan.text());
    }

    @ParameterizedTest
    @ValueSource(strings = { "turn on the kitchen lights", "turn on the kitchen light", "turn off all lights",
            "turn on all the lights in the kitchen", "turn off all lights downstairs" })
    void neverTakesTheToasterForALight(String sentence) {
        Plan plan = plan(sentence);
        assertTrue(plan.commands().containsKey("Kitchen_Counter_Light"), plan.toString());
        assertTrue(plan.commands().keySet().stream().noneMatch(name -> name.matches(".*(Toaster|Espresso).*")),
                plan.toString());
    }

    @Test
    void switchesTheToasterByName() {
        assertEquals(Map.of("Kitchen_Shelf_Toaster", "ON"), plan("turn on the toaster").commands());
    }

    @Test
    void saysTheNameOfTheDevice() {
        assertEquals("Nursery Fan is on.", plan("turn on the nursery fan").text());
        assertEquals("Living Room Thermostat set to 21 degrees.",
                plan("set the living room heating to 21 degrees").text());
        assertEquals("Okay, Stereo (Living Room) Volume.", plan("turn up the volume in the living room").text());
    }

    @Test
    void asksWhenItHadToGuessAWord() {
        Plan plan = plan("turn on the espreso machine");
        assertEquals(Action.CONFIRM, plan.action(), plan.toString());
        assertEquals(Set.of("Kitchen_Counter_Espresso"), plan.commands().keySet());
    }

    @ParameterizedTest
    @ValueSource(strings = { "Please open up!", "open the garage door", "unlock the garage door", "unlock the car",
            "open the garage", "turn off the garage door", "turn off the door lock", "open the front door please",
            "turn off the garage door lock", "open sesame", "can you open the gate" })
    void neverOpensDoors(String sentence) {
        Plan plan = plan(sentence);
        assertEquals(Action.REFUSE, plan.action(), plan.toString());
        assertTrue(plan.commands().isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = { "How late is it?", "Turn the lights on", "turn on the light", "Let the lights blink.",
            "turn off the hallway light in ten minutes", "don't turn off the hallway light", "turn on the helicopter",
            "turn off all lights except the hallway light", "turn on the hallway light and the desk lamp",
            "turn on the hallway light if it gets dark", "set the living room heating to 50 degrees",
            "Only the hallway light.",
            "the kitchen light", "yes", "turn off the front door camera", "turn off everything",
            "is the garage door locked", "set the desk lamp to blue",
            "Schalte das Licht in der K\u00fcche ein", "allume la lumi\u00e8re du bureau" })
    void passesOnWhatItDoesNotUnderstand(String sentence) {
        Plan plan = plan(sentence);
        assertEquals(Action.PASS_ON, plan.action(), plan.toString());
        assertTrue(plan.commands().isEmpty());
    }

    @Test
    void usesTheRoomOfTheSpeaker() {
        Plan plan = plan("turn on the lights", "living", "room");
        assertEquals(3, plan.commands().size(), plan.toString());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            what's the temperature in the living room | Living Room Thermostat Temperature: 20.9 degrees.
            what's the temperature in the nursery     | Nursery Temperature: 18.8 degrees.
            is the hallway light on                   | Hallway Light is on.
            is the garage door open                   | Garage Door is closed.
            """)
    void answersSimpleQuestions(String sentence, String answer) {
        Plan plan = plan(sentence);
        assertEquals(Action.ANSWER, plan.action(), plan.toString());
        assertEquals(answer, plan.text());
    }

    @Test
    void narrowsAQuestionToOneDevice() {
        assertEquals("turn on the hallway light", LocalCommandInterpreter.narrow("only the hallway light", Intent.ON));
        assertEquals("set it to blue", LocalCommandInterpreter.narrow("set it to blue", Intent.ON));
    }
}
