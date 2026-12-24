# What NavSTR's own features send, and to whom

The base app's requests are in [PRIVACY.md](../../PRIVACY.md). This page lists what NavSTR adds. NavSTR has no server of its own that sees your trips.

| Feature | Who gets what |
|---|---|
| **Driving from or to your saved Home or Work** | Google does not get that place. It gets another point: a street 250 to 750 m away, picked at random once and then always the same. routing.openstreetmap.de, an open router, gives the last streets, so it gets the real place, as it does for every route. More below |
| **Hearing road reports** (Settings > Navigation > Road alerts) | Four public Nostr relays (relay.damus.io, nos.lol, relay.primal.net, offchain.pub) are asked for the reports in the squares of about 20 by 40 km along your route, every 5 minutes during a drive. They see your internet address and those squares |
| **Sending a report, or answering "Still there?"** | The same relays, and everyone who reads them: the kind of report, the exact place, the time, and a key that your phone made. All reports from your phone carry the same key. Nothing is sent within 1 km of your saved Home or Work |
| **After a report expires** | NavSTR asks the relays to delete it, the next time the app opens. A relay can refuse |
| **Receiving zaps** | Your Lightning address becomes public, linked to the key of your reports. It goes to the relays above and to nostr.oxtr.dev. Remove it in the same settings |
| **Sending a zap** | The relays (to find the driver's address), the service behind that Lightning address, and your wallet. A zap can be public |
| **The wallet in the app** | The mint that holds the sats (mint.minibits.cash unless you change it) and npub.cash, which keeps zaps for you while the app is closed |
| **Your own wallet** | The relay that your Nostr Wallet Connect text names |
| **Road works and closures** | The road agencies whose area your route crosses. NavSTR downloads whole-area files, so your position is not in the request. Ontario's file comes from a copy on GitHub Pages |
| **"Go around?"** at a closed road | When you tap "Go around": valhalla1.openstreetmap.de, an open router, gets the start, stops and end of the trip, and the part of the road to leave out. Then the way around is asked for like any other route |
| **Media controls** | Nobody. NavSTR reads the player's title and state on the phone |
| **Listen for tunnel beacons** (a test, off by default) | Nobody. The phone listens to Bluetooth during a drive and keeps counts for the last ten drives: how many beacons, how many tunnels, how many other devices. No beacon's number, no device's address, no place |
| **Send a log** (Settings > Diagnostics) | Only when you tap it: how long searches and requests took, and the tunnel beacon counts, encrypted for the people who make NavSTR. No words, places or addresses |

## Home and Work

There is nothing to switch on. Save a place as Home or Work, and from then on:

- **A drive from or to it** goes to Google with the other point in its place. You keep Google's traffic for the trip, except on the last few streets.
- **Near it** (within 1 km of the other point), Google does not get your position: not in a route, not in a check during the drive, not in a search.
- **On foot, by bicycle or by public transit** from or to it, or with it as a stop on the way, NavSTR does not ask Google. You get the open routers' answer, without Google's traffic.
- **A pin on it** is looked up in OpenStreetMap, not at Google.

This is what Google can still learn:

- Your internet address. It gives your provider and often your city.
- The address of your home, when you type it in the search box. Setting Home the first time is such a search, and so is opening the page of a place next door.
- The part of the map you look at, when you turn on the traffic layer, zoom in far on the satellite map, or open Street View.
- That the same phone often drives to the same street near your home.

"Use NavSTR without Google" (Settings > Privacy) stops all of it.
