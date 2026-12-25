<p align="center"><img src="../docs/navstr/banner.png" alt="NavSTR: de-googled navigation" width="760"></p>

# NavSTR

**De-googled navigation for Android. You know where you're going. Google doesn't need to know it's you.**

No Google account. No Google Play Services. No Google code. No ads. Real live traffic.
And when a driver warns you about the police car behind the billboard, you can tip them in bitcoin.

[Download](https://github.com/cnghockey/navstr/releases/latest) · [What you get](#what-you-get) · [Is my road covered?](#is-my-road-covered) · [**Add your region**](#help-us-we-can-only-drive-so-many-roads) · [Privacy](#privacy-in-plain-words) · [Honest limits](#honest-limits)

## What you get

### 🕵️ De-googled, and still useful

- **It runs with no Google on the phone.** GrapheneOS, LineageOS, a normal phone: all fine.
- **You still get live traffic, opening hours, reviews and photos.** Your phone asks for them like a stranger with no login.
- **One switch cuts Google off completely.** Then NavSTR uses open data only, and downloaded maps work with no signal at all.
- **Moving the map around tells Google nothing.** Map tiles and most places come from open data.

### ⚡ Road reports that pay

- **Report** a crash, ice, a pothole, a closed road or an animal with strong opinions. Two taps.
- **Hear** what other drivers reported, about 30 seconds before you reach it.
- **Zap** the driver who warned you. You pass the spot, NavSTR asks "Still there?", you tap yes, and a few sats are on their way.
- **Get zapped** for your own reports, even while the app is closed.
- **Nobody owns it.** Reports travel over [Nostr](https://nostr.com), an open network. Other apps such as Roadstr and Roadbeacon share the same reports.
- **No signup to pay or get paid.** A small bitcoin wallet is in the app, or connect your own.

### 🚧 Road works, from the people who dig the holes

When you start a drive, NavSTR reads the official files of the road agencies along your route: works, closures and incidents. It asks again while you drive.
Without Google, a route can run into a closed road. Then NavSTR asks: "Go around?" It asks because a notice can say "closed" while cars drive past it every day.
Works planned for tonight are not announced at noon, and a closed ramp is not called a closed highway. [See the list](#is-my-road-covered).

### 💵 The toll before you go

- The price is next to the route, for your E-ZPass or transponder, or without one.
- The no-toll choice is one tap away, with its real cost: "No tolls: 6 h 48 min (16 min longer)".
- When NavSTR doesn't know a part of the price, it says "Toll at least". Surprises are for birthdays.

Today: the New York Thruway, New York City's bridges and tunnels, Highway 407 in Ontario, and the A-25 and A-30 bridges near Montreal.

### 🎵 Your music stays on the screen

Play, pause and skip from the map. It works with **any app that shows its controls in your notifications**: music, podcasts, audiobooks, NewPipe, and yes, the modded ones too. We don't ask questions.
Turn on 30-second jumps for podcasts. Change the speed when your player allows it.

### 🛣️ Small things that you notice on day two

- Your routes show at once. The turn details fill in behind them.
- The time to your next stop follows the real road, not an average of the whole trip.
- Home is one tap from the map.
- "Gas on my way" stays on your way: leave out the places that add too many minutes.
- Speed camera alerts follow the law where you are. In France you hear "danger zone". In Germany and Switzerland, NavSTR suddenly has nothing to say.

And what you expect from any map app: lane guidance, speed limits, gas prices, public transit, offline maps, spoken directions from a voice that runs on your phone, and routes that avoid license plate cameras.

## Is my road covered?

**Driver reports and zaps** have no border.

**Official road works and closures:**

| Region | Covered |
|---|---|
| **Canada** | Quebec's autoroutes and numbered routes, Ontario's highways, British Columbia, Montreal, Quebec City, Ottawa, Toronto |
| **United States** | New York Thruway, Delaware, Florida, Idaho, Indiana, Iowa, Kansas, Kentucky, Maine, Maryland, Minnesota, Mississippi, Missouri, New Hampshire, North Dakota, South Dakota, Vermont, Washington, Wisconsin. New York State's other roads, with a free login from the state |
| **Europe** | German motorways, French national roads |
| **Your region** | Not there? That's the next chapter. |

## Help us: we can only drive so many roads

You know your roads better than we do. You don't need to write code.

| You can | How |
|---|---|
| **Add your country, state or city** | Many road agencies publish their works and closures as open data. Find the link and [send it to us](https://github.com/cnghockey/navstr/issues/new?template=add_region.yml). A region that uses a common format (WZDx, Open511) is often one line of code. |
| **Add a toll road** | Send the link to the official price list, and tell us how the road bills you. |
| **Report what you see** | The first driver to report in a town is a pioneer. The second one is a community. |
| **Test it where you live** | Wrong turn? Silly pronunciation? A route through a lake? Open an issue. |
| **Translate** | The newest screens speak only English and French. Your language is welcome. |
| **Draw, film, write** | Icons, a short video, a better sentence on this page. |
| **Write code** | [CONTRIBUTING.md](../CONTRIBUTING.md) has the ground rules. The road agencies are in [`RoadEventSources.kt`](../core/src/main/java/app/vela/core/data/RoadEventSources.kt). |

⚠ Before you send a screenshot or a log, check that it doesn't show where you live.

## Privacy in plain words

- **No account, and no server of ours.** Your saved places and your history stay on your phone.
- **A road report is public.** It shows the exact place and time, signed by a key that your phone made. So NavSTR sends none around your saved Home or Work, and the middle of that quiet circle is another street. And it asks the network to delete your reports once they expire.
- **To be paid, you publish a Lightning address.** Anyone can link it to the reports from your phone. It is your choice, and you can remove it.
- **Search, place details, driving routes and traffic come from Google,** asked with no login. Google sees your IP, your question, and where a route starts and ends. For your saved Home and Work it gets another street about 500 m away instead. With the roads of your region on the phone, the phone finds the last streets itself, and no server gets your door for a drive, a walk or a bike ride. With Tor on, it sees the question and not your IP: NavSTR asks you once, and the switch is in Settings. The switch "Use NavSTR without Google" stops all of it.

Who gets what, feature by feature: [NavSTR's own features](../docs/navstr/PRIVACY.md) and [the base app](../PRIVACY.md).

## Install

1. Download the APK from the [latest release](https://github.com/cnghockey/navstr/releases/latest).
2. Open it on your phone. Android asks you to allow installs from your browser: allow it, then tap **Install**.
3. For road reports and media controls, say yes on the "Drive extras" page of the first start.

The app tells you when a new version is out.

## Honest limits

- **NavSTR is in beta.** If it tells you to drive into a lake, believe the lake.
- **The report network is young.** On many roads you will be the first to report. Somebody has to be.
- **The wallet in the app is for small change.** It uses ecash (Cashu): a service called a mint holds the sats, not your phone. If the mint closes, they are lost. Write down the 12 words. It holds at most 5,000 sats and needs a 64-bit (arm64) phone.
- **New York City bridge and tunnel prices are valid until February 28, 2027.** The operator plans an increase after that, and an update will bring the new prices.

## Why an ostrich?

It is the mascot of Nostr. It runs at 70 km/h, it has the biggest eyes of any land animal, and it can't fly, so it cares a lot about roads.

## Support

A report helped you? Zap the driver. That is the point of the app.

NavSTR itself helped you? Send us a few sats:

⚡ **`sats4ai@blink.sv`** (a Bitcoin Lightning address: pay it from any Lightning wallet)

Not this time? That's cool too. A star on this page helps other drivers find it.

## License and credits

NavSTR is free software under the [GPL-3.0](../LICENSE).

It is a modified version of [Vela Maps](https://github.com/PimpinPumpkin/Vela) by PimpinPumpkin and contributors, changed since November 2026. Vela's authors did not make NavSTR and do not check it: please [report NavSTR problems here](https://github.com/cnghockey/navstr/issues), not there. The [original README](../README.md) describes the base app and its data sources.

The app contains [Tor](https://www.torproject.org), packed for Android by the [Guardian Project](https://github.com/guardianproject/tor-android) ([licenses](../app/src/main/assets/licenses/Tor.txt)). NavSTR is not made or endorsed by the Tor Project.

Map data © [OpenStreetMap](https://www.openstreetmap.org/copyright) contributors. Contains information licensed under the [Open Government Licence - Ontario](https://www.ontario.ca/page/open-government-licence-ontario).

*Serious maps, by people who don't take themselves seriously.*
