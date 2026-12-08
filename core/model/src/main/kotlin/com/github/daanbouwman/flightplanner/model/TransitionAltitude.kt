package com.github.daanbouwman.flightplanner.model

import java.util.Locale

/**
 * Representative national default transition altitudes, in feet, keyed by ISO 3166-1 alpha-2
 * country code.
 *
 * OurAirports does not publish per-airport transition altitudes (`docs/PLAN.md` §11.9), so this
 * table provides a static national fallback when viewing an airport. Always expressed in **feet**
 * because aeronautical flight levels and transition altitudes are referenced to feet world-wide.
 */
object TransitionAltitudes {

    /**
     * Returns the representative national transition altitude in feet for [isoCode], or `null`
     * when [isoCode] is blank or not present in the table.
     */
    fun forCountry(isoCode: String?): Int? {
        val code = isoCode?.trim()?.takeIf { it.isNotEmpty() }?.uppercase(Locale.ROOT) ?: return null
        return BY_COUNTRY[code]
    }

    /** Expose the mapped entries cleanly for property/invariant validation in unit tests. */
    internal val entries: Map<String, Int> get() = BY_COUNTRY

    private val BY_COUNTRY: Map<String, Int> = mapOf(
        // North America, Central America & Caribbean (18,000 ft standard)
        "US" to 18_000,
        "CA" to 18_000,
        "MX" to 18_000,
        "BS" to 18_000,
        "CU" to 18_000,
        "DO" to 18_000,
        "HT" to 18_000,
        "JM" to 18_000,
        "PR" to 18_000,
        "VI" to 18_000,
        "KY" to 18_000,
        "TC" to 18_000,
        "BM" to 18_000,
        "BZ" to 18_000,
        "GT" to 18_000,
        "HN" to 18_000,
        "SV" to 18_000,
        "NI" to 18_000,
        "CR" to 19_000,
        "PA" to 18_000,
        "BB" to 18_000,
        "TT" to 18_000,
        "AW" to 4_500,
        "CW" to 4_500,

        // South America
        "AR" to 10_000,
        "BO" to 18_000,
        "BR" to 6_000,
        "CL" to 10_000,
        "CO" to 18_000,
        "EC" to 18_000,
        "GY" to 18_000,
        "PE" to 18_000,
        "PY" to 10_000,
        "SR" to 3_000,
        "UY" to 10_000,
        "VE" to 18_000,

        // Western, Northern & Central Europe
        "NL" to 3_000,
        "BE" to 4_500,
        "LU" to 5_000,
        "DE" to 5_000,
        "FR" to 5_000,
        "IE" to 5_000,
        "PT" to 5_000,
        "DK" to 5_000,
        "SE" to 5_000,
        "FI" to 5_000,
        "PL" to 5_000,
        "CZ" to 5_000,
        "SK" to 5_000,
        "HU" to 10_000,
        "GB" to 6_000,
        "IT" to 6_000,
        "ES" to 6_000,
        "NO" to 7_000,
        "CH" to 7_000,
        "IS" to 7_000,
        "FO" to 7_000,
        "GL" to 5_000,
        "AT" to 10_000,
        "SI" to 10_500,
        "HR" to 10_000,
        "BA" to 10_000,
        "RS" to 10_000,
        "ME" to 10_000,
        "MK" to 10_000,
        "AL" to 10_000,
        "GR" to 9_000,
        "BG" to 10_000,
        "RO" to 10_000,
        "MD" to 10_000,
        "MT" to 5_000,
        "CY" to 10_000,
        "GI" to 6_000,
        "IM" to 6_000,
        "JE" to 6_000,
        "GG" to 6_000,

        // Baltic, Eastern Europe & Central Asia
        "EE" to 5_000,
        "LV" to 5_000,
        "LT" to 5_000,
        "BY" to 10_000,
        "UA" to 10_000,
        "RU" to 10_000,
        "GE" to 10_000,
        "AM" to 10_000,
        "AZ" to 10_000,
        "KZ" to 10_000,
        "UZ" to 10_000,
        "KG" to 10_000,
        "TJ" to 10_000,
        "TM" to 10_000,
        "MN" to 9_800,

        // Middle East & North Africa
        "TR" to 10_000,
        "IL" to 18_000,
        "JO" to 13_000,
        "LB" to 10_000,
        "SY" to 10_000,
        "IQ" to 10_000,
        "IR" to 12_000,
        "SA" to 15_000,
        "AE" to 13_000,
        "QA" to 13_000,
        "BH" to 13_000,
        "KW" to 13_000,
        "OM" to 13_000,
        "YE" to 15_000,
        "EG" to 11_000,
        "MA" to 10_000,
        "DZ" to 10_000,
        "TN" to 10_000,
        "LY" to 10_000,
        "SD" to 11_000,

        // Sub-Saharan Africa
        "ZA" to 7_500,
        "NA" to 6_500,
        "BW" to 6_500,
        "ZW" to 6_500,
        "ZM" to 6_500,
        "KE" to 10_000,
        "TZ" to 10_000,
        "UG" to 10_000,
        "RW" to 10_000,
        "ET" to 11_000,
        "NG" to 10_000,
        "GH" to 10_000,
        "CI" to 10_000,
        "SN" to 10_000,
        "CM" to 10_000,
        "AO" to 10_000,
        "MZ" to 7_500,
        "MG" to 5_000,
        "MU" to 5_000,
        "SC" to 5_000,
        "CV" to 5_000,

        // South, East & Southeast Asia
        "IN" to 4_000,
        "PK" to 15_000,
        "BD" to 5_000,
        "LK" to 10_000,
        "NP" to 13_500,
        "MV" to 11_000,
        "CN" to 9_800,
        "HK" to 9_000,
        "MO" to 9_000,
        "TW" to 11_000,
        "JP" to 14_000,
        "KR" to 14_000,
        "TH" to 11_000,
        "SG" to 11_000,
        "MY" to 11_000,
        "ID" to 11_000,
        "PH" to 11_000,
        "VN" to 9_000,
        "KH" to 11_000,
        "LA" to 11_000,
        "MM" to 10_000,
        "BN" to 11_000,

        // Oceania
        "AU" to 10_000,
        "NZ" to 13_000,
        "PG" to 10_000,
        "FJ" to 11_000,
        "NC" to 10_000,
        "PF" to 10_000,
        "WS" to 11_000,
        "TO" to 11_000,
        "VU" to 11_000,
        "SB" to 11_000,
    )
}
