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
through your assistant server, and nothing about the news is linked to your recordings. Tapping a story opens it
in the phone's browser, which also locks the app when it goes to the background.
