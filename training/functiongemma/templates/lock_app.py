from ._base import expand_all, simple_example, keywords_ok

TOOL = "lock_app"
WEIGHT = 1.0
PHRASES = expand_all([
    "lock {the app|it|app|s.a.f.e|safe|the planner|everything|up}",
    "{please |}lock {the app|it|s.a.f.e} {now|right now|quickly|}",
    "{lock|secure|seal} {the app|my app|this app|the vault|the planner}",
    "{lock up|lock down|lock out}",
    "{i want to|i need to|let me} lock {the app|it}",
    "{someone is coming|someone's coming|someone is here|they are coming}, lock {the app|it|everything}",
    "{close and lock|close|hide} the app",
    "{app|vault} lock",
    "{put|set} the app on lock",
    "{can you|could you|please} lock {the app|it} {for me|}",
    "{lock karo|app lock karo|lock kar do|app ko lock karo}",
    "{engage|activate} the lock",
    "{hide everything|secure everything} and lock",
    "{log me out|log out|sign out} {and lock|}",
    "{lock|secure} {s.a.f.e|safe} {please|now|}",
    "{lock the screen|lock screen} of the app",
])


def generate(ctx):
    return simple_example(TOOL, PHRASES, ctx)


def validate_paraphrase(text, args):
    return keywords_ok(text, r"lock|secure|log ?out|sign out")
