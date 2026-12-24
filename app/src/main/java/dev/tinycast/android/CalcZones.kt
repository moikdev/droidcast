package dev.tinycast.android

import java.text.Normalizer
import java.time.Duration
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit

/** Clocks in other places. Adapted from Tinycast's CalcTimeZone and CalcZoneSchedule (AGPL-3.0-or-later, Copyright (C) 2026 Abue Ammar). */
internal class CalcZones(private val clock: CalcClock) {
    private val now = clock.now
    private val home = now.zone

    fun evaluate(raw: String): CalcAnswer? {
        val text = raw.replace(timeTo, "time in ").replace(leadIn, "time ").replace(Regex("\\b(?:time zone|timezone)\\b"), "time")
            .replace(Regex("^(.+) local time$"), "$1 time").replace(Regex("^(time in .+) now$"), "$1")
        whenPattern.matchEntire(text)?.destructured?.let { (place, given) -> return convert("${given.replace(Regex("\\b(?:in|at) "), "")} in $place") }
        datePattern.matchEntire(text)?.let { match ->
            val zone = if (match.groupValues[1].isNotEmpty()) zone(match.groupValues[1]) else bareZone(match.groupValues[2])
            return zone?.let { CalcAnswer(clock.format(now.withZoneSameInstant(it), "EEEE, d MMMM"), "Date", label(it)) }
        }
        differencePattern.matchEntire(text)?.let { return difference(it.groupValues[1]) }
        return (if (',' in text) list(text) else null) ?: convert(text)
    }

    /** `1pm et in london, tokyo`: one card, with the places in the same order as the times. */
    private fun list(text: String): CalcAnswer? {
        val (head, tail) = listPattern.matchEntire(text)?.destructured ?: return null
        // A trailing `+ 2h` shifts every place, not only the last one.
        val named = shiftPattern.matchEntire(tail)?.groupValues?.get(1) ?: tail
        val places = named.replace(" and ", ",").split(',').map(String::trim).filter(String::isNotEmpty)
        if (places.size !in 2..6 || places.any { place(it) == null }) return null
        val answers = places.map { convert("$head in $it${tail.removePrefix(named)}") ?: return null }
        // A narrow card wraps between places, not inside `4:00 PM`.
        return CalcAnswer(answers.joinToString(" · ") { it.result.replaceFirst(' ', '\u00a0') }, answers[0].source, answers.joinToString(" · ") { it.target },
            answers.joinToString(", ") { "${it.target} ${it.copy}" })
    }

    /** `diff paris` measures from here; `diff london and tokyo` from the first place. */
    private fun difference(places: String): CalcAnswer? {
        val words = places.split(' ')
        val joined = places.split(" and ", " & ")
        val (from, to) = if (joined.size == 2) (place(joined[0]) ?: return null) to (place(joined[1]) ?: return null)
            else place(places)?.let { home to it } ?: (1 until words.size).firstNotNullOfOrNull { split ->
                val first = place(words.take(split).joinToString(" ")); val second = place(words.drop(split).joinToString(" "))
                if (first != null && second != null) first to second else null
            } ?: return null
        val minutes = (now.withZoneSameInstant(to).offset.totalSeconds - now.withZoneSameInstant(from).offset.totalSeconds) / 60
        val part = kotlin.math.abs(minutes) % 60
        val offset = "${if (minutes < 0) "-" else "+"}${kotlin.math.abs(minutes) / 60}h" + if (part == 0) "" else " ${part}m"
        return CalcAnswer("${clock.time(now.withZoneSameInstant(to))} ($offset)", label(from), label(to), offset)
    }

    private fun convert(query: String): CalcAnswer? {
        // A trailing `+ 2h` shifts the answer, so `5pm london in sf + 2h` stays one query.
        val plain = query.replace(", ", " ")
        val shift = shiftPattern.matchEntire(plain)
        val text = shift?.groupValues?.get(1) ?: plain
        val shifted = shift?.destructured?.let { (_, sign, count, unit) -> duration(count, unit).multipliedBy(if (sign == "-") -1 else 1) } ?: Duration.ZERO
        aheadPattern.matchEntire(text)?.destructured?.let { (count, unit, place) ->
            val target = if (place.isEmpty()) home else zone(place) ?: return null
            return atPlace(duration(count, unit) + shifted, home, target)
        }
        nowPattern.matchEntire(text)?.let { return atPlace(shifted, home, zone(it.groupValues[1]) ?: return null) }
        for (pattern in listOf(sourcePattern, placePattern)) pattern.matchEntire(text)?.destructured?.let { (from, to) ->
            if (from in everyday) return null
            return atPlace(shifted, zone(from) ?: return null, place(to) ?: return null)
        }
        barePattern.matchEntire(text)?.let { match -> return bareZone(match.groupValues.drop(1).first(String::isNotEmpty))?.let { atPlace(shifted, home, it) } }
        return written(text, shifted)
    }

    /** `5pm london in sf`, `oct 28 1pm et`, `9am-5pm et in cet`: a written clock, with an optional place and day. */
    private fun written(text: String, shift: Duration): CalcAnswer? {
        val words = text.replace(Regex("(?<=\\d) (?=[ap]m\\b)"), "").replace(hyphenSpan, "$1 - $2").split(' ')
        val connector = words.indices.lastOrNull { it > 0 && words[it] in setOf("in", "to", "at") && place(words.drop(it + 1).joinToString(" ")) != null }
        // `5pm at sf to london`: an `at` right after the clock names the source, not the destination.
        val target = connector?.let { zone(words.drop(it + 1).joinToString(" ")) }
        val head = (connector?.let(words::take) ?: words)
        if (head.lastOrNull() in setOf("in", "at", "to", "on")) return null
        val rest = head.filterNot { it == "in" || it == "at" || it == "on" }.toMutableList()
        val at = rest.indexOfFirst { clockWord(it) != null }
        if (at < 0) return null
        val opening = rest.removeAt(at)
        val closing = if (rest.getOrNull(at) in setOf("-", "–", "to", "until") && rest.getOrNull(at + 1)?.let(::clockWord) != null) {
            rest.removeAt(at); rest.removeAt(at)
        } else null

        val (source, day) = sourceAndDay(rest, named = target != null) ?: return null
        val destination = target ?: home
        val wall = CalcDates(clock.copy(now = now.withZoneSameInstant(source)))
        val phrase = day.ifEmpty { "today" }
        val asked = wall.wallMoment("$phrase at $opening") ?: return null
        val begin = asked + shift
        val lead = { at: ZonedDateTime -> if (day.isEmpty()) "" else clock.date(at, weekday = true) }
        val local = begin.withZoneSameInstant(destination)
        if (local.year !in 1..9999) return null
        val note = if (day.isEmpty()) dayNote(asked, local) else ""
        if (closing == null) {
            val answer = (if (day.isEmpty()) "" else lead(local) + " at ") + clock.time(local)
            return CalcAnswer(answer + note, label(source), label(destination), answer)
        }
        if (source == destination) return null
        // On the next day when it is not later on this one. A clock that daylight saving skips on that day is no answer.
        val closes = clockWord(closing) ?: return null
        val wanted = asked.toLocalDate().plusDays(if (closes > asked.toLocalTime()) 0 else 1).atTime(closes)
        val end = (wanted.atZone(source).takeIf { it.toLocalDateTime() == wanted } ?: return null) + shift
        if (end.withZoneSameInstant(destination).year !in 1..9999) return null
        val answer = (if (day.isEmpty()) "" else lead(local) + ", ") + clock.time(local) + " – " + clock.time(end.withZoneSameInstant(destination))
        return CalcAnswer(answer + note, label(source), label(destination), answer)
    }

    /** Splits what surrounds the clock into a place and a day. One of them, or a destination, has to be there. */
    private fun sourceAndDay(words: List<String>, named: Boolean): Pair<ZoneId, String>? {
        val all = words.joinToString(" ")
        if (all.isEmpty() || namesDay(all)) return if (named) home to all else null
        for (length in minOf(3, words.size) downTo 1) for (start in words.size - length downTo 0) {
            val name = words.subList(start, start + length).joinToString(" ")
            // `7am wake` is a search, but `7am wake to london` names a place.
            val place = zone(name)?.takeUnless { !named && name in everyday } ?: continue
            val day = (words.take(start) + words.drop(start + length)).joinToString(" ")
            if (day.isEmpty() || CalcDates(clock.copy(now = now.withZoneSameInstant(place))).wallMoment("$day at noon") != null) return place to day
        }
        return if (named) home to all else null
    }

    /** `christmas at 5pm in tokyo` is a day here and not Christmas Island, which the time zone data also calls Christmas. */
    private fun namesDay(words: String) = CalcDates(clock).wallMoment("$words at noon") != null
    private fun place(name: String): ZoneId? = zone(name)?.takeUnless { namesDay(name) }

    private fun clockWord(word: String) = if (word.firstOrNull()?.isDigit() == true) CalcDates.clockTime(word) else null

    private fun atPlace(shift: Duration, from: ZoneId, to: ZoneId): CalcAnswer {
        val local = (now + shift).withZoneSameInstant(to)
        val time = clock.time(local)
        return CalcAnswer(time + dayNote(now.withZoneSameInstant(from), local), label(from), label(to), time)
    }

    /** Counts from the day of the question, so a shift such as `+ 2h` can itself reach tomorrow. Tinycast counts from the shifted day. */
    private fun dayNote(from: ZonedDateTime, to: ZonedDateTime): String = when (val days = ChronoUnit.DAYS.between(from.toLocalDate(), to.toLocalDate())) {
        0L -> ""; 1L -> " (tomorrow)"; -1L -> " (yesterday)"
        else -> if (days > 0) " (in $days days)" else " (${-days} days ago)"
    }

    private fun duration(count: String, unit: String): Duration = when (unit.firstOrNull()) {
        'm' -> Duration.ofMinutes(count.toLong()); 's' -> Duration.ofSeconds(count.toLong()); else -> Duration.ofHours(count.toLong())
    }

    companion object {
        private const val SUB_DAY = "h|hrs?|hours?|m|mins?|minutes?|s|secs?|seconds?"
        /** `time to paris` is a search, but `current time to paris` is not. */
        private val timeTo = Regex("^(?:current time|what time is it) to ")
        private val leadIn = Regex("^(?:what(?:'s| is|s)? )?(?:the )?(?:(?:current|local) )?time (?:zone )?(?:is it )?(?:now |right now )?")
        private val whenPattern = Regex("time (?:in |at )?(.+?) when (?:it's |it is |its )?(.+)")
        private val datePattern = Regex("date (?:in|at) (.+)|(.+) date")
        private val differencePattern = Regex("(?:time )?(?:diff|difference) (?:between )?(.+)")
        private val listPattern = Regex("(.+) (?:in|to) (.+)")
        private val shiftPattern = Regex("(.+) ([+-]) (\\d{1,5}) ?($SUB_DAY)?")
        private val aheadPattern = Regex("time in (\\d{1,5}) ?($SUB_DAY)(?: in (.+))?")
        private val nowPattern = Regex("(?:time|now) (?:in|at) (.+)")
        private val sourcePattern = Regex("time (.+) to (.+)")
        private val placePattern = Regex("(.+) time to (.+)")
        private val barePattern = Regex("time (.+)|(.+) time")
        private val hyphenSpan = Regex("(?<![\\d-])(\\d{1,2}(?::\\d{2})?(?:am|pm)?)[-–](\\d{1,2}(?::\\d{2})?(?:am|pm)?)(?![\\d-])")
        private val offsetPattern = Regex("(?:utc|gmt)([+-])(\\d{1,2})(?::([0-5]\\d))?")

        /** Places that are also everyday words: read after `in`, but `nice time` stays a search. */
        private val everyday = setOf("nice", "hue", "goa", "kota", "cali", "essen", "mobile", "center", "easter", "christmas", "midway", "wake", "troll", "davis", "victoria", "salvador",
            "canary", "dub", "marengo", "oral", "palmer", "resolute", "reunion", "virgin")
        /** `5pm pt` is a time, but `pt time` stays a search. */
        private val initials = setOf("ct", "mt", "pt")

        private fun bareZone(name: String): ZoneId? = if (name in everyday || name in initials) null else zone(name)

        /** An abbreviation or nickname outranks a city, and a city outranks a country with the same name. */
        fun zone(name: String): ZoneId? {
            val folded = Normalizer.normalize(name, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
            val key = if (folded in aliases) folded else folded.removePrefix("the ")
            (aliases[key] ?: cities[key] ?: countries[key])?.let { return ZoneId.of(it) }
            val (sign, hours, minutes) = offsetPattern.matchEntire(key)?.destructured ?: return null
            if (hours.toInt() > 14) return null
            return ZoneOffset.ofTotalSeconds((hours.toInt() * 60 + minutes.ifEmpty { "0" }.toInt()) * if (sign == "-") -60 else 60)
        }

        fun label(zone: ZoneId): String = when {
            zone is ZoneOffset && zone.totalSeconds != 0 -> {
                val minutes = kotlin.math.abs(zone.totalSeconds) / 60
                "UTC" + (if (zone.totalSeconds < 0) "-" else "+") + minutes / 60 + if (minutes % 60 == 0) "" else ":%02d".format(java.util.Locale.ROOT, minutes % 60)
            }
            zone is ZoneOffset || zone.id in setOf("GMT", "UTC", "Etc/UTC", "Etc/GMT") -> "UTC"
            // Older Android time zone data only knows the former spelling.
            zone.id == "Europe/Kiev" -> "Kyiv"
            zone.id == "America/Godthab" -> "Nuuk"
            else -> zone.id.substringAfterLast('/').replace('_', ' ')
        }

        private val regions = setOf("Africa", "America", "Antarctica", "Arctic", "Asia", "Atlantic", "Australia", "Europe", "Indian", "Pacific")
        /** Australia's zone list also holds plain directions. */
        private val directions = setOf("north", "south", "west", "act", "nsw", "lhi")

        /** Every city the device's own time zone data names. */
        private val cities: Map<String, String> by lazy {
            ZoneId.getAvailableZoneIds().filter { it.substringBefore('/') in regions }.sorted()
                .associateBy { it.substringAfterLast('/').replace('_', ' ').lowercase(java.util.Locale.ROOT) } - directions
        }

        /** Abbreviations, nicknames, airports and cities that share a listed city's clock. */
        private val aliases: Map<String, String> by lazy {
            """
        UTC|utc,zulu
        GMT|gmt
        America/New_York|est,edt,et,usa,nyc,new york city,boston,washington,dc,miami,atlanta,philadelphia,jfk,atl,bos,ewr,iad,charlotte,orlando,tampa,pittsburgh,cleveland,cincinnati,columbus,baltimore,raleigh,indianapolis,louisville,norfolk,buffalo,jacksonville,brooklyn,queens,manhattan
        America/Chicago|cst,cdt,ct,austin,dallas,houston,ord,dfw,iah,minneapolis,st louis,kansas city,milwaukee,new orleans,memphis,nashville,oklahoma city,san antonio,fort worth,omaha,tulsa
        America/Denver|mst,mdt,mt,salt lake city,albuquerque,boise,colorado springs,el paso
        America/Los_Angeles|pst,pdt,pt,la,sf,san francisco,silicon valley,seattle,las vegas,sfo,lax,san diego,san jose,portland,sacramento,fresno,oakland,davis,california
        Europe/Paris|cet,cest,cdg,ory,lyon,marseille,toulouse,nice,bordeaux,nantes,lille,strasbourg
        Europe/London|bst,ldn,lhr,lgw,manchester,birmingham,liverpool,leeds,glasgow,edinburgh,bristol,cardiff,cambridge,oxford,belfast
        Asia/Kolkata|ist,kolkata,bengaluru,bangalore,mumbai,delhi,new delhi,chennai,hyderabad,blr,pune,ahmedabad,jaipur,surat,lucknow,kanpur,nagpur,goa,kochi,indore,bhopal,visakhapatnam,vizag,patna,vadodara,ghaziabad,ludhiana,agra,nashik,faridabad,meerut,rajkot,varanasi,srinagar,aurangabad,amritsar,navi mumbai,allahabad,prayagraj,ranchi,howrah,coimbatore,jabalpur,gwalior,vijayawada,jodhpur,madurai,raipur,chandigarh,guwahati,mysore,mysuru,gurgaon,gurugram,noida,cochin,trivandrum,thiruvananthapuram,panaji,dehradun,udaipur,pondicherry,puducherry,jamshedpur,bhubaneswar,cuttack,siliguri,dhanbad,kota,shimla,tirupati
        Asia/Tokyo|jst,osaka,kyoto,nrt,hnd,kix,yokohama,nagoya,sapporo,fukuoka,kobe,hiroshima,sendai,okinawa
        Asia/Seoul|kst,icn,busan,incheon,daegu
        Australia/Sydney|aest,aedt,syd,canberra,newcastle
        Asia/Singapore|sgp
        Asia/Ho_Chi_Minh|saigon,ho chi minh city,hcmc,hanoi,haiphong,hue,da nang
        Europe/Berlin|munich,frankfurt,hamburg,cologne,fra,muc,txl,ber,hannover,hanover,stuttgart,dusseldorf,dortmund,essen,leipzig,dresden,bremen,nuremberg,nurnberg,bonn,mannheim,karlsruhe,freiburg,munster,augsburg,kiel,koln,munchen
        Europe/Rome|milan,fco,mxp,naples,turin,florence,venice,bologna,genoa,palermo,verona
        Europe/Madrid|barcelona,bcn,valencia,seville,malaga,bilbao,zaragoza
        Europe/Zurich|geneva,zrh,gva,basel,bern,lausanne,lucerne,luzern,winterthur,st gallen,lugano
        Europe/Moscow|st petersburg,saint petersburg,svo
        Europe/Kiev|kyiv,lviv,odesa
        Asia/Tel_Aviv|tel aviv,tlv
        Asia/Shanghai|shenzhen,beijing,guangzhou,pvg,pek,chengdu,tianjin,wuhan,xian,hangzhou,nanjing,qingdao,suzhou,shenyang,kunming,xiamen,xi'an,dalian,zhengzhou,changsha,ningbo
        Australia/Melbourne|melbourne
        Australia/Brisbane|brisbane,bne,gold coast
        Australia/Perth|perth
        America/Sao_Paulo|rio,rio de janeiro,gru,brasilia,salvador,curitiba,porto alegre,belo horizonte,recife
        America/Mexico_City|cdmx,mexico city,mex,guadalajara,puebla
        Europe/Vienna|vie,graz,salzburg,linz,innsbruck,klagenfurt,villach,wels,st polten,dornbirn,bregenz,wien
        Europe/Amsterdam|rotterdam,the hague,den haag,eindhoven,utrecht
        Europe/Copenhagen|cph,aarhus,odense
        Europe/Oslo|osl,bergen,trondheim
        Europe/Stockholm|arn,gothenburg,malmo
        Europe/Helsinki|tampere,turku
        Europe/Dublin|dub,galway
        Europe/Lisbon|porto
        Europe/Athens|ath,thessaloniki
        Europe/Prague|prg,brno,ostrava
        Europe/Warsaw|waw,krakow,gdansk,wroclaw,poznan,lodz
        Europe/Brussels|antwerp,ghent,bruges
        Asia/Dubai|uae,dxb,auh,abu dhabi,sharjah
        Asia/Qatar|doh,doha
        Asia/Hong_Kong|hkg,kowloon
        Asia/Bangkok|bkk,phuket,chiang mai
        Asia/Kuala_Lumpur|kul,penang,johor bahru
        Asia/Jakarta|cgk,surabaya,medan,bandung,semarang,yogyakarta
        Asia/Makassar|bali,denpasar,ubud
        Asia/Manila|mnl,quezon city,cebu,davao
        Pacific/Auckland|akl,wellington,christchurch
        America/Toronto|yyz,yul,ottawa,quebec,montreal
        America/Vancouver|yvr,victoria
        America/Phoenix|phx,tucson
        Pacific/Honolulu|hnl,hawaii
        America/Puerto_Rico|san juan
        America/Argentina/Buenos_Aires|eze,rosario,mendoza
        America/Santiago|scl,valparaiso
        America/Bogota|medellin,cali,cartagena
        America/Lima|arequipa
        Africa/Johannesburg|jnb,cpt,cape town,durban,pretoria,soweto
        Africa/Cairo|cai,alexandria,giza
        Africa/Nairobi|nbo,mombasa
        Africa/Lagos|abuja,kano,ibadan,port harcourt
        Africa/Casablanca|cmn,marrakech,rabat,tangier
        Europe/Istanbul|ankara,izmir,antalya,bursa
        Asia/Karachi|lahore,islamabad,faisalabad,rawalpindi,multan,peshawar
        America/Guayaquil|quito
        Europe/Malta|valletta
        Asia/Dhaka|chittagong,chattogram
        Asia/Riyadh|jeddah,mecca,medina,dammam
        Asia/Taipei|kaohsiung,taichung,tainan
        Asia/Kuwait|kuwait city
        Asia/Bahrain|manama
        Asia/Jerusalem|haifa
        America/Edmonton|calgary
        Indian/Christmas|christmas island
        Pacific/Easter|easter island
        Pacific/Apia|samoa
        Pacific/Pago_Pago|american samoa
            """.trim().lines().flatMap { line -> line.substringAfter('|').split(',').map { it to line.trim().substringBefore('|') } }.toMap()
        }

        /** Each country's main clock. Names from Unicode CLDR and clocks from the IANA time zone database, as in Tinycast's CountryZoneData. */
        private val countries: Map<String, String> by lazy {
            """
        afghanistan=Asia/Kabul aland_islands=Europe/Mariehamn albania=Europe/Tirane algeria=Africa/Algiers american_samoa=Pacific/Pago_Pago
        andorra=Europe/Andorra angola=Africa/Luanda anguilla=America/Anguilla antigua_and_barbuda=America/Antigua aotearoa_new_zealand=Pacific/Auckland
        argentina=America/Argentina/Buenos_Aires armenia=Asia/Yerevan aruba=America/Aruba australia=Australia/Sydney austria=Europe/Vienna
        azerbaijan=Asia/Baku bahamas=America/Nassau bahrain=Asia/Bahrain bangladesh=Asia/Dhaka barbados=America/Barbados belarus=Europe/Minsk
        belgium=Europe/Brussels belize=America/Belize benin=Africa/Porto-Novo bermuda=Atlantic/Bermuda bhutan=Asia/Thimphu bolivia=America/La_Paz
        bosnia=Europe/Sarajevo bosnia_and_herzegovina=Europe/Sarajevo botswana=Africa/Gaborone brazil=America/Sao_Paulo
        british_indian_ocean_territory=Indian/Chagos british_virgin_islands=America/Tortola brunei=Asia/Brunei bulgaria=Europe/Sofia
        burkina_faso=Africa/Ouagadougou burundi=Africa/Bujumbura cabo_verde=Atlantic/Cape_Verde cambodia=Asia/Phnom_Penh cameroon=Africa/Douala
        canada=America/Toronto cape_verde=Atlantic/Cape_Verde caribbean_netherlands=America/Kralendijk cayman_islands=America/Cayman
        central_african_republic=Africa/Bangui chad=Africa/Ndjamena chagos_archipelago=Indian/Chagos chile=America/Santiago china=Asia/Shanghai
        christmas_island=Indian/Christmas cocos_islands=Indian/Cocos colombia=America/Bogota comoros=Indian/Comoro cook_islands=Pacific/Rarotonga
        costa_rica=America/Costa_Rica cote_d'ivoire=Africa/Abidjan croatia=Europe/Zagreb cuba=America/Havana curacao=America/Curacao cyprus=Asia/Nicosia
        czech_republic=Europe/Prague czechia=Europe/Prague denmark=Europe/Copenhagen djibouti=Africa/Djibouti dominica=America/Dominica
        dominican_republic=America/Santo_Domingo east_timor=Asia/Dili ecuador=America/Guayaquil egypt=Africa/Cairo el_salvador=America/El_Salvador
        equatorial_guinea=Africa/Malabo eritrea=Africa/Asmara estonia=Europe/Tallinn eswatini=Africa/Mbabane ethiopia=Africa/Addis_Ababa
        falkland_islands=Atlantic/Stanley faroe_islands=Atlantic/Faroe fiji=Pacific/Fiji finland=Europe/Helsinki france=Europe/Paris
        french_guiana=America/Cayenne french_polynesia=Pacific/Tahiti french_southern_territories=Indian/Kerguelen gabon=Africa/Libreville
        gambia=Africa/Banjul georgia=Asia/Tbilisi germany=Europe/Berlin ghana=Africa/Accra gibraltar=Europe/Gibraltar greece=Europe/Athens
        greenland=America/Godthab grenada=America/Grenada guadeloupe=America/Guadeloupe guam=Pacific/Guam guatemala=America/Guatemala guernsey=Europe/Guernsey
        guinea-bissau=Africa/Bissau guinea=Africa/Conakry guyana=America/Guyana haiti=America/Port-au-Prince honduras=America/Tegucigalpa
        hong_kong=Asia/Hong_Kong hong_kong_sar_china=Asia/Hong_Kong hungary=Europe/Budapest iceland=Atlantic/Reykjavik india=Asia/Kolkata
        indonesia=Asia/Jakarta iran=Asia/Tehran iraq=Asia/Baghdad ireland=Europe/Dublin isle_of_man=Europe/Isle_of_Man israel=Asia/Jerusalem italy=Europe/Rome
        ivory_coast=Africa/Abidjan jamaica=America/Jamaica japan=Asia/Tokyo jersey=Europe/Jersey jordan=Asia/Amman kazakhstan=Asia/Almaty kenya=Africa/Nairobi
        kiribati=Pacific/Tarawa kuwait=Asia/Kuwait kyrgyzstan=Asia/Bishkek laos=Asia/Vientiane latvia=Europe/Riga lebanon=Asia/Beirut lesotho=Africa/Maseru
        liberia=Africa/Monrovia libya=Africa/Tripoli liechtenstein=Europe/Vaduz lithuania=Europe/Vilnius luxembourg=Europe/Luxembourg macao=Asia/Macau
        macao_sar_china=Asia/Macau madagascar=Indian/Antananarivo malawi=Africa/Blantyre malaysia=Asia/Kuala_Lumpur maldives=Indian/Maldives
        mali=Africa/Bamako malta=Europe/Malta marshall_islands=Pacific/Majuro martinique=America/Martinique mauritania=Africa/Nouakchott
        mauritius=Indian/Mauritius mayotte=Indian/Mayotte mexico=America/Mexico_City micronesia=Pacific/Pohnpei moldova=Europe/Chisinau monaco=Europe/Monaco
        mongolia=Asia/Ulaanbaatar montenegro=Europe/Podgorica montserrat=America/Montserrat morocco=Africa/Casablanca mozambique=Africa/Maputo
        myanmar=Asia/Yangon namibia=Africa/Windhoek nauru=Pacific/Nauru nepal=Asia/Kathmandu netherlands=Europe/Amsterdam new_caledonia=Pacific/Noumea
        new_zealand=Pacific/Auckland nicaragua=America/Managua niger=Africa/Niamey nigeria=Africa/Lagos niue=Pacific/Niue norfolk_island=Pacific/Norfolk
        north_korea=Asia/Pyongyang north_macedonia=Europe/Skopje northern_mariana_islands=Pacific/Saipan norway=Europe/Oslo oman=Asia/Muscat
        pakistan=Asia/Karachi palau=Pacific/Palau palestine=Asia/Gaza palestinian_territories=Asia/Gaza panama=America/Panama
        papua_new_guinea=Pacific/Port_Moresby paraguay=America/Asuncion peru=America/Lima philippines=Asia/Manila pitcairn=Pacific/Pitcairn
        pitcairn_islands=Pacific/Pitcairn poland=Europe/Warsaw portugal=Europe/Lisbon puerto_rico=America/Puerto_Rico qatar=Asia/Qatar reunion=Indian/Reunion
        romania=Europe/Bucharest russia=Europe/Moscow rwanda=Africa/Kigali samoa=Pacific/Apia san_marino=Europe/San_Marino
        sao_tome_and_principe=Africa/Sao_Tome saudi_arabia=Asia/Riyadh senegal=Africa/Dakar serbia=Europe/Belgrade seychelles=Indian/Mahe
        sierra_leone=Africa/Freetown singapore=Asia/Singapore sint_maarten=America/Lower_Princes slovakia=Europe/Bratislava slovenia=Europe/Ljubljana
        solomon_islands=Pacific/Guadalcanal somalia=Africa/Mogadishu south_africa=Africa/Johannesburg
        south_georgia_and_south_sandwich_islands=Atlantic/South_Georgia south_korea=Asia/Seoul south_sudan=Africa/Juba spain=Europe/Madrid
        sri_lanka=Asia/Colombo st._barthelemy=America/St_Barthelemy st._helena=Atlantic/St_Helena st._kitts_and_nevis=America/St_Kitts
        st._lucia=America/St_Lucia st._martin=America/Marigot st._pierre_and_miquelon=America/Miquelon st._vincent_and_grenadines=America/St_Vincent
        sudan=Africa/Khartoum suriname=America/Paramaribo svalbard_and_jan_mayen=Arctic/Longyearbyen swaziland=Africa/Mbabane sweden=Europe/Stockholm
        switzerland=Europe/Zurich syria=Asia/Damascus taiwan=Asia/Taipei tajikistan=Asia/Dushanbe tanzania=Africa/Dar_es_Salaam thailand=Asia/Bangkok
        timor-leste=Asia/Dili togo=Africa/Lome tokelau=Pacific/Fakaofo tonga=Pacific/Tongatapu trinidad_and_tobago=America/Port_of_Spain tunisia=Africa/Tunis
        turkey=Europe/Istanbul turkiye=Europe/Istanbul turkmenistan=Asia/Ashgabat turks_and_caicos_islands=America/Grand_Turk tuvalu=Pacific/Funafuti
        u.s._virgin_islands=America/St_Thomas uganda=Africa/Kampala uk=Europe/London ukraine=Europe/Kiev united_arab_emirates=Asia/Dubai
        united_kingdom=Europe/London united_states=America/New_York uruguay=America/Montevideo us=America/New_York uzbekistan=Asia/Tashkent
        vanuatu=Pacific/Efate vatican_city=Europe/Vatican venezuela=America/Caracas vietnam=Asia/Ho_Chi_Minh wallis_and_futuna=Pacific/Wallis
        western_sahara=Africa/El_Aaiun yemen=Asia/Aden zambia=Africa/Lusaka zimbabwe=Africa/Harare
            """.trim().split(Regex("\\s+")).associate { it.substringBefore('=').replace('_', ' ') to it.substringAfter('=') }
        }
    }
}
