# Local Command Interpreter for openHAB

> **This is an experimental community add-on, not an official openHAB add-on.**
> It is for **openHAB 5.3** and understands **English only**.
> It switches real devices, so please start with a [dry run](#first-try).

It carries out simple spoken or typed commands with a small model that runs inside openHAB.
It needs no cloud service, no account and no graphics card, and sends nothing over the network.
Everything it does not completely understand is left to the next interpreter, for example Claude.
If that one is a cloud service, it gets those requests.

## What It Does

| Example                                     | What happens                                                     |
|---------------------------------------------|------------------------------------------------------------------|
| "Turn on the desk lamp"                     | It is switched at once.                                          |
| "Turn off the kitchen lights"               | Up to 15 lights of a room are switched at once.                  |
| "Turn off all lights"                       | It asks first, because they are in several rooms.                |
| "Turn on the ceiling light"                 | It asks first if several rooms have one.                         |
| "Set the living room heating to 21 degrees" | The setpoint is changed.                                         |
| "What's the temperature in the bedroom?"    | It answers at once.                                              |
| "Turn off the heating"                      | It asks first, as for other essential devices.                   |
| "Open the garage door"                      | It refuses, as for every door, lock and gate that it recognizes. |
| "Turn off the light in ten minutes"         | The next interpreter gets the request.                           |

Times, conditions, exceptions, several requests in one sentence and unknown words are always left to the next interpreter.

**It does not ask before it switches a single device or up to 15 lights of a room.**
It asks before switching several other devices, and before switching something on or off whose name has a word such as heating, boiler, freezer, server or alarm.
It recognizes doors, locks and gates by English words in names and labels and by their tags.
A garage opener that is only called "Portail" or "Relay 3" looks like any other switch.
So set everything that must not be switched by voice to [`READ_ONLY`](#which-items-it-may-use).

## Requirements

- openHAB 5.3. Older versions cannot ask a second interpreter.
- Items with clear English labels, and preferably the semantic model (locations, equipment and points).
  The add-on uses labels, names, synonyms, groups and tags, so nothing has to be trained for your home.
- Temperatures in degrees Celsius. It only sets values from 5 to 28 degrees and leaves others to the next interpreter.

For speech you also need speech recognition, speech output and a microphone, for example with the Whisper and Piper add-ons.
They are independent of this add-on.

## Installation

1. Download the JAR file and `SHA256SUMS.txt` from the [Releases page](https://github.com/ulijoergens/openhab-local-ai/releases) into the same folder and check the file:

   ```shell
   sha256sum -c SHA256SUMS.txt
   ```

1. Set everything that must not be switched by voice to [`READ_ONLY`](#which-items-it-may-use).
1. Copy the JAR file to the `addons` folder of openHAB (`/usr/share/openhab/addons` on Linux packages, `/openhab/addons` in Docker).
1. Turn on **Dry Run** in **Settings > Add-on Settings > Local Command Interpreter**.
1. In **Settings > System Settings > Voice**, set **Default Human Language Interpreters**. Their order matters: Local Command Interpreter first, another one second.

The second interpreter gets everything that this one passes on.
It can be [this preview of the Claude add-on](https://github.com/ulijoergens/openhab-addons/releases/tag/anthropic-v0.2.0-preview) or another one, such as Gemini.
Only Claude has been tested.
Without a second interpreter, openHAB answers that it did not understand.

### First Try

With **Dry Run** on, the add-on only writes to the log what it would do ("Dry run for ..."), and the next interpreter handles every request.
Your requests are in these log entries.
If they do not show up, enter this in the openHAB console:

```text
log:set INFO org.openhab.voice.localai
```

Turn **Dry Run** off when you are happy with the results.

### Going Back

Turn on **Dry Run**, or remove the add-on from the **Default Human Language Interpreters**.
To remove it completely, change the default interpreters first and then delete the JAR file.
It does not change your Items or other settings.

### Your Own Rules

A rule that uses only the first default interpreter never reaches the second one.
Use all of them, for example with `voiceManager.getDefaultHLIs()` and `withHLIs(...)` when you build a dialog.

## Which Items It May Use

The add-on follows openHAB's own permissions for voice.
An Item with this metadata is never switched, but can still be asked about:

```java
Switch Boiler "Boiler" { voiceSystem="" [ permission="READ_ONLY" ] }
```

Use `NO_ACCESS` to hide an Item completely.
Items without this metadata follow **Implicit Item Permission** in the voice settings.
A code can switch reserved lights even if they are `READ_ONLY`.

## Settings

| Setting         | Name             | Description                                                                                             | Default |
|-----------------|------------------|---------------------------------------------------------------------------------------------------------|---------|
| Dry Run         | `dryRun`         | Only log what would be done, and leave every request to the next interpreter.                           | `false` |
| Corrections     | `corrections`    | What speech recognition often gets wrong, as heard=meant, for example `haul light=hall light`.      |         |
| Codes           | `codes`          | Exact sentences that switch off all lights of a room, for example `kitchen dark=kitchen, house dark=*`. |         |
| Reserved Lights | `reservedLights` | Light Items, or groups they are in, that only codes may switch.                                         |         |

Separate several entries with commas.

Codes work without asking.
In a room with a light group, for example `Group:Switch Kitchen_Lights "Kitchen Lights"`, a code switches off the lights in the group and the reserved ones.
In a room without one it switches off all lights.
`*` decides this for every room on its own.
Lights that belong to no room (location) are only included if none of the lights is in a light group.
Lights that are `READ_ONLY` and not reserved stay as they are.
`*` means the whole house without the outdoor lights.
The sentence has to match exactly, so add what speech recognition mishears as further codes.

Reserved lights are meant for lights that motion sensors control.
Normal commands leave them out.

## Voice Satellites

`examples/voice-satellite.groovy` is an example rule for a microphone without a speaker of its own.
It keeps the microphone ready, speaks the answers on any audio sink, and listens again after an answer.
You do not need it to use the add-on.

It was written for one home-made ESPHome satellite and has not been tried with others.
The firmware is not included.
Your satellite needs:

- an audio source in openHAB
- a channel with its state (`IDLE`, `LISTENING`), linked to a String Item
- a switch in its firmware that starts listening without the wake word (`voice_assistant.start` in ESPHome), linked to a Switch Item

To set it up:

1. Install the Groovy Scripting add-on, and add-ons for speech recognition and speech output. Choose a default voice.
1. Create the two Items. The example calls them `Satellite_State` and `Satellite_Listen`.
1. Create a rule and add an inline script of the type Groovy. Paste the file into it.
1. Copy the triggers from the comment at the top of the file into the code view of the rule. Remove the ones for things that you do not have.
1. Adapt the settings at the top of the script, at least `SOURCE`, `SINK` and `BOARD`.
   The log says "microphone or speaker not found" if `SOURCE` or `SINK` is wrong or offline.

It uses all default interpreters, so it works with this add-on alone, with Claude alone, and with both.
If Claude takes a while, it says "I need to check."
"Hang on, I need to think." needs a status channel that the Claude preview 0.2.0 does not have, so leave out trigger 8 with that version.
The three short sounds are not included; without the files the rule plays none.

## Building It

Needs Java 21 and Maven.

```shell
mvn package
```

`DryRun` in the test sources shows the planned commands for an Item list saved from the REST API.
It has no connection to openHAB and does not know your permissions for voice, only read-only state descriptions.
Get the list from `/rest/items?metadata=synonyms`; `sentences.txt` has one sentence per line:

```shell
mvn test-compile dependency:build-classpath -Dmdep.outputFile=target/cp.txt
java -cp target/classes:target/test-classes:$(cat target/cp.txt) org.openhab.voice.localai.internal.DryRun items.json sentences.txt
```

## Training the Model

This is only needed to change what it understands, not for your own Items.
It needs Python with PyTorch and `en-US.jsonl` from [MASSIVE 1.1](https://github.com/alexa/massive), and takes about 3 minutes on four CPU cores.

```shell
cd training
python3 train.py command.model en-US.jsonl
python3 evaluate.py command.model.pt
python3 benchmark.py command.model.pt en-US.jsonl
```

Copy `command.model` to `src/main/resources` and update the word list with `python3 known_words.py ../src/main/resources/known-words.txt`.

The model (0.7 MB) recognizes the intent and which words name the device, the room and the value.
The search for the Items and all safety rules are ordinary code.
The prepared Item list is kept until Items, permissions, synonyms or settings change, and for 5 minutes at most.
On a Raspberry Pi 4 a command took about 0.02 seconds with 57 Items and 0.13 seconds with 3000.
The first command after a change took about 0.03 and 0.9 seconds.

## Problems and Ideas

Please open an [issue](https://github.com/ulijoergens/openhab-local-ai/issues) with the sentence, what happened, and what you expected.
Issues are public: do not post your whole Item list or log.
One or two Items with changed names are enough.

## License

Eclipse Public License 2.0, see `LICENSE`.

The model was trained on generated sentences and on the English training part of MASSIVE 1.1 (FitzGerald et al., Amazon, [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)).
