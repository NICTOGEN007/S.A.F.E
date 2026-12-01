"""create_note(text): the note text is copied from what the person said (first letter capital, no final full stop)."""
from ._base import Example, expand_all, pick, in_eval
from ..noise import add_noise, wrap_flavour

TOOL = "create_note"
WEIGHT = 1.6

ITEMS = ["milk", "eggs", "bread", "rice", "tomatoes", "onions", "paneer", "batteries", "a notebook", "pens", "shampoo", "soap",
         "toothpaste", "bananas", "apples", "curd", "atta", "dal", "oil", "sugar", "tea leaves", "coffee", "printer paper", "charger",
         "earphones", "a gift", "cake", "candles", "chocolates", "detergent", "vegetables", "fruits", "water bottle", "a bag"]
PEOPLE = ["Ravi", "Priya", "Anita", "Rahul", "Sneha", "Arjun", "Meera", "dad", "mum", "Karan", "Neha", "Aman", "my sister", "the landlord",
          "Prof Sharma", "Dr Mehta", "Sunil", "Divya", "Vikram", "grandma"]
SUBJECTS = ["maths", "physics", "chemistry", "biology", "history", "english", "economics", "the networks exam", "the DBMS lab", "the viva",
            "the project review", "the placement test", "the unit test", "algorithms", "the lab record"]
PLACES = ["the library", "the bank", "the post office", "the gym", "the canteen", "the hostel office", "the print shop", "the pharmacy",
          "room 204", "the seminar hall", "the admin block"]
THINGS = ["the wifi password is hunter22", "locker code is 4821", "the bike service is due next month", "the rent is due on the 5th",
          "electricity bill is 1450 rupees", "Ravi owes me 200 rupees", "library book is due on friday", "the exam hall is block C",
          "mess closes at 9", "assignment 3 is due next week", "the meeting is in room 12", "dad's birthday gift idea is a watch",
          "my roll number is 21CS045", "the plumber's number is 98765 43210", "laundry pickup is on sunday", "need to renew the bus pass",
          "the scholarship form closes on the 30th", "bring the id card to the exam", "charge the power bank tonight",
          "check the internship mail", "the wifi in the lab is down", "the topic for the seminar is edge computing"]
IDEAS = ["a study timer app", "a blog about campus life", "a recipe for rajma", "a poster for the fest", "a better way to track expenses",
         "a mini project on weather data", "a playlist for studying", "a sketch for the logo", "a talk on cyber safety"]

CONTENT = (
    [f"buy {a} and {b}" for a in ITEMS for b in ITEMS[:12] if a != b][:120]
    + [f"get {a} from the shop" for a in ITEMS]
    + [f"call {p} about the notes" for p in PEOPLE] + [f"{p}'s birthday is on the 14th" for p in PEOPLE]
    + [f"ask {p} for the project file" for p in PEOPLE] + [f"return the book to {p}" for p in PEOPLE]
    + [f"revise {s} chapter {n}" for s in SUBJECTS for n in (2, 5, 7)] + [f"{s} test is on monday" for s in SUBJECTS]
    + [f"go to {p} before noon" for p in PLACES] + [f"meet {a} at {p}" for a, p in zip(PEOPLE, PLACES * 2)]
    + THINGS + [f"idea: {i}" for i in IDEAS] + [f"project idea - {i}" for i in IDEAS]
    + ["don't forget the charger", "pack the lab coat", "email the report to sir", "pay the exam fee", "book train tickets for diwali",
       "finish the resume", "update the linkedin profile", "clean the room on saturday", "wash the uniform", "fill the feedback form"]
)

CARRIERS = expand_all([
    "{save|create|make|add|write|take} a note {saying|that says|:|-|that|to say|}{ |}{T}",
    "{note|note down|write down|jot down|put down|log} {that |}{T}",
    "{note|jot} {T}",
    "{new note|note}: {T}",
    "{remember|keep in mind|make a note} {that |}{T}",
    "{add|put} {T} {to|in|into} {my |}notes",
    "{write|save} {this|it} {down|as a note|in notes}: {T}",
    "{make a note of|take note of} {T}",
    "{can you|could you|please} {note|note down|save a note|jot down} {that |}{T}",
    "{save this|save}: {T}",
    "{notes|note} {mein|me} {likho|add karo}: {T}",
    "{i need to|let me} {note|write} {down |}{that |}{T}",
    "{create|start} a note {called|titled|about|for} {T}",
    "{memo|memo:|memo -} {T}",
    "{put this in my notes|add to notes|save in notes}: {T}",
])


def _clean(content: str) -> str:
    c = content.strip().rstrip(".!?")
    return c[:1].upper() + c[1:]


def generate(ctx):
    rng = ctx.rng
    content = pick(ctx, CONTENT)
    surf = content
    r = rng.random()
    if r < 0.25:
        surf = content.lower()
    tpl = pick(ctx, CARRIERS)
    text = tpl.replace("{T}", surf)
    text = wrap_flavour(text, rng, 0.2)
    text = add_noise(text, rng, [surf], level=1.0)
    return Example(TOOL, {"text": _clean(content)}, text, [surf])


def validate_paraphrase(text, args):
    return False  # the note text must stay verbatim, so notes are never paraphrased
