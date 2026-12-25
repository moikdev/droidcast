package dev.tinycast.android

import java.util.Locale

/** [coinId] is CoinLore's name for a coin. Everything else is priced by the main rate table. */
internal data class Currency(val code: String, val name: String, val coinId: String? = null, val perBitcoin: Double? = null) {
    val feed get() = if (coinId != null || perBitcoin != null) RateFeed.CRYPTO else RateFeed.FIAT
    val priceCode get() = if (perBitcoin != null) "BTC" else code
    val isCoin get() = coinId != null || code == "POL"
    /** Android knows the names of currencies in every language. A coin has one name everywhere. */
    val shownName: String get() {
        if (isCoin || perBitcoin != null || Languages.locale.language == "en") return name
        val own = android.icu.util.Currency.getInstance(code).getName(Languages.locale, android.icu.util.Currency.LONG_NAME, null)
        return if (own == code) name else own.replaceFirstChar { it.titlecase(Languages.locale) }
    }
}

/**
 * Codes, names, signs and nouns ported from Tinycast's CalcCurrency.swift and CurrencyData.generated.swift (AGPL-3.0),
 * whose fiat names come from Unicode CLDR (Unicode-3.0). Words several currencies share are assigned the way Tinycast
 * assigns them; `krona` stays unassigned. Codes neither rate source prices are left out: CLF, BSV and LUNA.
 */
internal object Currencies {
    val coins = listOf(
        Currency("ADA", "Cardano", "cardano") to "", Currency("AVAX", "Avalanche", "avalanche") to "",
        Currency("BCH", "Bitcoin Cash", "bitcoin-cash") to "", Currency("BNB", "BNB", "binance-coin") to "binance",
        Currency("BTC", "Bitcoin", "bitcoin") to "", Currency("DASH", "Dash", "dash") to "",
        Currency("DOGE", "Dogecoin", "dogecoin") to "", Currency("DOT", "Polkadot", "polkadot") to "",
        Currency("EOS", "EOS", "eos") to "", Currency("ETC", "Ethereum Classic", "ethereum-classic") to "",
        Currency("ETH", "Ethereum", "ethereum") to "ether", Currency("LTC", "Litecoin", "litecoin") to "",
        Currency("NEO", "Neo", "neo") to "", Currency("SHIB", "Shiba Inu", "shiba-inu") to "shiba",
        Currency("SOL", "Solana", "solana") to "", Currency("TRX", "TRON", "tron") to "",
        Currency("USDT", "Tether", "tether") to "", Currency("XLM", "Stellar", "stellar") to "",
        Currency("XMR", "Monero", "monero") to "", Currency("XRP", "XRP", "ripple") to "ripple"
    )
    private val fiat = """
        AED|UAE Dirham|dirham dirhams
        AFN|Afghan Afghani|؋ afghani afghanis
        ALL|Albanian Lek|lek leke lekë
        AMD|Armenian Dram|֏ dram drams
        AOA|Angolan Kwanza|kwanza kwanzas
        ARS|Argentine Peso|
        AUD|Australian Dollar|
        AWG|Aruban Florin|florin
        AZN|Azerbaijani Manat|₼ manats
        BAM|Bosnia-Herzegovina Convertible Mark|mark marks
        BBD|Barbadian Dollar|
        BDT|Bangladeshi Taka|৳ taka takas
        BHD|Bahraini Dinar|
        BIF|Burundian Franc|
        BMD|Bermudan Dollar|
        BND|Brunei Dollar|
        BOB|Bolivian Boliviano|boliviano bolivianos
        BRL|Brazilian Real|real reals
        BSD|Bahamian Dollar|
        BTN|Bhutanese Ngultrum|ngultrum ngultrums
        BWP|Botswanan Pula|pula pulas
        BYN|Belarusian Ruble|
        BZD|Belize Dollar|
        CAD|Canadian Dollar|
        CDF|Congolese Franc|
        CHF|Swiss Franc|franc francs
        CLP|Chilean Peso|
        CNH|Chinese Yuan (offshore)|
        CNY|Chinese Yuan|yuan rmb renminbi
        COP|Colombian Peso|
        CRC|Costa Rican Colón|₡ colon colón colons colóns
        CUP|Cuban Peso|
        CVE|Cape Verdean Escudo|escudo escudos
        CZK|Czech Koruna|koruna korunas
        DJF|Djiboutian Franc|
        DKK|Danish Krone|
        DOP|Dominican Peso|
        DZD|Algerian Dinar|
        EGP|Egyptian Pound|
        ERN|Eritrean Nakfa|nakfa nakfas
        ETB|Ethiopian Birr|birr birrs
        EUR|Euro|€ euro euros
        FJD|Fijian Dollar|
        FKP|Falkland Islands Pound|
        GBP|British Pound|£ pound pounds
        GEL|Georgian Lari|₾ lari laris
        GGP|Guernsey Pound|
        GHS|Ghanaian Cedi|cedi cedis
        GIP|Gibraltar Pound|
        GMD|Gambian Dalasi|dalasi dalasis
        GNF|Guinean Franc|
        GTQ|Guatemalan Quetzal|quetzal quetzals
        GYD|Guyanaese Dollar|
        HKD|Hong Kong Dollar|
        HNL|Honduran Lempira|lempira lempiras
        HTG|Haitian Gourde|gourde gourdes
        HUF|Hungarian Forint|forint forints
        IDR|Indonesian Rupiah|rupiah rupiahs
        ILS|Israeli New Shekel|₪ shekel shekels
        IMP|Isle of Man Pound|
        INR|Indian Rupee|₹ rupee rupees
        IQD|Iraqi Dinar|
        IRR|Iranian Rial|
        ISK|Icelandic Króna|króna kronur krónur
        JEP|Jersey Pound|
        JMD|Jamaican Dollar|
        JOD|Jordanian Dinar|
        JPY|Japanese Yen|¥ yen
        KES|Kenyan Shilling|shilling shillings
        KGS|Kyrgyz Som|⃀ soms
        KHR|Cambodian Riel|៛ riel riels
        KMF|Comorian Franc|
        KPW|North Korean Won|
        KRW|South Korean Won|₩ won
        KWD|Kuwaiti Dinar|
        KYD|Cayman Islands Dollar|
        KZT|Kazakhstani Tenge|₸ tenge tenges
        LAK|Laotian Kip|₭ kip kips
        LBP|Lebanese Pound|
        LKR|Sri Lankan Rupee|
        LRD|Liberian Dollar|
        LSL|Lesotho Loti|loti lotis
        LYD|Libyan Dinar|
        MAD|Moroccan Dirham|
        MDL|Moldovan Leu|
        MGA|Malagasy Ariary|ariaries ariary
        MKD|Macedonian Denar|denar denari
        MMK|Myanmar Kyat|kyat kyats
        MNT|Mongolian Tugrik|₮ tugrik tugriks
        MOP|Macanese Pataca|pataca patacas
        MRU|Mauritanian Ouguiya|ouguiya ouguiyas
        MUR|Mauritian Rupee|
        MVR|Maldivian Rufiyaa|rufiyaa rufiyaas
        MWK|Malawian Kwacha|
        MXN|Mexican Peso|peso pesos
        MYR|Malaysian Ringgit|ringgit ringgits
        MZN|Mozambican Metical|metical meticals
        NAD|Namibian Dollar|
        NGN|Nigerian Naira|₦ naira nairas
        NIO|Nicaraguan Córdoba|cordoba córdoba cordobas córdobas
        NOK|Norwegian Krone|
        NPR|Nepalese Rupee|
        NZD|New Zealand Dollar|
        OMR|Omani Rial|
        PAB|Panamanian Balboa|balboa balboas
        PEN|Peruvian Sol|soles
        PGK|Papua New Guinean Kina|kina
        PHP|Philippine Peso|₱
        PKR|Pakistani Rupee|
        PLN|Polish Zloty|zloty zlotys
        PYG|Paraguayan Guarani|₲ guarani guaranis
        QAR|Qatari Riyal|
        RON|Romanian Leu|leu lei
        RSD|Serbian Dinar|
        RUB|Russian Ruble|₽ ruble rubles
        RWF|Rwandan Franc|
        SAR|Saudi Riyal|riyal riyals
        SBD|Solomon Islands Dollar|
        SCR|Seychellois Rupee|
        SDG|Sudanese Pound|
        SEK|Swedish Krona|kronor
        SGD|Singapore Dollar|
        SHP|St. Helena Pound|
        SLE|Sierra Leonean Leone|leone leones
        SOS|Somali Shilling|
        SRD|Surinamese Dollar|
        STN|São Tomé & Príncipe Dobra|dobra dobras
        SYP|Syrian Pound|
        SZL|Swazi Lilangeni|emalangeni lilangeni
        THB|Thai Baht|฿ baht
        TJS|Tajikistani Somoni|somoni somonis
        TMT|Turkmenistani Manat|
        TND|Tunisian Dinar|
        TOP|Tongan Paʻanga|paanga paʻanga
        TRY|Turkish Lira|₺ lira
        TTD|Trinidad & Tobago Dollar|
        TWD|New Taiwan Dollar|ntd
        TZS|Tanzanian Shilling|
        UAH|Ukrainian Hryvnia|₴ hryvnia hryvnias
        UGX|Ugandan Shilling|
        USD|US Dollar|$ dollar dollars
        UYU|Uruguayan Peso|
        UZS|Uzbekistani Som|
        VES|Venezuelan Bolívar|bolivar bolívar bolivars bolívars
        VND|Vietnamese Dong|₫ dong
        VUV|Vanuatu Vatu|vatu vatus
        WST|Samoan Tala|tala
        XAF|Central African CFA Franc|
        XAG|Silver (troy ounce)|silver
        XAU|Gold (troy ounce)|gold
        XCD|East Caribbean Dollar|
        XCG|Caribbean guilder|guilder guilders
        XDR|Special Drawing Rights|
        XOF|West African CFA Franc|
        XPF|CFP Franc|
        YER|Yemeni Rial|
        ZAR|South African Rand|rand
        ZMW|Zambian Kwacha|
    """.trimIndent().lines().map { line ->
        val (code, name, words) = line.split('|')
        Currency(code, name) to words
    }

    /** Coins come last, so a ticker beats a noun: `sol` is Solana and `soles` stays Peruvian. */
    private val byWord: Map<String, Currency> = buildMap {
        (fiat + (Currency("POL", "Polygon") to "polygon") + coins).forEach { (currency, words) ->
            put(currency.code.lowercase(), currency)
            if (currency.isCoin && ' ' !in currency.name) put(currency.name.lowercase(), currency)
            words.split(' ').filter(String::isNotEmpty).forEach { put(it, currency) }
        }
        put("sats", Currency("SATS", "Satoshi", perBitcoin = 100_000_000.0))
    }
    fun find(word: String): Currency? = byWord[word.lowercase()]
    private val byName = byWord.values.associateBy { it.name }
    /** The name in Droidcast's language of the currency Tinycast calls [name]. */
    fun shownName(name: String): String? = byName[name]?.shownName
    /** What people pay with in the region of [locale]. */
    fun of(locale: Locale): Currency? = runCatching { java.util.Currency.getInstance(locale) }.getOrNull()?.let { find(it.currencyCode) }
}
