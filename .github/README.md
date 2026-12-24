<p align="center"><img src="../docs/navstr/banner.png" alt="NavSTR: maps where a good warning earns sats" width="760"></p>

# NavSTR

**Maps and turn-by-turn navigation for Android, where drivers warn each other and a good warning earns sats.**

No account. No ads. No Google Play Services. Free and open source.

[Download](https://github.com/cnghockey/navstr/releases/latest) · [What you get](#why-navstr) · [Road coverage](#road-works-and-closures-where-they-work) · [Privacy](#privacy-in-plain-words) · [Limits](#honest-limits) · [Support](#support)

## Why NavSTR

### ⚡ Road reports that pay

- **See it, tap it.** Police, crash, road closed, ice, pothole, animal: twelve kinds of report, two taps from the map.
- **Hear it in time.** NavSTR says what is on your route about 30 seconds before you reach it, and how long ago it was reported.
- **Send sats.** You pass the spot and NavSTR asks "Still there?". Tap yes, and a few sats go to the driver who warned you.
- **Receive sats.** Your own good reports earn zaps, even while the app is closed.
- **No company in the middle.** Reports travel over [Nostr](https://nostr.com), an open network. Apps that use the same format, such as Roadstr and Roadbeacon, see your reports, and you see theirs.
- **No signup to pay or get paid.** A small bitcoin wallet is in the app. You already have a wallet? Connect it with Nostr Wallet Connect.

### 🚧 Road works and closures, from the people who run the roads

When you start a drive, NavSTR reads the official files of the road agencies along your route: works, closures and incidents. It asks again while you drive.
It covers 18 US states, the New York Thruway, Quebec, Ontario, British Columbia, the German motorways and France's national roads.
[See the full list](#road-works-and-closures-where-they-work).

Works planned for tonight are not announced at noon, and a closed ramp is not called a closed highway.

### 💵 The toll before you go

- **The price is next to the route:** the New York Thruway, the bridges and tunnels of New York City, Highway 407 in Ontario, the A-25 and A-30 bridges near Montreal.
- **It asks once** if you have an E-ZPass or a transponder, then shows the price that you pay.
- **The no-toll choice is one tap away,** with the real cost in time: "No tolls: 6 h 48 min (16 min longer)".
- **When a part of the total is unknown, it says "Toll at least".** You never get a total that looks complete and is not.

### 🎵 Your music on the same screen

Play, pause and skip without leaving the map. It works with any player that shows its controls in your notifications: music, podcasts, audiobooks, or video apps such as NewPipe.
Turn on 30-second jumps for podcasts. Change the speed when your player allows it.

### 🛣️ Made by people who drive

- **Your routes show at once.** The turn details fill in behind them.
- **The time to your next stop follows the real road,** not an average of the whole trip.
- **Home is one tap** from the map.
- **"Gas on my way" stays on your way.** Leave out the places that add too many minutes.
- **Speed camera alerts follow the law of the country you are in.** In France you hear "danger zone". In Germany and Switzerland the app says nothing.

### 🗺️ And all that you expect from a map app

Live traffic, lane guidance, speed limits, opening hours, reviews, photos, gas prices, public transit, offline maps, spoken directions from a voice that runs on your phone, and routes that avoid license plate cameras.

## Privacy in plain words

- **No account and no server of ours.** Your saved places and your history stay on your phone.
- **A road report is public.** It shows the exact place and time, signed by a key that your phone made. So NavSTR sends none within 1 km of your saved Home or Work, and it asks the network to delete your reports once they expire.
- **To be paid, you publish a Lightning address.** Anyone can link it to the reports from your phone. It is your choice, and you can remove it.
- **Search, place details and traffic come from Google.** Your phone asks for them as a visitor with no login. One switch, "Use NavSTR without Google", turns that off and uses open data only.

Who gets what, feature by feature: [NavSTR's own features](../docs/navstr/PRIVACY.md) and [the base app](../PRIVACY.md).

## Road works and closures: where they work

| Region | Covered |
|---|---|
| **Canada** | Quebec's autoroutes and numbered routes, Ontario's highways, British Columbia, Montreal, Quebec City, Ottawa, Toronto |
| **United States** | New York Thruway, Delaware, Florida, Idaho, Indiana, Iowa, Kansas, Kentucky, Maine, Maryland, Minnesota, Mississippi, Missouri, New Hampshire, North Dakota, South Dakota, Vermont, Washington, Wisconsin. New York State's other roads, with a free login from the state |
| **Europe** | German motorways, French national roads |

Reports from drivers and zaps have no border: they follow the law of the place, nothing else.

## Install

1. Download the APK from the [latest release](https://github.com/cnghockey/navstr/releases/latest).
2. Open it on your phone. Android asks you to allow installs from your browser: allow it, then tap **Install**.
3. For road reports and media controls, say yes on the "Drive extras" page of the first start.

The app tells you when a new version is out.

## Honest limits

- **NavSTR is in beta.** Keep your eyes on the road and trust the signs first.
- **The report network is young.** On many roads you will be the first to report. That is also why your reports matter.
- **The wallet in the app is for small change.** It uses ecash (Cashu): a service called a mint holds the sats, not your phone. If the mint closes, they are lost. Write down the 12 words. It holds at most 5,000 sats and needs a 64-bit (arm64) phone.
- **New York City bridge and tunnel prices are valid until February 28, 2027.** The operator plans an increase after that, and an update will bring the new prices.
- **The newest screens are in English and French.** The rest of the app speaks more than 20 languages.

## Support

A report that helped you? Zap the driver. That is the point of the app.

If NavSTR itself helped you, send us a few sats:

⚡ **`sats4ai@blink.sv`** (a Bitcoin Lightning address: pay it from any Lightning wallet)

Not this time? A star on this page helps other drivers find it.

## License and credits

NavSTR is free software under the [GPL-3.0](../LICENSE).

It is a modified version of [Vela Maps](https://github.com/PimpinPumpkin/Vela) by PimpinPumpkin and contributors, changed since November 2026. Vela's authors did not make NavSTR and do not check it: please [report NavSTR problems here](https://github.com/cnghockey/navstr/issues), not there. The [original README](../README.md) describes the base app and its data sources.

Map data © [OpenStreetMap](https://www.openstreetmap.org/copyright) contributors. Contains information licensed under the [Open Government Licence - Ontario](https://www.ontario.ca/page/open-government-licence-ontario).
