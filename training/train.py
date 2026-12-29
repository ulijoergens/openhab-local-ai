"""Trains the local command model and writes it in the format that the add-on reads.

Usage: python3 train.py <output file> <en-US.jsonl of the MASSIVE data set> [steps]

A quarter of the sentences comes from the training part of MASSIVE 1.1 (https://github.com/alexa/massive, CC BY 4.0),
mostly as examples of requests that are not direct commands. Its test part is only used by benchmark.py.

The model hashes the character n-grams of every word, so it needs no vocabulary. Three small convolutions then look at
the neighbouring words. It predicts one intent for the sentence and one tag for every word.
"""

import json
import random
import re
import struct
import sys

import torch
from torch import nn

from generate import INTENTS, TAGS, sentence

BUCKETS = 8192
EMBEDDING = 64
HIDDEN = 128
DILATIONS = [1, 2, 1]
MAX_WORDS = 32


def tokenize(text):
    text = text.lower().replace("\u2019", "'").replace("%", " percent ").replace("\u00b0", " degrees ")
    return re.findall(r"\d+(?:[.,]\d+)?|[^\W\d_]+(?:'[^\W\d_]+)*", text)[:MAX_WORDS]


def fnv1a(data):
    value = 0x811C9DC5
    for byte in data:
        value = ((value ^ byte) * 0x01000193) & 0xFFFFFFFF
    return value


CACHE = {}


def features(word):
    if word not in CACHE:
        marked = "<#>" if word[0].isdigit() else "<" + word + ">"
        grams = [marked] + [marked[i:i + n] for n in (3, 4) for i in range(len(marked) - n + 1) if n < len(marked)]
        CACHE[word] = [fnv1a(gram.encode("utf-8")) % BUCKETS for gram in grams]
    return CACHE[word]


class CommandModel(nn.Module):
    def __init__(self):
        super().__init__()
        self.embedding = nn.EmbeddingBag(BUCKETS, EMBEDDING, mode="mean")
        self.convolutions = nn.ModuleList(
            nn.Conv1d(EMBEDDING if i == 0 else HIDDEN, HIDDEN, 3, padding=d, dilation=d) for i, d in enumerate(DILATIONS))
        self.intent = nn.Linear(HIDDEN, len(INTENTS))
        self.tags = nn.Linear(2 * HIDDEN, len(TAGS))
        self.dropout = nn.Dropout(0.2)

    def forward(self, grams, offsets, mask):
        batch, length = mask.shape
        flat = self.embedding(grams, offsets)
        x = torch.zeros(batch, length, EMBEDDING)
        x[mask] = flat
        x = self.dropout(x).transpose(1, 2)
        keep = mask.unsqueeze(1)
        for i, convolution in enumerate(self.convolutions):
            y = torch.relu(convolution(x)) * keep
            x = y if i == 0 else x + y
        pooled = x.masked_fill(~keep, float("-inf")).max(dim=2).values
        wide = torch.cat([x, pooled.unsqueeze(2).expand_as(x)], dim=1).transpose(1, 2)
        return self.intent(self.dropout(pooled)), self.tags(self.dropout(wide))


def batch(samples):
    length = max(len(words) for words, _, _ in samples)
    mask = torch.zeros(len(samples), length, dtype=torch.bool)
    tags = torch.full((len(samples), length), -100)
    grams, offsets = [], []
    for row, (words, labels, _) in enumerate(samples):
        mask[row, :len(words)] = True
        for column, word in enumerate(words):
            offsets.append(len(grams))
            grams += features(word)
            if labels:
                tags[row, column] = TAGS.index(labels[column])
    return torch.tensor(grams), torch.tensor(offsets), mask, tags


IOT = {"iot_hue_lightoff": "OFF", "iot_hue_lighton": "ON", "iot_hue_lightup": "INCREASE", "iot_hue_lightdim": "DECREASE",
       "iot_hue_lightchange": "SET", "iot_wemo_on": "ON", "iot_wemo_off": "OFF", "iot_cleaning": "ON", "iot_coffee": "ON",
       "audio_volume_up": "INCREASE", "audio_volume_down": "DECREASE"}
SLOTS = {"house_place": "LOCATION", "device_type": "TARGET", "color_type": "VALUE", "change_amount": "VALUE"}
DEVICE_WORDS = {"light", "lights", "lamp", "lamps", "volume", "speaker", "speakers", "socket", "sound", "brightness"}


def massive(path, partition):
    """Returns the sentences of one part of MASSIVE for which our intent is clear."""
    samples = []
    for line in open(path, encoding="utf-8"):
        row = json.loads(line)
        if row["partition"] != partition:
            continue
        name, text, annotated = row["intent"], row["utt"], row["annot_utt"]
        words, tags = [], []
        for slot, content, plain in re.findall(r"\[(\w+) : ([^\]]*)\]|([^\[\]]+)", annotated):
            for word in tokenize(content or plain):
                words.append(word)
                tags.append(SLOTS.get(slot) or ("TARGET" if word in DEVICE_WORDS else "ALL" if word == "all" else "O"))
        known = set(words)
        if name in IOT:
            intent = IOT[name]
            if "[time" in annotated or "[date" in annotated:
                intent = "OTHER"
            elif intent == "OFF" and not known & {"off", "out", "deactivate", "disable"} \
                    or intent == "ON" and ("TARGET" not in tags or not known & {"on", "start", "activate", "enable"}) \
                    or intent == "SET" and "VALUE" not in tags \
                    or intent in ("INCREASE", "DECREASE") and "TARGET" not in tags:
                continue
        elif name.startswith(("audio", "music_settings")) or name == "general_greet" and len(words) < 2 \
                or name.startswith("play") and "[" not in annotated \
                or name == "weather_query" and "temperature" in known and "[" not in annotated:
            continue
        else:
            intent = "OTHER"
        if words:
            samples.append((words[:MAX_WORDS], ["O"] * len(words[:MAX_WORDS]) if intent == "OTHER" else tags[:MAX_WORDS],
                            intent))
    return samples


def predict(model, text):
    words = tokenize(text)
    model.eval()
    with torch.no_grad():
        grams, offsets, mask, _ = batch([(words, None, None)])
        intent, tags = model(grams, offsets, mask)
    probabilities = intent[0].softmax(0)
    best = int(probabilities.argmax())
    return INTENTS[best], float(probabilities[best]), words, [TAGS[int(i)] for i in tags[0].argmax(1)]


def write(model, path):
    """Big endian: magic, sizes, names, then every tensor as float scale per row and int8 values."""
    with open(path, "wb") as file:
        file.write(b"OHCM" + struct.pack(">6i", 1, BUCKETS, EMBEDDING, HIDDEN, len(DILATIONS), MAX_WORDS))
        file.write(struct.pack(f">{len(DILATIONS)}i", *DILATIONS))
        for names in (INTENTS, TAGS):
            file.write(struct.pack(">i", len(names)))
            for name in names:
                file.write(struct.pack(">H", len(name)) + name.encode("ascii"))
        for tensor in model.state_dict().values():
            rows = tensor.reshape(tensor.shape[0], -1)
            for row in rows:
                scale = max(float(row.abs().max()) / 127, 1e-9)
                quantized = (row / scale).round().clamp(-127, 127).to(torch.int8)
                file.write(struct.pack(">f", scale) + quantized.numpy().tobytes())


def main():
    path, steps = sys.argv[1], int(sys.argv[3]) if len(sys.argv) > 3 else 6000
    random.seed(1)
    torch.manual_seed(1)
    recorded = massive(sys.argv[2], "train")
    model = CommandModel()
    optimizer = torch.optim.AdamW(model.parameters(), lr=3e-3, weight_decay=0.01)
    schedule = torch.optim.lr_scheduler.OneCycleLR(optimizer, 5e-3, total_steps=steps)
    criterion = nn.CrossEntropyLoss(label_smoothing=0.03)
    for step in range(steps):
        samples = random.sample(recorded, 32)
        while len(samples) < 128:
            words, labels, intent = sentence()
            split = [(token, label) for word, label in zip(words, labels) for token in tokenize(word)]
            if split:
                samples.append(([t for t, _ in split][:MAX_WORDS], [l for _, l in split][:MAX_WORDS], intent))
        grams, offsets, mask, tags = batch(samples)
        intents = torch.tensor([INTENTS.index(intent) for _, _, intent in samples])
        model.train()
        intent_logits, tag_logits = model(grams, offsets, mask)
        loss = criterion(intent_logits, intents) + criterion(tag_logits.reshape(-1, len(TAGS)), tags.reshape(-1))
        optimizer.zero_grad()
        loss.backward()
        optimizer.step()
        schedule.step()
        if step % 500 == 0 or step == steps - 1:
            accuracy = (intent_logits.argmax(1) == intents).float().mean()
            print(f"step {step} loss {loss:.3f} intent accuracy {accuracy:.3f}", flush=True)
    torch.save(model.state_dict(), path + ".pt")
    write(model, path)


if __name__ == "__main__":
    main()
