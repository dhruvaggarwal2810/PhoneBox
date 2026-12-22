package com.phonebox.lite;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Isolated offline horoscope generator and stale-result guard.
 * Preserves Scorpio / 28 Oct default personalization while keeping identity fields configurable.
 */
public final class OfflineHoroscope {

    public static final String DEFAULT_SIGN = "scorpio";
    public static final String DEFAULT_BIRTHDATE = "28 Oct";

    public static final class Reading {
        public final String sign;
        public final String name;
        public final String symbol;
        public final String dates;
        public final String element;
        public final String planet;
        public final String birthdate;
        public final String dateKey;
        public final String dateFormatted;
        public final String horoscope;
        public final int love;
        public final int career;
        public final int wellness;
        public final int luckyNumber;
        public final String luckyColor;
        public final String mood;
        public final String source;

        public Reading(String sign, String name, String symbol, String dates, String element, String planet,
                       String birthdate, String dateKey, String dateFormatted, String horoscope,
                       int love, int career, int wellness, int luckyNumber, String luckyColor,
                       String mood, String source) {
            this.sign = sign;
            this.name = name;
            this.symbol = symbol;
            this.dates = dates;
            this.element = element;
            this.planet = planet;
            this.birthdate = birthdate;
            this.dateKey = dateKey;
            this.dateFormatted = dateFormatted;
            this.horoscope = horoscope;
            this.love = love;
            this.career = career;
            this.wellness = wellness;
            this.luckyNumber = luckyNumber;
            this.luckyColor = luckyColor;
            this.mood = mood;
            this.source = source;
        }
    }

    private static final String[][] SIGNS = {
        {"aries", "Aries", "\u2648", "Mar 21 - Apr 19", "Fire", "Mars"},
        {"taurus", "Taurus", "\u2649", "Apr 20 - May 20", "Earth", "Venus"},
        {"gemini", "Gemini", "\u264A", "May 21 - Jun 20", "Air", "Mercury"},
        {"cancer", "Cancer", "\u264B", "Jun 21 - Jul 22", "Water", "Moon"},
        {"leo", "Leo", "\u264C", "Jul 23 - Aug 22", "Fire", "Sun"},
        {"virgo", "Virgo", "\u264D", "Aug 23 - Sep 22", "Earth", "Mercury"},
        {"libra", "Libra", "\u264E", "Sep 23 - Oct 22", "Air", "Venus"},
        {"scorpio", "Scorpio", "\u264F", "Oct 23 - Nov 21", "Water", "Pluto"},
        {"sagittarius", "Sagittarius", "\u2650", "Nov 22 - Dec 21", "Fire", "Jupiter"},
        {"capricorn", "Capricorn", "\u2651", "Dec 22 - Jan 19", "Earth", "Saturn"},
        {"aquarius", "Aquarius", "\u2652", "Jan 20 - Feb 18", "Air", "Uranus"},
        {"pisces", "Pisces", "\u2653", "Feb 19 - Mar 20", "Water", "Neptune"}
    };

    private static final String[] COLORS = {
        "Midnight Blue", "Warm Amber", "Emerald", "Coral Rose", "Silver Mist", "Gold", "Violet", "Teal"
    };
    private static final String[] MOODS = {
        "Focused", "Radiant", "Calm", "Inspired", "Confident", "Curious", "Balanced", "Driven"
    };
    private static final String[] READINGS = {
        "Clarity arrives early today when you focus on one priority instead of scattering attention. Short focused work blocks outperform marathon effort, and relaxing with music this evening restores easy confidence.",
        "Steady momentum favors thoughtful conversations and wrapping up unfinished details. Trust calm observation before committing, and celebrate one concrete win before turning in tonight.",
        "Your intuition is especially sharp right now. Organizing your workspace mid-day clears mental clutter and opens room for fresh creative ideas to flow naturally.",
        "Warmth in personal exchanges softens tension and aligns shared plans. Keep an eye on pacing through the afternoon and protect a peaceful evening window."
    };

    private OfflineHoroscope() {}

    public static String normalizeSign(String sign) {
        if (sign == null) return DEFAULT_SIGN;
        String clean = sign.trim().toLowerCase(Locale.US);
        for (String[] s : SIGNS) {
            if (s[0].equals(clean)) return clean;
        }
        return DEFAULT_SIGN;
    }

    public static String[][] getAllSigns() {
        return SIGNS;
    }

    public static Reading generate(String signInput, String birthdateInput, long nowMs) {
        String norm = normalizeSign(signInput);
        String[] chosen = SIGNS[7];
        for (String[] s : SIGNS) {
            if (s[0].equals(norm)) {
                chosen = s;
                break;
            }
        }
        Date d = new Date(nowMs);
        String todayKey = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(d);
        String dateFmt = new SimpleDateFormat("EEEE, MMM d", Locale.US).format(d);
        int seed = Math.abs((todayKey + "|" + chosen[0]).hashCode());
        String bday = (birthdateInput != null && birthdateInput.trim().length() > 0)
            ? birthdateInput.trim()
            : (DEFAULT_SIGN.equals(chosen[0]) ? DEFAULT_BIRTHDATE : "");
        return new Reading(
            chosen[0], chosen[1], chosen[2], chosen[3], chosen[4], chosen[5],
            bday, todayKey, dateFmt,
            READINGS[seed % READINGS.length],
            72 + (seed % 26),
            74 + ((seed / 7) % 25),
            73 + ((seed / 13) % 25),
            1 + ((seed / 3) % 99),
            COLORS[(seed / 5) % COLORS.length],
            MOODS[(seed / 11) % MOODS.length],
            "daily-offline"
        );
    }

    /** Prevents stale async response from overwriting newer sign or newer day state. */
    public static boolean shouldAcceptResponse(String reqSign, String reqDateKey, String currentSign, String currentDateKey) {
        if (reqSign == null || currentSign == null) return false;
        if (!normalizeSign(reqSign).equals(normalizeSign(currentSign))) return false;
        if (reqDateKey != null && currentDateKey != null && reqDateKey.length() > 0 && currentDateKey.length() > 0) {
            return reqDateKey.equals(currentDateKey);
        }
        return true;
    }
}
