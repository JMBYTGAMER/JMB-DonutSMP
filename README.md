# JMB DonutSMP Offline

A lightweight, Donut-inspired economy and progression mod for **Minecraft Java 1.21.11 + Fabric**. Designed for offline and single-player worlds, with autonomous local trader agents instead of a required online economy service.

## What's new in 1.3.0

- **Clickable JMB dashboard** — use `/jmb` or `/menu` for a styled chat dashboard with shortcuts to the main features.
- **In-game command guide** — use `/jmb help` for examples and quick access to common commands.
- **Offline trader agents** — five simulated traders create market activity locally.
- **Live economy** — supply, demand and trader activity influence market prices.
- **Player trading** — shop, auction listings, escrow-backed buy orders and mailbox delivery.
- **Progression** — Miner, Farmer, Hunter and Trader jobs with XP and sale bonuses.
- **Daily rewards and crates** — claim daily rewards, build a streak and use earned crate keys.
- **PvP bounties and statistics** — place bounties, claim them through player kills and track account stats.
- **Persistent saves** — balances, market activity, listings, orders, mailbox items and progression are saved in the world.

## Requirements

- Minecraft Java Edition **1.21.11**
- Fabric Loader **0.18.0 or newer**
- Fabric API for Minecraft 1.21.11
- Java **21 or newer**

## Install

1. Install Fabric Loader for Minecraft 1.21.11.
2. Install the matching Fabric API.
3. Put `jmb-donutsmp-offline-1.3.0.jar` in your Fabric `mods` folder.
4. Launch the world or server.

For a single-player world, put the mod in your local instance's `mods` folder. For a dedicated server, put it in the server's `mods` folder. The dashboard is chat-based and uses server commands; a custom client-side screen is not required.

**Before updating an existing world:** make a backup first. The economy data is stored in `jmb_donutsmp.properties` in the world folder.

## Main commands

| Command | Purpose |
|---|---|
| `/jmb` or `/menu` | Open the clickable dashboard |
| `/jmb help` | Open the in-game command guide |
| `/balance` | View your balance |
| `/pay <player> <amount>` | Pay another player |
| `/shop` | Browse shop prices |
| `/shop buy <item> <amount>` | Buy items |
| `/sell <item> <amount>` | Sell items held in your main hand |
| `/sellall` | Sell supported items in your main inventory |
| `/worth` | Check the value of your held stack |
| `/market` | Browse live prices and trends |
| `/ah` | Browse auction listings |
| `/ah list <item> <amount> <price>` | List the held item |
| `/ah buy <id> [amount]` | Buy all or part of a listing |
| `/ah mine` | View your own listings |
| `/ah cancel <id>` | Cancel your listing |
| `/order <item> <amount> <maxPrice>` | Create an escrow-backed buy order |
| `/orders` | View active buy orders |
| `/ordercancel <id>` | Cancel your order and refund remaining escrow |
| `/mail` | Claim items waiting in your mailbox |
| `/traders` | View the offline trader agents |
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

- The trader agents are deterministic/local game simulations, not online players or cloud AI.
- No API key or internet connection is needed for the in-game economy.
- The interactive dashboard is a styled clickable chat menu, not a custom inventory GUI.
- A successful CI build confirms source compilation and artifact creation; always test in a backed-up Minecraft world before using it on a long-running save.

Repository: https://github.com/JMBYTGAMER/JMB-DonutSMP
