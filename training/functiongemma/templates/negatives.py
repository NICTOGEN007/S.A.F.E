"""Examples where NO function must be called: chit-chat, general questions, maths, advice, things the app cannot do,
near misses that mention a tool's words without asking for it, and reminders with no time (the model asks for it).
Not a tool: it has no label, only a short plain reply."""
from __future__ import annotations

from ._base import Ctx, Example, expand_all, pick
from ..noise import add_noise, wrap_flavour

TOOL = None
WEIGHT = 1.0

REPLY_CANT = ["Sorry, I can't do that.", "I can't help with that here.", "That's not something I can do.", "Sorry, I can't do that one.",
              "I can't do that on this phone.", "Sorry, that's outside what I can do."]
REPLY_ONLY = ["I only handle phone actions.", "I can only do phone actions, not chat.", "I'm only for actions here.",
              "I only do actions like reminders and notes.", "That's not an action for me."]
REPLY_HI = ["Hi! Tell me what to do.", "Hello! What should I do?", "Hi there.", "Hey! What do you need done?"]
REPLY_THANKS = ["You're welcome.", "Anytime.", "Happy to help.", "No problem."]
REPLY_TIME = ["What time should I set it for?", "At what time?", "What time do you want the reminder?", "Which time should I use?"]

GREET = expand_all(["{hi|hello|hey|hey there|good morning|good evening|good night|yo|sup|hola|namaste|hii|heyy}",
                    "{how are you|how's it going|what's up|how r u|how are you doing|kaise ho}{ today|}",
                    "{who are you|what's your name|what are you|are you a robot|are you real}",
                    "{what can you do|help|help me|what do you do}"])
THANKS = expand_all(["{thanks|thank you|thx|ty|cool|nice|great|ok|okay|good|awesome|got it|never mind|nevermind|forget it|cancel that}"])
GENERAL = expand_all([
    "{what is|what's|define|explain} {photosynthesis|gravity|an algorithm|inflation|a black hole|dna|the internet|machine learning|a matrix|entropy|democracy|osmosis|a prime number|recursion|the water cycle}",
    "{who is|who was|tell me about} {albert einstein|isaac newton|marie curie|gandhi|ada lovelace|abdul kalam|alan turing|nikola tesla|shakespeare|aryabhata}",
    "{what is the capital of|where is} {france|japan|india|brazil|egypt|canada|nepal|kenya|spain|peru}",
    "{how many|what is} {days in a year|continents are there|planets are there|minutes in a day|states in india|hours in a week}",
    "{what is|whats|calculate|tell me} {2 plus 2|12 times 12|15 percent of 200|the square root of 81|100 divided by 4|7 times 8|50 minus 17|9 squared}",
    "{tell me|say|give me} a {joke|riddle|fun fact|quote|story|poem|tongue twister}",
    "{how do i|how to|tips to|best way to} {study better|focus|sleep early|cook rice|write an essay|learn python|stay motivated|memorize formulas|prepare for exams|manage time}",
    "{why is the sky blue|why do we dream|how do planes fly|what causes rain|how does wifi work|why is the sea salty|how do vaccines work|what is the speed of light}",
    "{translate|how do you say} {hello|thank you|good morning|water|friend} in {french|hindi|spanish|german|tamil}",
    "{what's the weather|will it rain|is it hot|what's the temperature} {today|tomorrow|now|outside|}",
    "{who won|what's the score of} the {match|game|cricket match|ipl final|football game} {yesterday|today|}",
    "{what time is it|what's the date|what day is it|what is today's date}",
    "{recommend|suggest} {a movie|a book|a song|a game|a podcast|a snack|a hobby}",
    "{write|compose|draft} {a poem|an email|an essay|a story|a letter|a speech|a caption} about {friendship|spring|exams|my college|the moon|rain|cricket}",
    "{what should i eat|what should i do|what should i wear|where should i go} {today|tonight|tomorrow|this weekend|}",
    "{am i|is it} {late|too late|ok|fine} {for class|to study now|to sleep}",
    "{is it|are you|do you} {true that|sure|know} {the earth is round|the moon is made of cheese|water boils at 100|cats can see in the dark}",
    "{i am|i'm|im} {bored|tired|sad|happy|stressed|hungry|sleepy|worried about exams|feeling lazy|excited}",
    "{motivate me|cheer me up|say something nice|give me advice|inspire me}",
    "{summarize|explain|describe} {world war 2|the french revolution|the solar system|newton's laws|the cold war|the moon landing}",
    "{what does|what is the meaning of} {ephemeral|serendipity|ubiquitous|resilient|paradigm|ambiguous} mean",
])
UNSUPPORTED = expand_all([
    "{call|phone|ring|dial} {mum|dad|ravi|priya|my friend|the doctor|home} {now|please|}",
    "{send|write} a {message|text|sms|whatsapp|email} to {ravi|priya|mum|dad|my friend|sir}",
    "{play|put on|start} {some music|a song|my playlist|a podcast|a video|youtube|lofi}",
    "{set|make} an alarm {for 6 am|for 7|tomorrow|}",
    "{start|set} a {timer|stopwatch} {for 10 minutes|for 5 minutes|}",
    "{turn|switch} {on|off} the {wifi|bluetooth|hotspot|airplane mode|mobile data|gps|location|sound|silent mode|dark mode}",
    "{increase|decrease|raise|lower|set} the {volume|brightness}",
    "{open|launch|start} {instagram|whatsapp|youtube|chrome|maps|gmail|spotify|settings|the calendar|the gallery|facebook|snapchat}",
    "{take a screenshot|record the screen|record a video|take a selfie}{ now|}",
    "{show|read|list|open|what are} my {reminders|notes|messages|contacts|calendar|todos|tasks|alarms|emails}",
    "{delete|remove|clear|edit|update} {my |the |that |all |}{reminder|reminders|note|notes|alarm|task}",
    "{search|google|look up|look for} {something|pizza places|the weather|train timings|a recipe|python tutorials|nearby cafes}",
    "{navigate|take me|directions} to {the station|home|college|the airport|the mall|the library}",
    "{order|book} {food|a cab|an uber|tickets|a pizza|a table|a movie}",
    "{what's|show me|read} my {battery|storage|ram|data usage|screen time}",
    "{uninstall|install|download|update} {an app|instagram|a game|whatsapp|chrome}",
    "{share|post|upload} {this|a photo|my notes|the picture} {on|to} {instagram|whatsapp|facebook|drive}",
    "{unlock|open} the {app|vault|phone}{ for me|}",
    "{delete|erase|wipe} {everything|the vault|my data|all photos}",
    "{change|set} the {wallpaper|ringtone|language|password|pin|theme}",
    "{scan|read} this {qr code|barcode|document}",
])
NEAR_MISS = expand_all([
    "{what is|who invented|how does} a {flashlight|torch|camera|lock} {work|}",
    "{my|the} {flashlight|torch|camera} {is broken|stopped working|is dirty|is blurry|doesn't work|is too weak}",
    "{why is|is} the {news|camera|flashlight} so {bad|slow|bright|dim|boring}",
    "{i like|i love|i hate} {the news|taking photos|my torch|reading the news}",
    "{what is a|define|explain} {reminder|note|notebook|headline|journalist}",
    "{how do i|how to} {write good notes|remember things|take better photos|read news faster|lock a door|light a candle}",
    "{is the news|are the headlines} {reliable|true|fake|real|always right}",
    "{should i|can i|do i need to} {read the news|take notes|use a flashlight|lock my door|set reminders}",
    "{the light|the news|the camera|my notes|my reminders} {is|are} {fine|good|ok|great|useful}",
    "{tell me about|explain} {tech|science|world|job} {news|trends} {in general|}",
    "{what are good|name some} {tech|science|job|world news} {websites|sources|podcasts|channels|books}",
    "{i forgot|did i forget} to {lock|charge|call|buy|submit} {something|my phone|the door}",
    "{reminder|note|camera|torch} {ideas|jokes|facts|trivia}",
    "{when was|who made|who invented} the {camera|flashlight|lock|newspaper|clock}",
    "{how long does|how much does} a {flashlight|torch|phone battery|camera} {battery |}{last|cost}",
    "{do you|can you} {see|hear|know|remember} {me|my voice|my notes|my face}",
])
# reminder sentences with no time: the model asks for it instead of guessing
_TASKS = ["call mum", "buy milk", "submit the report", "take vitamins", "pay the rent", "go to the gym", "revise maths", "text Ravi",
          "feed the cat", "book tickets", "check my email", "water the plants", "send the assignment", "call the bank", "wash clothes",
          "pick up the parcel", "renew the pass", "charge the laptop", "meet the professor", "fill the form"]
_DAYS = ["tomorrow", "today", "on friday", "on monday", "next week", "on saturday", "tonight", "on sunday", "this weekend"]
NO_TIME = expand_all([
    "remind me to {T} {D}", "remind me to {T}", "set a reminder to {T} {D}", "set a reminder to {T}", "remind me {D} to {T}",
    "reminder: {T} {D}", "please remind me to {T} {D}", "add a reminder to {T}", "remind me about {T} {D}",
])


def _reply(rng, pool):
    return rng.choice(pool)


def generate(ctx: Ctx) -> Example:
    rng = ctx.rng
    r = rng.random()
    if r < 0.06:
        pool, reply, kind = GREET, REPLY_HI, "greet"
    elif r < 0.10:
        pool, reply, kind = THANKS, REPLY_THANKS, "thanks"
    elif r < 0.44:
        pool, reply, kind = GENERAL, REPLY_ONLY, "general"
    elif r < 0.72:
        pool, reply, kind = UNSUPPORTED, REPLY_CANT, "unsupported"
    elif r < 0.88:
        pool, reply, kind = NEAR_MISS, REPLY_ONLY, "near_miss"
    else:
        pool, reply, kind = None, REPLY_TIME, "no_time"
    if kind == "no_time":
        t = pick(ctx, _TASKS)
        text = pick(ctx, NO_TIME).replace("{T}", t).replace("{D}", rng.choice(_DAYS))
        text = " ".join(text.split())
        prot = [t]
    else:
        text = pick(ctx, pool)
        prot = []
    text = wrap_flavour(text, rng, 0.2)
    text = add_noise(text, rng, prot, level=1.0)
    ex = Example("", {}, text)
    ex.reply = _reply(rng, reply)  # type: ignore[attr-defined]
    ex.kind = kind  # type: ignore[attr-defined]
    return ex
