package dev.tinycast.android

import android.text.format.DateFormat
import androidx.annotation.VisibleForTesting

/**
 * The words on the two sides of a calculator card. The calculator names them in English, because its tests and the text
 * for a screen reader compare them, and this gives the text to show. What it reads, its answers and its history stay as they are.
 */
internal object CalcLabels {
    /** A date, a formula or a year has no entry and is shown as it is. */
    fun shown(name: String): String {
        names[name]?.let { return tr(it) }
        Currencies.shownName(name)?.let { return it }
        base.matchEntire(name)?.let { return tr(R.string.calculator_base, it.groupValues[1]) }
        // `Feet and inches`: two units of one kind, the second one in lower case.
        name.split(" and ").takeIf { it.size == 2 }?.map { part -> names[part.replaceFirstChar(Char::uppercase)] ?: return@map null }?.let { (larger, smaller) ->
            if (larger != null && smaller != null) return tr(R.string.calculator_and, tr(larger), inside(tr(smaller)))
        }
        return if (Languages.locale.language == "en") name else name.split(" · ").joinToString(" · ", transform = ::place)
    }

    /** German writes every noun with a capital. */
    private fun inside(noun: String) = if (Languages.locale.language == "de") noun else noun.replaceFirstChar { it.lowercase(Languages.locale) }

    /** Android knows the names of the cities in its time zones. */
    private fun place(name: String): String {
        val zone = CalcZones.zone(name.lowercase(java.util.Locale.ROOT))?.takeIf { it !is java.time.ZoneOffset && CalcZones.label(it) == name && name != "UTC" } ?: return name
        return cityName(zone.id, Languages.locale)
    }

    private val base = Regex("Base (\\d+)")
    @VisibleForTesting val names: Map<String, Int> = mapOf(
        "Expression" to R.string.launcher_expression, "Result" to R.string.result,
        "Value" to R.string.calculator_value, "Text" to R.string.text, "Characters" to R.string.calculator_characters, "Words" to R.string.calculator_words,
        "Density" to R.string.calculator_density, "Pitch" to R.string.calculator_pitch, "Molar mass" to R.string.calculator_molar_mass, "Binary" to R.string.calculator_binary,
        "Octal" to R.string.calculator_octal, "Decimal" to R.string.calculator_decimal, "Hexadecimal" to R.string.calculator_hexadecimal,
        "Degrees, minutes, seconds" to R.string.calculator_degrees_minutes_seconds, "Hours, minutes, seconds" to R.string.calculator_hours_minutes_seconds,
        "Lap time" to R.string.calculator_lap_time, "Multiplier" to R.string.calculator_multiplier, "Scientific" to R.string.calculator_scientific,
        "Rounded" to R.string.calculator_rounded, "Fraction" to R.string.calculator_fraction, "Boolean" to R.string.calculator_boolean, "Timespan" to R.string.calculator_timespan,
        "Compound units" to R.string.calculator_compound_units, "Tip" to R.string.calculator_tip, "Total" to R.string.calculator_total, "Discounted" to R.string.calculator_discounted,
        "Increased" to R.string.calculator_increased, "Decreased" to R.string.calculator_decreased, "Tax" to R.string.calculator_tax,
        "Percent change" to R.string.calculator_percent_change, "Percentage" to R.string.calculator_percentage, "Proportion" to R.string.calculator_proportion,
        "Ratio" to R.string.calculator_ratio, "Remainder" to R.string.calculator_remainder, "Prime number" to R.string.calculator_prime_number,
        "Clamped" to R.string.calculator_clamped, "Root" to R.string.calculator_root, "Combinations" to R.string.calculator_combinations,
        "Permutations" to R.string.calculator_permutations, "Logarithm" to R.string.calculator_logarithm, "Average" to R.string.calculator_average, "Sum" to R.string.calculator_sum,
        "Minimum" to R.string.calculator_minimum, "Maximum" to R.string.calculator_maximum, "Median" to R.string.calculator_median, "Count" to R.string.calculator_count,
        "Standard deviation" to R.string.calculator_standard_deviation, "Interest" to R.string.calculator_interest, "Present value" to R.string.calculator_present_value,
        "Total interest" to R.string.calculator_total_interest, "Monthly interest" to R.string.calculator_monthly_interest,
        "Annual interest" to R.string.calculator_annual_interest, "Total payment" to R.string.calculator_total_payment,
        "Monthly payment" to R.string.calculator_monthly_payment, "Annual payment" to R.string.calculator_annual_payment, "Future value" to R.string.calculator_future_value,
        "Return" to R.string.calculator_return_text, "Investment" to R.string.calculator_investment, "Duration" to R.string.calculator_duration,
        "Growth rate" to R.string.calculator_growth_rate, "Time saved" to R.string.calculator_time_saved, "Rate" to R.string.calculator_rate,
        "Per person" to R.string.calculator_per_person, "Week of the month" to R.string.calculator_week_of_the_month,
        "Week of the year" to R.string.calculator_week_of_the_year, "Day of the year" to R.string.calculator_day_of_the_year,
        "Day of the month" to R.string.calculator_day_of_the_month, "Day of the week" to R.string.calculator_day_of_the_week, "Age" to R.string.calculator_age,
        "Remaining" to R.string.calculator_remaining, "Date" to R.string.date, "Unix seconds" to R.string.calculator_unix_seconds,
        "Unix milliseconds" to R.string.calculator_unix_milliseconds, "Midpoint" to R.string.calculator_midpoint,
        // Units, in the order of CalcUnitTable.
        "Millimeters" to R.string.launcher_millimeters, "Centimeters" to R.string.launcher_centimeters, "Decimeters" to R.string.calculator_decimeters,
        "Meters" to R.string.launcher_meters, "Kilometers" to R.string.launcher_kilometers, "Inches" to R.string.launcher_inches,
        "Feet" to R.string.launcher_feet, "Yards" to R.string.calculator_yards, "Miles" to R.string.launcher_miles,
        "Nautical miles" to R.string.calculator_nautical_miles, "Light years" to R.string.calculator_light_years, "Parsecs" to R.string.calculator_parsecs,
        "Astronomical units" to R.string.calculator_astronomical_units, "Fathoms" to R.string.calculator_fathoms, "Furlongs" to R.string.calculator_furlongs,
        "Ångströms" to R.string.calculator_ngstr_ms, "Micrometers" to R.string.calculator_micrometers, "Chains" to R.string.calculator_chains, "Rods" to R.string.calculator_rods,
        "Leagues" to R.string.calculator_leagues, "Light seconds" to R.string.calculator_light_seconds, "Pixels" to R.string.calculator_pixels, "REM" to R.string.calculator_rem,
        "EM" to R.string.calculator_em, "Square pixels" to R.string.calculator_square_pixels, "Pixels per inch" to R.string.calculator_pixels_per_inch,
        "Pixels per centimeter" to R.string.calculator_pixels_per_centimeter, "Pixels per millimeter" to R.string.calculator_pixels_per_millimeter,
        "Pixels per meter" to R.string.calculator_pixels_per_meter, "Milligrams" to R.string.calculator_milligrams, "Grams" to R.string.launcher_grams,
        "Kilograms" to R.string.launcher_kilograms, "Ounces" to R.string.launcher_ounces, "Pounds" to R.string.launcher_pounds,
        "Tonnes" to R.string.calculator_tonnes, "Carats" to R.string.calculator_carats, "Troy ounces" to R.string.calculator_troy_ounces, "Stone" to R.string.calculator_stone,
        "US tons" to R.string.calculator_us_tons, "UK tons" to R.string.calculator_uk_tons, "Grains" to R.string.calculator_grains, "Pennyweights" to R.string.calculator_pennyweights,
        "Slugs" to R.string.calculator_slugs, "Daltons" to R.string.calculator_daltons, "Hundredweight" to R.string.calculator_hundredweight,
        "Celsius" to R.string.launcher_celsius, "Fahrenheit" to R.string.launcher_fahrenheit, "Kelvin" to R.string.launcher_kelvin,
        "Milliseconds" to R.string.launcher_milliseconds, "Seconds" to R.string.launcher_seconds, "Minutes" to R.string.launcher_minutes,
        "Hours" to R.string.launcher_hours, "Days" to R.string.launcher_days, "Weeks" to R.string.calculator_weeks, "Months" to R.string.calculator_months,
        "Years" to R.string.calculator_years, "Fortnights" to R.string.calculator_fortnights, "Decades" to R.string.calculator_decades, "Centuries" to R.string.calculator_centuries,
        "Millennia" to R.string.calculator_millennia, "Workdays" to R.string.calculator_workdays, "Square millimeters" to R.string.calculator_square_millimeters,
        "Square centimeters" to R.string.calculator_square_centimeters, "Square decimeters" to R.string.calculator_square_decimeters,
        "Square meters" to R.string.calculator_square_meters, "Square kilometers" to R.string.calculator_square_kilometers,
        "Square inches" to R.string.calculator_square_inches, "Square feet" to R.string.calculator_square_feet, "Square yards" to R.string.calculator_square_yards,
        "Square miles" to R.string.calculator_square_miles, "Acres" to R.string.calculator_acres, "Hectares" to R.string.calculator_hectares,
        "Milliliters" to R.string.calculator_milliliters, "Microliters" to R.string.calculator_microliters, "Centiliters" to R.string.calculator_centiliters,
        "Deciliters" to R.string.calculator_deciliters, "Liters" to R.string.calculator_liters, "Kiloliters" to R.string.calculator_kiloliters,
        "Megaliters" to R.string.calculator_megaliters, "Metric cups" to R.string.calculator_metric_cups, "Bushels" to R.string.calculator_bushels,
        "Barrels" to R.string.calculator_barrels, "Acre-Feet" to R.string.calculator_acre_feet, "Cups" to R.string.calculator_cups, "Tablespoons" to R.string.calculator_tablespoons,
        "Teaspoons" to R.string.calculator_teaspoons, "Gallons" to R.string.calculator_gallons, "Quarts" to R.string.calculator_quarts, "Pints" to R.string.calculator_pints,
        "Fluid ounces" to R.string.calculator_fluid_ounces, "Cubic millimeters" to R.string.calculator_cubic_millimeters,
        "Cubic centimeters" to R.string.calculator_cubic_centimeters, "Cubic decimeters" to R.string.calculator_cubic_decimeters,
        "Cubic meters" to R.string.calculator_cubic_meters, "Cubic inches" to R.string.calculator_cubic_inches, "Cubic feet" to R.string.calculator_cubic_feet,
        "Cubic yards" to R.string.calculator_cubic_yards, "Cubic kilometers" to R.string.calculator_cubic_kilometers, "Cubic miles" to R.string.calculator_cubic_miles,
        "Gills" to R.string.calculator_gills, "Cords" to R.string.calculator_cords, "Shots" to R.string.calculator_shots, "Liters per second" to R.string.calculator_liters_per_second,
        "Liters per minute" to R.string.calculator_liters_per_minute, "Liters per hour" to R.string.calculator_liters_per_hour,
        "Cubic meters per second" to R.string.calculator_cubic_meters_per_second, "Cubic meters per hour" to R.string.calculator_cubic_meters_per_hour,
        "Gallons per minute" to R.string.calculator_gallons_per_minute, "Kilometers per liter" to R.string.calculator_kilometers_per_liter,
        "Miles per gallon" to R.string.calculator_miles_per_gallon, "Liters per 100 kilometers" to R.string.calculator_liters_per_100_kilometers,
        "Bits" to R.string.calculator_bits, "Nibbles" to R.string.calculator_nibbles, "Bytes" to R.string.calculator_bytes, "Kilobytes" to R.string.calculator_kilobytes,
        "Megabytes" to R.string.calculator_megabytes, "Gigabytes" to R.string.calculator_gigabytes, "Terabytes" to R.string.calculator_terabytes,
        "Petabytes" to R.string.calculator_petabytes, "Kibibytes" to R.string.calculator_kibibytes, "Mebibytes" to R.string.calculator_mebibytes,
        "Gibibytes" to R.string.calculator_gibibytes, "Tebibytes" to R.string.calculator_tebibytes, "Pebibytes" to R.string.calculator_pebibytes,
        "Exabytes" to R.string.calculator_exabytes, "Exbibytes" to R.string.calculator_exbibytes, "Zettabytes" to R.string.calculator_zettabytes,
        "Yottabytes" to R.string.calculator_yottabytes, "Radians" to R.string.calculator_radians, "Degrees" to R.string.calculator_degrees, "Gradians" to R.string.calculator_gradians,
        "Arcminutes" to R.string.calculator_arcminutes, "Arcseconds" to R.string.calculator_arcseconds, "Turns" to R.string.calculator_turns,
        "Meters per second" to R.string.calculator_meters_per_second, "Kilometers per hour" to R.string.calculator_kilometers_per_hour,
        "Miles per hour" to R.string.calculator_miles_per_hour, "Feet per second" to R.string.calculator_feet_per_second, "Knots" to R.string.calculator_knots,
        "Kilometers per second" to R.string.calculator_kilometers_per_second, "Mach" to R.string.calculator_mach, "Inches per second" to R.string.calculator_inches_per_second,
        "Feet per minute" to R.string.calculator_feet_per_minute, "Pascals" to R.string.calculator_pascals, "Hectopascals" to R.string.calculator_hectopascals,
        "Kilopascals" to R.string.calculator_kilopascals, "Bar" to R.string.calculator_unit_bar, "Millibar" to R.string.calculator_millibar, "PSI" to R.string.calculator_psi,
        "Atmospheres" to R.string.calculator_atmospheres, "Millimeters of mercury" to R.string.calculator_millimeters_of_mercury, "Torr" to R.string.calculator_torr,
        "Inches of mercury" to R.string.calculator_inches_of_mercury, "Bits per second" to R.string.calculator_bits_per_second,
        "Kilobits per second" to R.string.calculator_kilobits_per_second, "Megabits per second" to R.string.calculator_megabits_per_second,
        "Gigabits per second" to R.string.calculator_gigabits_per_second, "Terabits per second" to R.string.calculator_terabits_per_second,
        "Bytes per second" to R.string.calculator_bytes_per_second, "Kilobytes per second" to R.string.calculator_kilobytes_per_second,
        "Megabytes per second" to R.string.calculator_megabytes_per_second, "Gigabytes per second" to R.string.calculator_gigabytes_per_second,
        "Terabytes per second" to R.string.calculator_terabytes_per_second, "Meters per second squared" to R.string.calculator_meters_per_second_squared,
        "Feet per second squared" to R.string.calculator_feet_per_second_squared, "Standard gravity" to R.string.calculator_standard_gravity,
        "Newtons" to R.string.calculator_newtons, "Dynes" to R.string.calculator_dynes, "Kilograms force" to R.string.calculator_kilograms_force,
        "Joules" to R.string.calculator_joules, "Kilojoules" to R.string.calculator_kilojoules, "Watt hours" to R.string.calculator_watt_hours,
        "Milliwatt hours" to R.string.calculator_milliwatt_hours, "Kilowatt hours" to R.string.calculator_kilowatt_hours,
        "Megawatt hours" to R.string.calculator_megawatt_hours, "Gigawatt hours" to R.string.calculator_gigawatt_hours, "Terawatt hours" to R.string.calculator_terawatt_hours,
        "Calories" to R.string.calculator_calories, "Kilocalories" to R.string.calculator_kilocalories, "Electronvolts" to R.string.calculator_electronvolts,
        "Kiloelectronvolts" to R.string.calculator_kiloelectronvolts, "Megaelectronvolts" to R.string.calculator_megaelectronvolts,
        "Gigaelectronvolts" to R.string.calculator_gigaelectronvolts, "Ergs" to R.string.calculator_ergs, "Therms" to R.string.calculator_therms,
        "Foot-Pounds" to R.string.calculator_foot_pounds, "Tons of TNT" to R.string.calculator_tons_of_tnt, "Watts" to R.string.calculator_watts,
        "Milliwatts" to R.string.calculator_milliwatts, "Kilowatts" to R.string.calculator_kilowatts, "Megawatts" to R.string.calculator_megawatts,
        "Gigawatts" to R.string.calculator_gigawatts, "Metric horsepower" to R.string.calculator_metric_horsepower, "BTU per hour" to R.string.calculator_btu_per_hour,
        "Amperes" to R.string.calculator_amperes, "Milliamperes" to R.string.calculator_milliamperes, "Megaamperes" to R.string.calculator_megaamperes,
        "Microamperes" to R.string.calculator_microamperes, "Kiloamperes" to R.string.calculator_kiloamperes, "Volts" to R.string.calculator_volts,
        "Millivolts" to R.string.calculator_millivolts, "Kilovolts" to R.string.calculator_kilovolts, "Megavolts" to R.string.calculator_megavolts,
        "Microvolts" to R.string.calculator_microvolts, "Ohms" to R.string.calculator_ohms, "Milliohms" to R.string.calculator_milliohms, "Kilohms" to R.string.calculator_kilohms,
        "Megohms" to R.string.calculator_megohms, "Microohms" to R.string.calculator_microohms, "Coulombs" to R.string.calculator_coulombs,
        "Ampere hours" to R.string.calculator_ampere_hours, "Milliampere hours" to R.string.calculator_milliampere_hours,
        "Megaampere hours" to R.string.calculator_megaampere_hours, "Hertz" to R.string.calculator_hertz, "Kilohertz" to R.string.calculator_kilohertz,
        "Megahertz" to R.string.calculator_megahertz, "Gigahertz" to R.string.calculator_gigahertz, "Beats per minute" to R.string.calculator_beats_per_minute,
        "UK gallons" to R.string.calculator_uk_gallons, "UK quarts" to R.string.calculator_uk_quarts, "UK pints" to R.string.calculator_uk_pints,
        "UK fluid ounces" to R.string.calculator_uk_fluid_ounces, "UK tablespoons" to R.string.calculator_uk_tablespoons, "UK teaspoons" to R.string.calculator_uk_teaspoons,
        "Horsepower" to R.string.calculator_horsepower, "British thermal units" to R.string.calculator_british_thermal_units,
        "Revolutions per minute" to R.string.calculator_revolutions_per_minute, "Revolutions per second" to R.string.calculator_revolutions_per_second,
        "Radians per second" to R.string.calculator_radians_per_second, "Pounds force" to R.string.calculator_pounds_force, "Poundals" to R.string.calculator_poundals,
        "KSI" to R.string.calculator_ksi, "Farads" to R.string.calculator_farads, "Millifarads" to R.string.calculator_millifarads, "Microfarads" to R.string.calculator_microfarads,
        "Nanofarads" to R.string.calculator_nanofarads, "Picofarads" to R.string.calculator_picofarads, "Henries" to R.string.calculator_henries,
        "Millihenries" to R.string.calculator_millihenries, "Microhenries" to R.string.calculator_microhenries, "Siemens" to R.string.calculator_siemens,
        "Millisiemens" to R.string.calculator_millisiemens, "Microsiemens" to R.string.calculator_microsiemens, "Webers" to R.string.calculator_webers,
        "Milliwebers" to R.string.calculator_milliwebers, "Teslas" to R.string.calculator_teslas, "Milliteslas" to R.string.calculator_milliteslas,
        "Microteslas" to R.string.calculator_microteslas, "Gauss" to R.string.calculator_gauss, "Newton meters" to R.string.calculator_newton_meters,
        "Pound feet" to R.string.calculator_pound_feet, "Pound inches" to R.string.calculator_pound_inches, "Ounce inches" to R.string.calculator_ounce_inches,
        "Moles" to R.string.calculator_moles, "Millimoles" to R.string.calculator_millimoles, "Micromoles" to R.string.calculator_micromoles,
        "Nanomoles" to R.string.calculator_nanomoles, "Picometers" to R.string.calculator_picometers, "Picograms" to R.string.calculator_picograms,
        "Picoseconds" to R.string.calculator_picoseconds, "Picohertz" to R.string.calculator_picohertz, "Piconewtons" to R.string.calculator_piconewtons,
        "Picojoules" to R.string.calculator_picojoules, "Picowatts" to R.string.calculator_picowatts, "Picopascals" to R.string.calculator_picopascals,
        "Nanometers" to R.string.calculator_nanometers, "Nanograms" to R.string.calculator_nanograms, "Nanoseconds" to R.string.calculator_nanoseconds,
        "Nanohertz" to R.string.calculator_nanohertz, "Nanonewtons" to R.string.calculator_nanonewtons, "Nanojoules" to R.string.calculator_nanojoules,
        "Nanowatts" to R.string.calculator_nanowatts, "Nanopascals" to R.string.calculator_nanopascals, "Micrograms" to R.string.calculator_micrograms,
        "Microseconds" to R.string.calculator_microseconds, "Microhertz" to R.string.calculator_microhertz, "Micronewtons" to R.string.calculator_micronewtons,
        "Microjoules" to R.string.calculator_microjoules, "Microwatts" to R.string.calculator_microwatts, "Micropascals" to R.string.calculator_micropascals,
        "Millihertz" to R.string.calculator_millihertz, "Millinewtons" to R.string.calculator_millinewtons, "Millijoules" to R.string.calculator_millijoules,
        "Millipascals" to R.string.calculator_millipascals, "Centigrams" to R.string.calculator_centigrams, "Centiseconds" to R.string.calculator_centiseconds,
        "Centihertz" to R.string.calculator_centihertz, "Centinewtons" to R.string.calculator_centinewtons, "Centijoules" to R.string.calculator_centijoules,
        "Centiwatts" to R.string.calculator_centiwatts, "Centipascals" to R.string.calculator_centipascals, "Decigrams" to R.string.calculator_decigrams,
        "Deciseconds" to R.string.calculator_deciseconds, "Decihertz" to R.string.calculator_decihertz, "Decinewtons" to R.string.calculator_decinewtons,
        "Decijoules" to R.string.calculator_decijoules, "Deciwatts" to R.string.calculator_deciwatts, "Decipascals" to R.string.calculator_decipascals,
        "Kiloseconds" to R.string.calculator_kiloseconds, "Kilonewtons" to R.string.calculator_kilonewtons, "Megameters" to R.string.calculator_megameters,
        "Megagrams" to R.string.calculator_megagrams, "Megaseconds" to R.string.calculator_megaseconds, "Meganewtons" to R.string.calculator_meganewtons,
        "Megajoules" to R.string.calculator_megajoules, "Megapascals" to R.string.calculator_megapascals, "Gigameters" to R.string.calculator_gigameters,
        "Gigagrams" to R.string.calculator_gigagrams, "Gigaseconds" to R.string.calculator_gigaseconds, "Giganewtons" to R.string.calculator_giganewtons,
        "Gigajoules" to R.string.calculator_gigajoules, "Gigapascals" to R.string.calculator_gigapascals, "Terameters" to R.string.calculator_terameters,
        "Teragrams" to R.string.calculator_teragrams, "Teraseconds" to R.string.calculator_teraseconds, "Terahertz" to R.string.calculator_terahertz,
        "Teranewtons" to R.string.calculator_teranewtons, "Terajoules" to R.string.calculator_terajoules, "Terawatts" to R.string.calculator_terawatts,
        "Terapascals" to R.string.calculator_terapascals, "Petameters" to R.string.calculator_petameters, "Petagrams" to R.string.calculator_petagrams,
        "Petaseconds" to R.string.calculator_petaseconds, "Petahertz" to R.string.calculator_petahertz, "Petanewtons" to R.string.calculator_petanewtons,
        "Petajoules" to R.string.calculator_petajoules, "Petawatts" to R.string.calculator_petawatts, "Petapascals" to R.string.calculator_petapascals,
        "Kilobits" to R.string.calculator_kilobits, "Megabits" to R.string.calculator_megabits, "Gigabits" to R.string.calculator_gigabits, "Terabits" to R.string.calculator_terabits,
        "Kibibytes per second" to R.string.calculator_kibibytes_per_second, "Kibibits" to R.string.calculator_kibibits,
        "Kibibits per second" to R.string.calculator_kibibits_per_second, "Mebibytes per second" to R.string.calculator_mebibytes_per_second,
        "Mebibits" to R.string.calculator_mebibits, "Mebibits per second" to R.string.calculator_mebibits_per_second,
        "Gibibytes per second" to R.string.calculator_gibibytes_per_second, "Gibibits" to R.string.calculator_gibibits,
        "Gibibits per second" to R.string.calculator_gibibits_per_second, "Tebibytes per second" to R.string.calculator_tebibytes_per_second,
        "Tebibits" to R.string.calculator_tebibits, "Tebibits per second" to R.string.calculator_tebibits_per_second,
        // Constants.
        "Speed of light" to R.string.calculator_speed_of_light, "Light speed" to R.string.calculator_light_speed, "Speed of sound" to R.string.calculator_speed_of_sound,
        "Gravity" to R.string.calculator_gravity, "Gravitational constant" to R.string.calculator_gravitational_constant,
        "Planck constant" to R.string.calculator_planck_constant, "Planck's constant" to R.string.calculator_plancks_constant,
        "Boltzmann constant" to R.string.calculator_boltzmann_constant, "Avogadro constant" to R.string.calculator_avogadro_constant,
        "Avogadro number" to R.string.calculator_avogadro_number, "Avogadro's number" to R.string.calculator_avogadros_number,
        "Gas constant" to R.string.calculator_gas_constant, "Elementary charge" to R.string.calculator_elementary_charge, "Electron mass" to R.string.calculator_electron_mass,
        "Proton mass" to R.string.calculator_proton_mass, "Neutron mass" to R.string.calculator_neutron_mass, "Earth mass" to R.string.calculator_earth_mass,
        "Mass of earth" to R.string.calculator_mass_of_earth, "Earth radius" to R.string.calculator_earth_radius, "Radius of earth" to R.string.calculator_radius_of_earth,
        "Solar mass" to R.string.calculator_solar_mass, "Mass of the sun" to R.string.calculator_mass_of_the_sun, "Absolute zero" to R.string.calculator_absolute_zero,
        // Ingredients.
        "Water" to R.string.calculator_water, "Milk" to R.string.calculator_milk, "Buttermilk" to R.string.calculator_buttermilk, "Heavy cream" to R.string.calculator_heavy_cream,
        "Cream" to R.string.calculator_cream, "Sour cream" to R.string.calculator_sour_cream, "Yogurt" to R.string.calculator_yogurt, "Yoghurt" to R.string.calculator_yoghurt,
        "Cream cheese" to R.string.calculator_cream_cheese, "Flour" to R.string.calculator_flour, "All purpose flour" to R.string.calculator_all_purpose_flour,
        "Bread flour" to R.string.calculator_bread_flour, "Whole wheat flour" to R.string.calculator_whole_wheat_flour, "Sugar" to R.string.calculator_sugar,
        "Granulated sugar" to R.string.calculator_granulated_sugar, "White sugar" to R.string.calculator_white_sugar, "Brown sugar" to R.string.calculator_brown_sugar,
        "Powdered sugar" to R.string.calculator_powdered_sugar, "Icing sugar" to R.string.calculator_icing_sugar, "Butter" to R.string.calculator_butter,
        "Honey" to R.string.calculator_honey, "Maple syrup" to R.string.calculator_maple_syrup, "Molasses" to R.string.calculator_molasses,
        "Corn syrup" to R.string.calculator_corn_syrup, "Oil" to R.string.calculator_oil, "Vegetable oil" to R.string.calculator_vegetable_oil,
        "Olive oil" to R.string.calculator_olive_oil, "Coconut oil" to R.string.calculator_coconut_oil, "Shortening" to R.string.calculator_shortening,
        "Lard" to R.string.calculator_lard, "Salt" to R.string.calculator_salt, "Baking soda" to R.string.calculator_baking_soda, "Baking powder" to R.string.calculator_baking_powder,
        "Cocoa" to R.string.calculator_cocoa, "Cocoa powder" to R.string.calculator_cocoa_powder, "Cornstarch" to R.string.calculator_cornstarch, "Oats" to R.string.calculator_oats,
        "Rolled oats" to R.string.calculator_rolled_oats, "Rice" to R.string.calculator_rice, "White rice" to R.string.calculator_white_rice,
        "Brown rice" to R.string.calculator_brown_rice, "Quinoa" to R.string.calculator_quinoa, "Lentils" to R.string.calculator_lentils,
        "Peanut butter" to R.string.calculator_peanut_butter, "Chocolate chips" to R.string.calculator_chocolate_chips, "Raisins" to R.string.calculator_raisins,
        "Almonds" to R.string.calculator_almonds, "Walnuts" to R.string.calculator_walnuts, "Shredded cheese" to R.string.calculator_shredded_cheese,
        "Parmesan" to R.string.calculator_parmesan, "Mayonnaise" to R.string.calculator_mayonnaise, "Ketchup" to R.string.calculator_ketchup,
    )
}

/** Dates on a card in the language Droidcast shows. English keeps the order that the answers have. */
internal class ShownDateLabels : CalcDateLabels(Languages.locale) {
    override fun pattern(english: String): String =
        if (locale.language == "en") english else DateFormat.getBestDateTimePattern(locale, english.filter(Char::isLetter))
    override fun at(day: String, time: String) = tr(R.string.calculator_at, day, time)
}
