# Deco Outings

Suggests things to see, do and visit, one card at a time, and learns what you enjoy. An art deco Android app in the style of [Deco Weather](https://github.com/ejl191/weather) and [Deco Calories](https://github.com/ejl191/art-deco-calories). No account or ads, and no key needed.

## What it does

| Tab | Contents |
| --- | --- |
| Discover | One suggestion at a time, around you today or in a town you choose for your dates. Answer No, Not now or Yes |
| Liked | Everything you said yes to, here and elsewhere. Mark the ones you have been to. Also lists what you set aside with Not now on this trip |
| Plan | An optional itinerary built around opening hours, distance and meals |
| Settings | Tastes, history, Google Maps lists, extra sources, units, colors |

### How far it looks

Choose 1, 3, 6, 15, 30, 50, 75 or 100 miles (2 to 160 km) when you pick a place.

- Up to 15 miles it looks for everything: small galleries and parks as well as the famous places. If the map servers cannot get through that much around a big city, small places come from the nearest 6 miles.
- Beyond 15 miles it keeps to places that somebody has written about, so a day trip is worth the drive. Nearly a third of the suggestions are farther out.
- Places to eat come mostly from the nearest 2 to 3 miles. A Google Places key widens that to 30 miles, the farthest Google allows.
- Ticketed events, national parks and Recreation.gov cover the whole distance. Local calendars count when their town is within it.
- Historic places come from the nearest 15 miles, and beyond that only National Historic Landmarks do.

### The three answers

| Answer | What happens |
| --- | --- |
| Yes | Goes on your Liked list, and similar places come up more |
| Not now | Hidden for this trip only. It teaches the app nothing. Remove a place from the Not Now list under Liked to see it again |
| No | Never suggested again, and neither are places like it. No to one military museum hides military museums, not all museums |

Every answer can be undone. Under Settings, Tastes you can read everything that has been ruled out, change a no to cover just that one place, or allow it again. Liking something just as similar also brings that kind of place back.

## How it learns

- **Your answers.** Each yes and no counts toward the kind of place and its details, such as "Thai" or "natural history".
- **What you tell it.** Pick kinds you enjoy and kinds never to suggest.
- **Google Maps history.** Google has no way for apps to read your Timeline, but your phone can export it: Settings, Location, Location services, Timeline, Export Timeline data. Choose that file in the app. iPhone exports and older Google Takeout files work too. Places you went back to, or visited on trips, count for more.
- **Google Maps lists and reviews.** Google Takeout sends you a copy, and the app reads the zip. Places on "Want to go", starred places and your own lists come up first when you are near them. Favorites and good reviews teach it what you enjoy. Somewhere you gave one or two stars is never suggested. [How to get the file](docs/KEYS.md#google-maps-lists-and-reviews).
- **Where you go, if you turn it on.** The phone notes its position about every 15 minutes and remembers places you stay for 20 minutes or more. This is off to begin with, and leaves out wherever you spend the night.

Suggestions say why they were chosen, such as "Because you liked the Field Museum".

## Itineraries

Choose how you get around, your pace, when the day starts and ends, and which meals to plan. The app then:

- puts each place on a day it is open, and groups nearby places together
- fits meals in at the times you choose, close to where you will be
- keeps events at their set time, and outdoor places away from wet days
- fills free time with suggestions, if you want that
- lists anything that did not fit, and why

Travel times are estimates from the distance, not real routes. Where nobody has listed hours, the app assumes typical ones and marks the stop "hours unconfirmed".

## Sources

| Data | Source | Key |
| --- | --- | --- |
| Places and opening hours | OpenStreetMap | None |
| Descriptions, photos, how well known a place is | Wikipedia, Wikivoyage | None |
| Which places Atlas Obscura covers | Wikidata | None |
| Historic places in the United States | National Register of Historic Places, as recorded in Wikidata | None |
| Town, library, museum and venue events | Any [calendar you add](docs/KEYS.md#local-calendars) | None |
| Towns and weather | Open-Meteo | None |
| Ratings, prices, fuller hours | Google Places | [Your own](docs/KEYS.md#google-places), optional |
| Concerts, sports, shows | Ticketmaster | [Your own](docs/KEYS.md#ticketmaster), optional |
| National parks, things to do in them, ranger events | National Park Service | [Your own](docs/KEYS.md#national-park-service), optional |
| Campgrounds, tours, lakes and trails on federal land | Recreation.gov | [Your own](docs/KEYS.md#recreationgov), optional |

Atlas Obscura has no feed for apps. Wikidata records about 12,000 of the places it covers, so the app marks those and links to the Atlas Obscura page. It does not copy Atlas Obscura's text or photos.

Most of the National Register is private homes and offices. The app keeps the kinds of place you can go and see, such as churches, bridges, theaters, parks and forts.

Volunteers keep the OpenStreetMap data, so check hours before a long journey. The free services are shared and sometimes busy. The app then shows what it has and asks again by itself twice, 20 seconds apart.

## Privacy

Your answers, history, trips and plans stay on the phone, apart from the backup Android makes to your Google account if you have that turned on. Keys are left out of that backup.

To find places, the app sends the position you are looking around to the sources above. To recognize places in your history, it sends their positions to OpenStreetMap, or to Google if you added a key, but skips your home and work. For saved lists it sends the names as well. Calendars are fetched from the site that publishes them, and an address in one is looked up with Android's own address search, which on most phones is Google's.

## Build

Needs JDK 17 or later and the Android SDK (platform 36).

    ./gradlew :app:assembleRelease                      # app/build/outputs/apk/release
    ./gradlew :core:test :app:testDebugUnitTest         # screenshots in app/build/shots

Set `LIVE=1` to also run the tests that call the real services.

`core` is plain Kotlin: places, opening hours, taste, planning, history files and every source. `app` is the Android UI, storage and tracking.

### Automatic versions

Every code change is tested. Changes on the default branch are then signed and published under [Releases](https://github.com/ejl191/art-deco-activity-tool-/releases/latest) with a higher version number, so each installs over the last. This needs a repository secret named `SIGNING_KEY`: the base64 text of a zip of the `signing/` folder. Until it is there, changes are only tested.

### Signing

Release builds are signed with the permanent key in `signing/` (`deco-outings.p12` and `signing.properties`). Git ignores that folder. Android only installs an update signed with the same key, so keep a private backup and copy the folder into the project root before building a release. Without it, the build produces `app-release-unsigned.apk`, which will not install. For testing, use `assembleDebug`.

A Google key locked to the released app does not work in a debug build, which has a different fingerprint. The keys screen always shows the right one for the build it is in.

Typefaces are Limelight, Poiret One and Josefin Sans, under the SIL Open Font License (see `licenses/`).
