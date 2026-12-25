#!/usr/bin/env python3
"""Prints CalcHolidays.lunarNewYears from the Hong Kong Observatory's Gregorian-Lunar conversion tables, which cover 1901 to 2100.

Each character is one year: how many days after 21 January the Chinese year begins, in base 36.
"""
import datetime
import re
import time
import urllib.request

SOURCE = "https://www.hko.gov.hk/en/gts/time/calendar/text/files/T{}e.txt"
DIGITS = "0123456789abcdefghijklmnopqrstuvwxyz"


def days(year):
    with urllib.request.urlopen(SOURCE.format(year), timeout=30) as response:
        table = response.read(200_000).decode("ascii", "replace")
    month, day = re.search(rf"^{year}/(\d+)/(\d+)\s+1st Lunar Month\b", table, re.MULTILINE | re.IGNORECASE).groups()
    after = (datetime.date(year, int(month), int(day)) - datetime.date(year, 1, 21)).days
    assert 0 <= after <= 30, (year, month, day)
    return after


if __name__ == "__main__":
    table = ""
    for year in range(1901, 2101):
        table += DIGITS[days(year)]
        time.sleep(0.2)
    print(table)
