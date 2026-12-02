# Changelog

## r6 (outputs only, rules version still r5)

No decision rule changed, so the rules version stays r5. Probabilities are added to the output only.

### Added
- Hold probability for each zone: the chance the next session does not travel beyond the zone's far edge.
- Touch probability for the core strike: the chance the next session's range reaches it.
- Method: a reflection-principle estimate from daily volatility, 2 x (1 - N(d / sigma)), blended with the zone's track record. The blend weights history by its judged days and the model by 20 pseudo-observations.
- A range for each probability. It is the wider of the history interval and the volatility band (sigma x 0.8 to x 1.2).

### Limits
- The estimate covers the next session's range, which is close to intraday movement. It is not measured from intraday data, because the app has none.
- Calibration is unchecked. Until the forward record or a backtest shows that a 70% zone holds about 70% of the time, treat the numbers as estimates.

### Tests
- 22 JVM tests. New checks cover the reflection formula, the no-history case, and the history blend.

## r5

Rules version `r5`.

### Changes
- Analysis window raised from 22 sessions to 250 (about one year), set by one constant, `Rules.WINDOW_SESSIONS`.
- Persistence checks use a per-session index built once, instead of rescanning every prior session for every strike on every day. The old approach grew with the square of the window length.
- Cache is per session file: a file already on the phone is reused, and a file is downloaded only when it is missing (for example after the user deletes temporary files).

### Not included
- Intraday levels. NSE bhavcopy and the other files used here are end-of-day data, so the app cannot place levels on intraday moves. Close-to-close levels for the next session are what this data supports.
- Guaranteed accuracy. Results depend on whether signals hold in a year of data; check the Evidence and Record tabs.
- Visual redesign beyond the earlier theme work. Layouts still need a device check.

### Tests
- 19 JVM tests, including a full-year (250-session) run on synthetic data and an indexed-lookup regression test. The full-year run finished in about a second on the JVM. Phone timing has not been measured.

## r3 (this release)

Rules version `r3`. Forward-test records store the rules version that produced them.

### Fixes
- Typical defence rate for each signal now uses only earlier sessions (it previously used the whole window, including later days).
- Signals are judged only on strikes that can form a zone, so a signal is no longer dropped silently.
- A signal is ACTIVE only if the lower confidence bound of its defence rate, corrected for testing 5 signals, clears the typical rate. Minimum fired days raised from 6 to 8.
- Zones are single-strike. Two strikes 50 points apart already span 50 points before the cushion, so the old merge rule could never apply. Neighbouring writing is reported as corroboration in the zone explanation.
- Forward-test predictions are saved once (first write wins). Re-running an old date can no longer change its record.
- Each prediction records the date it was saved. Only predictions saved before the session they predicted count as evidence; others are shown as backfilled.
- Actual next-session ranges are stored with each prediction, so the forward record keeps growing after the 22-session window moves on.

### Additions
- Nearest support and resistance to the NIFTY close, shown at the top of the Overview tab.
- Plain-language verdicts and break levels (`Narrator`), shared by the screen and the report.
- Plain-text report export (Share button).
- Four-tab interface: Overview, Zones, Evidence, Record.

### Verification
- New verification gate. Zones count as verified only after at least 20 prospective checks AND a defence rate at least 5 points above typical strikes. Until then the Record tab says "Building record", and the app never describes a zone as verified.
- Longer history (a year or more of NSE files) is still required for statistically meaningful verification. The app currently uses 22 sessions.

### Theme
- Teal primary and indigo secondary for light and dark modes. Green and red still mean support and resistance.
- Removed overlapping min/max axis labels on the price map.

### Tests
- 17 engine tests (JVM) and one end-to-end pipeline smoke test on synthetic data.
