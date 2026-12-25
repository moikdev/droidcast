# Source and license notices

Droidcast is an unofficial Android adaptation of [Tinycast](https://github.com/abue-ammar/tinycast). It is not affiliated with Tinycast's maintainers or Raycast.

Tinycast Copyright (C) 2026 Abue Ammar. Android implementation and modifications: Droidcast contributors, 2026. The Android implementation, host adapter and publication branding were developed/modified on 2026-10-30. Distributed under the GNU Affero General Public License, version 3 or later; see [LICENSE](LICENSE). There is no warranty.

- The upstream generated Raycast runtime is copied unchanged into `app/src/main/assets/RaycastRuntime.generated.js`.
- Its complete upstream runtime sources, package lock, build instructions, license and exact revision are in [`third_party/tinycast-runtime`](third_party/tinycast-runtime).
- Original Swift visual-reference files and provenance are in [`third_party/tinycast-palette`](third_party/tinycast-palette). The Android palette adapts their design tokens and view structure into Compose; the Swift references are not compiled into the APK.
- The runtime includes React under the MIT license. The React license is retained in `third_party/tinycast-runtime/REACT-LICENSE` and bundled as `app/src/main/assets/REACT-LICENSE`.
- Brotli data is decoded with Google's `org.brotli:dec` 0.1.2 under the MIT license, bundled as `app/src/main/assets/BROTLI-LICENSE`.
- The translucent Android activity interaction was informed by [Launchpad Search](https://github.com/jaxparrow07/launchpad-search); its implementation was not copied.
- Store extensions are downloaded at runtime under their respective licenses. No Store extension bundles are shipped in the APK or this repository.
- The offline emoji data is derived from GitHub's gemoji under its MIT license. The exact source and revision are in `third_party/gemoji`; the full license is bundled in `app/src/main/assets/GEMOJI-LICENSE`. Common text-symbol annotations are authored for Droidcast. Glyph artwork is rendered by the device font.

Android/Compose dependencies and the Gradle wrapper retain their own upstream licenses. No upstream copyright or license notice is replaced by the Droidcast branding.

The `.tinycast` importer's decompressor follows Apple's [LZFSE reference decoder](https://github.com/lzfse/lzfse), Copyright (c) 2015-2016 Apple Inc., under the BSD 3-Clause license, bundled in `app/src/main/assets/LZFSE-LICENSE`.

The Android emoji picker also includes Unicode Emoji 18.0 and CLDR 49 data under Unicode-3.0. The full notice is bundled as `UNICODE-LICENSE`.

The calculator's country names and time zones are adapted from CLDR, under Unicode-3.0, and the public domain IANA time zone database. Its ingredient weights are from USDA FoodData Central, which is in the public domain.

The calculator's color parser, currency names and conversion rules are ported from Tinycast under the AGPL; its currency names come from Unicode CLDR under Unicode-3.0. Exchange rates are downloaded at runtime and not shipped: currencies from [Frankfurter](https://frankfurter.dev), and data provided by [CoinLore](https://www.coinlore.com/) for coins.

The Weather widget rounds and formats [MET Norway forecasts](https://api.met.no/weatherapi/locationforecast/2.0/documentation) under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). No forecast data is bundled.

Dictionary definitions come from [Open English WordNet](https://en-word.net/) 2026, Copyright 2019-present The Open English WordNet Team, under CC BY 4.0, derived from Princeton WordNet, Copyright 2011 Princeton University. `scripts/generate-dictionary.py` reformats them into `dictionary.dict`: relations other than synonyms, pronunciations and identifiers are left out. The exact release and checksum are in `third_party/open-english-wordnet`; both notices are bundled as `OEWN-LICENSE`.

Built-in icons in extension views use Material Symbols Rounded by Google under the Apache License 2.0, matched to Raycast icon names. Raycast's own icon artwork is not included. The mapping and source revision are in `third_party/material-symbols`; the notice is bundled as `MATERIAL-SYMBOLS-NOTICE`.
