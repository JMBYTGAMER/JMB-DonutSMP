# JMB DonutSMP Offline

## Version 2.2.0 — stability, safer economy and auction polish

- Keeps the existing world data file name `jmb_donutsmp.properties` so updates can read the same economy, player accounts, auctions, orders, mailbox, bounties and AI progress.
- Adds a rolling automatic save copy at `jmb_donutsmp.properties.bak` before replacing the current data file, and automatically attempts recovery from it if the main file cannot be loaded.
- Writes the new data to a temporary file and uses an atomic replacement when the filesystem supports it.
- Advances the data schema to 6 while keeping older properties optional/defaulted; new UUID fields are migrated from matching saved account names.
- Optimizes trader item reservation indexing and expiry iteration to reduce repeated scans and temporary allocations.

**Normal mod updates:** stop Minecraft/server cleanly, replace the old JAR with the new JAR, and launch the same world. The main save file remains `jmb_donutsmp.properties`; no manual migration is needed for compatible updates. Do not delete the world folder or `jmb_donutsmp.properties`. The mod keeps its data file in place and automatically maintains a rolling recovery copy. No manual data migration step is intended for compatible future releases. Automatic recovery is not a substitute for a full world backup against disk failure, unrelated mods, or Minecraft world corruption.

A lightweight, Donut-inspired survival economy and AI-player simulation for **Minecraft Java 1.21.11 + Fabric**. Built to avoid unnecessary work on low-memory computers and to run completely offline.

## What's included in 2.2.0

- **Styled tab list** — JMB header and footer, real-player count, and four clearly labelled AI survivor profiles.
- **AI survivor progression** — Miner, Farmer, Hunter and Explorer profiles gather role-based resources, level up, keep loot and occasionally sell common supplies.
- **Better AI loot** — rare finds become more likely as a survivor levels up. Loot and progression persist with the world.
- **LAN player economy** — connected players on the same hosted world share accounts, balances, market activity, auctions and buy orders.
- **Player balance lookup** — `/bal [player]` and `/balance [player]` show your balance or a saved player's balance by username.
- **Flexible payments** — `/pay <online-player> <amount>` supports regular amounts plus `k`, `m` and `b` suffixes (for example `500k`, `1m`, `2.5m`, `1b`), with payment-overflow checks.
- **Economy integrity fixes** — market supply/demand is counted once per action instead of being accidentally double-counted; completed orders refund any rounding remainder.
- **Stable player ownership** — new auction listings and buy orders store player UUIDs, so name changes no longer strand new records. Older name-based records are migrated where the saved account name still matches.
- **Automatic save recovery** — if the main economy file cannot be parsed, the mod tries the rolling `.bak` copy and restores it. Invalid data is checked before it can enter the economy.
- **Safer mailbox** — unregistered items are kept in the mailbox instead of being deleted, so installing their content mod later can make them claimable.
- **Safe shop delivery** — purchases that do not fit in a full inventory are moved to the JMB mailbox instead of being dropped into the world.
- **Better auction house** — `/ah search <item>` filters listings; views show time remaining, and `/ah mine` and `/orders mine` show your own listings and escrow-backed orders.
- **Flexible prices** — auction prices, order limits, bounties and admin money commands accept `k`, `m` and `b` suffixes such as `500k`, `1m` and `2.5m`.
- **Live dashboard and tab polish** — the dashboard shows online players, live listings and buy orders; the TAB footer has clearer survival/economy shortcuts.
- **Low-memory scheduling** — no offline catch-up loops on startup, no per-tick market work, and no repeated save when there are no expired records.
- **Lower-cost market matching** — listing asks are indexed and sorted once per matching pass instead of rescanning the full listing list for every order.
- **Bounded market state** — maximum 500 active auction listings and 500 active buy orders.
- **Clickable dashboard** — use `/jmb` or `/menu`.
- **In-game command guide** — use `/jmb help`.
- Five offline market traders, dynamic prices, player auctions, escrow-backed orders, jobs, daily rewards, crates, bounties, mailbox and statistics.

## Version 2.2.0 stability notes

The economy save now uses schema 6. Existing schema 5 worlds load with defaults and matching name-based auction owners are upgraded to UUID ownership when possible. The loader checks key wallet, price, listing, order and mailbox fields; if a primary save is invalid, it tries the `.bak` recovery copy. This protects JMB economy data, not the entire Minecraft world or data owned by unrelated mods. Old records whose previous username no longer matches a saved account cannot always be reassigned automatically, so they are preserved rather than silently deleted. The economy manager also clears its in-memory state when a different single-player world is opened, preventing data from leaking between worlds.

Auction and buy-order expiry is checked when matching, not only when the once-per-minute cleanup runs. Open listings/orders reduce their market pressure when filled, cancelled or expired.

## LAN multiplayer

To play with a friend, install the same Minecraft 1.21.11 Fabric setup, Fabric API and JMB DonutSMP 2.2.0 JAR on both computers. The host opens the single-player world to LAN; the friend joins from Minecraft's Multiplayer screen. Both players use the host world's one shared JMB economy and save file. A player must join the world once to create their saved account. `/pay` requires the recipient to be online; `/bal PlayerName` can display a previously saved account while that player is offline. LAN discovery still depends on both computers being on a network that allows local connections and the host's firewall.

## AI player behaviour — important detail

The four `AI_*` names are **virtual AI profiles**. They appear in the tab list and independently progress through a lightweight survival-loot simulation. They gather items, gain experience, level up, retain rare loot and sell some common resources.

They are **not connected human accounts and do not physically walk around, mine blocks or fight as world entities**. This is intentional for the low-RAM profile: the mod does not spawn player entities, force chunks to stay loaded, or run pathfinding for the AI profiles. The tab list clearly labels them as AI.

Use `/aiplayers` to view their levels, roles, wallets and loot.

## Performance design

- Economy and AI work is scheduled in coarse server-tick intervals, not on every game tick.
- Market traders and survivor profiles run on the main server thread at intervals; there are no background worker threads or online AI/API calls.
- The mod creates no extra ticking mobs or AI chunks.
- Startup skips missed offline trader cycles instead of replaying up to 120 cycles in one burst.
- Expiry checks run once per minute and only write the save file when something actually expires.
- The market matching pass indexes listings by item to avoid repeated full-list scans.
- Active listings and orders are capped to prevent unbounded growth.

The mod's own work is kept small, but **no mod can guarantee smooth Minecraft performance on every 4 GB PC**. Minecraft, Windows, graphics settings and other mods still use memory and CPU.

### Suggested settings for a 4 GB computer

- Keep Minecraft's maximum heap around **2 GB** to leave memory for Windows; don't allocate all 4 GB to Java.
- Start with render distance **4–6 chunks** and simulation distance **4 chunks**.
- Turn off shaders and heavy resource packs.
- Use a lightweight Fabric setup and avoid running many large mods together.
- If Windows starts paging heavily, try reducing the heap to around **1.5 GB** and close other applications.

## Requirements

- Minecraft Java Edition **1.21.11**
- Fabric Loader **0.18.0 or newer**
- Fabric API for Minecraft 1.21.11
- Java **21 or newer**

## Install

1. Install Fabric Loader for Minecraft 1.21.11.
2. Install the matching Fabric API.
3. Put `jmb-donutsmp-offline-2.2.0.jar` in your Fabric `mods` folder.
4. Launch the world or server.

For a single-player world, put the mod in your local instance's `mods` folder. For a dedicated server, put it in the server's `mods` folder. The dashboard and tab list are server-driven; no separate client companion mod is required.

**Update procedure:** stop the game/server cleanly, remove the previous JMB DonutSMP JAR, place the new JAR in `mods`, and launch the same world. Keep `jmb_donutsmp.properties` in the world folder; the mod automatically preserves a rolling `.bak` copy when it saves. Compatible updates do not require a manual migration.

## Main commands

| Command | Purpose |
|---|---|
| `/jmb` or `/menu` | Open the clickable dashboard |
| `/jmb help` | Open the in-game command guide |
| `/aiplayers` | View the four AI survivors and their loot |
| `/balance [player]` or `/bal [player]` | View your balance or another saved player's balance |
| `/pay <online-player> <amount>` | Pay a connected player; supports `500k`, `1m`, `2.5m`, `1b` and plain amounts |
| `/shop` | Browse shop prices |
| `/shop buy <item> <amount>` | Buy items |
| `/sell <item> <amount>` | Sell items held in your main hand |
| `/sellall` | Sell supported items in your main inventory |
| `/worth` | Check the value of your held stack |
| `/market` | Browse live prices and trends |
| `/ah` | Browse auction listings, sorted by lowest price |\n| `/ah search <item>` | Filter auction listings by item name |
| `/ah list <item> <amount> <price>` | List the held item; price is per item and supports `500k` or `1m` |
| `/ah buy <id> [amount]` | Buy all or part of a listing |
| `/ah mine` | View your own listings |
| `/ah cancel <id>` | Cancel your listing |
| `/order <item> <amount> <maxPrice>` | Create an escrow-backed buy order; max price supports `k`, `m` and `b` |
| `/orders` | View active buy orders |\n| `/orders mine` | View your own active orders and remaining escrow |
| `/ordercancel <id>` | Cancel your order and refund remaining escrow |
| `/mail` | Claim items waiting in your mailbox |
| `/traders` | View the five offline market traders |
| `/daily` | Claim your daily reward |
| `/job` | View your job and progression |
| `/job miner`, `/job farmer`, `/job hunter`, `/job trader` | Choose a job |
| `/crate` or `/crate open` | View or open crates |
| `/stats` | View your economy and survival stats |
| `/bounty` | View active bounties |
| `/bounty set <player> <amount>` | Place a bounty |
| `/baltop` | View the richest accounts |

Administrative commands are permission-protected:

- `/jmbadmin give <player> <amount>`
- `/jmbadmin price <item> <price>`

## Build from source

The repository includes a GitHub Actions workflow that builds the mod with Java 21 and uploads the JAR as a workflow artifact on pushes to `main`.

Locally, with Java 21 installed:

```bash
gradle clean build --no-daemon
```

The remapped mod JAR is created in `build/libs/`.

## Project notes

- All AI profiles and traders run locally; no API key, internet connection, online LLM, or external server is needed.
- AI profiles are lightweight tab-list entries plus persistent simulation data, not world entities.
- The interactive dashboard is a styled clickable chat menu, not a custom inventory GUI.
- CI confirms compilation and artifact creation. CI confirms compilation and artifact creation, not runtime correctness. The automatic rolling data copy protects the mod's economy file from many interrupted-save failures, but cannot protect the entire Minecraft world from unrelated corruption or hardware failure.

Repository: https://github.com/JMBYTGAMER/JMB-DonutSMP
