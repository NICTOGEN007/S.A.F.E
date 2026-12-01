from ._base import expand_all, simple_example, keywords_ok

TOOL = "refresh_news"
WEIGHT = 1.5
# FETCH the news from the internet: refresh, reload, update, fetch, sync, download, "check for new". Asking to SEE the
# news (show, open, pull up, read, "what's the latest") is open_news.
PHRASES = expand_all([
    "{refresh|reload|update} the news",
    "{refresh|reload|update} {news|my news|the news feed|news feed|my feed}",
    "{get|fetch|download|load} the {latest|newest|fresh|new} {news|stories|headlines|articles}",
    "{fetch|load} {latest|new|fresh} {news|stories|headlines}",
    "{check|look} for {new|fresh|latest} {news|stories|headlines}",
    "{news|stories|headlines} {refresh|update|reload}",
    "{update|refresh} {all |}{the |}{feeds|news sources}",
    "{can you|could you|please} {refresh|update|reload} the news",
    "{news|khabar} {refresh karo|update karo|reload karo}",
    "{fetch|get} {me |}{the |}{newest|latest} {news|headlines} {now|please|}",
    "{sync|refresh} {the |}news",
    "{reload|refresh} {the |}{headlines|stories|brief}",
    "{refresh|update} {the |}news {now|please|again}",
    "{refresh|reload} it",
    "fetch new stories",
    "update the headlines",
])


def generate(ctx):
    return simple_example(TOOL, PHRASES, ctx)


def validate_paraphrase(text, args):
    return keywords_ok(text, r"news|stories|headlines|feed|articles")
