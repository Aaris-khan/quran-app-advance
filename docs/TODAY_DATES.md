# Dates on Today

Tap the date card above **Continue reading**. The left side follows the Hijri calendar and the right side follows the selected clock's Gregorian date. The time and sunset shown below use the same clock. Each parenthesized number repeats its neighbour in Arabic-Indic digits. The bottom lines show progress through each month. The sheet marks each digit in today's Hijri day.

**Moon adjustment** shifts the civil Hijri calculation by up to two days. It applies to the occasion labels, the Ramadan Juz link and the night hints together. It never moves Friday, the Gregorian date or the physical Moon. The tabular calendar assigns 29 days to Sha'ban and 30 to Ramadan. A local observation can give a different result. Check each new month locally and review the adjustment again at Eid.

## Choose a sunset

**Automatic** is the default on a fresh installation. Tap **Use my location for sunset** on Today to allow approximate location. The calendar uses the phone's clock and time zone, including daylight saving changes, and calculates sunset at the reported coordinates. Two towns in the same time zone can therefore change Hijri dates at different times. When a listed place is within 20 km, the details sheet shows its name as a hint. Check the phone's time zone when travelling, especially if the clock is set manually.

Without a usable location, the card names the time zone's reference place and labels its sunset as a **Time zone estimate**. This can be far from your home. The app never shows this estimate as an iftar time. You can grant access later, turn on device location or retry from Today. A zone without a reference, such as a fixed UTC offset, falls back to the saved fixed time.

**Choose city** lets you search the offline list. A newly selected city uses its own date and clock. When that zone differs from the phone's, use **Phone time** to display the city's sunset on your phone's clock, or **City time** to switch back. Existing manual city choices retain their original phone clock after an upgrade. Saved fixed times also stay selected. Choose **Automatic** to follow the phone again.

**Set fixed time** uses the phone clock. Choose a time between noon and 11:59 PM. The default fallback is 6 PM. An old morning entry falls back to 6 PM. Selecting a morning time in the picker keeps the previous setting. If the clock repeats a fixed time, the first occurrence counts. If the clock jumps over it, the date changes at the jump.

**Maghrib** is the default Hijri day boundary. A sunset after midnight still ends the previous day's daylight. For example, if Thursday's sunset falls at 00:04 on Friday, the Gregorian date changes at midnight and the Hijri date and Friday shortcut change four minutes later. The card adds the date when the sunset falls on a different calendar day.

When there is no usable sunrise and sunset, the card identifies the fixed fallback and omits the iftar estimate. The same applies when a distant city displayed in phone time has zero or two sunsets on the phone date. A repeated estimated sunset hour includes the UTC offset to identify the correct occurrence. Verify iftar locally.

## Ramadan and daily shortcuts

**Ramadan** shows the expected Gregorian date of the first fast during the last week of Sha'ban and on the opening evening. After the last fast, the card shows the expected date of Eid al-Fitr while the Gregorian side still shows the previous date. Both estimates follow the moon adjustment.

At sunset the night number refers to the upcoming fast. The odd-night hint marks nights 21, 23, 25, 27 and 29 until dawn. At dawn the card switches to the matching fast number. If dawn in the selected city occurs before the phone reaches midnight, the card includes the phone date of the upcoming iftar. Fixed mode uses 5 AM for the end of night hints and 6 AM for the sunrise illustration. Location and city estimates use astronomical dawn and sunrise respectively. When astronomical dawn is unavailable, the illustration uses sunrise. These visual cues do not establish prayer or fasting times.

**Midnight** (12:00 AM or 00:00) changes the displayed Hijri date and its Juz shortcut at local midnight. The Thursday sunset through Friday sunset Al-Kahf shortcut and the night hints still follow sunset. For example, the card can show day 20 and Juz 20 alongside the night 21 hint until midnight. The crescent reminder uses the date before sunset on 29 Sha'ban and 29 Ramadan. Juz links use the start coordinates from the bundled Tanzil metadata.

## Updates and privacy

The card and open sheet share a clock. They refresh on minute boundaries and on system time, date and time zone changes while visible. Both reading shortcuts check the clock again on tap. The app requests only Android's foreground approximate location permission, on a tap. It does not store or transmit device coordinates, use a geocoder, start a background service or require a notification. Android's location providers may use the network. The calendar and city list work offline.

While Today is visible, automatic mode checks recent fixes at five-minute intervals. It rejects invalid positions, fixes from before a detected time zone change, estimates with reported uncertainty over 25 km and data older than 15 minutes. It waits up to 12 seconds for a usable update. Leaving Today, pausing the app or selecting a manual option cancels the request. The next visible session checks permission and provider availability again.

## Calculation and image sources

- The [offline place list](../app/src/main/res/raw/sunset_places.tsv) includes the public-domain IANA tzdb 2026c reference points and aliases from `zone.tab` and `tzdata.zi`, plus manually listed city centres. The representative point is only a fallback for the zone.
- [US Naval Observatory, tabular Islamic dates](https://aa.usno.navy.mil/data/islamic_observances) and [2026 primary lunar phases](https://aa.usno.navy.mil/calculated/moon/phases?year=2026).
- [NOAA solar calculations](https://gml.noaa.gov/grad/solcalc/calcdetails.html) using the [solar hour angle](https://gml.noaa.gov/grad/solcalc/solareqns.PDF). The offline calculation refines declination and the equation of time at each event, uses a 90.833° zenith for sunrise and sunset and 108° for astronomical dawn, and rounds to the nearest minute. Tests compare city estimates to [USNO daily data](https://aa.usno.navy.mil/data/RS_OneDay) at the same coordinates.
- The short lunar phase series in Jean Meeus, *Astronomical Algorithms*, chapter 48. The disc is north-up and approximates the illuminated fraction in UTC. It does not predict local crescent visibility.
- [NASA CGI Moon Kit, SVS 4720](https://svs.gsfc.nasa.gov/4720/). Credit to NASA/Goddard Space Flight Center Scientific Visualization Studio, Arizona State University, the LRO LOLA and LROC teams. The public-domain [1K albedo texture](https://github.com/Baszert/trmnl-moon/blob/HEAD/albedo-1k.webp) is included byte-for-byte as `moon_albedo.webp` (Git blob `2eff2b9d32e6e2f3503e45694748befc16a282e5`). The app projects and shades the near side locally.
