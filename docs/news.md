# News tab

The News tab shows a short daily brief and four topic lists (World, Tech & AI, Science, Jobs & AI). It runs
entirely on the phone: no server and no account. The code is in `android/app/src/main/java/com/studyplanner/app/news/`.

| File | What it does |
|---|---|
| `NewsFeeds.kt` | The feed list. Add or remove a source here. |
| `RssParser.kt` | Reads RSS, Atom and RDF feeds into headlines |
| `NewsRanker.kt` | Merges copies of a story, scores them, picks the brief |
| `NewsFetcher.kt` | Downloads the feeds in parallel, skipping any that fail |
| `NewsRepository.kt` | Fetch, rank, save to the database; both profiles get the same rows |
| `NewsWorker.kt` | Refreshes every 3 hours when online and the battery is not low |
| `NewsPrefs.kt` | Which topics are switched on (Settings, under More) |
| `ArticleExtractor.kt` | Pulls the readable text out of a story's web page, or its published `articleBody` |
| `ArticleRepository.kt` | Downloads a story's page and keeps the last 20 opened |
| `ui/ReaderScreen.kt` | The in-app reader |
| `ui/PageView.kt` | The web view behind "Load the page here" |

## Reading a story in the app

Tapping a story opens it in the in-app reader: the headline, the outlet, reading time and the article text, with no
ads, menus or tracking scripts. Back returns to the list; the arrow at the top right opens the original page in the
browser. The reader keeps headings, paragraphs, quotes and bullets. It does not show photos or video.

When a page keeps its text out of the markup (the site builds it with JavaScript), the reader tries, in order: the
article text the site publishes for search engines (schema.org `articleBody`), then the site's AMP copy if it is on
the same host. Whichever of the page's own text and the published text is clearly longer is shown.

Some stories still can't be read as text: paywalled pages, sites that refuse the request, Google News links (which
are redirects) and video pages with no article. The reader then offers two buttons:

- **Load the page here** shows the site's real page inside the app, scripts and all, so it works for any page. It is
  a locked-down web view: HTTPS only, no file access, no third-party cookies, and cookies and cache are cleared when
  you leave. Because the site's own scripts run, the site and its advertisers can see you as they would in a browser.
  It only starts when you tap the button, one story at a time. Back goes through the page's history, then returns.
- **Open in browser** hands the link to the phone's browser.

A dropped connection shows "Couldn't load the story" with a Try again button.

## Summaries on the phone

With the on-phone AI switched on (Settings), the Brief starts with a "Today in brief" tile written from the day's
headlines and the short description each feed gives with them, and the reader gets a **Summarize** button. Both are
generated on the phone by a small Qwen3.5 model; see [on-device-ai.md](on-device-ai.md). They are off by default.

## How a story is chosen

- A story reported by several outlets ranks above one reported by a single outlet.
- Newer beats older; anything over 48 hours old is dropped.
- Deals, reviews, how-tos and press-release wires are pushed down or left out.
- In Jobs & AI, only layoffs, hiring and the effect of AI on work rank well.
- The brief takes about 13 stories: 5 world, 4 tech, 2 science and 2 jobs. Switching a topic off
  shares its seats among the others, so the brief keeps its length.

## Adding a feed

Add a `NewsFeed(name, url, topic, weight)` line to `NewsFeeds.ALL`. Fetch the URL first: outlets drop their feeds
without notice. Use the same `name` for every feed from one outlet so it only counts once as "covered by".

## Privacy

The phone contacts each news site directly over HTTPS, so each site sees the phone's IP address. Nothing goes
through your assistant server, and nothing about the news is linked to your recordings. Tapping a story makes the
phone fetch that one page directly, over HTTPS only, so the outlet sees the phone's IP address and which story was
opened. Because the reader stays inside the app, the app does not lock itself the way it does when the browser takes
over. "Open in browser" does hand over to the browser, which locks the app when it goes to the background.
