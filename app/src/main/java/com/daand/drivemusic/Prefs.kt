package com.daand.drivemusic

import androidx.core.content.edit
import android.content.Context

class Prefs(context: Context) {
    private val ctx = context.applicationContext
    private val sp = context.applicationContext.getSharedPreferences("drive_music", Context.MODE_PRIVATE)

    init { watch(sp) }

    companion object {
        private val _changes = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 64)
        /** Keys of settings as they change (any Prefs instance, any thread), so a screen can follow instead of polling. */
        val changes: kotlinx.coroutines.flow.SharedFlow<String> = _changes

        // Held strongly here: SharedPreferences keeps its listeners weakly. One per prefs object, in a process.
        private var watched: android.content.SharedPreferences? = null
        private val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, k -> if (k != null) _changes.tryEmit(k) }
        @Synchronized private fun watch(sp: android.content.SharedPreferences) {
            if (watched === sp) return
            watched?.unregisterOnSharedPreferenceChangeListener(listener)
            sp.registerOnSharedPreferenceChangeListener(listener); watched = sp
        }

        /** How long a detected music app is trusted (see [musicPackage]). */
        private const val DETECT_TTL_MS = 60_000L
        /** package + when it was found, shared across Prefs instances (one is made per call site). */
        @Volatile private var detected: Pair<String, Long>? = null
        /** The fallback [detected] holds when the scan found no music app at all (else null). */
        @Volatile private var noneFound: String? = null
    }

    /** Start YouTube Music playback automatically when Android Auto connects. */
    var autoStart: Boolean
        get() = sp.getBoolean("auto_start", true)
        set(v) = sp.edit().putBoolean("auto_start", v).apply()

    /** Automatically resume if music pauses while driving and nothing else is using the audio. */
    var autoResume: Boolean
        get() = sp.getBoolean("auto_resume", true)
        set(v) = sp.edit().putBoolean("auto_resume", v).apply()

    /** Seconds to wait after an unexpected pause before resuming. */
    var resumeDelaySec: Int
        get() = sp.getInt("resume_delay", 8).coerceIn(2, 60)
        set(v) = sp.edit().putInt("resume_delay", v).apply()

    /** Package of the YouTube Music app to control (official or patched e.g. Morphe). Auto-detected if not set. */
    var musicPackage: String
        get() {
            val stored = sp.getString("music_pkg", null)
            if (stored != null && MusicApps.isInstalled(ctx.packageManager, stored)) return stored
            // Nothing usable stored (or the app was uninstalled): find it. That asks the package
            // manager about every launcher app, so the answer is kept for a minute - this getter runs
            // on every page render and every playback event, and re-scanning (and re-writing the
            // preference) each time was pure waste. A fresh answer matters only when the installed
            // apps changed, hence the short lifetime.
            val now = System.currentTimeMillis()
            detected?.let { (pkg, at) ->
                // "None installed" is an answer too: without remembering it, the home screen re-scanned
                // every launcher app every 5 s while no YouTube Music was installed.
                if (now - at < DETECT_TTL_MS && (pkg == noneFound || MusicApps.isInstalled(ctx.packageManager, pkg))) return pkg
            }
            val found = MusicApps.autoDetect(ctx)
            detected = found to now
            noneFound = if (MusicApps.isInstalled(ctx.packageManager, found)) null else found
            if (found != stored) sp.edit().putString("music_pkg", found).apply()  // once, not on every read
            return found
        }
        set(v) {
            detected = null
            sp.edit().putString("music_pkg", v).apply()
        }

        /** Test hook: forget a cached auto-detection (each test starts from a clean set of installed apps). */
        @androidx.annotation.VisibleForTesting
        fun clearDetectedForTest() { detected = null }

    /** Seconds to wait after Android Auto connects before pressing play (lets the car settle). */
    var startDelaySec: Int
        get() = sp.getInt("start_delay", 2).coerceIn(0, 30)
        set(v) = sp.edit().putInt("start_delay", v).apply()

    var setVolumeOnConnect: Boolean
        get() = sp.getBoolean("set_volume", false)
        set(v) = sp.edit().putBoolean("set_volume", v).apply()

    var connectVolumePct: Int
        get() = sp.getInt("volume_pct", 60).coerceIn(10, 100)
        set(v) = sp.edit().putInt("volume_pct", v).apply()

    /** Pause the music when Android Auto disconnects, so it doesn't carry on from the phone speaker. */
    var pauseOnDisconnect: Boolean
        get() = sp.getBoolean("pause_on_disconnect", true)
        set(v) = sp.edit().putBoolean("pause_on_disconnect", v).apply()

    var lastDrive: String
        get() = sp.getString("last_drive", "") ?: ""
        set(v) = sp.edit().putString("last_drive", v).apply()

    /** Check GitHub for app updates once a day (never while driving). */
    var autoUpdateCheck: Boolean
        get() = sp.getBoolean("auto_update", true)
        set(v) = sp.edit().putBoolean("auto_update", v).apply()

    var lastUpdateCheck: Long
        get() = sp.getLong("last_update_check", 0L)
        set(v) = sp.edit().putLong("last_update_check", v).apply()
    /** When an update was installed in the middle of a drive (the app restarts: the music is put back on after). */
    var updateMidDriveAt: Long
        get() = sp.getLong("update_mid_drive_at", 0L)
        set(v) = sp.edit().putLong("update_mid_drive_at", v).commit().let { }

    /** Version name of an available update we already notified about ("" = none). */
    var notifiedUpdate: String
        get() = sp.getString("notified_update", "") ?: ""
        set(v) = sp.edit().putString("notified_update", v).apply()

    var updateStatus: String
        get() = sp.getString("update_status", "") ?: ""
        set(v) = sp.edit().putString("update_status", v).apply()

    /**
     * What changed between the version installed now and the one waiting, one per line, from GitHub's
     * compare API. Public release information, so it is nothing to hide - but it is only meaningful for
     * [updateChangelogFor], so both are stored together.
     */
    var updateChangelog: String
        get() = sp.getString("update_changelog", "") ?: ""
        set(v) = sp.edit().putString("update_changelog", v).apply()

    var updateChangelogFor: String
        get() = sp.getString("update_changelog_for", "") ?: ""
        set(v) = sp.edit().putString("update_changelog_for", v).apply()

    // ---- welcome greeting
    var greetingEnabled: Boolean
        get() = sp.getBoolean("greeting", true)
        set(v) = sp.edit().putBoolean("greeting", v).apply()

    /** How the voice addresses you, e.g. "Mr. Smith". Stored only on the phone. */
    var greetingName: String
        get() = sp.getString("greeting_name", "") ?: ""
        set(v) {
            sp.edit().putString("greeting_name", v).apply()
            hideInLog()
        }

    /** During a drive: speak up when weather / road conditions change. */
    var updatesWeather: Boolean
        get() = sp.getBoolean("updates_weather", true)
        set(v) = sp.edit().putBoolean("updates_weather", v).apply()

    /** During a drive: breaking news (strictly filtered). */
    var updatesNews: Boolean
        get() = sp.getBoolean("updates_news", true)
        set(v) = sp.edit().putBoolean("updates_news", v).apply()

    /** Ask ("there is an update, shall I go ahead?") with green/red buttons before reading updates. */
    var askBeforeUpdates: Boolean
        get() = sp.getBoolean("ask_before_updates", true)
        set(v) = sp.edit().putBoolean("ask_before_updates", v).apply()

    /** A story you follow during drives: comma-separated keywords ("kabinet, coalitie, Jetten"). */
    var followTopic: String
        get() = sp.getString("follow_topic", "") ?: ""
        set(v) = sp.edit().putString("follow_topic", v).apply()

    /** Following stops by itself at this time (so an old story doesn't keep nagging). */
    var followUntil: Long
        get() = sp.getLong("follow_until", 0L)
        set(v) = sp.edit().putLong("follow_until", v).apply()

    val followActive get() = followTopic.isNotBlank() && System.currentTimeMillis() < followUntil

    /** Headlines already read out, so a story is never told twice. */
    var toldNews: List<String>
        get() = (sp.getString("told_news", "") ?: "").split('\n').filter { it.isNotBlank() }
        set(v) = sp.edit().putString("told_news", v.joinToString("\n")).apply()

    /** Read the car through an OBD Bluetooth adapter while driving. */
    var obdEnabled: Boolean
        get() = sp.getBoolean("obd_enabled", false)
        set(v) = sp.edit().putBoolean("obd_enabled", v).apply()

    /** Bluetooth address of the paired OBD adapter (e.g. "Android-Vlink"). */
    var obdDevice: String
        get() = sp.getString("obd_device", "") ?: ""
        set(v) = sp.edit().putString("obd_device", v).apply()

    var obdDeviceName: String
        get() = sp.getString("obd_device_name", "") ?: ""
        set(v) = sp.edit().putString("obd_device_name", v).apply()

    /** Say when the engine has warmed up (after a cold start). */
    var obdWarmup: Boolean
        get() = sp.getBoolean("obd_warmup", true)
        set(v) = sp.edit().putBoolean("obd_warmup", v).apply()

    /** After a cold start, say when the engine has idled long enough to drive off. 0 = off. */
    var obdReadySeconds: Int
        get() = sp.getInt("obd_ready_s", 30).let { if (it == 0) 0 else it.coerceIn(10, 120) }
        set(v) = sp.edit().putInt("obd_ready_s", v).apply()

    /** Fault codes already told, with when ("P0420=1731000000000"), so known ones aren't news at every start. */
    var obdToldCodes: Map<String, Long>
        get() = (sp.getString("obd_told", "") ?: "").split(',').mapNotNull {
            val (k, v) = it.split('=').takeIf { p -> p.size == 2 } ?: return@mapNotNull null
            v.toLongOrNull()?.let { t -> k to t }
        }.toMap()
        set(v) = sp.edit().putString("obd_told", v.entries.take(50).joinToString(",") { "${it.key}=${it.value}" }).apply()

    /** Engine size in litres (for fuel use when the car reports intake pressure but no air flow). */
    var obdEngineLitres: Double
        get() = sp.getFloat("obd_engine_l", 1.6f).toDouble().let { if (it.isNaN()) 1.6 else it.coerceIn(0.8, 6.0) }
        set(v) = sp.edit().putFloat("obd_engine_l", v.toFloat()).apply()

    /** Fuel tank size in litres (for the range estimate). The 2011 ASX 1.6: 63 L. */
    var tankLitres: Double
        get() = sp.getFloat("tank_l", 63f).toDouble().let { if (it.isNaN()) 63.0 else it.coerceIn(20.0, 150.0) }
        set(v) = sp.edit().putFloat("tank_l", v.toFloat()).apply()

    /** Fuel price per litre (0 = not set: costs are hidden). Used when automatic lookup is off or stale. */
    var fuelPrice: Double
        get() = sp.getFloat("fuel_price", 0f).toDouble().let { if (it.isNaN() || it < 0) 0.0 else it.coerceAtMost(10.0) }
        set(v) = sp.edit().putFloat("fuel_price", v.toFloat()).apply()

    /** Look the fuel price up for the area you're in (ANWB stations), instead of typing it in. */
    var fuelPriceAuto: Boolean
        get() = sp.getBoolean("fuel_price_auto", true)
        set(v) = sp.edit().putBoolean("fuel_price_auto", v).apply()

    /** Which fuel this car takes (see FuelPrices.Fuel: EURO95 / DIESEL / AUTOGAS). */
    /** You picked the fuel type yourself: the car's own answer (01-51) doesn't overrule it. */
    var fuelTypeSetByUser: Boolean
        get() = sp.getBoolean("fuel_type_by_user", false)
        set(v) = sp.edit().putBoolean("fuel_type_by_user", v).apply()

    /** The catalytic converter's self-test over time: "time:closeness;..." (see OnBoardTests). */
    var catalystLog: String
        get() = sp.getString("catalyst_log", "") ?: ""
        set(v) = sp.edit().putString("catalyst_log", v).apply()

    /** The last freeze frame: "P0420|pid=value,pid=value" (what the car saved when the code was stored). */
    var freezeFrame: String
        get() = sp.getString("freeze_frame", "") ?: ""
        set(v) = sp.edit().putString("freeze_frame", v).apply()

    /** Car-screen shortcuts (see [Shortcuts]): "name|lat|lon" each, and "name|number;..." - on the phone only. */
    var placeHome: String
        get() = sp.getString("place_home", "") ?: ""
        set(v) = sp.edit().putString("place_home", v).apply()
    var placeWork: String
        get() = sp.getString("place_work", "") ?: ""
        set(v) = sp.edit().putString("place_work", v).apply()
    var favourites: String
        get() = sp.getString("favourites", "") ?: ""
        set(v) = sp.edit().putString("favourites", v).apply()

    /** Your radio stations ([Radio.encode]); "" = the Dutch set. */
    /** The station you listened to last ([Radio.Station.encode]) - for the one-tap switch back. */
    var radioLast: String
        get() = sp.getString("radio_last", "") ?: ""
        set(v) = sp.edit().putString("radio_last", v).apply()
    /** Start the radio again on the next drive when it was on as you parked. */
    var radioResume: Boolean
        get() = sp.getBoolean("radio_resume", true)
        set(v) = sp.edit().putBoolean("radio_resume", v).apply()
    /** The radio was playing when the last drive ended. */
    var radioWasOn: Boolean
        get() = sp.getBoolean("radio_was_on", false)
        set(v) = sp.edit().putBoolean("radio_was_on", v).apply()
    /** YouTube Music won't start (no session after 22 s): play the radio instead of silence. */
    var radioFallback: Boolean
        get() = sp.getBoolean("radio_fallback", true)
        set(v) = sp.edit().putBoolean("radio_fallback", v).apply()
    var radioStations: String
        get() = sp.getString("radio_stations", "") ?: ""
        set(v) = sp.edit().putString("radio_stations", v).apply()

    /** The FM frequency the Senzo screen sends on, in MHz (0 = not set). */
    var fmFrequency: Double
        get() = sp.getFloat("fm_frequency", 0f).toDouble().let { Math.round(it * 10) / 10.0 }.takeIf { FmTip.valid(it) } ?: 0.0
        set(v) = sp.edit().putFloat("fm_frequency", v.toFloat()).apply()

    /** Your number plate (for the RDW's APK date and recalls) - on the phone only, never logged. */
    var plate: String
        get() = sp.getString("plate", "") ?: ""
        set(v) = sp.edit().putString("plate", v).apply()
    var apkDate: String
        get() = sp.getString("apk_date", "") ?: ""
        set(v) = sp.edit().putString("apk_date", v).apply()
    var recalls: String
        get() = sp.getString("recalls", "") ?: ""
        set(v) = sp.edit().putString("recalls", v).apply()
    var rdwCheckedAt: Long
        get() = sp.getLong("rdw_checked_at", 0L)
        set(v) = sp.edit().putLong("rdw_checked_at", v).apply()
    var lastRdwReminder: Long
        get() = sp.getLong("last_rdw_reminder", 0L)
        set(v) = sp.edit().putLong("last_rdw_reminder", v).apply()

    /** Fuel level (%) where the last drive ended (-1 = unknown) - a jump at the next start is a fill-up. */
    var lastFuelPct: Int
        get() = sp.getInt("last_fuel_pct", -1)
        set(v) = sp.edit().putInt("last_fuel_pct", v).apply()
    /** Fill-ups seen by the adapter ([com.daand.drivemusic.obd.FuelLog]). */
    var fuelLog: String
        get() = sp.getString("fuel_log", "") ?: ""
        set(v) = sp.edit().putString("fuel_log", v).apply()

    /** What the gear coach learned about the gears (km/h per 1000 rpm histogram), for the gear advice. */
    var gearLearned: String
        get() = sp.getString("gear_learned", "") ?: ""
        set(v) = sp.edit().putString("gear_learned", v).apply()

    /** The drive mode (Eco / Normal / Performance): how the gear advice coaches ([com.daand.drivemusic.obd.DriveStyle]). */
    var driveStyle: com.daand.drivemusic.obd.DriveStyle
        get() = com.daand.drivemusic.obd.DriveStyle.of(sp.getString("drive_style", "normal") ?: "normal")
        set(v) = sp.edit().putString("drive_style", v.key).apply()
    /** Gear advice on the Car tab of Drive Mode. */
    var gearAdvice: Boolean
        get() = sp.getBoolean("gear_advice", true)
        set(v) = sp.edit().putBoolean("gear_advice", v).apply()
    /** Fuel used per drive mode ([com.daand.drivemusic.obd.ModeFuel]). */
    var modeFuel: String
        get() = sp.getString("mode_fuel", "") ?: ""
        set(v) = sp.edit().putString("mode_fuel", v).apply()

    /** Voltage dip while starting, per day ([com.daand.drivemusic.obd.CrankCheck]) and when we last asked for one. */
    /** The turning car on the home card when there's no own photo (CarTurntableView). */
    var showTurntable: Boolean
        get() = sp.getBoolean("show_turntable", true)
        set(v) = sp.edit().putBoolean("show_turntable", v).apply()
    /** Show the owner's own car photo on the home card instead of the 3D car (picked a photo, or chose it). */
    var preferOwnPhoto: Boolean
        get() = sp.getBoolean("prefer_own_photo", false)
        set(v) = sp.edit().putBoolean("prefer_own_photo", v).apply()
    /** The last car explorer report (obd/Explorer.text). */
    var exploreReport: String
        get() = sp.getString("explore_report", "") ?: ""
        set(v) = sp.edit().putString("explore_report", v).apply()
    /** "Teach the car": step -> body computer bits (obd/Teach.toJson), and its shareable report. Not in backups. */
    var teachMap: String
        get() = sp.getString("teach_map", "") ?: ""
        set(v) = sp.edit().putString("teach_map", v).apply()
    var teachReport: String
        get() = sp.getString("teach_report", "") ?: ""
        set(v) = sp.edit().putString("teach_report", v).apply()
    /** "Teach the steering wheel": the learned field (obd/SteeringDecode.toJson), its shareable report, and blocks found per computer. */
    var steeringMap: String
        get() = sp.getString("steering_map", "") ?: ""
        set(v) = sp.edit().putString("steering_map", v).apply()
    var steeringReport: String
        get() = sp.getString("steering_report", "") ?: ""
        set(v) = sp.edit().putString("steering_report", v).apply()
    var teachBlocks: String
        get() = sp.getString("teach_blocks", "") ?: ""
        set(v) = sp.edit().putString("teach_blocks", v).apply()
    /** Diagnostics results (obd/Diagnostics.encode), newest last. */
    var diagResults: String
        get() = sp.getString("diag_results", "") ?: ""
        set(v) = sp.edit().putString("diag_results", v).apply()
    var crankLog: String
        get() = sp.getString("crank_log", "") ?: ""
        set(v) = sp.edit().putString("crank_log", v).apply()
    var lastCrankPrompt: Long
        get() = sp.getLong("last_crank_prompt", 0L)
        set(v) = sp.edit().putLong("last_crank_prompt", v).apply()

    /** The month (yyyyMM) whose summary was last said in a greeting. */
    var lastMonthSummary: Int
        get() = sp.getInt("last_month_summary", 0)
        set(v) = sp.edit().putInt("last_month_summary", v).apply()

    var fuelType: String
        get() = sp.getString("fuel_type", FuelPrices.Fuel.EURO95.code) ?: FuelPrices.Fuel.EURO95.code
        set(v) = sp.edit().putString("fuel_type", v).apply()

    /** The price fetched last: € per litre (0 = never), when, and where it came from. */
    var fuelPriceQuoted: Double
        get() = sp.getFloat("fuel_quoted", 0f).toDouble().let { if (it.isNaN() || it < 0) 0.0 else it.coerceAtMost(10.0) }
        set(v) = sp.edit().putFloat("fuel_quoted", v.toFloat()).apply()
    var fuelPriceQuoteAt: Long
        get() = sp.getLong("fuel_quoted_at", 0L)
        set(v) = sp.edit().putLong("fuel_quoted_at", v).apply()
    /**
     * When a lookup was last *attempted* (0 = never). Without this, a lookup that can never succeed -
     * no location permission, abroad, the service down - was retried on every single app open.
     */
    var fuelPriceTriedAt: Long
        get() = sp.getLong("fuel_tried_at", 0L)
        set(v) = sp.edit().putLong("fuel_tried_at", v).apply()
    /** e.g. "Esso Cartesiusweg, Utrecht · 1,2 km · 14 stations" - shown with the price. */
    var fuelPriceQuoteSource: String
        get() = sp.getString("fuel_quoted_src", "") ?: ""
        set(v) = sp.edit().putString("fuel_quoted_src", v.take(120)).apply()

    /** The price the app actually charges for costs: fetched while fresh, else what you typed in. */
    val fuelPriceForCosts: Double
        get() = FuelPrices.effectivePrice(
            auto = fuelPriceAuto, quoted = fuelPriceQuoted, quotedAt = fuelPriceQuoteAt,
            manual = fuelPrice, now = System.currentTimeMillis(),
        )

    /** Last service (0 = not set) and the interval. */
    var serviceDate: Long
        get() = sp.getLong("service_date", 0L)
        set(v) = sp.edit().putLong("service_date", v).apply()
    var serviceKm: Int
        get() = sp.getInt("service_km", 15_000).coerceIn(1_000, 60_000)
        set(v) = sp.edit().putInt("service_km", v).apply()
    var serviceMonths: Int
        get() = sp.getInt("service_months", 12).coerceIn(1, 36)
        set(v) = sp.edit().putInt("service_months", v).apply()
    /** Remind me in the greeting when the service is due (off = the car's own reminder is enough). */
    var serviceReminderOn: Boolean
        get() = sp.getBoolean("service_reminder_on", true)
        set(v) = sp.edit().putBoolean("service_reminder_on", v).apply()
    /** Synced with the car's dashboard: when, and the km / days it showed then (0 = never synced). */
    /** The dashboard's ODO when you typed it in, and when - the app adds your drives to it. */
    var odoKm: Int
        get() = sp.getInt("odo_km", 0)
        set(v) = sp.edit().putInt("odo_km", v).apply()
    var odoAt: Long
        get() = sp.getLong("odo_at", 0L)
        set(v) = sp.edit().putLong("odo_at", v).apply()
    var serviceSyncAt: Long
        get() = sp.getLong("service_sync_at", 0L)
        set(v) = sp.edit().putLong("service_sync_at", v).apply()
    var serviceSyncKm: Int
        get() = sp.getInt("service_sync_km", 0).coerceIn(-60_000, 60_000)
        set(v) = sp.edit().putInt("service_sync_km", v).apply()
    var serviceSyncDays: Int
        get() = sp.getInt("service_sync_days", 0).coerceIn(-3650, 3650)
        set(v) = sp.edit().putInt("service_sync_days", v).apply()
    /** Early-warning trends: when each kind was last told (kind=time), and kinds still to say in a greeting. */
    var trendTold: Map<String, Long>
        get() = (sp.getString("trend_told", "") ?: "").split(',').mapNotNull {
            val kv = it.split('='); if (kv.size != 2) null else kv[1].toLongOrNull()?.let { t -> kv[0] to t }
        }.toMap()
        set(v) = sp.edit().putString("trend_told", v.entries.joinToString(",") { "${it.key}=${it.value}" }).apply()
    /** How often each stored / pending fault code showed up in reads (see CodeTracker), across drives. */
    var storedCodeLog: String
        get() = sp.getString("code_log_stored", "") ?: ""
        set(v) = sp.edit().putString("code_log_stored", v).apply()
    var pendingCodeLog: String
        get() = sp.getString("code_log_pending", "") ?: ""
        set(v) = sp.edit().putString("code_log_pending", v).apply()
    var trendToSay: List<String>
        get() = (sp.getString("trend_say", "") ?: "").split(',').filter { it.isNotBlank() }
        set(v) = sp.edit().putString("trend_say", v.joinToString(",")).apply()
    /** Premium voice (Microsoft Azure, free tier) - see CloudVoice. The key is never backed up or logged. */
    var cloudVoiceOn: Boolean
        get() = sp.getBoolean("cloud_voice_on", false)
        set(v) = sp.edit().putBoolean("cloud_voice_on", v).apply()
    var azureKey: String
        get() = sp.getString("azure_key", "") ?: ""
        set(v) = sp.edit().putString("azure_key", v.trim()).apply()
    var azureRegion: String
        get() = sp.getString("azure_region", CloudVoice.DEFAULT_REGION) ?: CloudVoice.DEFAULT_REGION
        set(v) = sp.edit().putString("azure_region", v).apply()
    var azureVoice: String
        get() = sp.getString("azure_voice", "en-GB-ThomasNeural") ?: "en-GB-ThomasNeural"
        set(v) = sp.edit().putString("azure_voice", v).apply()
    /** Characters sent this month (counted against the free allowance) and which month that is. */
    var cloudVoiceChars: Int
        get() = sp.getInt("cloud_voice_chars", 0)
        set(v) = sp.edit().putInt("cloud_voice_chars", v).apply()
    var cloudVoiceMonth: String
        get() = sp.getString("cloud_voice_month", "") ?: ""
        set(v) = sp.edit().putString("cloud_voice_month", v).apply()
    /** The app's animations (launch, pages, Drive Mode power-up); independent of the phone's setting. */
    var animations: Boolean
        get() = sp.getBoolean("animations", true)
        set(v) = sp.edit().putBoolean("animations", v).apply()
    /** A soft chime in Drive Mode when a door, the tailgate or the bonnet opens (read from the car). */
    var doorChime: Boolean
        get() = sp.getBoolean("door_chime", true)
        set(v) = sp.edit().putBoolean("door_chime", v).apply()
    /** Draw the real road (offline map) around the car in Drive Mode. Off until the road map is downloaded. */
    var realRoad: Boolean
        get() = sp.getBoolean("real_road", false)
        set(v) = sp.edit().putBoolean("real_road", v).apply()
    /** Has the owner (or the first download) ever set [realRoad]? Then a later download leaves it alone. */
    val realRoadChosen: Boolean get() = sp.contains("real_road")
    /** When the road map was last checked for a newer version (millis); working state, not backed up. */
    var roadCheckedAt: Long
        get() = sp.getLong("road_checked_at", 0L)
        set(v) = sp.edit().putLong("road_checked_at", v).apply()
    /** Draw 3D buildings along the real road (once the buildings map is downloaded). */
    var buildings3d: Boolean
        get() = sp.getBoolean("buildings_3d", true)
        set(v) = sp.edit().putBoolean("buildings_3d", v).apply()
    /** When the buildings map was last checked for a newer version (millis); working state, not backed up. */
    var buildingsCheckedAt: Long
        get() = sp.getLong("buildings_checked_at", 0L)
        set(v) = sp.edit().putLong("buildings_checked_at", v).apply()
    /** Show the traffic lights on the road ahead (once the traffic-lights map is downloaded). */
    var trafficLights: Boolean
        get() = sp.getBoolean("traffic_lights", true)
        set(v) = sp.edit().putBoolean("traffic_lights", v).apply()
    /** Live traffic jams on the road ahead (NDW open data, the whole country's file: nothing about the car is sent). */
    var trafficJams: Boolean
        get() = sp.getBoolean("traffic_jams", true)
        set(v) = sp.edit().putBoolean("traffic_jams", v).apply()
    /** Learn the owner's usual way at junctions, to predict the road ahead (kept on the phone only). */
    var learnRoutes: Boolean
        get() = sp.getBoolean("learn_routes", true)
        set(v) = sp.edit().putBoolean("learn_routes", v).apply()
    /** Record each drive's GPS fixes and motion on the phone, to replay the road on (owner's wish, 19 Dec 2026). Off by default. */
    var recordTraces: Boolean
        get() = sp.getBoolean("record_traces", false)
        set(v) = sp.edit().putBoolean("record_traces", v).apply()
    /** Drive Mode's world drawn by Rust ([com.daand.drivemusic.drive.RustSceneView]); off = the old drawing. Not backed up. */
    var rustScene: Boolean
        get() = sp.getBoolean("rust_scene_3", true)   // 3: on for everyone after the phone's demo log of 23 Dec 2026 (it was a trial, off)
        set(v) = sp.edit { putBoolean("rust_scene_3", v) }
    /** When the traffic-lights map was last checked for a newer version (millis); working state, not backed up. */
    var signalsCheckedAt: Long
        get() = sp.getLong("signals_checked_at", 0L)
        set(v) = sp.edit().putLong("signals_checked_at", v).apply()
    /** Car parks on the map and live free spaces in garages near the car (RDW open data). */
    var parking: Boolean
        get() = sp.getBoolean("parking", true)
        set(v) = sp.edit().putBoolean("parking", v).apply()
    /** When the car parks map was last checked for a newer version (millis); working state, not backed up. */
    /** Water, green areas and woods drawn flat on the ground round the car. */
    var landAreas: Boolean
        get() = sp.getBoolean("land_areas", true)
        set(v) = sp.edit().putBoolean("land_areas", v).apply()

    var landCheckedAt: Long
        get() = sp.getLong("land_checked_at", 0L)
        set(v) = sp.edit().putLong("land_checked_at", v).apply()

    /** Trees drawn upright beside the road. */
    var trees: Boolean
        get() = sp.getBoolean("trees", true)
        set(v) = sp.edit().putBoolean("trees", v).apply()

    /** Named shops, fuel, charging, food and pharmacies as small labels beside the road. */
    var places: Boolean
        get() = sp.getBoolean("places", true)
        set(v) = sp.edit().putBoolean("places", v).apply()

    var placesCheckedAt: Long
        get() = sp.getLong("places_checked_at", 0L)
        set(v) = sp.edit().putLong("places_checked_at", v).apply()

    var treesCheckedAt: Long
        get() = sp.getLong("trees_checked_at", 0L)
        set(v) = sp.edit().putLong("trees_checked_at", v).apply()

    /** Road markings on the drawn road: lane arrows, cycle/bus lanes, zebras, shark's teeth. */
    var roadMarkings: Boolean
        get() = sp.getBoolean("road_markings", true)
        set(v) = sp.edit().putBoolean("road_markings", v).apply()

    /** Separate cycle paths (fietspaden) drawn beside the roads. */
    var cyclePaths: Boolean
        get() = sp.getBoolean("cycle_paths", true)
        set(v) = sp.edit().putBoolean("cycle_paths", v).apply()

    /** Sidewalks (stoepen) drawn as pale strips beside the roads. */
    var sidewalks: Boolean
        get() = sp.getBoolean("sidewalks", true)
        set(v) = sp.edit().putBoolean("sidewalks", v).apply()

    /** The real outline of every road, pavement and island (the BGT), where that map is on the phone. */
    var roadSurfaces: Boolean
        get() = sp.getBoolean("road_surfaces", true)
        set(v) = sp.edit { putBoolean("road_surfaces", v) }

    var surfacesCheckedAt: Long
        get() = sp.getLong("surfaces_checked_at", 0L)
        set(v) = sp.edit { putLong("surfaces_checked_at", v) }

    var sidewalksCheckedAt: Long
        get() = sp.getLong("sidewalks_checked_at", 0L)
        set(v) = sp.edit().putLong("sidewalks_checked_at", v).apply()

    /** Road signs beside the road ahead (NDW) and a sign where the road enters another municipality. */
    var roadSigns: Boolean
        get() = sp.getBoolean("road_signs", true)
        set(v) = sp.edit().putBoolean("road_signs", v).apply()

    var signsCheckedAt: Long
        get() = sp.getLong("signs_checked_at", 0L)
        set(v) = sp.edit().putLong("signs_checked_at", v).apply()

    var cyclesCheckedAt: Long
        get() = sp.getLong("cycles_checked_at", 0L)
        set(v) = sp.edit().putLong("cycles_checked_at", v).apply()

    var markingsCheckedAt: Long
        get() = sp.getLong("markings_checked_at", 0L)
        set(v) = sp.edit().putLong("markings_checked_at", v).apply()

    var parkingCheckedAt: Long
        get() = sp.getLong("parking_checked_at", 0L)
        set(v) = sp.edit().putLong("parking_checked_at", v).apply()
    /** When the garages list was last checked for a newer version (millis); working state, not backed up. */
    var garagesCheckedAt: Long
        get() = sp.getLong("garages_checked_at", 0L)
        set(v) = sp.edit().putLong("garages_checked_at", v).apply()
    /** After a drive with the OBD adapter, remind me to take it out (stays until a button is tapped). */
    var obdUnplugReminder: Boolean
        get() = sp.getBoolean("obd_unplug_reminder", true)
        set(v) = sp.edit().putBoolean("obd_unplug_reminder", v).apply()
    /** "Take the adapter out?" was asked after the last drive and not answered yet (shown in the app too). */
    var adapterPromptPending: Boolean
        get() = sp.getBoolean("adapter_prompt_pending", false)
        set(v) = sp.edit().putBoolean("adapter_prompt_pending", v).apply()
    /** Battery readings before each start, with parked time and adapter state (see BatteryLog). */
    var batteryEvents: List<com.daand.drivemusic.obd.BatteryLog.Entry>
        get() = com.daand.drivemusic.obd.BatteryLog.decode(sp.getString("battery_events", "") ?: "")
        set(v) = sp.edit().putString("battery_events", com.daand.drivemusic.obd.BatteryLog.encode(v)).apply()
    /** When the last drive ended (for "parked 14 h"). */
    var lastDriveEndAt: Long
        get() = sp.getLong("last_drive_end", 0L)
        set(v) = sp.edit().putLong("last_drive_end", v).apply()
    /** The OBD adapter while parked since the last drive: BatteryLog.ADAPTER_IN / _OUT / _UNKNOWN. */
    var adapterWhileParked: Int
        get() = sp.getInt("adapter_parked", -1)
        set(v) = sp.edit().putInt("adapter_parked", v).apply()
    var lastServiceReminder: Long
        get() = sp.getLong("service_reminded", 0L)
        set(v) = sp.edit().putLong("service_reminded", v).apply()

    /** Resting battery voltage before each start: "day=volts,..." (last 30). */
    var batteryLog: List<Pair<Long, Double>>
        get() = (sp.getString("battery_log", "") ?: "").split(',').mapNotNull {
            val p = it.split('='); if (p.size != 2) null else { val d = p[0].toLongOrNull(); val v = p[1].toDoubleOrNull(); if (d == null || v == null) null else d to v }
        }
        set(v) = sp.edit().putString("battery_log", v.takeLast(30).joinToString(",") { "${it.first}=${it.second}" }).apply()
    var lastBatteryWarning: Long
        get() = sp.getLong("battery_warned", 0L)
        set(v) = sp.edit().putLong("battery_warned", v).apply()

    /** Say when fuel gets low. */
    var obdFuel: Boolean
        get() = sp.getBoolean("obd_fuel", true)
        set(v) = sp.edit().putBoolean("obd_fuel", v).apply()

    /** The co-driver mentions things by itself during a drive (drive/Remarks): a jam ahead, a door open, lights, a break, arriving. */
    var remarks: Boolean
        get() = sp.getBoolean("remarks", true)
        set(v) = sp.edit { putBoolean("remarks", v) }

    /** "sassy" (default) or "butler". */
    var greetingStyle: String
        get() = sp.getString("greeting_style", "sassy") ?: "sassy"
        set(v) = sp.edit().putString("greeting_style", v).apply()

    val butler get() = greetingStyle == "butler"

    var greetingDutch: Boolean
        get() = sp.getBoolean("greeting_dutch", false)
        set(v) = sp.edit().putBoolean("greeting_dutch", v).apply()

    var weatherEnabled: Boolean
        get() = sp.getBoolean("weather", true)
        set(v) = sp.edit().putBoolean("weather", v).apply()

    /** Weather location (already rounded to ~10 km). NaN = not set. */
    var weatherLat: Double
        get() = sp.getFloat("weather_lat", Float.NaN).toDouble()
        set(v) = sp.edit().putFloat("weather_lat", v.toFloat()).apply()

    var weatherLon: Double
        get() = sp.getFloat("weather_lon", Float.NaN).toDouble()
        set(v) = sp.edit().putFloat("weather_lon", v.toFloat()).apply()

    var weatherPlace: String
        get() = sp.getString("weather_place", "") ?: ""
        set(v) { sp.edit().putString("weather_place", v).apply(); hideInLog() }

    /** The greeting is logged in full and the log is shared: your name stays out in every spelling, and so does the town. */
    fun hideInLog() = DriveLog.setPrivateNames(*(LogPrivacy.names(greetingName, namePronunciation) + weatherPlace).toTypedArray())

    var roadConditionsEnabled: Boolean
        get() = sp.getBoolean("road_conditions", true)
        set(v) = sp.edit().putBoolean("road_conditions", v).apply()

    /** Say which song is about to play. */
    /** Ask "the weather forecast?" (green / red) instead of always reading it in the greeting. */
    var weatherAsk: Boolean
        get() = sp.getBoolean("weather_ask", true)
        set(v) = sp.edit().putBoolean("weather_ask", v).apply()

    /** The greeting is one line, "Co-driver loaded." ([GreetingText.oneLine]); off = [greetingShort] and the other choices count. */
    var greetingOneLine: Boolean
        get() = sp.getBoolean("greeting_one_line", true)
        set(v) = sp.edit { putBoolean("greeting_one_line", v) }

    /** The greeting in about 20 seconds (one joke, the weather in one sentence...); off = the long one. */
    var greetingShort: Boolean
        get() = sp.getBoolean("greeting_short", true)
        set(v) = sp.edit().putBoolean("greeting_short", v).apply()

    var announceSong: Boolean
        get() = sp.getBoolean("announce_song", true)
        set(v) = sp.edit().putBoolean("announce_song", v).apply()

    // ---- voice
    /** Text-to-speech engine package ("" = Google if installed, else phone default). */
    var ttsEngine: String
        get() = sp.getString("tts_engine", "") ?: ""
        set(v) = sp.edit().putString("tts_engine", v).apply()

    /** Chosen voice name ("" = pick the best automatically). */
    var voiceName: String
        get() = sp.getString("voice_name", "") ?: ""
        set(v) = sp.edit().putString("voice_name", v).apply()

    /** George (English) or Daan (Dutch) speaks, on the phone itself (owner, 23 Dec 2026); see [LocalVoice]. */
    var localVoice: Boolean
        get() = sp.getBoolean("local_voice", true)
        set(v) = sp.edit { putBoolean("local_voice", v) }
    var voicesCheckedAt: Long
        get() = sp.getLong("voices_checked_at", 0L)
        set(v) = sp.edit { putLong("voices_checked_at", v) }

    var speechRate: Float
        get() = sp.getFloat("speech_rate", 0.95f).let { if (it.isNaN()) 0.95f else it.coerceIn(0.6f, 1.4f) }
        set(v) = sp.edit().putFloat("speech_rate", v).apply()

    var speechPitch: Float
        get() = sp.getFloat("speech_pitch", 1.0f).let { if (it.isNaN()) 1.0f else it.coerceIn(0.6f, 1.4f) }
        set(v) = sp.edit().putFloat("speech_pitch", v).apply()

    /** Optional phonetic spelling of the name, e.g. "Mister Dik-hof". Overrides the name when speaking. */
    var namePronunciation: String
        get() = sp.getString("name_pronunciation", "") ?: ""
        set(v) {
            sp.edit().putString("name_pronunciation", v).apply()
            hideInLog()
        }

    /** Optional birthday as "MM-DD" for a birthday greeting. */
    var birthday: String
        get() = sp.getString("birthday", "") ?: ""
        set(v) = sp.edit().putString("birthday", v).apply()

    /** Short weather line cached from the last greeting, shown on the car screen. */
    var lastWeatherSummary: String
        get() = sp.getString("last_weather", "") ?: ""
        set(v) = sp.edit().putString("last_weather", v).apply()

    var lastWeatherAt: Long
        get() = sp.getLong("last_weather_at", 0L)
        set(v) = sp.edit().putLong("last_weather_at", v).apply()

    var lastGreetingAt: Long
        get() = sp.getLong("last_greeting", 0L)
        set(v) = sp.edit().putLong("last_greeting", v).apply()

    /** The "allow full-screen pop-ups" card on the home page was waved away. */
    var fullScreenNagDismissed: Boolean
        get() = sp.getBoolean("fsi_nag_dismissed", false)
        set(v) = sp.edit().putBoolean("fsi_nag_dismissed", v).apply()

    /** Auto-open the phone Drive Mode screen when the car connects (Android Auto, or the adapter). */
    var autoOpenDriveMode: Boolean
        get() = sp.getBoolean("auto_open_drive_mode", true)
        set(v) = sp.edit().putBoolean("auto_open_drive_mode", v).apply()

    /** The car's name, the heading of the car page. */
    var carName: String
        get() = sp.getString("car_name", "ASX") ?: "ASX"
        set(v) = sp.edit().putString("car_name", v).apply()

    // Keys that old settings files may still hold: read once (a restore keeps only what `restorable` lists, so
    // these are skipped) and then ignored, with no getter. "show_splash" (Drive Mode's intro screen went 8 Dec 2026).

    /** Music app + version seen on the previous drive, to spot Morphe updates/renames. */
    var lastSeenMusicApp: String
        get() = sp.getString("last_seen_music_app", "") ?: ""
        set(v) = sp.edit().putString("last_seen_music_app", v).apply()

    var lastMusicChangeAt: Long
        get() = sp.getLong("last_music_change_at", 0L)
        set(v) = sp.edit().putLong("last_music_change_at", v).apply()

    /** UI theme id (see Style.THEMES). */
    var theme: String
        get() = sp.getString("theme", Style.THEME_RED) ?: Style.THEME_RED
        set(v) = sp.edit().putString("theme", v).apply()

    var lastCarState: String
        get() = sp.getString("last_car_state", "unknown") ?: "unknown"
        set(v) = sp.edit().putString("last_car_state", v).apply()

    // ---- backup / restore

    /** Save where the car is when Android Auto disconnects. */
    var rememberParking: Boolean
        get() = sp.getBoolean("remember_parking", false)
        set(v) = sp.edit().putBoolean("remember_parking", v).apply()

    /** Last parked spot as "lat,lon,accuracyMeters,timeMillis" (see [Parking.Spot]); "" = none. */
    var parkedSpot: String
        get() = sp.getString("parked_spot", "") ?: ""
        set(v) = sp.edit().putString("parked_spot", v).apply()

    /** Your own choices only - not run-time state like the last drive or update checks. */
    internal val notBackedUp = setOf(
        "record_traces",   // recording positions is switched on by the owner on this phone, never by a restore
        "rust_scene", "rust_scene_2", "rust_scene_3",   // what this phone can draw
        "last_car_state", "last_drive", "last_greeting", "last_weather", "last_weather_at",
        "last_update_check", "update_mid_drive_at", "notified_update", "update_status", "last_seen_music_app", "last_music_change_at",
        "parked_spot", "told_news", "follow_topic", "follow_until", "obd_told",
        "service_reminded", "battery_log", "battery_warned", "trend_told", "trend_say", "code_log_stored", "code_log_pending", "battery_events", "last_drive_end", "adapter_parked",
        "catalyst_log", "freeze_frame", "diag_results", "explore_report",
        // The Azure key never leaves the phone; the usage count must not be reset by restoring an old backup.
        "azure_key", "cloud_voice_chars", "cloud_voice_month",
        // Questions that were open on the old phone, and a fuel price quoted for the old phone's area
        // (restoring it would show another town's price as if it were measured here).
        "adapter_prompt_pending", "fsi_nag_dismissed",
        "fuel_quoted", "fuel_quoted_at", "fuel_quoted_src", "fuel_tried_at",
        // Personal: where you live / work, who you call, your plate - never in a backup file (a backup is
        // often shared or kept in the cloud). Set them again on a new phone.
        "place_home", "place_work", "favourites", "plate",
        // This car's own history and the app's working state: not for another phone / car.
        "apk_date", "recalls", "rdw_checked_at", "last_rdw_reminder", "crank_log", "last_crank_prompt",
        "fuel_log", "last_fuel_pct", "gear_learned", "mode_fuel", "radio_last", "radio_was_on", "last_month_summary",
        "odo_km", "odo_at", "road_checked_at", "buildings_checked_at", "signals_checked_at", "parking_checked_at", "garages_checked_at", "voices_checked_at", "markings_checked_at", "cycles_checked_at", "signs_checked_at", "land_checked_at", "trees_checked_at", "sidewalks_checked_at", "surfaces_checked_at",
        "update_changelog", "update_changelog_for", "teach_map", "teach_report", "steering_report", "places_checked_at",
    )

    /**
     * The settings a backup may restore, with their type. Anything else in a file is ignored, so a
     * damaged or edited backup can't plant a wrong-typed value that would crash the app on start.
     */
    internal val restorable = mapOf(
        "fuel_type_by_user" to "bool", "show_turntable" to "bool", "prefer_own_photo" to "bool", "weather_ask" to "bool", "greeting_short" to "bool", "greeting_one_line" to "bool",
        "announce_song" to "bool", "auto_open_drive_mode" to "bool", "auto_resume" to "bool", "auto_start" to "bool",
        "auto_update" to "bool", "greeting" to "bool", "greeting_dutch" to "bool", "pause_on_disconnect" to "bool",
        "remember_parking" to "bool", "road_conditions" to "bool", "set_volume" to "bool",
        "weather" to "bool", "updates_weather" to "bool", "updates_news" to "bool", "ask_before_updates" to "bool",
        "obd_enabled" to "bool", "service_reminder_on" to "bool", "cloud_voice_on" to "bool", "local_voice" to "bool", "remarks" to "bool", "obd_unplug_reminder" to "bool", "animations" to "bool", "door_chime" to "bool", "real_road" to "bool", "buildings_3d" to "bool", "traffic_lights" to "bool", "traffic_jams" to "bool", "parking" to "bool", "land_areas" to "bool", "trees" to "bool", "places" to "bool", "road_markings" to "bool", "cycle_paths" to "bool", "sidewalks" to "bool", "road_surfaces" to "bool", "road_signs" to "bool", "gear_advice" to "bool", "learn_routes" to "bool", "obd_warmup" to "bool", "obd_fuel" to "bool",
        "resume_delay" to "int", "start_delay" to "int", "volume_pct" to "int", "obd_ready_s" to "int", "service_km" to "int", "service_months" to "int", "service_sync_km" to "int", "service_sync_days" to "int",
        "speech_pitch" to "float", "speech_rate" to "float", "obd_engine_l" to "float",
        "tank_l" to "float", "fuel_price" to "float", "service_date" to "long", "service_sync_at" to "long", "weather_lat" to "float", "weather_lon" to "float",
        "fuel_price_auto" to "bool", "fuel_type" to "string", "drive_style" to "string",
        "birthday" to "string", "car_name" to "string", "greeting_name" to "string", "music_pkg" to "string",
        "name_pronunciation" to "string", "theme" to "string", "tts_engine" to "string", "voice_name" to "string",
        "weather_place" to "string", "greeting_style" to "string", "azure_region" to "string", "azure_voice" to "string",
        "obd_device" to "string", "obd_device_name" to "string",
        // Radio and the new switches (stations are checked again when read: Radio.decode).
        "radio_stations" to "string", "radio_resume" to "bool", "radio_fallback" to "bool", "gear_coach" to "bool",
        "fm_frequency" to "float",
        // What Teach the steering wheel learned about this car (a few numbers, nothing personal).
        "steering_map" to "string", "teach_blocks" to "string",
    )

    /**
     * Your settings as JSON (each value tagged with its type so it restores exactly). Only what a restore
     * accepts ([restorable]): a setting added later stays out of the file until it is listed there on
     * purpose, so nothing personal ends up in a shared backup by default.
     */
    fun exportJson(): String {
        val o = org.json.JSONObject()
        for ((k, v) in sp.all) {
            if (k in notBackedUp || k !in restorable || v == null) continue
            val type = when (v) {
                is Boolean -> "bool"; is Int -> "int"; is Long -> "long"; is Float -> "float"; is String -> "string"
                else -> continue
            }
            o.put(k, org.json.JSONObject().put("t", type).put("v", if (v is Float) v.toDouble() else v))
        }
        return org.json.JSONObject().put("app", "drive-music").put("version", 1).put("settings", o).toString(2)
    }

    /** Restores settings from [exportJson]. Returns how many were restored; throws if it isn't a backup. */
    fun importJson(json: String): Int {
        val root = org.json.JSONObject(json)
        require(root.optString("app") == "drive-music") { "Not a Bijrijder settings file" }
        val settings = root.getJSONObject("settings")
        val e = sp.edit()
        var n = 0
        for (k in settings.keys()) {
            if (k in notBackedUp) continue
            val item = settings.optJSONObject(k) ?: continue
            val type = item.optString("t")
            if (restorable[k] != type) continue  // unknown setting or wrong type: skip it
            // Strings are short - except your radio station list (up to 20 stations with their addresses).
            if (type == "string" && item.optString("v").length > (if (k == "radio_stations") 6000 else 500)) continue
            val ok = runCatching {  // a single bad value is skipped, not the whole restore
                when (type) {
                    "bool" -> e.putBoolean(k, item.getBoolean("v"))
                    "int" -> e.putInt(k, item.getInt("v"))
                    "float" -> e.putFloat(k, item.getDouble("v").toFloat())
                    "long" -> e.putLong(k, item.getLong("v"))
                    "string" -> e.putString(k, item.getString("v"))
                }
            }.isSuccess
            if (ok) n++
        }
        e.apply()
        return n
    }
}
