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
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * What the {@link DeviceFinder} needs to know about an Item. It is independent of the Item registry, so that the
 * search can also be tried on an exported Item list.
 *
 * @param name the Item name
 * @param type the Item type without dimension; for a group the type of its members, or "Group" if it has none
 * @param group whether the Item is a group
 * @param label the label, empty if there is none
 * @param tags all tags, including the semantic ones
 * @param groups names of the groups that it directly belongs to
 * @param synonyms names from the synonyms metadata
 * @param readOnly whether its state description or its permission for voice says that it takes no commands
 *
 * @author Uli Jörgens - Initial contribution
 */
@NonNullByDefault
record ItemInfo(String name, String type, boolean group, String label, Set<String> tags, List<String> groups,
        List<String> synonyms, boolean readOnly) {

    ItemInfo withReadOnly(boolean value) {
        return value == readOnly ? this : new ItemInfo(name, type, group, label, tags, groups, synonyms, value);
    }

    static String baseType(@Nullable String type) {
        return type == null ? "Group" : type.replaceFirst(":.*", "");
    }
}
