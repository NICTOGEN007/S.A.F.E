from ._base import expand_all, simple_example, keywords_ok

TOOL = "open_camera"
WEIGHT = 1.0
PHRASES = expand_all([
    "{open|start|launch|show|bring up} the {camera|vault camera|cam|safe camera}",
    "{open|start} {camera|my camera|the cam}",
    "{take|snap|click|capture} a {photo|picture|pic|photo of this|snap}",
    "{i want to|let me|i need to|i'd like to} {take|click|snap} a {photo|picture|pic}",
    "{camera|cam|vault camera} {on|please|open|now}",
    "{open|start|use} the camera {in the vault|for the vault|please|}",
    "{vault|safe} camera",
    "{can you|could you|please} {open|start} the {camera|vault camera}",
    "{camera|cam} {kholo|open karo|chalu karo|on karo}",
    "{click|take} {a photo|a pic|a picture|photos} {and save it in the vault|for the vault|in the vault|}",
    "{record|capture} something {with|using} the vault camera",
    "{switch on|turn on|fire up} the camera",
    "{photo|pic|picture} {time|mode}",
    "{secretly |quietly |}{take|snap} a {photo|picture}",
    "{need|want} to {photograph|take a photo of} {something|this|a document|my notes}",
])


def generate(ctx):
    return simple_example(TOOL, PHRASES, ctx)


def validate_paraphrase(text, args):
    return keywords_ok(text, r"camera|cam\b|photo|picture|pic\b|snap|capture")
