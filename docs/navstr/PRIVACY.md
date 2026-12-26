# What NavSTR's own features send, and to whom

The base app's requests are in [PRIVACY.md](../../PRIVACY.md). This page lists what NavSTR adds. NavSTR has no server of its own that sees your trips.

| Feature | Who gets what |
|---|---|
| **Driving from or to your saved Home or Work** | No server gets that place, if the roads of your region are on the phone. Google and routing.openstreetmap.de, an open router, get another point: a street 250 to 750 m away, picked at random once and then always the same. The phone works out the last streets itself. Without those roads, the open router is asked for the last streets, and it gets the real place. More below |
| **Tor: hide my IP from Google** (asked at the first start; Settings > Privacy) | Google gets the same searches and trips, but from the address of a Tor computer. Your internet provider sees that the phone uses Tor, and not what for. The first Tor computer sees your address and not what you ask. The last one sees that somebody asks Google, and not who. More below |
| **Hearing road reports** (Settings > Navigation > Road alerts) | Four public Nostr relays (relay.damus.io, nos.lol, relay.primal.net, offchain.pub) are asked for the reports in the squares of about 20 by 40 km along your route, every 5 minutes during a drive. They see your IP and those squares |
| **Sending a report, or answering "Still there?"** | The same relays, and everyone who reads them: the kind of report, the exact place, the time, and a key that your phone made. All reports from your phone carry the same key. Nothing is sent around your saved Home or Work: not within 1 km of the other point (see the first row), so the empty circle on the map doesn't have your home in its middle |
| **After a report expires** | NavSTR asks the relays to delete it, the next time the app opens. A relay can refuse |
| **Receiving zaps** | Your Lightning address becomes public, linked to the key of your reports. It goes to the relays above and to nostr.oxtr.dev. Remove it in the same settings |
| **Sending a zap** | The relays (to find the driver's address), the service behind that Lightning address, and your wallet. A zap can be public |
| **The wallet in the app** (optional: there is none until you create it) | The mint that holds the sats (mint.minibits.cash unless you change it) and npub.cash, which keeps zaps for you while the app is closed |
| **Your own wallet** | The relay that your Nostr Wallet Connect text names |
| **Road works and closures** | The road agencies whose area your route crosses. NavSTR downloads whole-area files, so your position is not in the request. Ontario's file comes from a copy on GitHub Pages |
| **"Go around?"** at a closed road | When you tap "Go around": valhalla1.openstreetmap.de, an open router, gets the start, stops and end of the trip (the other point for your Home or Work), and the part of the road to leave out. Then the way around is asked for like any other route |
| **Media controls** | Nobody. NavSTR reads the player's title and state on the phone |
| **Listen for tunnel beacons** (a test, off by default) | Nobody. The phone listens to Bluetooth during a drive and keeps counts for the last ten drives: how many beacons, how many tunnels, how many other devices. No beacon's number, no device's address, no place |
| **Send a log** (Settings > Diagnostics) | Only when you tap it: how long searches and requests took, and the tunnel beacon counts, encrypted for the people who make NavSTR. No words, places or addresses |

## Home and Work

There is nothing to switch on. Save a place as Home or Work, and from then on:

- **A drive from or to it** goes to Google and to the open router with the other point in its place. You keep Google's traffic for the trip, except on the last few streets. The phone finds those by itself.
- **Near it** (within 1 km of the other point), Google does not get your position: not in a route, not in a check during the drive, not in a search.
- **On foot or by bicycle** from or to it, the phone finds the way alone. No server is asked.
- **A pin on it** is looked up on your phone only.

The phone needs the roads of your region for this. NavSTR offers the download when you save the place (about 80 MB for Quebec). If you say no, Google still gets only the other point, but the open router gets the real place for the last streets.

**How to set it:** stand there, or pick it on the map. An address you type while you set Home or Work is looked up on your phone only. An address you type in the normal search box goes to Google, so don't look for your home there.

This is what others can still learn:

- Your IP, unless you turn on Tor (next part). It gives your provider and often your city.
- The address of your home, when you type it in the normal search box, or when you searched for it or put a pin on it before you saved it. Opening the page of a place next door comes close to it.
- The part of the map you look at, when you turn on the traffic layer, zoom in far on the satellite map, or open Street View.
- That the same phone often drives to the same street near your home.
- **Public transit and shared bikes:** Transitous, the open trip planner, gets the real place. It needs it to find your stop.

"Use NavSTR without Google" (Settings > Privacy) stops what Google gets. Transitous is still asked.

## Tor: your IP

NavSTR asks once: "Turn on Tor for NavSTR?" You can change the answer in Settings > Privacy. What NavSTR asks Google then goes through [Tor](https://www.torproject.org), a free network that passes a request along three computers so that the last one doesn't know who asked. There is nothing else to install, no account and nothing to pay.

- **Only Google.** The map, the open routers, the road agencies and the road reports are asked as before. They see your IP.
- **Never directly.** While Tor isn't connected, NavSTR doesn't ask Google. Search and routes then use open map data, without Google's traffic. A card says so and stays until Tor is back, with two choices: "Reconnect", or "Go on without Tor". Only the second one lets Google see your IP, and only until your trip ends or you leave NavSTR.
- **A little slower.** Most answers took 1 to 2.5 seconds in our test, some 10 or more. About one path in 30 was refused by Google. NavSTR then tries another one.
- **Google still sees what you ask,** and ties your requests together for as long as one Google session lasts. That is a setting on the same page.
- **It doesn't cover** what Android itself sends to Google, or a link you open in your browser.
