# Dates on Today

Tap the date card above **Continue reading**. The left side follows the Hijri calendar and the right side follows the phone's local date. Each parenthesized number repeats its neighbour in Arabic-Indic digits. The bottom lines show progress through each month. The sheet marks each digit in today's Hijri day.

**Moon adjustment** shifts the civil Hijri calculation by up to two days. It applies to the occasion labels, the Ramadan Juz link and the night hints together. It never moves Friday, the Gregorian date or the physical Moon. Confirm the start of each month locally. A single correction cannot predict future observations.

**Maghrib** is the default. Pick a city in India to estimate sunset offline using the phone's time zone, or set a fixed local time. The initial fixed value is 6 PM. The app only displays an approximate iftar time when a solar estimate is available. Check the time locally before relying on it. Fixed mode uses 5 AM for the end of the odd-night hint and 6 AM for the sunrise illustration. City mode uses astronomical dawn and sunrise respectively. These are visual cues, not a prayer timetable.

**12:00 AM** changes the date display at midnight. The Thursday sunset through Friday sunset Al-Kahf shortcut and the last ten nights of Ramadan still follow sunset. The crescent reminder uses the date before sunset on 29 Sha'ban and 29 Ramadan. Juz links use the start coordinates from the bundled Tanzil metadata. No network request, location permission, background service or notification is involved.

## Calculation and image sources

- [US Naval Observatory, tabular Islamic dates](https://aa.usno.navy.mil/data/islamic_observances) and [2026 primary lunar phases](https://aa.usno.navy.mil/calculated/moon/phases?year=2026).
- [NOAA solar calculations](https://gml.noaa.gov/grad/solcalc/solareqns.PDF) and the short lunar phase series in Jean Meeus, *Astronomical Algorithms*, chapter 48. The disc is north-up and approximates the illuminated fraction in UTC. It does not predict local crescent visibility.
- [NASA CGI Moon Kit, SVS 4720](https://svs.gsfc.nasa.gov/4720/). Credit to NASA/Goddard Space Flight Center Scientific Visualization Studio, Arizona State University, the LRO LOLA and LROC teams. The public-domain [1K albedo texture](https://github.com/Baszert/trmnl-moon/blob/HEAD/albedo-1k.webp) is included byte-for-byte as `moon_albedo.webp` (Git blob `2eff2b9d32e6e2f3503e45694748befc16a282e5`). The app projects and shades the near side locally.
