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

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * The {@link CommandModel} runs the small neural network that recognizes what a sentence asks for. It predicts one
 * intent for the sentence and one tag for every word, for example which words name the device and which the room.
 * <p>
 * The network and the file format are defined by <code>training/train.py</code>; the calculations here have to match.
 *
 * @author Uli Jörgens - Initial contribution
 */
@NonNullByDefault
class CommandModel {
    enum Intent {
        OTHER,
        ON,
        OFF,
        SET,
        INCREASE,
        DECREASE,
        OPEN,
        CLOSE,
        STOP,
        LOCK,
        UNLOCK,
        PLAY,
        PAUSE,
        NEXT,
        PREVIOUS,
        QUERY
    }

    enum Tag {
        O,
        TARGET,
        LOCATION,
        VALUE,
        ALL
    }

    record Prediction(Intent intent, float confidence, List<String> words, List<Tag> tags) {
        List<String> words(Tag tag) {
            List<String> result = new ArrayList<>();
            for (int i = 0; i < words.size(); i++) {
                if (tags.get(i) == tag) {
                    result.add(words.get(i));
                }
            }
            return result;
        }
    }

    private static final Pattern TOKEN = Pattern.compile("\\p{Nd}+(?:[.,]\\p{Nd}+)?|\\p{L}+(?:'\\p{L}+)*");
    private static final int KERNEL = 3;

    private final int buckets;
    private final int embeddingSize;
    private final int hiddenSize;
    private final int maxWords;
    private final int[] dilations;
    private final Intent[] intents;
    private final Tag[] tags;
    private final float[][] embedding;
    private final float[][][] convolutions;
    private final float[][] convolutionBias;
    private final float[][] intentWeights;
    private final float[] intentBias;
    private final float[][] tagWeights;
    private final float[] tagBias;

    CommandModel(InputStream stream) throws IOException {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(stream))) {
            if (in.readInt() != 0x4F48434D || in.readInt() != 1) {
                throw new IOException("Not a command model of version 1");
            }
            buckets = in.readInt();
            embeddingSize = in.readInt();
            hiddenSize = in.readInt();
            dilations = new int[in.readInt()];
            maxWords = in.readInt();
            for (int i = 0; i < dilations.length; i++) {
                dilations[i] = in.readInt();
            }
            intents = new Intent[in.readInt()];
            for (int i = 0; i < intents.length; i++) {
                intents[i] = Intent.valueOf(in.readUTF());
            }
            tags = new Tag[in.readInt()];
            for (int i = 0; i < tags.length; i++) {
                tags[i] = Tag.valueOf(in.readUTF());
            }
            embedding = readMatrix(in, buckets, embeddingSize);
            convolutions = new float[dilations.length][][];
            convolutionBias = new float[dilations.length][];
            for (int i = 0; i < dilations.length; i++) {
                convolutions[i] = readMatrix(in, hiddenSize, (i == 0 ? embeddingSize : hiddenSize) * KERNEL);
                convolutionBias[i] = readVector(in, hiddenSize);
            }
            intentWeights = readMatrix(in, intents.length, hiddenSize);
            intentBias = readVector(in, intents.length);
            tagWeights = readMatrix(in, tags.length, 2 * hiddenSize);
            tagBias = readVector(in, tags.length);
        }
    }

    private static float[][] readMatrix(DataInputStream in, int rows, int columns) throws IOException {
        float[][] matrix = new float[rows][columns];
        byte[] values = new byte[columns];
        for (float[] row : matrix) {
            float scale = in.readFloat();
            in.readFully(values);
            for (int i = 0; i < columns; i++) {
                row[i] = values[i] * scale;
            }
        }
        return matrix;
    }

    private static float[] readVector(DataInputStream in, int size) throws IOException {
        float[] vector = new float[size];
        for (int i = 0; i < size; i++) {
            float scale = in.readFloat();
            vector[i] = in.readByte() * scale;
        }
        return vector;
    }

    static List<String> tokenize(String text) {
        String normalized = text.toLowerCase(Locale.ROOT).replace('\u2019', '\'').replace("%", " percent ")
                .replace("\u00b0", " degrees ");
        List<String> tokens = new ArrayList<>();
        Matcher matcher = TOKEN.matcher(normalized);
        while (matcher.find()) {
            tokens.add(matcher.group());
        }
        return tokens;
    }

    /**
     * Predicts the intent and the tags. A sentence without words or with too many words has the intent OTHER.
     */
    Prediction predict(String text) {
        List<String> words = tokenize(text);
        int length = words.size();
        if (length == 0 || length > maxWords) {
            return new Prediction(Intent.OTHER, 1, words, words.stream().map(word -> Tag.O).toList());
        }
        float[][] state = new float[length][];
        for (int i = 0; i < length; i++) {
            state[i] = embed(words.get(i));
        }
        for (int layer = 0; layer < dilations.length; layer++) {
            float[][] next = convolve(state, layer);
            if (layer > 0) {
                for (int i = 0; i < length; i++) {
                    for (int j = 0; j < hiddenSize; j++) {
                        next[i][j] += state[i][j];
                    }
                }
            }
            state = next;
        }
        float[] pooled = state[0].clone();
        for (float[] word : state) {
            for (int j = 0; j < hiddenSize; j++) {
                pooled[j] = Math.max(pooled[j], word[j]);
            }
        }
        float[] scores = new float[intents.length];
        for (int i = 0; i < scores.length; i++) {
            scores[i] = intentBias[i] + dot(intentWeights[i], 0, pooled);
        }
        int intent = argMax(scores);
        double sum = 0;
        for (float score : scores) {
            sum += Math.exp(score - scores[intent]);
        }
        List<Tag> wordTags = new ArrayList<>();
        float[] tagScores = new float[tags.length];
        for (float[] word : state) {
            for (int i = 0; i < tagScores.length; i++) {
                tagScores[i] = tagBias[i] + dot(tagWeights[i], 0, word) + dot(tagWeights[i], hiddenSize, pooled);
            }
            wordTags.add(tags[argMax(tagScores)]);
        }
        return new Prediction(intents[intent], (float) (1 / sum), words, wordTags);
    }

    private float[] embed(String word) {
        String marked = Character.isDigit(word.charAt(0)) ? "<#>" : "<" + word + ">";
        List<String> grams = new ArrayList<>(List.of(marked));
        for (int size = 3; size <= 4; size++) {
            for (int start = 0; start + size <= marked.length() && size < marked.length(); start++) {
                grams.add(marked.substring(start, start + size));
            }
        }
        float[] result = new float[embeddingSize];
        for (String gram : grams) {
            float[] row = embedding[(int) (hash(gram) % buckets)];
            for (int j = 0; j < embeddingSize; j++) {
                result[j] += row[j] / grams.size();
            }
        }
        return result;
    }

    /** 32 bit FNV-1a, as an unsigned value. */
    private static long hash(String text) {
        int value = 0x811C9DC5;
        for (byte b : text.getBytes(StandardCharsets.UTF_8)) {
            value = (value ^ (b & 0xFF)) * 0x01000193;
        }
        return value & 0xFFFFFFFFL;
    }

    private float[][] convolve(float[][] input, int layer) {
        int width = input[0].length;
        float[][] output = new float[input.length][hiddenSize];
        for (int i = 0; i < input.length; i++) {
            for (int j = 0; j < hiddenSize; j++) {
                float[] weights = convolutions[layer][j];
                float sum = convolutionBias[layer][j];
                for (int k = 0; k < KERNEL; k++) {
                    int position = i + (k - 1) * dilations[layer];
                    if (position >= 0 && position < input.length) {
                        // the weights are stored per input channel, then per kernel position
                        for (int channel = 0; channel < width; channel++) {
                            sum += weights[channel * KERNEL + k] * input[position][channel];
                        }
                    }
                }
                output[i][j] = Math.max(0, sum);
            }
        }
        return output;
    }

    private static float dot(float[] weights, int offset, float[] values) {
        float sum = 0;
        for (int i = 0; i < values.length; i++) {
            sum += weights[offset + i] * values[i];
        }
        return sum;
    }

    private static int argMax(float[] values) {
        int best = 0;
        for (int i = 1; i < values.length; i++) {
            if (values[i] > values[best]) {
                best = i;
            }
        }
        return best;
    }

    /** Reads a word list from a resource, one entry per line; lines that start with # are comments. */
    static Set<String> readWords(InputStream stream) throws IOException {
        Set<String> words = new LinkedHashSet<>();
        for (String line : new String(stream.readAllBytes(), StandardCharsets.UTF_8).split("\n")) {
            if (!line.isBlank() && !line.startsWith("#")) {
                words.add(line.trim());
            }
        }
        return words;
    }
}
