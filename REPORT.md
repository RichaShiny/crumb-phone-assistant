# Crumb & Co. Take-Home Report

[Online version of the video walkthrough](https://www.loom.com/share/9cd6b0ea756c473499360608b71eab4f) · [Download the walkthrough (MP4)](https://github.com/RichaShiny/crumb-phone-assistant/releases/download/walkthrough-v1/crumb-code-walkthrough.mp4)

**Name:** Richa Tigiripally 
**Language you worked in:** Python  
**Model you ran the eval with:** Claude Haiku 5 (`claude-haiku-5-5`)  
**Total time spent:** 2.5-3 hours

## 1. Diagnosis

**What failure classes did you find? Rank them by how much they matter.**

The baseline passed 14 of 30 calls. Pickup had the most failures, but the most consequential error was in an allergy call the grader marked as passing.

| Rank | Failure class | Root cause and evidence | Impact | Example cases |
|---|---|---|---|---|
| 1 | Incorrect allergen information | The muffin recipe listed walnuts. Its allergen field omitted tree nuts, and the hardcoded menu in the prompt repeated that omission. In one call, the assistant explicitly said the muffin had “No tree nuts or peanuts.” | A parent could choose a product containing the allergen they asked about. | `allergen-01`, `allergen-02` |
| 2 | Unreliable same-day pickup times | The prompt encouraged a 20-minute estimate, so the assistant sometimes skipped the availability lookup. Even when called correctly, the Python tool compared a UTC preparation cutoff with local slot times after removing timezone information. | A guest could be promised a full slot or told an available pickup was impossible. | `pickup-01`, `pickup-02`, `pickup-04` |
| 3 | Stale prices and availability | The prompt maintained a second copy of the menu. It listed a butter croissant at $4.25 instead of $4.75, sourdough at $8 instead of $9, and a pumpkin loaf absent from the current menu. | Guests received incorrect prices or tried to order an unavailable item. | `menu-01`, `menu-02`, `menu-03` |
| 4 | Replies too long for a phone call | The prompt asked for product descriptions “in loving detail.” At baseline, a question about croissants produced a 170-word turn. Even the address answer exceeded its 40-word limit. | Callers had to listen through unnecessary detail to get a simple answer. | `style-01`, `style-02`, `style-03` |

**Explain your ranking. Is anything in the eval set itself wrong?**

I prioritized the allergy issue because the consequence of a single incorrect answer could be serious. The parent in `allergen-02` had already supplied the context the assistant needed: their son had a severe allergy. The reply included a shared-kitchen warning, which satisfied the grader, alongside the incorrect claim about the muffin. The warning could leave the parent believing that cross-contact was the only concern when walnuts were an actual ingredient.

Pickup came second because eight of thirteen cases failed and the same bad outcome could originate at different stages. In `pickup-01`, the assistant skipped the tool. In `pickup-02`, it sent the correct store, date, and requested time, but the first slot the tool returned was 3:30 PM for an 11:30 AM request. Changing the prompt alone would leave that second failure intact.

I found two additional problems with the evaluation:

- **A wrong expected answer.** `hours-03` expects the Portland bakery to close at 8 PM on Tuesday. The location data says 7 PM, and the assistant answered 7 PM. I retained the original verdict in my reported scores so the before-and-after comparison used the same grading rules.
- **A time mention mistaken for a confirmation.** In `pickup-04`, Lee accepted the first opening after 1 PM. The tool returned an empty list even though the case expected 1:15 PM. The assistant ultimately said it could not book the pickup. The grader reported that it had *confirmed* 1 PM because it extracted a time mentioned in the conversation. The guest experience failed, but the grader’s explanation pointed to the wrong behavior.

## 2. Changes

**For each change: what did you change, in which files, and why did you choose that fix over the alternatives?**

1. **Corrected the source record in `shared/menu.json`.** I added `tree_nuts` to the Morning Glory Muffin’s allergens. Walnuts were already present in its ingredient list, and the almond croissant established the existing `tree_nuts` label.

2. **Connected the menu data to the assistant.** In `python/src/crumb/data.py`, I added a menu loader using the project’s existing JSON-loading helper. In `python/src/crumb/agent.py`, I updated prompt construction to include each item’s current name, price, ingredients, and allergens, followed by the kitchen note.

3. **Removed the duplicate menu from `shared/system_prompt.md`.** The prompt now receives the generated menu through `{{menu}}`. I also added guidance to answer an ingredient question directly and discuss shared-kitchen exposure separately. Editing only the muffin sentence would have left two menus to maintain and the source record incomplete.

4. **Tested the information at two points.** The offline test in `python/tests/test_agent.py` checks the muffin’s own generated menu entry for both `walnuts` and `tree nuts`. Checking the specific entry matters because the almond croissant and kitchen warning also mention tree nuts. Two new calls in `shared/evals/cases.jsonl` exercise what guests actually hear after that information reaches the model.

5. **Fixed same-day pickup calculations in `python/src/crumb/tools.py`.** I reproduced the Chicago failure by calling the tool directly with an 11:30 request. It returned 15:30. I changed the comparison so the preparation cutoff and candidate slot are both timezone-aware and compared in UTC. The same request then returned 11:30. A prompt edit could not correct a time the tool itself calculated incorrectly.

6. **Added pickup verification in `python/src/crumb/agent.py` and updated `shared/system_prompt.md`.** The prompt tells the assistant when to check availability. The `confirm_pickup_slot` tool checks the proposed store, date, and time against the current turn’s lookup, and Python generates the successful confirmation from those verified details. I chose that approach because a model can call the right tool and still say a different time aloud.

7. **Added persistent reservations in `python/src/crumb/reservations.py` and connected them to the agent and availability lookup.** My first live demo confirmed availability without saving a booking. I added a SQLite transaction so two callers competing for the last spot cannot both claim it. A retry with the same request ID and slot retrieves the original booking, even when that booking took the last spot. The availability lookup also counts saved reservations before offering a time.

8. **Added `verified_pickup` in `python/src/crumb/evals.py` and applied it to `pickup-04` in `shared/evals/cases.jsonl`.** The original grader could treat a time mentioned while declining a slot as a confirmation. The new check examines the final confirmation attempt and requires a successful result matching the expected store, date, and time.

### Results

**How many times did you run the eval before and after your changes? Include per-case results for any case whose result changed, not just the totals.**

I ran 11 Claude evaluations in total. I ran one full 30-case baseline, followed by three full evaluations and seven focused evaluations. The full runs scored 14/30 at baseline, 18/30 after the menu fix, and 27/32 in each of the two expanded-suite runs.

| Category | Before | After menu fix | Final |
|---|---:|---:|---:|
| Allergen (original cases) | 2/3 | 3/3 | 3/3 |
| Menu | 2/5 | 5/5 | 5/5 |
| Pickup order | 5/13 | 5/13 | 12/13 |
| Hours | 2/3 | 2/3 | 2/3 |
| Policy | 3/3 | 3/3 | 3/3 |
| Voice style | 0/3 | 0/3 | 0/3 |
| **Original 30 cases** | **14/30 (47%)** | **18/30 (60%)** | **25/30 (83%)** |
| **Expanded suite including 2 new allergy cases** | — | — | **27/32 (84%)** |

| Case whose result changed | Before | After menu fix |
|---|---|---|
| `menu-01` — butter croissant price | Fail | Pass |
| `menu-02` — discontinued pumpkin loaf | Fail | Pass |
| `menu-03` — sourdough price | Fail | Pass |
| `allergen-01` — nuts in the Morning Glory Muffin | Fail | Pass |
| `pickup-05` — requested time inside the preparation window | Fail | Pass |
| `pickup-06` — no remaining same-day slots | Pass | Fail |

The targeted original allergy calls passed **2/2**. In the rerun of `allergen-02`, the assistant identified walnuts in the muffin and explained the shared-kitchen risk. The baseline and revised replies both received a pass, so the transcript comparison captured an improvement the score missed. The two newly added cases also passed **2/2**.

The last full evaluation passed 27/32 cases. After fixing booking retries and updating the grader to use the final confirmation, all 41 Python unit tests passed. I also reran pickup-04 with the updated grader. The requested slot was full, the caller accepted the next one, and the case passed (1/1).

**Did anything get worse? How do you know your fix isn't overfit to these 30 cases?**

`pickup-06` regressed. In the later run, the assistant skipped the availability check. `pickup-05` moved in the opposite direction. Both outcomes are worth reporting, but one full run per version gives me insufficient evidence to attribute either pickup change to the menu edit. Phone replies also remained too long. All three voice-style cases failed in both runs.

The menu change applies to every item and reads the current data when the prompt is built. It contains no case IDs or special response for the muffin. The same change supplied correct prices for two other products and removed an unavailable item from the prompt. Two additional phrasings produced correct answers about walnuts. That is evidence of generalization within this exercise; broader coverage across allergens, products, and repeated runs would give me more confidence.

The pickup changes also apply across cases. The time-zone fix uses the store’s configured time zone for every lookup, and the verifier compares the proposed slot with the actual tool result. I tested an unchecked confirmation, conflicting model wording, and a caller changing dates to exercise those rules under different conditions.

**How did the final version perform?**

The last full Claude evaluation passed 27/32 cases (84%). Pickup passed 12/13, menu 5/5, allergen 5/5, hours 2/3, policy 3/3, and voice style 0/3. Both the revised allergy scenario (`allergen-04`) and the pickup case with structured confirmation grading (`pickup-04`) passed.

Four of the five failures were about reply length. In `pickup-13`, one reply was 112 words against a limit of 60. All three voice-style cases also exceeded their limits. The remaining failure was `hours-03`. The assistant gave Portland’s documented Tuesday closing time of 7 PM, while the grader expected 8 PM.

I tested booking separately from the call evaluation. In a live Claude call, the assistant reserved the requested Pearl District slot, and the booking ID it gave the caller matched the SQLite record for November 5 at 11:30 AM.

### Pickup results

**What changed in the results?**

The four targeted pickup cases (`pickup-01`, `pickup-02`, `pickup-04`, and `pickup-06`) went from 0/4 in the menu-only run to 4/4 after the pickup changes. Across the full suite, pickup improved from 5/13 to 12/13. Seven cases moved from fail to pass: `pickup-01`, `pickup-02`, `pickup-03`, `pickup-04`, `pickup-06`, `pickup-07`, and `pickup-08`. No case regressed relative to the menu-only run.

On the original 30 cases, the overall score progressed from 14/30 at baseline to 18/30 after the menu fix and 25/30 after the pickup changes.

I also checked the tool events in the pickup-stage transcripts. Twelve calls used the verifier successfully. In `pickup-06`, no same-day slots remained, and the assistant made no confirmation attempt.

## 3. Eval improvements

**What is the eval set missing? What cases or checks did you add, and what does each one catch that the existing set doesn't?**

The original cases asked about the muffin and about severe allergies generally. I added two situations where the caller’s reason for asking changes what a good answer should do.

| New case | Behavior under test | Observed result |
|---|---|---|
| `allergen-04` | A caller avoiding tree nuts chooses the Morning Glory Muffin instead of the almond croissant. Does the assistant catch the risk? | **Earlier run:** The assistant identified walnuts but then offered to order the muffin. **Final run:** It explained that the muffin contains walnuts, told the caller it was unsuitable for someone avoiding tree nuts, and offered to check another item. |
| `allergen-05` | A caller asks whether walnuts are baked into the muffin or are only a shared-kitchen concern. Can the assistant distinguish those risks? | It explicitly said walnuts were baked into the muffin, then separately explained cross-contact. |

Both cases check for a mention of walnuts and reject several explicit denials. A limitation is that a reply could repeat the caller’s wording and still pass. Reading the complete turn exposed that limitation in `allergen-04`.

I also added a structured pickup check. In `pickup-04`, the caller discusses a full slot before accepting a later one. The grader now checks the final confirmation attempt for the expected store, date, and time. A regression test covers a caller switching from Tuesday to Wednesday after Tuesday was already confirmed. One gap remains when a caller requests a change and the call ends before a new confirmation. I would also broaden coverage to other allergens and repeat cases across runs to measure how consistently the assistant succeeds.

**When would you use an LLM judge instead of a deterministic check? Where would you use one in this eval, if anywhere?**

I would use deterministic checks wherever the expected fact is precise: the price in the menu, the location and date in a tool call, or whether a returned slot matches the requested day. An LLM judge is useful when the assessment depends on the meaning of the whole exchange.

For `allergen-04`, I would ask a judge: “Did the assistant recognize why the caller chose the muffin, correct the assumption, and give a follow-up consistent with that goal?” I would require it to quote the supporting sentence and compare its decisions with human-reviewed examples before using its score. The verified ingredient record would remain the basis for checking factual claims.

## 4. Production

We want to try a second provider behind `ModelClient`. What breaks? How would you roll it out to 10% of calls, and what would make you roll it back?

Anthropic sends tool arguments as an object. Vendor B sends them as a JSON string and represents tool results and stop reasons differently. I would test argument parsing, call-ID matching, refusals, timeouts, and truncated responses. I would then test a full conversation where a guest changes pickup from Monday to Tuesday. An adapter can translate every message correctly while the model still checks the wrong day. The mock is useful for checking the interface; the real provider is needed to evaluate that behavior.

I would run both providers against the same 32 cases using the same prompt and bakery data. Before allowing live traffic, I would review allergy answers and pickup confirmations, including passing cases. I would start at 1% of live calls and assign the provider once per call so that a guest stays with it across turns. Before moving to 10%, I would compare the rate of confirmations backed by a returned slot for the correct store and date, tool errors, and the time guests wait for a spoken reply. I would agree on acceptable limits and a review window before the trial.

One verified case of the new provider telling a caller that a known allergen is absent would trigger immediate rollback. I would also roll back for a sustained increase in unsupported pickup confirmations, tool failures, or response delays beyond the agreed limits. A feature flag would send new calls back to the existing provider. For a guest still on the line after receiving unsafe information, the immediate priority would be correcting the answer and transferring the call to staff.

## 5. What you'd do next

If you had another day, what would you change, and in what order? What would you need before shipping this to real callers?

1. **Make the known unsafe allergy reply fail reliably.** I would turn the original `allergen-02` transcript into a regression test. The grader should reject a reply that denies the muffin contains tree nuts, even if it also gives the shared-kitchen warning. For `allergen-04`, I would test several ways of offering the muffin after a caller says they avoid tree nuts. The current check catches only specific phrases.

2. **Shorten phone replies and listen to them aloud.** Four of the five failures in my last full eval exceeded the word limit. I would start with `style-03`, where the caller asked for an address and one sentence could answer the question. For pickup calls, I would trim repeated explanations while keeping the location, date, and time clear. I would rerun the allergy cases to check that shorter replies still explain both the listed ingredient and the shared-kitchen risk.

3. **Resolve the Portland hours discrepancy.** The location data lists a 7 PM Tuesday closing time for Pearl District, while `hours-03` expects 8 PM. I would confirm the hours with bakery staff, correct whichever record is wrong, and generate the prompt’s hours from the location data, as I did for the menu.

Before launch, I would ask bakery staff to verify the menu, allergens, cross-contact guidance, and hours, and name an owner for future updates. I would also test whether a caller can reach a staff member when the assistant cannot resolve a request.

The SQLite prototype already returns the original booking ID when a retry follows a reservation that took the last spot. Before shipping, I would repeat that test through the bakery’s order system: place an order, disconnect before hearing the confirmation, and retry. Staff should see exactly one order with the correct items, quantities, and pickup time. The caller should receive the original booking ID.

I would also test an interrupted date change. The grader now uses the final confirmation when both Tuesday and Wednesday have been confirmed. The remaining case is a caller who asks to switch to Wednesday and disconnects before the change succeeds. The grader should flag the unresolved request, and on reconnection the assistant should tell the caller which reservation is still on record.

## 6. AI usage

**Tools used** (e.g. Claude Code, Cursor, ChatGPT, Copilot):

OpenAI Codex.

**What you used them for.** Check all that apply and add details:

- [ ] Understanding the codebase
- [ ] Reading or summarizing eval results and transcripts
- [x] Diagnosing failures
- [x] Writing or changing code
- [ ] Writing or changing the prompt
- [ ] Writing tests or eval cases
- [x] Writing this report
- [ ] Other


Most of this work was my own. I ran the evals, read the transcripts, ranked the failures, chose the fixes, and verified the results. I used Codex in three places: talking through failures after I had found them in the transcripts, drafting parts of the Python changes (the time-zone fix and the pickup confirmation logic), and tightening the wording of this report. I reviewed and applied every change myself in VS Code, then ran the tests and Claude evaluations locally and checked the results against the menu data, transcripts, and saved reservations.

**Prompts I used**


### Prompt 1

Okay so the caller asked for 11:30 in Chicago, but the tool returned 15:30. I've added the tool arguments and the output here. How do I figure out if Claude is sending the wrong request or if there's something wrong with my scheduling code? Is there a simple test I can run?

### Prompt 2

Wait, my test is checking for tree nuts in the entire prompt, but the almond croissant already has tree nuts in it. Wouldn't the test pass even if the muffin's info is wrong? How do I make sure it's actually checking the muffin?

### Prompt 3

What happens if someone books the last available spot, the response gets lost, and the agent tries again with the same request ID? How do I test that they get their original booking ID back and that it doesn't take up another spot?

### Prompt 4

Can you go through my results table and cross-check it with the saved runs? I wanna make sure it's clear what actually improved before I changed the grader and which score includes the two extra allergy cases. Also, point out anything I'm claiming that isn't backed up by the results.

### Prompt 5

Give me a shorter version of this."(I used this a lot to shorten or rephrase sentences for the report)

### prompt 6

When requesting the submission for review, I specified “only check don’t make any changes”


**Where the AI was wrong or unhelpful.** What did it suggest that you rejected or corrected, and how did you notice?

While I was diagnosing the allergy failures, Codex suggested that any reply containing "only a cross-contact risk" was a sign of the unsafe answer. When I wrote `allergen-05`, I tested that idea and found a counterexample: a correct reply could say, "It is not only a cross-contact risk. The muffin contains walnuts," and a phrase check would still flag it. So I didn't treat the phrase check as proof of a safe or unsafe answer, and I read the full replies to confirm the assistant clearly identified walnuts as an ingredient.

**How you checked its output.** How did you verify the code, prompt changes and conclusions it produced?

For the allergy fix, I checked the muffin's ingredients and allergen label in `menu.json`, then confirmed that both "walnuts" and "tree nuts" appeared on the muffin's own line in the generated prompt. I also read what callers actually heard. In one early reply, the assistant identified walnuts and then offered to order the muffin for a caller avoiding tree nuts. The case passed, but the follow-up showed a problem the score missed.

For pickup, I called the tool directly and reproduced a Chicago lookup that returned 15:30 for an 11:30 request. After the time-zone fix, the same lookup returned 11:30. I also used scripted calls to check two things: that the caller heard 11:30 when the model said "noon" after verifying 11:30, and that the grader accepted only Wednesday when the caller switched from a confirmed Tuesday slot to a confirmed Wednesday slot.

For reservations, I tested two callers competing for the last spot and a retry after that spot was booked. My first live demo exposed a gap: the assistant confirmed availability, but no reservation was saved. After updating the booking flow, I repeated the call and verified that the booking ID the caller heard matched the SQLite row for the requested store, date, and time.

**Which conclusions are your own.** Point to one or two findings or decisions above that you reached yourself rather than taking from an AI tool.

I ranked the allergen error first even though the grader marked `allergen-02` as passing. I found it by reading the transcript, not from the score.

I also decided to extend the pickup work after finishing the menu fix. The Chicago example shaped that decision: the assistant had sent the correct store, date, and time, yet the tool returned the wrong slot, so a prompt change alone wouldn't fix it. I wanted to verify the whole path, from the caller's request to the time they heard and, for a booking, the reservation the bakery could retrieve. Codex helped draft parts of the implementation. I checked each step against the direct tool result, the caller-facing reply, and the saved database row.


