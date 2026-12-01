from ._base import expand_all, simple_example, keywords_ok

TOOL = "turn_off_flashlight"
WEIGHT = 1.0
PHRASES = expand_all([
    "{turn|switch|put|flip|shut} off the {flashlight|torch|flash light|light|phone light|phone torch|phone flashlight}",
    "{turn|switch|put} the {flashlight|torch|light} off",
    "{turn|switch} off {flashlight|torch|light|my torch|my flashlight}",
    "{flashlight|torch|light} off",
    "{flashlight|torch|light} off {please|now||quick}",
    "{disable|deactivate|stop|kill|cut} the {flashlight|torch}",
    "{off|stop} the {torch|flashlight|light}",
    "{can you|could you|please} {turn|switch} off the {torch|flashlight|light}",
    "{torch|flashlight} {band karo|off karo|off kar do|bandh karo}",
    "{that's|its|it is} bright enough, {turn off|switch off} the {torch|flashlight}",
    "{no need for|don't need} the {torch|flashlight|light} {now|anymore|}",
    "{lights off|flash off|torch off please|flashlight off please}",
    "{done with|finished with} the {flashlight|torch}, {turn it off|switch it off|off}",
    "{close|kill} the {flashlight|torch}",
    "{turn|switch} the phone light off",
    "{put|keep} the {torch|flashlight} off",
    "{make the|let the} {flashlight|torch} {go off|stop}",
    "{the |}flashlight, {off|stop}",
])


def generate(ctx):
    return simple_example(TOOL, PHRASES, ctx)


def validate_paraphrase(text, args):
    return keywords_ok(text, r"(torch|flash|light|lamp).*\b(off|out|disable|stop|kill|close|shut)\b|\b(off|out|disable|stop|kill|close|shut)\b.*(torch|flash|light|lamp)")
