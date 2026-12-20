# Fortuna roadmap

This document splits the [user flows](user-flows.md) into two sets: what the first usable version (the MVP) contains, and what is planned for later.

The line is drawn with one rule. The MVP captures and protects everything that cannot be recreated later: values, amount added, exchange rates, and the encryption and recovery setup. Anything that can be calculated later from stored data waits.

## MVP

### Getting in

- **UF-01 First-time setup.** PIN, recovery phrase with confirmation, and base currency. Categories are a fixed starter set. The welcome screen is reworked before release.
- **UF-02 Unlock the app.** PIN, or a fingerprint (or a face where the phone counts it as strong) as a shortcut beside it, with auto-lock and growing delays after failed PINs. Biometric unlock is offered once after setup and has a switch in settings.
- **UF-14 Recover from a forgotten PIN.** Get back in with the recovery phrase and set a new PIN.

### Recording

- **UF-03 Add a source.** Name, category, currency, opening value and date, and optionally what of that value was put in (for a debt, borrowed), so an account added part-way through its life starts with the gain or loss it has already made.
- **UF-05 Update a single source.** Value, amount added, date and note.
- **UF-04 Periodic update, basic.** Walk through the sources, entering a value or skipping, after confirming the date and the rates for foreign currencies.
- **UF-06 Corrections, basic.** Edit any snapshot's figures, delete a source's latest snapshot unless it is the only one, and delete a source created by mistake. Edits are saved without a confirmation; deleting and replacing ask first.
- **UF-09 Currencies and rates, basic.** Add a currency when adding a source, then enter, correct and delete rates by hand. A rate the earliest snapshot depends on cannot be deleted.

### Insights

- **UF-10 Net worth, basic.** Current net worth, total assets and liabilities, a timeline with a second line for what was put in, the gain or loss on the latest change and since the start (with percentages), and the source list with each value, its latest gain and when it was last updated. Decided: a gain is what money earned, never money paid in or borrowed.
- **UF-11 View a source, basic.** Value over time in the source's own currency, with each snapshot's change split into added and growth.

### Protecting the data

- **UF-12 Back up.** Export one encrypted file, on request.
- **UF-13 Restore from a backup.** On a fresh install, from a backup file and the recovery phrase.
- **UF-19 Hide amounts.** An eye on the dashboard turns every amount in the app into dots, and the choice is remembered.

### Support

- **UF-18 Report a bug.** A prefilled email with the user's description and app and device details, and a saved record of crashes that the user reviews before sending. Offered in settings and on the welcome and lock screens.

### MVP simplifications

These keep the MVP small. Each is lifted by an item in the future plans.

- A new snapshot must be dated on or after the source's latest one, so history can only be entered in date order. One dated the same as the latest replaces it, after confirmation.
- A periodic update dated earlier than a source's latest snapshot leaves that source out, and says how many sources were left out and why.
- A source cannot be closed. The workaround is to record a value of zero by hand; the source stays in the list.
- Categories cannot be added, renamed or removed.
- The PIN can only be changed through the forgotten-PIN flow.

## Future plans

### Working with AI agents

- **File-based AI agent handoff (UF-20).** Work with any AI agent without giving it access to the encrypted store or adding network permission:
  - Export a **structure-only file** (account names, categories, currencies, tags and last-updated dates, with zero amounts) so an agent knows exact names and what needs updating without seeing balances.
  - Export an opt-in **full JSON copy** (with amounts and history) when asking an agent to analyse net worth, growth or allocation, with an explicit warning that it leaves Fortuna's protection.
  - Open or **share a change-request file** produced by an AI agent straight into Fortuna, review every proposed account, value, deposit, rate, tag and note in a preview screen after unlocking, and apply all changes atomically or reject them.
- **Live AI agent connectors (deferred for later).** Kept for a later stage after the offline features: a **local MCP server and CLI** built directly on the shared KMP `core` (for desktop and local LLM agents working against a synced `.fortuna` backup), and **Android AppFunctions** (for on-device Android assistants, gated by unlock and confirmation, still with no `INTERNET` permission).

### Sharing

- **Share a picture of a screen (UF-17).** The dashboard, a source or a chart as a picture to post on forums, with the amounts shown or hidden. With amounts hidden, percentages and the shape of charts stay, so progress can be discussed without revealing wealth. The app makes the picture itself and hands it to the phone's share sheet, so it works although the app blocks ordinary screenshots, and Fortuna itself still never uses the network.

### Recording

- **Backfilling (UF-06).** Insert or delete snapshots in the middle of a source's history, with the app adjusting the neighbouring amount added for the user to confirm.
- **Close a source (UF-07).** Closing snapshot, archiving and reopening.
- **Manage categories (UF-08).** Add, rename and archive categories, and move sources between them.
- **Periodic update extras (UF-04).** The "unchanged" shortcut, the typing-mistake check and the end-of-update summary.
- **Change base currency (UF-09).**
- **Import history from a spreadsheet (UF-15).** The app provides an empty, simplified template for the user to fill in and import.
- **Tags and chart markers.** Tag a value, such as "bonus" or "house sale", and show tagged values and notes as markers on the chart, so a jump explains itself.

### Insights

- **Change breakdown (UF-10).** Added, growth, currency effect and newly tracked sources, across all sources and for a chosen period.
- **Allocation by category (UF-10).**
- **Base-currency view of a source (UF-11),** including the currency effect.
- **Out-of-date markers.** Each source gets an expected update frequency, with a default, and is marked once that period has passed.
- **Goals.** A target for net worth, or for one source, with progress towards it and a projected date from past growth.
- **Projection.** Where net worth is heading at the current rate of saving and growth, worked out on the phone.
- **Debt payoff.** For a debt, the date it is paid off at the repayments recorded so far.
- **Year in review.** A summary of each year: what was put in, growth and currency effect. It can be shared as a picture, as other screens can.

### Protecting the data

- **Security settings (UF-16).** Change the PIN and replace the recovery phrase.
- **Backup prompts (UF-12).** Offer a backup after each update and show whether data has changed since the last one.
- **Restore over existing data (UF-13).**
- **Automatic backups.** Save an encrypted backup on a schedule, or after each update, to a folder the user chooses. If the folder is synced to the user's own cloud storage, the phone uploads it; Fortuna itself still never uses the network.

### Convenience

- **Unencrypted spreadsheet export.** A readable copy of the data for the user's own analysis. It leaves the app's protection, so the app must say so at the point of export.
- **Update reminders.** Prompt the user to do a periodic update.
- **Home-screen widget.** Net worth on the home screen, with amounts hidden unless the user turns them on. It shows figures outside the locked app, so it is opt-in.

### Network features

The architecture keeps the app off the network. These two features need it, so they change that constraint and should be opt-in and off by default.

- **Automatic exchange rates.** Fetch current rates instead of typing them in. The request reveals which currencies the user holds but no amounts.
- **Open banking connections.** Read balances from the user's accounts automatically. This usually goes through a third-party provider that can see the account data, which is a much larger departure from keeping data on the device. It needs its own design before it is committed to.
