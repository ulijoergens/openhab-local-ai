"""Generates labelled English smart home sentences for the local command model.

Every sentence is a list of (word, tag) pairs and an intent. Device and room names are drawn from generic lists and
from random made-up words, so that the model learns the shape of a command and not the names of one house.
"""

import random

INTENTS = ["OTHER", "ON", "OFF", "SET", "INCREASE", "DECREASE", "OPEN", "CLOSE", "STOP", "LOCK", "UNLOCK", "PLAY",
           "PAUSE", "NEXT", "PREVIOUS", "QUERY"]
TAGS = ["O", "TARGET", "LOCATION", "VALUE", "ALL"]

LIGHTS = """light|lights|lamp|lamps|ceiling light|ceiling lights|floor lamp|reading lamp|bedside lamp|desk lamp|table lamp
|spots|spotlights|led strip|light strip|chandelier|wall light|wall lights|night light|main light|mirror light|star lights
|christmas lights|christmas tree|tree lights|fairy lights|garden lights|pendant|bulb|hue play|lamp left|left lamp
|right lamp|corner lamp|cabinet lights|counter light|stair lights|path lights|entrance light|porch light"""
SWITCHES = """fan|ceiling fan|tv|television|coffee machine|coffee maker|kettle|heater|plug|socket|outlet|printer|pump
|pool pump|dishwasher|washing machine|dryer|tumble dryer|air conditioning|ac|air conditioner|dehumidifier|humidifier
|heating|radiator|floor heating|towel rail|boiler|water heater|sprinkler|sprinklers|irrigation|vacuum|robot vacuum
|receiver|amplifier|amp|subwoofer|speaker|speakers|radio|playstation|computer|monitor|router|camera|siren|alarm
|aquarium|fountain|charger|wallbox|car charger|electric blanket|oven|extractor fan|ventilation|projector|wall plug
|smart plug|heat pump|night mode|party mode|away mode|guest mode|holiday mode|vacation mode|do not disturb"""
COVERS = """blind|blinds|shutter|shutters|roller shutter|roller shutters|curtain|curtains|shade|shades|awning|awnings
|sunshade|venetian blinds|left blind|right blind|roof window|skylight|window|windows|screen|projector screen"""
ACCESS = """door|front door|back door|garage door|garage|gate|garden gate|driveway gate|main door|side door|door lock
|front door lock|lock|car|cellar door|entrance|entrance door"""
CLIMATE = """temperature|thermostat|heating|radiator|air conditioning|ac|setpoint|target temperature|room temperature
|floor heating|heater|water temperature"""
MEDIA = """music|tv|radio|speaker|speakers|sonos|soundbar|television|song|track|playback|movie|receiver|amp|record player"""
SENSORS = """temperature|humidity|power consumption|energy consumption|air quality|co2 level|co2|battery|battery level
|pressure|wind speed|solar production|solar power|water level|tank level|charge level|state of charge|outside temperature
|water temperature|brightness|noise level|pool temperature|fuel level|range|pollen level|rain|setpoint|uv index"""
ROOMS = """kitchen|living room|bedroom|bathroom|hall|hallway|office|study|garage|garden|terrace|patio|balcony|basement
|cellar|attic|dining room|guest room|kids room|children's room|nursery|laundry room|laundry|corridor|entrance|porch
|stairs|staircase|master bedroom|master bath|shower|toilet|wc|guest bathroom|workshop|shed|pool house|pool|lab|boost
|library|gym|sauna|loft|family room|playroom|pantry|utility room|wardrobe|dressing room|driveway|carport|yard|backyard
|front yard|conservatory|winter garden|salon|cuisine|chambre|lounge|den|media room|home cinema|boiler room|server room
|ground floor|first floor|second floor|top floor|house|anna's room|tom's room|emma's bedroom|dad's office|technical room"""
UNPREPOSED = "upstairs|downstairs|outside|here|in here|outdoors|inside"
COLORS = """red|green|blue|yellow|orange|purple|violet|pink|white|warm white|cold white|cool white|turquoise|cyan|magenta
|warmer white|daylight|soft white|amber|lime"""
NUMBERS = """five|ten|fifteen|twenty|twenty five|thirty|forty|fifty|sixty|seventy|seventy five|eighty|ninety|one hundred
|a hundred|twelve|eighteen|nineteen|twenty one|twenty two|twenty three|one|two|three|zero|twenty one point five"""


def words(text):
    return [entry.strip() for entry in text.replace("\n", "").split("|")]


LIGHTS, SWITCHES, COVERS, ACCESS, CLIMATE, MEDIA, SENSORS, ROOMS, UNPREPOSED, COLORS, NUMBERS = map(
    words, (LIGHTS, SWITCHES, COVERS, ACCESS, CLIMATE, MEDIA, SENSORS, ROOMS, UNPREPOSED, COLORS, NUMBERS))

PREFIXES = ["", "", "", "", "", "", "", "please", "can you", "could you", "could you please", "can you please",
            "would you", "hey", "ok", "okay", "hey openhab", "i want you to", "i'd like you to", "claude", "hey claude",
            "would you mind", "do you mind", "now", "and", "so", "alright", "um", "just", "go ahead and", "you can", "will you", "let's", "nabu"]
SUFFIXES = ["", "", "", "", "", "", "", "", "please", "now", "for me", "thanks", "thank you", "right now", "again",
            "for me please", "will you", "would you", "too", "for the {N}", "for my {N}", "it's going to rain", "it's late",
            "i'm going to bed", "it's getting dark", "a little", "a bit", "immediately", "when you can", "if you can"]

# {T} target, {L} location with preposition, {V} value; "!" before a word marks a quantifier
ON = ["turn on {T} {L}", "turn {T} on {L}", "switch on {T} {L}", "switch {T} on {L}", "turn {T} {L} on", "{T} on",
      "{T} {L} on", "switch {T} {L} on", "put {T} on {L}", "put on {T} {L}", "activate {T} {L}", "enable {T} {L}",
      "start {T} {L}", "power on {T} {L}", "light up {R}", "i need {T} on {L}", "get {T} on {L}", "fire up {T} {L}",
      "make sure {T} is on {L}", "on with {T} {L}", "{L} turn on {T}", "{L} {T} on", "i want {T} on {L}",
      "let there be light {L}", "turning on {T} {L}", "turning {T} on {L}", "switching on {T} {L}", "{T} {L} should be on",
      "get {T} going {L}", "get {T} running {L}", "bring {T} {L} on", "i need light {L}", "i need some light {L}"]
OFF = ["turn off {T} {L}", "turn {T} off {L}", "switch off {T} {L}", "switch {T} off {L}", "turn {T} {L} off",
       "{T} off", "{T} {L} off", "switch {T} {L} off", "put {T} off {L}", "deactivate {T} {L}", "disable {T} {L}",
       "power off {T} {L}", "shut off {T} {L}", "shut {T} off {L}", "kill {T} {L}", "put out {T} {L}", "cut {T} {L}",
       "power down {T} {L}", "make sure {T} is off {L}", "lights out {L}", "turning off {T} {L}", "turning {T} off {L}", "switching off {T} {L}", "{T} {L} should be off",
       "turn of {T} {L}", "switch of {T} {L}", "i don't need {T} {L} anymore",
       "off with {T} {L}", "{L} turn off {T}", "{L} {T} off", "i want {T} off {L}", "shut down {T} {L}"]
SET = ["set {T} {L} to {V}", "set {T} to {V} {L}", "change {T} {L} to {V}", "change {T} to {V} {L}", "put {T} {L} to {V}",
       "put {T} at {V} {L}", "make {T} {L} {V}", "turn {T} {L} to {V}", "{T} {L} to {V}", "{T} {V}", "{T} {L} {V}",
       "adjust {T} {L} to {V}", "bring {T} {L} to {V}", "i want {T} {L} at {V}", "i want {T} {V} {L}", "{T} to {V}",
       "turn {T} {V} {L}", "set {T} {L} at {V}", "switch {T} to {V} {L}", "make it {V} {L}", "set it to {V} {L}"]
SET_LIGHT = ["dim {T} {L} to {V}", "dim {T} to {V} {L}", "brighten {T} {L} to {V}", "turn on {T} {L} at {V}",
             "turn {T} up to {V} {L}", "turn {T} down to {V} {L}", "color {T} {V} {L}", "light {T} to {V}",
             "set the brightness of {T} {L} to {V}", "set the color of {T} {L} to {V}", "set {T} brightness to {V}",
             "raise {T} to {V}", "lower {T} to {V}", "reduce {T} {L} to {V}"]
SET_COVER = ["open {T} {L} to {V}", "close {T} {L} to {V}", "lower {T} {L} to {V}", "raise {T} to {V} {L}",
             "move {T} {L} to {V}"]
SET_CLIMATE = ["heat {R} to {V}", "warm {R} to {V}", "raise {T} {L} to {V}", "lower {T} {L} to {V}", "heat {T} to {V}",
               "increase {T} {L} to {V}", "turn {T} {L} up to {V}", "turn {T} {L} down to {V}", "cool {R} to {V}",
               "set {R} to {V}", "reduce {T} {L} to {V}", "decrease {T} {L} to {V}"]
INCREASE = ["turn up {T} {L}", "turn {T} up {L}", "increase {T} {L}", "raise {T} {L}", "increase {T} {L} by {V}",
            "turn {T} {L} up", "turn up {T} {L} by {V}", "{T} up {L}", "more {T} {L}", "crank up {T} {L}", "{T} {L} louder", "make {T} louder {L}", "{T} {L} up please", "turn {T} up by {V} {L}",
            "turn {T} up a bit {L}", "raise {T} {L} by {V}", "bump up {T} {L}", "turn {T} up a little {L}"]
INCREASE_LIGHT = ["brighten {T} {L}", "make {T} {L} brighter", "make {T} brighter {L}", "{T} {L} brighter",
                  "brighten up {R}", "make it brighter {L}", "a bit brighter {L}", "it's too dark {L}", "it is way too dark {L}", "it's so dark {L}",
                  "more light {L}", "brighter {T} {L}", "make {T} a bit brighter {L}", "i can't see anything {L}"]
INCREASE_CLIMATE = ["make it warmer {L}", "it's too cold {L}", "it is too cold {L}", "it's way too cold {L}", "it is really cold {L}", "warmer {L}", "it's cold {L}", "make {R} warmer",
                    "i'm cold", "a bit warmer {L}", "warm up {R}", "it's freezing {L}"]
DECREASE = ["turn down {T} {L}", "turn {T} down {L}", "decrease {T} {L}", "reduce {T} {L}", "decrease {T} {L} by {V}",
            "turn {T} {L} down", "turn down {T} {L} by {V}", "{T} down {L}", "less {T} {L}", "make {T} quieter {L}", "{T} {L} quieter", "turn {T} down by {V} {L}",
            "turn {T} down a bit {L}", "reduce {T} {L} by {V}", "lower {T} {L} by {V}", "turn {T} down a little {L}"]
DECREASE_LIGHT = ["dim {T} {L}", "make {T} {L} darker", "make {T} darker {L}", "{T} {L} darker", "dim {R}",
                  "make it darker {L}", "a bit darker {L}", "it's too bright {L}", "it is way too bright {L}", "less light {L}", "dim down {T} {L}",
                  "make {T} dimmer {L}", "dim {T} a little {L}", "dim {T} a bit"]
DECREASE_CLIMATE = ["make it cooler {L}", "it's too hot {L}", "it is too hot {L}", "it's way too hot {L}", "it is far too warm {L}", "cooler {L}", "it's too warm {L}", "make {R} cooler",
                    "i'm hot", "a bit cooler {L}", "make it colder {L}", "cool down {R}"]
OPEN = ["open {T} {L}", "open up {T} {L}", "raise {T} {L}", "roll up {T} {L}", "pull up {T} {L}", "{T} {L} up", "{T} open",
        "move {T} {L} up", "lift {T} {L}", "put {T} up {L}", "open {T} {L} fully", "draw back {T} {L}", "roll {T} up {L}",
        "{T} up", "extend {T} {L}"]
OPEN_ACCESS = ["open {T}", "open up {T}", "{T} open", "open {T} {L}", "let me in", "open up", "open sesame",
               "let them in {L}", "buzz them in"]
CLOSE = ["close {T} {L}", "shut {T} {L}", "lower {T} {L}", "roll down {T} {L}", "pull down {T} {L}", "{T} {L} down",
         "{T} closed", "move {T} {L} down", "close {T} {L} completely", "draw {T} {L}", "put {T} down {L}", "{T} down",
         "roll {T} down {L}", "bring down {T} {L}", "retract {T} {L}", "{T} close"]
STOP = ["stop {T} {L}", "stop {T} moving {L}", "halt {T} {L}", "stop", "hold {T} {L}", "{T} stop", "stop moving {T}",
        "stop it", "freeze {T}"]
LOCK = ["lock {T} {L}", "lock up {T} {L}", "{T} lock", "make sure {T} is locked", "bolt {T}", "lock up"]
UNLOCK = ["unlock {T} {L}", "{T} unlock", "unbolt {T}", "release {T}", "unlock", "undo {T}", "disarm {T}"]
PLAY = ["play {T} {L}", "resume {T} {L}", "continue {T} {L}", "start {T} {L}", "resume", "keep playing {L}",
        "play some {T} {L}", "put some {T} on {L}", "play", "start playing {L}", "unpause {T} {L}"]
PAUSE = ["pause {T} {L}", "pause", "stop {T} {L}", "hold {T} {L}", "stop playing {T} {L}", "stop playing {L}",
         "pause playback {L}", "silence {T} {L}"]
NEXT = ["next {T} {L}", "skip {T} {L}", "skip this {T}", "next", "play the next {T} {L}", "skip to the next {T}",
        "skip", "jump to the next {T}"]
PREVIOUS = ["previous {T} {L}", "play the previous {T} {L}", "go back to the last {T}", "previous", "last {T} {L}",
            "go back one {T}", "play the last {T} again"]
QUERY = ["what is {T} {L}", "what's {T} {L}", "how high is {T} {L}", "tell me {T} {L}", "is {T} on {L}", "is {T} {L} on",
         "is {T} {L} off", "is {T} open {L}", "is {T} {L} closed", "are {T} on {L}", "are {T} {L} open", "is {T} locked",
         "are {T} {L} closed", "how warm is it {L}", "how cold is it {L}", "what's {L} {T}", "check {T} {L}",
         "did i leave {T} on {L}", "is {T} running", "what does {T} say {L}", "give me {T} {L}", "how much is {T}",
         "how is {T} {L}", "is {T} still on {L}", "is {T} still open", "what is the status of {T} {L}", "{T} {L}",
         "do you know {T} {L}", "read {T} {L}", "how hot is it {L}", "status of {T}", "how full is {T}"]

# Requests that need more than one direct command go to the next interpreter
OTHER = """what time is it|turn {T} off at {V} pm|turn off {T} {L} at {V} am|turn {T} on at {V} o'clock|close {T} at {V}
|{T} {L} was on all night|{T} was still on yesterday|{T} {L} were off this morning|the lights were on the whole day
|she opened {T} and went to {L}|he closed {T} and left|i closed {T} already|they turned on {T} {L}|we painted {T} {N}
|how long does {T} take|how long does {T} run|how often does {T} run|how does {T} work|how old is {T}|is {T} broken
|order more {N}|buy more {N}|get me some {N}|more {N} please|play the new album by {N}|play the album {N}
|only {T}|just {T} {L}|{T} please|no {T}|do you want to {N} like this|do you like {T}|i like {T} {L}|come {N}|{N} from {N}
|thank you very much|thanks a lot|thank you so much|that's all|all right|all good|all done|what's the weather like today|what is the weather tomorrow|tell me a joke|who are you
|what can you do|how are you|good morning|good night|thank you|hello|set a timer for {V}|remind me to {N} at {V}
|turn off {T} in {V} minutes|turn on {T} {L} at {V} o'clock|turn {T} on in half an hour|turn off {T} after {V} minutes
|turn off {T} {L} when i leave|if it rains close {T}|turn on {T} when the sun sets|turn {T} on at sunset
|every morning open {T}|turn off all lights except {T}|turn off everything but {T}|close all {T} except {L}
|turn everything off except {T} {L}|which lights are on|what lights are on {L}|which windows are open
|are any windows open|is anything still on|how many lights are on|how many {T} are open|what's still on {L}
|when did {T} open|when was {T} last on|how long has {T} been on|what was {T} {L} yesterday|how much energy did we use today
|show me the history of {T}|why is {T} on|why is it so cold {L}|why did {T} turn on|who turned on {T}
|what happened {L} last night|compare {T} {L} with yesterday|is it cheaper to charge now|order a pizza|call {N}
|send a message to {N}|what's on my calendar|add milk to the shopping list|play some jazz {L}|play {N} {L}
|play my favorite playlist {L}|turn off {T} and tell me a joke|turn on {T} and close {T}|turn off {T} and turn on {T}
|dim {T} and close {T} {L}|set the scene for a movie|make it cozy {L}|i'm leaving|i'm home|we are going to bed
|good night turn everything off|start the evening scene|what do you think|never mind|forget it|cancel|cancel that
|undo that|do that again|do the same {L}|and {L}|what about {L}|not that one|the other one|no i meant {T}|yes|no|yeah
|explain how {T} works|how do i reset {T}|is {T} {L} usually on|what was the highest temperature this week
|average temperature {L} today|turn {T} on for {V} minutes|turn on {T} for an hour|leave {T} on until {V}|{N} {N}
|{N} {N} {N}|{N} is {N}|i was talking to {N}|did you see the {N}|so then i said {N}|the {N} was really {N}
|we should {N} tomorrow|what's for dinner|where is {N}|is {N} at home|who is at home|don't turn off {T}|don't open {T}
|do not turn on {T} {L}|keep {T} on|leave {T} off|leave {T} as it is|never open {T}|when is sunset|translate {N} to french
|how far is {N}|what is {V} plus {V}|what is the capital of {N}|make {T} blink|make {T} flash red|are we out of {N}
|when will the {T} be done|is the washing finished|how long until {T} is finished|thanks for watching|you|bye
|give me a summary of the house|turn on the first {T} and then the second one|let me know when {T} opens
|tell me if {T} is open at {V}|as soon as it gets dark turn on {T}|turn {T} on tomorrow|at {V} turn off {T}
|wake me up at {V}|in {V} minutes turn off {T} {L}|remember that i like {N}|the light in the painting is lovely
|i turned on the light already|he said turn off the light|it's nice {L}|the kitchen looks great|search the web for {N}"""
OTHER = words(OTHER)
NOUNS = """anna|tom|dinner|homework|bank|garden|paris|london|trash|milk|bread|football|movie|book|water|music|beatles|mozart
|coffee|train|school|holiday|meeting|car|dentist|laundry|weather|story|birthday|mother|chicken|table|dog|cat|radio|news
|berlin|geneva|work|game|phone|lunch|party|friend|jacket|kids|painting|walk|wonderful|terrible|interesting|quiet"""
NOUNS = words(NOUNS)

SYLLABLES = "ba be bi bo da de di do fa fi ga go ka ki ko la le li lo ma me mi mo na ne ni no pa pe pi ra re ri ro sa se " \
            "si so ta te ti to va ve vi vo za zo ber ter mel son der lin ton mar vil rin sen tel".split()

HOMOPHONES = {"off": ["of", "off", "of"], "hall": ["whole", "all", "haul", "hole"], "lights": ["light's", "lites", "likes"],
              "light": ["lite", "like", "right"], "lamp": ["lump", "lamb", "land"], "blinds": ["blind", "blends", "lines"],
              "to": ["two", "too"], "set": ["said", "sat"], "dim": ["them", "deem", "tim"], "close": ["clothes", "closed"],
              "heating": ["eating", "heeding"], "office": ["officer"], "study": ["steady"], "turn": ["torn", "term", "turned"],
              "switch": ["which", "swift"], "shutters": ["shudders", "shatters"], "bedroom": ["bed room", "bathroom"],
              "four": ["for"], "salon": ["saloon", "salmon"], "in": ["and", "on"], "on": ["and", "in"], "the": ["a", "that"],
              "lounge": ["launch"], "play": ["played"], "stairs": ["stares"], "fan": ["van"], "tv": ["t v"]}


def pseudo_word():
    return "".join(random.choice(SYLLABLES) for _ in range(random.randint(2, 3)))


def device(names):
    name = random.choice(names)
    roll = random.random()
    if roll < 0.08:
        name = pseudo_word()
    elif roll < 0.2:
        name = pseudo_word() + " " + name
    elif roll < 0.4:
        name = random.choice(ROOMS) + " " + name
    elif roll < 0.45:
        name = random.choice(["left", "right", "big", "small", "old", "new", "second", "front", "back", "upper"]) + " " + name
    elif roll < 0.48:
        name = name + " " + random.choice(["one", "two", "three", "1", "2", "3", "left", "right"])
    return name


def tag(text, label):
    return [(word, label) for word in text.split()]


def target(names):
    roll = random.random()
    phrase = []
    if roll < 0.12:
        phrase = tag(random.choice(["all the", "all", "all of the", "every"]), "O")
        phrase = [(word, "ALL" if word in ("all", "every") else "O") for word, _ in phrase]
    elif roll < 0.75:
        phrase = tag(random.choice(["the", "the", "the", "the", "my", "our", "this", "that"]), "O")
    if roll > 0.985:
        return [(random.choice(["everything", "it"]), "ALL")] if random.random() < 0.6 else [("it", "O")]
    phrase += tag(device(names), "TARGET")
    if random.random() < 0.06:
        phrase += [("and", "O")] + (tag("the", "O") if random.random() < 0.7 else []) + tag(device(names), "TARGET")
    return phrase


def room():
    return pseudo_word() if random.random() < 0.08 else random.choice(ROOMS)


def location(always=False):
    if not always and random.random() < 0.5:
        return []
    if random.random() < 0.18:
        return tag(random.choice(UNPREPOSED), "LOCATION")
    preposition = random.choice(["in the", "in the", "in the", "in the", "in", "on the", "of the", "at the", "in my", "from the"])
    phrase = tag(preposition, "O") + tag(room(), "LOCATION")
    if random.random() < 0.03:
        phrase += tag("and the", "O") + tag(room(), "LOCATION")
    return phrase


def number(low, high):
    return random.choice(NUMBERS) if random.random() < 0.35 else str(random.randint(low, high))


def value(kind):
    if kind == "light":
        roll = random.random()
        if roll < 0.35:
            return random.choice(COLORS)
        if roll < 0.45:
            return random.choice(["half", "full", "maximum", "minimum", "max", "full brightness", "half brightness"])
        return number(1, 100) + random.choice([" percent", " percent", " percent", ""])
    if kind == "cover":
        return random.choice(["half", "halfway"]) if random.random() < 0.2 else number(1, 100) + random.choice(
            [" percent", " percent", ""])
    if kind == "climate":
        degrees = str(random.randint(15, 28)) + random.choice(["", "", ".5"]) if random.random() < 0.6 else number(15, 28)
        return degrees + random.choice([" degrees", " degrees", "", " degrees celsius"])
    return number(1, 100) + random.choice([" percent", ""])


def fill(template, names, kind):
    pairs = []
    for word in template.split():
        if word == "{T}":
            pairs += target(names)
        elif word == "{L}":
            pairs += location()
        elif word == "{R}":
            pairs += [("the", "O")] * (random.random() < 0.8) + tag(room(), "LOCATION")
        elif word == "{V}":
            pairs += tag(value(kind), "VALUE")
        elif word == "{N}":
            pairs += tag(random.choice(NOUNS) if random.random() < 0.8 else pseudo_word(), "O")
        else:
            pairs.append((word, "TARGET" if template.startswith(("lights out", "let there be light", "i need light",
                          "i need some light")) and word in ("light", "lights") else "O"))
    if template in ("light {T} to {V}",):
        pairs[0] = (pairs[0][0], "O")
    return pairs


COMMANDS = {
    "ON": [(ON, LIGHTS + SWITCHES + MEDIA, "light", 8)],
    "OFF": [(OFF, LIGHTS + SWITCHES + MEDIA, "light", 8)],
    "SET": [(SET + SET_LIGHT, LIGHTS, "light", 5), (SET + SET_COVER, COVERS, "cover", 2),
            (SET + SET_CLIMATE, CLIMATE, "climate", 4), (SET, ["volume", "speed", "level", "brightness"] + MEDIA, "level", 2)],
    "INCREASE": [(INCREASE, ["volume", "brightness", "speed"] + MEDIA + CLIMATE + LIGHTS, "level", 2),
                 (INCREASE_LIGHT, LIGHTS, "light", 1), (INCREASE_CLIMATE, CLIMATE, "climate", 1)],
    "DECREASE": [(DECREASE, ["volume", "brightness", "speed"] + MEDIA + CLIMATE + LIGHTS, "level", 2),
                 (DECREASE_LIGHT, LIGHTS, "light", 1), (DECREASE_CLIMATE, CLIMATE, "climate", 1)],
    "OPEN": [(OPEN, COVERS, "cover", 3), (OPEN_ACCESS, ACCESS, "cover", 1.5)],
    "CLOSE": [(CLOSE, COVERS + ACCESS, "cover", 4)],
    "STOP": [(STOP, COVERS + ["vacuum", "robot vacuum", "pump", "irrigation"], "cover", 1.5)],
    "LOCK": [(LOCK, ACCESS, "cover", 1)],
    "UNLOCK": [(UNLOCK, ACCESS, "cover", 1)],
    "PLAY": [(PLAY, MEDIA, "level", 1)],
    "PAUSE": [(PAUSE, MEDIA, "level", 1)],
    "NEXT": [(NEXT, ["song", "track", "title", "station", "chapter"], "level", 0.7)],
    "PREVIOUS": [(PREVIOUS, ["song", "track", "title", "station", "chapter"], "level", 0.7)],
    "QUERY": [(QUERY, SENSORS * 2 + LIGHTS + SWITCHES + COVERS + ACCESS, "level", 6)],
    "OTHER": [(OTHER, LIGHTS + SWITCHES + COVERS + ACCESS, "climate", 12)],
}
CHOICES = [(intent, *entry) for intent, entries in COMMANDS.items() for entry in entries]
WEIGHTS = [choice[4] for choice in CHOICES]


def misspell(word):
    position = random.randrange(len(word))
    roll = random.random()
    if roll < 0.4:
        return word[:position] + word[position + 1:]
    letter = random.choice("abcdefghijklmnoprstuvwyz")
    return word[:position] + letter + word[position + (roll < 0.75):]


def distort(pairs, intent):
    """Imitates speech recognition errors that leave the sentence understandable."""
    result = []
    for word, label in pairs:
        roll = random.random()
        if roll < 0.04 and word in HOMOPHONES and not (word in ("on", "off") and intent in ("QUERY", "OTHER")):
            result += tag(random.choice(HOMOPHONES[word]), label)
        elif roll < 0.055 and len(word) > 3 and word.isalpha():
            result.append((misspell(word), label))
        elif roll < 0.1 and word in ("the", "a", "please", "in", "my"):
            continue
        else:
            result.append((word, label))
    return result


def sentence():
    """Returns the words, their tags and the intent of one random sentence."""
    intent, templates, names, kind, _ = random.choices(CHOICES, WEIGHTS)[0]
    pairs = fill(random.choice(templates), names, kind)
    if intent == "OTHER":
        pairs = [(word, "O") for word, _ in pairs]
    ending = random.choice(SUFFIXES) if random.random() < 0.7 else ""
    if intent in ("INCREASE", "DECREASE", "OTHER", "QUERY") or "{N}" not in ending:
        ending = ending if "{" not in ending else ""
    pairs = tag(random.choice(PREFIXES), "O") + pairs + fill(ending, names, kind)
    pairs = distort(pairs, intent) or pairs
    return [word for word, _ in pairs], [label for _, label in pairs], intent


if __name__ == "__main__":
    for _ in range(40):
        tokens, labels, name = sentence()
        print(name, " ".join(word if label == "O" else f"{word}/{label[0]}" for word, label in zip(tokens, labels)))
