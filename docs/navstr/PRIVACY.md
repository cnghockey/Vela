# What NavSTR's own features send, and to whom

The base app's requests are in [PRIVACY.md](../../PRIVACY.md). This page lists what NavSTR adds. NavSTR has no server of its own that sees your trips.

| Feature | Who gets what |
|---|---|
| **Hearing road reports** (Settings > Navigation > Road alerts) | Four public Nostr relays (relay.damus.io, nos.lol, relay.primal.net, offchain.pub) are asked for the reports in the squares of about 20 by 40 km along your route, every 5 minutes during a drive. They see your internet address and those squares |
| **Sending a report, or answering "Still there?"** | The same relays, and everyone who reads them: the kind of report, the exact place, the time, and a key that your phone made. All reports from your phone carry the same key. Nothing is sent within 1 km of your saved Home or Work |
| **After a report expires** | NavSTR asks the relays to delete it, the next time the app opens. A relay can refuse |
| **Receiving zaps** | Your Lightning address becomes public, linked to the key of your reports. It goes to the relays above and to nostr.oxtr.dev. Remove it in the same settings |
| **Sending a zap** | The relays (to find the driver's address), the service behind that Lightning address, and your wallet. A zap can be public |
| **The wallet in the app** | The mint that holds the sats (mint.minibits.cash unless you change it) and npub.cash, which keeps zaps for you while the app is closed |
| **Your own wallet** | The relay that your Nostr Wallet Connect text names |
| **Road works and closures** | The road agencies whose area your route crosses. NavSTR downloads whole-area files, so your position is not in the request. Ontario's file comes from a copy on GitHub Pages |
| **Media controls** | Nobody. NavSTR reads the player's title and state on the phone |
| **Send a log** (Settings > Diagnostics) | Only when you tap it: how long searches and requests took, encrypted for the people who make NavSTR. No words, places or addresses |
