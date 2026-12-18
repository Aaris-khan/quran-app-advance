# Dates on Today

Tap the date card above **Continue reading**. The left side follows the Hijri calendar and the right side follows the phone's local date. Each parenthesized number repeats its neighbour in Arabic-Indic digits. The bottom lines show progress through each month. The sheet marks each digit in today's Hijri day.

**Moon adjustment** shifts the civil Hijri calculation by up to two days. It applies to the occasion labels, the Ramadan Juz link and the night hints together. It never moves Friday, the Gregorian date or the physical Moon. The tabular calendar assigns 29 days to Sha'ban and 30 to Ramadan. A local observation can give a different result. Check each new month locally and review the adjustment again at Eid.

**Maghrib** is the default. Pick a city in India to estimate sunset offline using the phone's time zone, or set a fixed local time between noon and 11:59 PM. The initial value is 6 PM. An old morning entry falls back to 6 PM. Selecting a morning time in the picker keeps the previous setting. If the clock repeats a fixed time, the first occurrence counts. If the clock jumps over it, the date changes at the jump.

The city estimate uses the phone date containing the sunset. If a clock change repeats the hour of an estimated sunset, the UTC offset identifies which occurrence applies. If the phone date contains zero or two sunsets for the selected city, the sheet shows the fixed fallback and the card omits the iftar estimate. Verify the selected city when travelling and check iftar locally.

**Ramadan** shows the expected Gregorian date of the first fast during the last week of Sha'ban and on the opening evening. After the last fast, the card shows the expected date of Eid al-Fitr while the phone still shows the previous date. Both estimates follow the moon adjustment.

At sunset the night number refers to the upcoming fast. The odd-night hint marks nights 21, 23, 25, 27 and 29 until dawn. At dawn the card switches to the matching fast number. If dawn in the selected city occurs before the phone reaches midnight, the card includes the phone date of the upcoming iftar. Fixed mode uses 5 AM for the end of night hints and 6 AM for the sunrise illustration. City mode uses astronomical dawn and sunrise respectively. These visual cues do not establish prayer or fasting times.

**Midnight** (12:00 AM or 00:00) changes the displayed Hijri date and its Juz shortcut at local midnight. The Thursday sunset through Friday sunset Al-Kahf shortcut and the night hints still follow sunset. For example, the card can show day 20 and Juz 20 alongside the night 21 hint until midnight. The crescent reminder uses the date before sunset on 29 Sha'ban and 29 Ramadan. Juz links use the start coordinates from the bundled Tanzil metadata.

The card and open sheet share a clock. They refresh on minute boundaries and on system time, date and time zone changes while visible. Both reading shortcuts check the clock again on tap. No network request, location permission, background service or notification is involved.

## Calculation and image sources

- [US Naval Observatory, tabular Islamic dates](https://aa.usno.navy.mil/data/islamic_observances) and [2026 primary lunar phases](https://aa.usno.navy.mil/calculated/moon/phases?year=2026).
- [NOAA solar calculations](https://gml.noaa.gov/grad/solcalc/calcdetails.html) using the [solar hour angle](https://gml.noaa.gov/grad/solcalc/solareqns.PDF). The offline calculation refines declination and the equation of time at each event, uses a 90.833° zenith for sunrise and sunset and 108° for astronomical dawn, and rounds to the nearest minute. Tests compare city estimates to [USNO daily data](https://aa.usno.navy.mil/data/RS_OneDay) at the same coordinates.
- The short lunar phase series in Jean Meeus, *Astronomical Algorithms*, chapter 48. The disc is north-up and approximates the illuminated fraction in UTC. It does not predict local crescent visibility.
- [NASA CGI Moon Kit, SVS 4720](https://svs.gsfc.nasa.gov/4720/). Credit to NASA/Goddard Space Flight Center Scientific Visualization Studio, Arizona State University, the LRO LOLA and LROC teams. The public-domain [1K albedo texture](https://github.com/Baszert/trmnl-moon/blob/HEAD/albedo-1k.webp) is included byte-for-byte as `moon_albedo.webp` (Git blob `2eff2b9d32e6e2f3503e45694748befc16a282e5`). The app projects and shades the near side locally.
