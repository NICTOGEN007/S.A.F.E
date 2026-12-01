from ._base import expand_all, simple_example, keywords_ok

TOOL = "turn_on_flashlight"
WEIGHT = 1.0
PHRASES = expand_all([
    "{turn|switch|put|flip} on the {flashlight|torch|flash light|light|phone light|phone torch|phone flashlight}",
    "{turn|switch|put} the {flashlight|torch|light} on",
    "{turn|switch} on {flashlight|torch|light|my torch|my flashlight}",
    "{flashlight|torch|light} on",
    "{flashlight|torch|light} on {please|now||quick}",
    "{enable|activate|start} the {flashlight|torch}",
    "{i need|give me|get me} the {flashlight|torch|light}",
    "{open|show|use} the {flashlight|torch}",
    "{light|lite} {up|it up}",
    "{can you|could you|please} {turn|switch} on the {torch|flashlight|light}",
    "{on|start} the {torch|flashlight|light}",
    "{torch|flashlight} {chalu karo|on karo|on kar do}",
    "{it's|its|it is} too dark, {turn on|switch on} the {torch|flashlight}",
    "{i can't see|cant see anything}, {torch|flashlight|light} on",
    "{need|want} some light",
    "{lights on|flash on|torch please|flashlight please}",
    "{lighten|brighten} up the room with the flashlight",
    "{shine|use} the phone {torch|flashlight}",
    "{turn|switch} the phone light on",
    "{put|keep} the {torch|flashlight} on",
    "illuminate with the flashlight",
    "{the |}flashlight, {on|now}",
])


def generate(ctx):
    return simple_example(TOOL, PHRASES, ctx)


def validate_paraphrase(text, args):
    return keywords_ok(text, r"torch|flash|light|lamp|dark", r"\b(off|out|disable|kill)\b")
