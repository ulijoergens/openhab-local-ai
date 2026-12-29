"""Measures a trained model on the test part of MASSIVE 1.1. Usage: python3 benchmark.py <model.pt> <en-US.jsonl>"""

import sys
from collections import Counter

import torch

from train import CommandModel, massive, predict


def main():
    model = CommandModel()
    model.load_state_dict(torch.load(sys.argv[1]))
    samples = massive(sys.argv[2], "test")
    results = [(intent, *predict(model, " ".join(words))[:2]) for words, _, intent in samples]
    commands = [result for result in results if result[0] != "OTHER"]
    others = [result for result in results if result[0] == "OTHER"]
    for threshold in (0.0, 0.6, 0.8, 0.9):
        right = sum(found == intent and sure >= threshold for intent, found, sure in commands)
        wrong = sum(found not in (intent, "OTHER") and sure >= threshold for intent, found, sure in commands)
        taken = Counter(found for _, found, sure in others if found != "OTHER" and sure >= threshold)
        print(f"threshold {threshold}: commands right {right}/{len(commands)}, wrong command {wrong}, passed on "
              f"{len(commands) - right - wrong}; other requests taken as a command {sum(taken.values())}/{len(others)} "
              f"{dict(taken)}")


if __name__ == "__main__":
    main()
