<p align="center"><img src="../docs/navstr/banner.png" alt="NavSTR: de-googled navigation" width="760"></p>

# NavSTR

**De-googled navigation for Android. You know where you're going. Google doesn't need to know it's you.**

Live traffic, through Tor. When you drive home, your address stays on your phone. No Google account, no Play Services, no Google code, no ads, no server of ours.
And when a driver warns you about the police car behind the billboard, you can tip them in bitcoin. Or just wave. [The wallet is optional](#-bitcoin-is-optional).

[**Download**](https://github.com/cnghockey/navstr/releases/latest) · [Anonymity](#-anonymity-first) · [Bitcoin is optional](#-bitcoin-is-optional) · [All the features](#all-the-features) · [Is my road covered?](#is-my-road-covered) · [**Add your region**](#help-us-we-can-only-drive-so-many-roads) · [Honest limits](#honest-limits)

<p align="center">
<img src="../docs/screenshots/05-navigation.png" width="185" alt="Turn-by-turn navigation with the speed limit">
<img src="../docs/screenshots/04-directions.png" width="185" alt="Two routes, with the license plate cameras counted on each">
<img src="../docs/screenshots/01-map.png" width="185" alt="The map, drawn from open data">
<img src="../docs/screenshots/03-place.png" width="185" alt="A place page">
</p>
<p align="center"><sub>Screens of the base app, in Davis, California. The newest cards (road reports, Tor, media controls) are not in these pictures yet.</sub></p>

## 🥷 Anonymity first

A map app knows where you live, where you work and when you are out. For a bitcoiner, a database with all of that is not an ad problem. It is a front door problem. So:

| What Google gets | Google Maps app, signed in | NavSTR with Tor | NavSTR without Google |
|---|---|---|---|
| **Who you are** | Your account | No account, no login | Nothing |
| **Your IP** | Yes | The IP of a Tor exit | Nothing |
| **Your Home and Work** | Yes, when you save them | Another street, 250 to 750 m away | Nothing |
| **Your searches and trips** | Yes, in your account | Yes, from "somebody on Tor" | Nothing |
| **Your saved places and history** | Yes, in your account | No, they stay on your phone | Nothing |
| **What you get back** | Everything | Live traffic, hours, reviews, photos | Open maps, and routes without live traffic |

### How it works

- **Tor is built in.** On the first start, NavSTR asks: "Turn on Tor for NavSTR?" One tap. Google then sees the IP of a Tor exit, so it can't use yours to follow you over time. Nothing else to install.
- **It never fails in silence.** If Tor drops, NavSTR stops asking Google, and a card stays on the screen: "Reconnect", or "Go on without Tor". Only you can choose the second one, and only for that trip.
- **Your door stays on your phone.** Save your Home and Work, and Google gets another street in their place. It is picked at random once and is then always the same, because a new one each day would draw a circle around your house. The phone works out the last streets by itself, with the roads of your region (NavSTR offers the download).
- **Your road reports don't point home.** They are public, so none is sent near your Home or Work. The middle of that quiet circle is the other street, not your house.
- **No account, and no server of ours.** We can't lose, sell or hand over your trips. We never had them.
- **A new visitor every week.** Google ties requests together with a cookie. NavSTR throws it away each week. You can make that each day, or each time you open the app.
- **One switch cuts Google off completely.** "Use NavSTR without Google" gives you open data only. Downloaded maps work with no signal at all.
- **License plate cameras are on the map.** NavSTR counts them on each route and can take a way around them.
- **No Google on the phone needed.** GrapheneOS, LineageOS, a normal phone: all fine.

### What it can't hide

We prefer that you read it here.

- **Google still sees what you ask,** and it can link the trips of one session, a week by default. Tor hides who asks, not the question.
- **An address you type in the search box goes to Google.** Set your Home by standing there, or with a pin on the map.
- **Without the roads of your region on the phone,** Google still gets only the other street, but an open router gets your real door for the last streets. Say yes to the download.
- **Public transit and shared bikes** need your real stop, so an open trip planner (Transitous) gets the real place.
- **The traffic layer, close-up satellite pictures and Street View** show Google which area you look at. So does the map itself in places where we have no open data on shops.
- **Tor is only for Google.** The map servers, open routers, road agencies and Nostr relays see your IP, like any website. Your internet provider sees that you use Tor, not what for.
- **A road report is public:** the kind, the exact place, the time, and a key that your phone made. NavSTR asks the network to delete it once it expires. A relay can refuse.

Who gets what, feature by feature: [what NavSTR adds](../docs/navstr/PRIVACY.md) and [the base app](../PRIVACY.md).

## ⚡ Bitcoin is optional

**You can use all of NavSTR with no wallet, no sats and no signup.** Navigation, live traffic, Tor, hearing road reports and sending your own work without one. A wallet does one thing here: it lets drivers thank each other with a few sats, called a zap.

| You want to | You need |
|---|---|
| **Just drive** | Nothing. NavSTR makes no wallet unless you ask for one. |
| **Zap from a wallet you already have** | Connect it with Nostr Wallet Connect. |
| **Get zapped for your reports** | A Lightning address, from any wallet. It becomes public, next to your reports. |
| **Do both with no other app** | Turn on the small ecash wallet in the app. One switch, no signup. |

The wallet in the app uses ecash (Cashu). A service called a mint holds the sats, not your phone. If the mint closes, they are lost. So it is for small change: it holds 5,000 sats at most. Write down its 12 words.

## All the features

### 🚨 Road reports, from drivers

<p align="center"><img src="../docs/navstr/reports.svg" width="760" alt="The twelve kinds of road report, each with its icon: police, crash, hazard, traffic jam, road work, road closed, speed camera, pothole, ice, fog, animal, bad road"></p>

- **Report** what you see in two taps. Big buttons, one icon each. Animals with strong opinions included.
- **Hear** what other drivers reported, about 30 seconds before you reach it, with its icon on the screen.
- **"Still there?"** You pass the spot, NavSTR asks, you tap yes or no. The map stays honest.
- **Zap** the driver who warned you with that same tap, [if you want to](#-bitcoin-is-optional).
- **Nobody owns it.** Reports travel over [Nostr](https://nostr.com), an open network. Other apps such as Roadstr and Roadbeacon share the same reports.

### 🚧 Road works, from the people who dig the holes

When you start a drive, NavSTR reads the official files of the road agencies along your route: works, closures and incidents. It asks again while you drive.
Without Google, a route can run into a closed road. Then NavSTR asks: "Go around?" It asks because a notice can say "closed" while cars drive past it every day.
Works planned for tonight are not announced at noon, and a closed ramp is not called a closed highway. [See the list](#is-my-road-covered).

### 🧭 Navigation

- Routes with live traffic, colored by how bad it is, and an offer when a faster way opens up.
- Lanes, exit numbers, road shields, your speed and the speed limit.
- A natural voice that runs on your phone. Nothing you hear or say goes to a speech service.
- Alerts for speed cameras, license plate cameras, speeding and a lower limit ahead. Speed camera alerts follow the law where you are: in France you hear "danger zone", and in Germany and Switzerland NavSTR suddenly has nothing to say.
- Stops, saved routes, avoid tolls, highways, ferries or cameras, "leave at" and "arrive by".
- It keeps going in a tunnel, over the lock screen and in a small window over other apps.
- By car, on foot, by bike, or along a GPX track.
- Android Auto screens. A car accepts an app from outside the Play Store only in some setups: [how to try](../docs/ANDROID-AUTO.md).

### 💵 The toll before you go

- The price is next to the route, for your E-ZPass or transponder, or without one.
- The no-toll choice is one tap away, with its real cost: "No tolls: 6 h 48 min (16 min longer)".
- When NavSTR doesn't know a part of the price, it says "Toll at least". Surprises are for birthdays.

Today: the New York Thruway, New York City's bridges and tunnels, Highway 407 in Ontario, and the A-25 and A-30 bridges near Montreal.

### 🎵 Your music stays on the screen

Play, pause and skip from the map. It works with **any app that shows its controls in your notifications**: music, podcasts, audiobooks, NewPipe, and yes, the modded ones too. We don't ask questions.
Turn on 30-second jumps for podcasts. Change the speed when your player allows it.

### 🔎 Search and places

- Hours, reviews, photos, busy times, phone and website, asked for like a stranger with no login.
- Gas prices on the map, and "gas on my way" that stays on your way: leave out the places that add too many minutes.
- Say it or type it: "take me home", "nearest pharmacy", "what's my ETA". Your voice is turned into text on the phone.
- Street View and satellite pictures in the app.
- Lists with notes, saved routes, where you parked, and import of a shared Google Maps list. All of it can be backed up to a file.

### 📴 No signal, no problem

Download an area, a state or a country. The map, its places, addresses, search and spoken navigation then work with no connection.

### 🚌 Public transit

Departure boards from open timetables, trips with live delays, and a guide that tells you when to get off.

### 🛣️ Small things that you notice on day two

- Your routes show at once. The turn details fill in behind them.
- The time to your next stop follows the real road, not an average of the whole trip.
- Home is one tap from the map.
- 22 languages, light and dark, and every screen works with a keypad.
- The arrow can be a rubber duck.

The base app's full list is in [FEATURES.md](../FEATURES.md).

## Is my road covered?

**Driver reports** have no border.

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
| **Test it where you live** | Wrong turn? Silly pronunciation? A route through a lake? [Open an issue](https://github.com/cnghockey/navstr/issues/new/choose). |
| **Translate** | The newest screens speak only English and French. Your language is welcome. |
| **Draw, film, write** | Icons, a short video, a better sentence on this page. |
| **Write code** | [CONTRIBUTING.md](../CONTRIBUTING.md) has the ground rules. The road agencies are in [`RoadEventSources.kt`](../core/src/main/java/app/vela/core/data/RoadEventSources.kt). |

⚠ Before you send a screenshot or a log, check that it doesn't show where you live.

## Install

1. Download `navstr-all.apk` from the [latest release](https://github.com/cnghockey/navstr/releases/latest). It needs Android 8 or newer.
2. Open it on your phone. Android asks you to allow installs from your browser: allow it, then tap **Install**.
3. The first start asks you: Google or not, Tor, road reports, and the wallet (off unless you turn it on).

The app tells you when a new version is out. To look yourself: Settings > About > Check for updates.

## Honest limits

- **NavSTR is in beta.** If it tells you to drive into a lake, believe the lake.
- **The report network is young.** On many roads you will be the first to report. Somebody has to be.
- **Tor costs a little time.** Most answers took 1 to 2.5 seconds in our test, some 10 or more. Some networks block Tor.
- **The wallet in the app** needs a 64-bit (arm64) phone. Almost every recent phone is one.
- **New York City bridge and tunnel prices are valid until February 28, 2027.** The operator plans an increase after that, and an update will bring the new prices.

## Why an ostrich?

It is the mascot of Nostr. It runs at 70 km/h, it has the biggest eyes of any land animal, and it can't fly, so it cares a lot about roads.

And no, it doesn't put its head in the sand. That's a myth. It just doesn't tell Google where the sand is.

## Support

A report helped you? Zap the driver. That is the point of the zaps.

NavSTR itself helped you? Send us a few sats:

⚡ **`sats4ai@blink.sv`** (a Bitcoin Lightning address: pay it from any Lightning wallet)

Not this time? That's cool too. A star on this page helps other drivers find it.

## License and credits

NavSTR is free software under the [GPL-3.0](../LICENSE).

It is a modified version of [Vela Maps](https://github.com/PimpinPumpkin/Vela) by PimpinPumpkin and contributors, changed since November 2026. Vela's authors did not make NavSTR and do not check it: please [report NavSTR problems here](https://github.com/cnghockey/navstr/issues), not there. The [original README](../README.md) describes the base app and its data sources.

The app contains [Tor](https://www.torproject.org), packed for Android by the [Guardian Project](https://github.com/guardianproject/tor-android) ([licenses](../app/src/main/assets/licenses/Tor.txt)). NavSTR is not made or endorsed by the Tor Project. The icons are [Material Symbols](https://fonts.google.com/icons) (Apache 2.0).

Map data © [OpenStreetMap](https://www.openstreetmap.org/copyright) contributors. Contains information licensed under the [Open Government Licence - Ontario](https://www.ontario.ca/page/open-government-licence-ontario).

*Serious maps, by people who don't take themselves seriously.*
