#!/usr/bin/env python3
"""Prints CalcHolidays.lunarNewYears: for each year from 1901 to 2100, how many days after 21 January the Chinese year begins, in base 36.

A Chinese month begins on the day of a new moon in China. The eleventh one holds the winter solstice. When there are thirteen months from
one solstice to the next, the first of them in which the Sun does not enter a new 30-degree sector is a leap month, which takes the number
of the month before it. The year begins with the first month. New moons and the longitude of the Sun follow chapters 49 and 25 of
Jean Meeus, Astronomical Algorithms, 2nd edition.
"""
from datetime import date
from math import floor, radians, sin


def day_in_china(jde):
    """The ordinal of the day in China at a moment in Terrestrial Time."""
    year = 2000 + (jde - 2451545) / 365.25
    known = [(1900, -3), (1950, 29), (2000, 64), (2050, 93), (2100, 203)]
    (y0, s0), (y1, s1) = next(pair for pair in zip(known, known[1:]) if year < pair[1][0] or pair[1][0] == 2100)
    seconds = s0 + (s1 - s0) * (year - y0) / (y1 - y0)
    zone = 8 if year >= 1929 else 7 + 46 / 60  # Until 1929 the calendar used the local time of Beijing.
    return floor(jde - seconds / 86400 + zone / 24 + .5) - 1721425


def new_moon(k):
    t = k / 1236.85
    e = 1 - .002516 * t - .0000074 * t * t
    sun = radians(2.5534 + 29.1053567 * k - .0000014 * t * t)
    moon = radians(201.5643 + 385.81693528 * k + .0107582 * t * t)
    f = radians(160.7108 + 390.67050284 * k - .0016118 * t * t)
    node = radians(124.7746 - 1.56375588 * k + .0020672 * t * t)
    terms = [(-.4072, moon), (.17241 * e, sun), (.01608, 2 * moon), (.01039, 2 * f), (.00739 * e, moon - sun), (-.00514 * e, moon + sun), (.00208 * e * e, 2 * sun),
             (-.00111, moon - 2 * f), (-.00057, moon + 2 * f), (.00056 * e, 2 * moon + sun), (-.00042, 3 * moon), (.00042 * e, sun + 2 * f), (.00038 * e, sun - 2 * f),
             (-.00024 * e, 2 * moon - sun), (-.00017, node), (.000325, radians(299.77 + .107408 * k)), (.000165, radians(251.88 + .016321 * k))]
    return 2451550.09766 + 29.530588861 * k + .00015437 * t * t + sum(size * sin(angle) for size, angle in terms)


def sector(ordinal):
    """Which 30-degree sector the Sun is in when a day begins in China, from 0 to 11. The winter solstice begins sector 9."""
    t = (ordinal + 1721424.5 - 1 / 3 - 2451545) / 36525
    m = radians(357.52911 + 35999.05029 * t)
    centre = (1.914602 - .004817 * t) * sin(m) + (.019993 - .000101 * t) * sin(2 * m) + .000289 * sin(3 * m)
    return floor((280.46646 + 36000.76983 * t + centre - .00569 - .00478 * sin(radians(125.04 - 1934.136 * t))) % 360 / 30)


def eleventh(year):
    """The new moon that begins the month with the winter solstice of a year."""
    solstice = next(day for day in range(date(year, 12, 18).toordinal(), date(year, 12, 26).toordinal()) if sector(day) == 8 and sector(day + 1) == 9)
    k = floor((year + 1 - 2000) * 12.3685) + 2
    while day_in_china(new_moon(k)) > solstice:
        k -= 1
    return k


def new_year(year):
    first, last = eleventh(year - 1), eleventh(year)
    starts = [day_in_china(new_moon(k)) for k in range(first, last + 1)]
    leap = next(i for i in range(1, 13) if sector(starts[i]) == sector(starts[i + 1])) if last - first == 13 else 13
    return date.fromordinal(starts[2 if leap > 2 else 3])


if __name__ == "__main__":
    print("".join("0123456789abcdefghijklmnopqrstuvwxyz"[(new_year(year) - date(year, 1, 21)).days] for year in range(1901, 2101)))
