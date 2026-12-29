"""Checks a trained model against the hand-written sentences. Usage: python3 evaluate.py <model.pt> [file]"""

import sys
from pathlib import Path

import torch

from train import CommandModel, predict, tokenize


def spans(words, tags, wanted):
    return " ".join(word for word, tag in zip(words, tags) if tag == wanted)


def main():
    model = CommandModel()
    model.load_state_dict(torch.load(sys.argv[1]))
    path = Path(sys.argv[2]) if len(sys.argv) > 2 else Path(__file__).parent / "test-sentences.txt"
    total = intents = slots = commands = false_commands = others = 0
    for line in path.read_text().splitlines():
        if not line or line.startswith("#"):
            continue
        intent, target, location, value, text = [part.strip() for part in line.split("|")]
        found, confidence, words, tags = predict(model, text)
        total += 1
        intents += found == intent
        if intent == "OTHER":
            others += 1
            false_commands += found != "OTHER"
            good = found == intent
        else:
            commands += 1
            everything = target.startswith("+")
            good = found == intent and ("ALL" in tags) == everything
            names = {word for part in (target, location) for word in tokenize(part.replace("-", ""))}
            tagged = {word for word, tag in zip(words, tags) if tag in ("TARGET", "LOCATION")}
            # "kitchen light" may be one name or a room and a device; the interpreter handles both
            good &= {w.rstrip("s") for w in names} == {w.rstrip("s") for w in tagged}
            good &= spans(words, tags, "VALUE").split() == tokenize(value.replace("-", ""))
            slots += good
        if not good:
            tagged = " ".join(word if tag == "O" else f"{word}/{tag[0]}" for word, tag in zip(words, tags))
            print(f"{intent:9} -> {found:9} {confidence:.2f} {tagged}")
    print(f"intent {intents}/{total}, commands fully right {slots}/{commands}, "
          f"wrongly taken as a command {false_commands}/{others}")


if __name__ == "__main__":
    main()
