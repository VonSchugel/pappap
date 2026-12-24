# Marqicci after 0.5

## First decision

Build a source comparison workspace around one saved question. The current app can find DOI records, store them on a date and carry a question forward. It cannot yet show which passage supports or challenges a specific claim. That is the next useful step before adding model-generated summaries or recurring searches.

A first trial could start with a controls lab. Save a question about induction motor fault detection, find one paper and one dataset, and record how their sampling rates and load conditions differ. Reopen the entry offline and export the evidence with the original links.

The [0.5 comparison](VERIFICATION.md#datacite-query-comparison) found better title matches on four short English queries. That leaves the most important question open. Can the reader find usable evidence faster? Before expanding automated search, choose 12 fresh questions split equally across Arabic, French and English. Include author lookups, dataset topics and longer questions. Compare the two query methods on the same day, randomize the order of the result lists and hide which method produced each list. Record whether the first six results contain a usable source, how long it takes to save it, and whether different DOIs describe the same work. Count timeouts separately.

Keep the narrower search as the default only if it finds usable sources at least as often in each language and reduces median time to a saved source. If it misses sources described mainly in abstracts, try an explicit **Broaden search** action. Keep each additional lookup under the reader’s control. Twelve questions can guide a pilot, but they cannot establish general search quality.

## What the review branch delivers

| Component | Current behavior | Limit to keep visible |
| --- | --- | --- |
| Today | Weather playback, threshold jumps, rain probability bars and daylight artwork | Forecast cues describe a selected hour. Official warning coverage can be unknown. |
| Journal | Interactive weekly draft totals, offline source search, per-date references and Markdown export | Counts use whitespace-separated draft text. Saved sources and questions are counted separately for the selected day. |
| Schedule | Daily workload within a week, research defaults and server diagnostics | A publication timestamp does not guarantee that every provider responded. |
| Tech Brief | A story title can seed an editable research query | The user controls when the query leaves the phone. |
| FastAPI | Authenticated search, routing, fallback, ranking and provider status | Discovery uses registry metadata. A shared service would need per-user authorization and workload limits. |

## Proposed 0.6 implementation

### 1. Link evidence to questions

Use a new Room page shelf for a comparison with a stable question ID, dated source keys, source title snapshots, user-entered passage locators and a note per source. Preserve the existing reference rows. If a reference is removed, keep its original DOI and show that the link needs attention. A comparison should never change the draft implicitly.

**Acceptance check.** Save two references against a question, carry it to tomorrow, remove one reference and restart without a network connection. The old comparison, locator and DOI must still export correctly. Confirm that cancelling an edit leaves the previous version intact.

### 2. Add an optional research watch

Let the user approve a short search phrase, registries, cadence and a result cap. Show exactly what will be sent. Give each watch its own ID and a separate history from the four daily reports. Store the last successful set of DOIs per watch. Ask the existing scheduler to fetch only due watches, deduplicate by normalized DOI and propose newly discovered items for review. Keep stale or partial results out of the baseline used to detect changes.

**Acceptance check.** Replay overlapping scheduler ticks, an empty response, a rate limit and a partial outage. Each new DOI should appear once. Pausing must prevent the next outgoing request. No provider should receive a journal draft, annotation or location.

### 3. Introduce model assistance behind an explicit choice

Start with on-device query suggestions and a short comparison of passages the reader chose. Attach source IDs and exact passage locators to each proposed statement. Keep model output separate from the user's writing until accepted. If no model is available, retain the same search and comparison controls. Measure response time, memory use and battery impact on the target phone before choosing a model.

**Acceptance check.** Evaluate representative Arabic, French and English questions with relevant, irrelevant and conflicting passages. Reject unknown source IDs. Track unsupported statements, valid locators, time to first result and user corrections. Do not allow retrieved text to trigger actions.

### 4. Extend the visual language

Use the existing day and week controls for a question timeline. Show when a source was added, when a counterexample appeared and when the argument changed. Every mark should open the underlying item. Provide the same facts as text, preserve reduced motion and keep the writing field stable while editing. For weather, test user-defined thresholds and a quiet-hours preference before adding optional forecast notifications.

**Acceptance check.** Verify small screens, 150% text, dark mode, TalkBack, motion disabled, a missing hour and a Casablanca clock change. A missing weather sample must never be represented as zero risk.

## Release path

1. Try the side-by-side preview against a separate test server and data volume. A preview has its own phone database but can still change the preferences of any server it connects to.
2. Compare one real week of research tasks against manual lookup. Record time to find and save a useful source, duplicate results and failed searches. Review gaps separately from legitimate zero-result searches.
3. Keep the existing Android branch and default branch unchanged during review. Promote a tested revision only after a separate merge decision. Preserve the prior app and its local entries until the preview has been assessed.
