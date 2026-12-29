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
import java.util.Arrays;
import java.util.List;
import java.util.Set;

/** A made-up house for the tests. */
class House {
    final List<ItemInfo> items = new ArrayList<>();

    House() {
        place("Home", "Home", "Location");
        place("FirstFloor", "First Floor", "FirstFloor", "Home");
        place("GroundFloor", "Ground Floor", "GroundFloor", "Home");
        place("Kitchen", "Kitchen", "Kitchen", "GroundFloor");
        place("LivingRoom", "Living Room", "LivingRoom", "GroundFloor");
        place("Nursery", "Nursery", "Bedroom", "FirstFloor");
        place("Office", "Office", "Office", "FirstFloor");
        place("Garage", "Garage", "Garage", "GroundFloor");

        lightGroup("AllLights", "All Lights");
        lightGroup("Lights_Kitchen", "Kitchen Lights", "AllLights");
        lightGroup("Lights_LivingRoom", "Living Room Lights", "AllLights");
        lightGroup("Lights_Office", "Office Lights", "AllLights");

        equipment("Kitchen_Island", "Kitchen Island Spots", "WallSwitch", "Kitchen");
        item("Kitchen_Island_Switch", "Switch", "Switch", "Kitchen_Island", "Lights_Kitchen");
        equipment("Kitchen_Counter", "Kitchen Counter", "WallSwitch", "Kitchen");
        item("Kitchen_Counter_Light", "Switch", "Kitchen Counter Switch", "Kitchen_Counter", "Lights_Kitchen");
        item("Kitchen_Counter_Espresso", "Switch", "Espresso machine", "Kitchen_Counter");
        // wrongly grouped with the lights
        item("Kitchen_Shelf_Toaster", "Switch", "Toaster", "Kitchen_Counter", "Lights_Kitchen");

        equipment("LivingRoom_Globe", "Living Room Globe Hue Spot", "Lightbulb", "LivingRoom");
        item("LivingRoom_Globe_Color", "Color", "Color", "LivingRoom_Globe", "Lights_LivingRoom");
        item("LivingRoom_Globe_Temperature", "Dimmer", "Color Temperature", "LivingRoom_Globe");
        equipment("LivingRoom_Switch", "Living Room Lights", "WallSwitch", "LivingRoom");
        item("LivingRoom_Switch_1", "Switch", "Shelf", "LivingRoom_Switch", "Lights_LivingRoom");
        item("LivingRoom_Switch_2", "Switch", "Lamp", "LivingRoom_Switch", "Lights_LivingRoom");
        equipment("LivingRoom_Stereo", "Stereo (Living Room)", "Speaker", "LivingRoom");
        item("LivingRoom_Stereo_Volume", "Dimmer", "Volume", "LivingRoom_Stereo");
        item("LivingRoom_Stereo_Control", "Player", "Media Control", "LivingRoom_Stereo");
        equipment("LivingRoom_Heater", "Living Room Thermostat", "RadiatorControl", "LivingRoom");
        item("LivingRoom_Heater_Occupied_Setpoint", "Number", "Occupied Heating Setpoint", "LivingRoom_Heater");
        item("LivingRoom_Heater_Unoccupied_Setpoint", "Number", "Unoccupied Heating Setpoint", "LivingRoom_Heater");
        readOnly("LivingRoom_Heater_Temperature", "Number", "Temperature", "LivingRoom_Heater");

        equipment("Office_Lights", "Office Lights", "WallSwitch", "Office");
        item("Office_Lights_1", "Switch", "Office Spots", "Office_Lights", "Lights_Office");
        item("Office_Lights_2", "Switch", "Desk", "Office_Lights", "Lights_Office");
        equipment("Hallway", "Hallway", "WallSwitch", "FirstFloor");
        item("Hallway_1", "Switch", "Hallway Light", "Hallway", "Lights_Office");

        place("FamilyRoom", "Familyroom", "FamilyRoom", "GroundFloor");
        lightGroup("Lights_FamilyRoom", "Family Room Lights", "AllLights");
        equipment("Family_Table_Dimmer", "Family Table Dimmer", "WallSwitch", "FamilyRoom");
        item("Family_Table_Dimmer_1", "Dimmer", "Family table", "Family_Table_Dimmer", "Lights_FamilyRoom");
        equipment("Family_Table", "Family Table", "Lightbulb", "FamilyRoom");
        item("Family_Table_Level", "Dimmer", "Level Control", "Family_Table");
        place("Bathroom", "Bathroom", "Bathroom", "FirstFloor");
        lightGroup("Lights_Bathroom", "Bathroom Lights", "AllLights");
        // not linked to the bathroom
        equipment("Bath_Spots", "Bathroom Mirror Spots", "WallSwitch", "Nowhere");
        item("Bath_Spots_Switch", "Switch", "Switch", "Bath_Spots", "Lights_Bathroom");
        equipment("Bath_Shower", "Bathroom Shower Light", "WallSwitch", "Nowhere");
        item("Bath_Shower_Switch", "Switch", "Bathroom shower", "Bath_Shower", "Lights_Bathroom");
        equipment("Nursery_Radio", "Radio (Nursery)", "Speaker", "Nursery");
        item("Nursery_Radio_Led", "Switch", "Led", "Nursery_Radio");
        equipment("Boiler", "Boiler", "WaterHeater", "GroundFloor");
        item("Boiler_Circuit_1", "Switch", "Towel rail on/off", "Boiler");
        item("Vacation_Mode", "Switch", "Vacation Mode", "Home");
        equipment("Dryer_Plug", "Dryer Plug", "PowerOutlet", "GroundFloor");
        item("Dryer_Plug_Switch", "Switch", "Switch", "Dryer_Plug");
        equipment("Nursery_Thermostat", "Nursery Thermostat", "RadiatorControl", "Nursery");
        readOnly("Nursery_Thermostat_Local", "Number", "Nursery Temperature", "Nursery_Thermostat");
        equipment("Nursery_Button", "Nursery Wall Button", "WallSwitch", "Nursery");
        readOnly("Nursery_Button_Sensor", "Number", "Sensor (temperature)", "Nursery_Button");
        readOnly("LivingRoom_Globe_Kelvin", "Number", "Color Temperature", "LivingRoom_Globe");

        equipment("Nursery_Fan", "Nursery Fan", "Fan", "Nursery");
        item("Nursery_Fan_Power", "Switch", "Power", "Nursery_Fan");
        item("Nursery_Fan_Light", "Switch", "Nursery fan light", "Nursery_Fan", "AllLights");
        equipment("Nursery_Blind", "Nursery Blind", "Blinds", "Nursery");
        item("Nursery_Blind_Control", "Rollershutter", "Control", "Nursery_Blind");

        equipment("Garage_Entry", "Garage Door", "GarageDoor", "Garage");
        item("Garage_Entry_Lock", "Switch", "Door Lock", "Garage_Entry");
        item("Garage_Entry_Control", "Rollershutter", "Garage Door", "Garage_Entry");
        readOnly("Garage_Entry_Contact", "Contact", "Garage Door", "Garage_Entry");
        equipment("Side_Door_Lamp", "Side Door", "Lightbulb", "LivingRoom");
        item("Side_Door_Lamp_Color", "Color", "Color", "Side_Door_Lamp");
    }

    private void place(String name, String label, String tag, String... groups) {
        items.add(new ItemInfo(name, "Group", true, label, Set.of(tag), Arrays.asList(groups), List.of(), false));
    }

    private void equipment(String name, String label, String tag, String place) {
        items.add(new ItemInfo(name, "Group", true, label, Set.of(tag), List.of(place), List.of(), false));
    }

    private void lightGroup(String name, String label, String... groups) {
        items.add(new ItemInfo(name, "Switch", true, label, Set.of(), Arrays.asList(groups), List.of(), false));
    }

    private void item(String name, String type, String label, String... groups) {
        items.add(new ItemInfo(name, type, false, label, Set.of("Point"), Arrays.asList(groups), List.of(), false));
    }

    private void readOnly(String name, String type, String label, String... groups) {
        items.add(new ItemInfo(name, type, false, label, Set.of("Measurement"), Arrays.asList(groups), List.of(), true));
    }

    static String state(String name) {
        return switch (name) {
            case "LivingRoom_Heater_Temperature" -> "20.94 \u00b0C";
            case "LivingRoom_Heater_Occupied_Setpoint" -> "20 \u00b0C";
            case "LivingRoom_Stereo_Volume" -> "30";
            case "LivingRoom_Globe_Color" -> "10,20,50";
            case "Hallway_1" -> "ON";
            case "Nursery_Thermostat_Local" -> "18.78 \u00b0C";
            case "Nursery_Button_Sensor" -> "21.4 \u00b0C";
            case "Garage_Entry_Contact" -> "CLOSED";
            default -> null;
        };
    }
}
