package com.daand.drivemusic.obd

/** One reading of the car. null = not known (yet) or not supported by this car. */
data class CarSnapshot(
    val at: Long,
    val coolantC: Int? = null,
    val rpm: Int? = null,
    val speedKmh: Int? = null,
    val fuelPct: Int? = null,
    val volts: Double? = null,
    val ambientC: Int? = null,
    val checkEngine: Boolean? = null,
    val codes: List<String> = emptyList(),
    /** Seconds since the engine started (from the car, if it reports it). */
    val runtimeS: Int? = null,
    /** Every other standard value the car reported, by PID (see [Pids]). */
    val extra: Map<Int, Double> = emptyMap(),
    /** Faults the car has noticed but not confirmed yet (an early warning). */
    val pendingCodes: List<String> = emptyList(),
    /** Faults that stay until the car itself has verified the repair. */
    val permanentCodes: List<String> = emptyList(),
    /** Emissions self-tests: (complete, available), from PID 01. */
    val readiness: Pair<Int, Int>? = null,
    /** Fuel use right now, if it can be worked out. */
    val litresPerHour: Double? = null,
    /** When the pending codes were last actually read (they're kept in between reads). */
    val codesReadAt: Long? = null,
    /** When the stored codes were last actually read. */
    val storedReadAt: Long? = null,
    /** How many stored codes the car itself says it has (from the status, PID 01). */
    val codeCount: Int? = null,
) {
    val engineRunning get() = (rpm ?: 0) > 400
}

/**
 * Fault codes in plain language: what it means, how serious it is, what to do. A table of common
 * codes, rules that decode the code's structure (cylinder, sensor position, coil...), and the code's
 * category for anything else. Pure, unit tested.
 */
object TroubleCodes {
    enum class Severity { INFO, CHECK_SOON, CAREFUL, STOP }

    class Explanation(val what: String, val severity: Severity, val advice: String)

    private fun t(en: String, nl: String, sev: Severity = Severity.CHECK_SOON) = Triple(en, nl, sev)

    private val TABLE: Map<String, Triple<String, String, Severity>> = mapOf(
        "P0010" to t("camshaft timing actuator circuit fault", "storing in de nokkenasverstelling"),
        "P0011" to t("camshaft timing is off (often low or old oil)", "de nokkenas-timing klopt niet (vaak te weinig of oude olie)"),
        "P0016" to t("camshaft and crankshaft are out of sync (timing chain?)", "nokkenas en krukas lopen niet gelijk (distributieketting?)", Severity.CAREFUL),
        "P0030" to t("front oxygen sensor heater fault", "storing in de verwarming van de voorste lambdasonde"),
        "P0100" to t("air flow sensor fault", "storing in de luchtmassameter"),
        "P0101" to t("air flow sensor reading is implausible (dirty sensor or air leak)", "de luchtmassameter geeft een onlogische waarde (vuil of luchtlek)"),
        "P0102" to t("air flow sensor signal low", "signaal luchtmassameter te laag"),
        "P0103" to t("air flow sensor signal high", "signaal luchtmassameter te hoog"),
        "P0106" to t("intake pressure sensor reading is implausible", "inlaatdruksensor geeft een onlogische waarde"),
        "P0107" to t("intake pressure sensor signal low", "signaal inlaatdruksensor te laag"),
        "P0108" to t("intake pressure sensor signal high", "signaal inlaatdruksensor te hoog"),
        "P0112" to t("intake air temperature sensor signal low", "signaal inlaatluchttemperatuur te laag"),
        "P0113" to t("intake air temperature sensor signal high", "signaal inlaatluchttemperatuur te hoog"),
        "P0115" to t("coolant temperature sensor fault", "storing in de koelvloeistoftemperatuursensor"),
        "P0116" to t("coolant temperature sensor reading is implausible", "koelvloeistoftemperatuursensor geeft een onlogische waarde"),
        "P0117" to t("coolant temperature sensor signal low", "signaal koelvloeistoftemperatuur te laag"),
        "P0118" to t("coolant temperature sensor signal high", "signaal koelvloeistoftemperatuur te hoog"),
        "P0120" to t("throttle position sensor fault", "storing in de gasklepsensor", Severity.CAREFUL),
        "P0121" to t("throttle position sensor reading is implausible", "gasklepsensor geeft een onlogische waarde", Severity.CAREFUL),
        "P0122" to t("throttle position sensor signal low", "signaal gasklepsensor te laag", Severity.CAREFUL),
        "P0123" to t("throttle position sensor signal high", "signaal gasklepsensor te hoog", Severity.CAREFUL),
        "P0125" to t("engine takes too long to warm up", "de motor wordt te langzaam warm"),
        "P0128" to t("the thermostat may be stuck open (engine stays too cold)", "de thermostaat blijft mogelijk open (motor blijft te koud)"),
        "P0171" to t("engine running too lean (often an air leak or a weak fuel pump)", "het mengsel is te arm (vaak een luchtlek of zwakke benzinepomp)"),
        "P0172" to t("engine running too rich (often a leaking injector or a sensor)", "het mengsel is te rijk (vaak een lekkende injector of een sensor)"),
        "P0300" to t("random misfires", "willekeurige overslagen", Severity.CAREFUL),
        "P0325" to t("knock sensor fault", "storing in de klopsensor"),
        "P0335" to t("crankshaft position sensor fault (the engine may cut out)", "storing in de krukassensor (de motor kan afslaan)", Severity.CAREFUL),
        "P0340" to t("camshaft position sensor fault", "storing in de nokkenassensor", Severity.CAREFUL),
        "P0400" to t("exhaust gas recirculation fault", "storing in de uitlaatgasrecirculatie"),
        "P0401" to t("exhaust gas recirculation flow too low", "te weinig uitlaatgasrecirculatie"),
        "P0420" to t("the catalytic converter is underperforming", "de katalysator werkt niet goed genoeg"),
        // The one the ASX stores where most cars store P0420.
        "P0421" to t("the catalytic converter is underperforming", "de katalysator werkt niet goed genoeg"),
        "P0440" to t("fuel vapour system fault", "storing in het brandstofdampsysteem"),
        "P0441" to t("fuel vapour system flow problem", "probleem met de doorstroming in het dampsysteem"),
        "P0442" to t("small leak in the fuel vapour system", "klein lek in het brandstofdampsysteem"),
        "P0443" to t("fuel vapour purge valve fault", "storing in de spoelklep van het dampsysteem"),
        "P0446" to t("fuel vapour vent valve fault", "storing in de ontluchtingsklep van het dampsysteem"),
        "P0455" to t("large leak in the fuel vapour system - check the fuel cap first", "groot lek in het brandstofdampsysteem - controleer eerst de tankdop", Severity.INFO),
        "P0456" to t("very small fuel vapour leak - check the fuel cap first", "heel klein dampleek - controleer eerst de tankdop", Severity.INFO),
        "P0457" to t("fuel cap loose or missing", "tankdop los of afwezig", Severity.INFO),
        "P0500" to t("vehicle speed sensor fault", "storing in de snelheidssensor"),
        "P0505" to t("idle control problem", "probleem met de stationairregeling"),
        "P0506" to t("idle speed lower than expected", "stationair toerental lager dan verwacht"),
        "P0507" to t("idle speed higher than expected (air leak or dirty throttle)", "stationair toerental hoger dan verwacht (luchtlek of vuile gasklep)"),
        "P0560" to t("system voltage problem", "probleem met de boordspanning"),
        "P0562" to t("system voltage is low (battery or alternator)", "de boordspanning is te laag (accu of dynamo)", Severity.CAREFUL),
        "P0563" to t("system voltage is high (alternator regulator)", "de boordspanning is te hoog (dynamoregelaar)", Severity.CAREFUL),
        "P0600" to t("engine computer communication fault", "communicatiestoring in de motorcomputer", Severity.CAREFUL),
        "P0601" to t("engine computer memory error", "geheugenfout in de motorcomputer", Severity.CAREFUL),
        "P0606" to t("engine computer processor fault", "processorfout in de motorcomputer", Severity.CAREFUL),
        "P2135" to t("the two throttle sensors disagree (limp mode possible)", "de twee gasklepsensoren zijn het oneens (noodloop mogelijk)", Severity.CAREFUL),
        "P2138" to t("the two accelerator pedal sensors disagree", "de twee gaspedaalsensoren zijn het oneens", Severity.CAREFUL),
        // ---- The ASX 1.6 MIVEC (4A92): the rest of what its engine computer can store (workshop manual, group 13A)
        "P0221" to t("throttle position sensor 2 reading is implausible", "gasklepsensor 2 geeft een onlogische waarde", Severity.CAREFUL),
        "P0515" to t("battery temperature sensor fault", "storing in de temperatuursensor van de accu", Severity.INFO),
        "P0602" to t("the engine computer isn't set up for this car", "de motorcomputer is niet op deze auto ingesteld", Severity.CAREFUL),
        "P0604" to t("engine computer memory fault", "geheugenfout in de motorcomputer", Severity.CAREFUL),
        "P060B" to t("engine computer can't read the accelerator pedal properly", "de motorcomputer leest het gaspedaal niet goed", Severity.CAREFUL),
        "P060D" to t("the accelerator pedal reading failed its check", "de meting van het gaspedaal klopt niet", Severity.CAREFUL),
        "P061A" to t("the engine gives more or less power than asked (throttle or air leak)", "de motor geeft meer of minder kracht dan gevraagd (gasklep of luchtlek)", Severity.CAREFUL),
        "P061C" to t("engine computer counts the engine speed wrongly", "de motorcomputer telt het toerental verkeerd", Severity.CAREFUL),
        "P061F" to t("the throttle motor can't be switched off", "de gasklepmotor kan niet worden uitgeschakeld", Severity.CAREFUL),
        "P0620" to t("the alternator doesn't reach the voltage asked (belt, battery or alternator)", "de dynamo haalt de gevraagde spanning niet (V-snaar, accu of dynamo)", Severity.CAREFUL),
        "P0622" to t("alternator control circuit fault", "storing in de aansturing van de dynamo", Severity.CAREFUL),
        "P062F" to t("the engine computer couldn't save its settings", "de motorcomputer kon zijn instellingen niet bewaren", Severity.INFO),
        "P0630" to t("the engine computer has no chassis number", "de motorcomputer heeft geen chassisnummer"),
        "P0642" to t("supply voltage of the throttle sensors is too low", "voedingsspanning van de gasklepsensoren is te laag", Severity.CAREFUL),
        "P1231" to t("odd signal from the stability control", "vreemd signaal van de stabiliteitsregeling"),
        "P1238" to t("intake pressure doesn't fit what the engine is doing (sensor or air leak)", "de inlaatdruk past niet bij wat de motor doet (sensor of luchtlek)"),
        "P1240" to t("odd ignition request from the stability control", "vreemd ontstekingsverzoek van de stabiliteitsregeling"),
        "P1242" to t("engine speed higher than the engine computer expects", "toerental hoger dan de motorcomputer verwacht", Severity.CAREFUL),
        "P1243" to t("the engine computer failed its own check", "de motorcomputer kwam niet door zijn eigen controle", Severity.CAREFUL),
        "P1608" to t("battery current sensor fault (Stop & Go stays off)", "storing in de stroomsensor van de accu (Stop & Go blijft uit)", Severity.INFO),
        "P1609" to t("battery worn out, or its current sensor stuck", "accu versleten, of zijn stroomsensor hangt"),
        "P2100" to t("electronic throttle motor circuit open (limp mode possible)", "gasklepmotor: onderbroken circuit (noodloop mogelijk)", Severity.CAREFUL),
        "P2252" to t("oxygen sensor reference voltage too low", "referentiespanning van de lambdasondes te laag"),
        "P2253" to t("oxygen sensor reference voltage too high", "referentiespanning van de lambdasondes te hoog"),
        "P2530" to t("ignition switch signals don't agree", "signalen van het contactslot kloppen niet met elkaar", Severity.CAREFUL),
        "U0131" to t("lost communication with the power steering", "geen communicatie met de stuurbekrachtiging", Severity.CAREFUL),
        "U0167" to t("lost communication with the immobiliser", "geen communicatie met de startonderbreker", Severity.CAREFUL),
        "U0415" to t("odd data from the ABS / stability control", "vreemde gegevens van het ABS / de stabiliteitsregeling", Severity.CAREFUL),
        "U1004" to t("lost communication with the Stop & Go computer", "geen communicatie met de Stop & Go-computer", Severity.INFO),
        "P0012" to t("camshaft timing too far retarded (often low or old oil)", "nokkenas-timing te ver verlaat (vaak te weinig of oude olie)"),
        "P0014" to t("exhaust camshaft timing over-advanced", "uitlaatnokkenas-timing te ver vervroegd"),
        "P0031" to t("front oxygen sensor heater circuit low", "verwarming voorste lambdasonde: signaal te laag"),
        "P0032" to t("front oxygen sensor heater circuit high", "verwarming voorste lambdasonde: signaal te hoog"),
        "P0037" to t("rear oxygen sensor heater circuit low", "verwarming achterste lambdasonde: signaal te laag"),
        "P0038" to t("rear oxygen sensor heater circuit high", "verwarming achterste lambdasonde: signaal te hoog"),
        "P0068" to t("intake pressure and throttle readings don't agree (air leak?)", "inlaatdruk en gasklep kloppen niet met elkaar (luchtlek?)"),
        "P0105" to t("intake pressure sensor circuit fault", "storing in het circuit van de inlaatdruksensor"),
        "P0222" to t("throttle position sensor 2 signal low", "signaal gasklepsensor 2 te laag", Severity.CAREFUL),
        "P0223" to t("throttle position sensor 2 signal high", "signaal gasklepsensor 2 te hoog", Severity.CAREFUL),
        "P0327" to t("knock sensor signal low", "signaal klopsensor te laag"),
        "P0328" to t("knock sensor signal high", "signaal klopsensor te hoog"),
        "P0336" to t("crankshaft sensor signal out of range", "signaal krukassensor buiten bereik", Severity.CAREFUL),
        "P0341" to t("camshaft sensor signal out of range", "signaal nokkenassensor buiten bereik", Severity.CAREFUL),
        "P0342" to t("camshaft sensor signal low", "signaal nokkenassensor te laag", Severity.CAREFUL),
        "P0343" to t("camshaft sensor signal high", "signaal nokkenassensor te hoog", Severity.CAREFUL),
        "P0403" to t("exhaust gas recirculation valve circuit fault", "storing in het circuit van de EGR-klep"),
        "P0451" to t("fuel tank pressure sensor reading implausible", "druksensor brandstoftank geeft een onlogische waarde"),
        "P0461" to t("fuel level sensor reading implausible (gauge may be wrong)", "brandstofniveausensor onlogisch (meter kan verkeerd staan)", Severity.INFO),
        "P0462" to t("fuel level sensor signal low", "signaal brandstofniveausensor te laag", Severity.INFO),
        "P0463" to t("fuel level sensor signal high", "signaal brandstofniveausensor te hoog", Severity.INFO),
        "P0513" to t("immobiliser doesn't recognise the key", "startonderbreker herkent de sleutel niet", Severity.CAREFUL),
        "P0551" to t("power steering pressure switch fault", "storing in de stuurbekrachtigingsdrukschakelaar"),
        "P0603" to t("engine computer lost its memory (common after a battery change - often clears itself)", "motorcomputer is zijn geheugen kwijt (vaak na accuwissel - gaat meestal vanzelf weg)", Severity.INFO),
        "P0605" to t("engine computer memory fault", "geheugenfout in de motorcomputer", Severity.CAREFUL),
        "P0627" to t("fuel pump relay circuit fault", "storing in het relais van de benzinepomp", Severity.CAREFUL),
        "P0638" to t("electronic throttle actuator problem (limp mode possible)", "probleem met de elektronische gasklep (noodloop mogelijk)", Severity.CAREFUL),
        "P0657" to t("actuator power supply fault", "storing in de voeding van de actuatoren", Severity.CAREFUL),
        "P2101" to t("electronic throttle motor circuit problem (limp mode possible)", "storing in de gasklepmotor (noodloop mogelijk)", Severity.CAREFUL),
        "P2122" to t("accelerator pedal sensor 1 signal low", "signaal gaspedaalsensor 1 te laag", Severity.CAREFUL),
        "P2123" to t("accelerator pedal sensor 1 signal high", "signaal gaspedaalsensor 1 te hoog", Severity.CAREFUL),
        "P2127" to t("accelerator pedal sensor 2 signal low", "signaal gaspedaalsensor 2 te laag", Severity.CAREFUL),
        "P2128" to t("accelerator pedal sensor 2 signal high", "signaal gaspedaalsensor 2 te hoog", Severity.CAREFUL),
        "P2195" to t("front oxygen sensor stuck lean", "voorste lambdasonde blijft op arm hangen"),
        "P2196" to t("front oxygen sensor stuck rich", "voorste lambdasonde blijft op rijk hangen"),
        "P2228" to t("barometric pressure sensor signal low", "signaal luchtdruksensor te laag"),
        "P2229" to t("barometric pressure sensor signal high", "signaal luchtdruksensor te hoog"),
        // ---- Mitsubishi's own codes (meanings vary a little by model - these are the agreed ones)
        "P1021" to t("MIVEC oil control valve circuit (variable valve timing) - check the oil level first", "MIVEC-oliestuurklep (variabele kleptiming) - controleer eerst het oliepeil"),
        "P1400" to t("manifold pressure sensor circuit (Mitsubishi)", "inlaatspruitstuk-druksensor (Mitsubishi)"),
        "P1500" to t("alternator FR terminal circuit (charging system)", "dynamo FR-aansluiting (laadsysteem)", Severity.CAREFUL),
        "P1530" to t("air conditioning switch / control circuit", "aircoschakelaar / regelcircuit", Severity.INFO),
        "P1603" to t("engine computer battery backup circuit (often after the battery was disconnected)", "back-upvoeding van de motorcomputer (vaak na loskoppelen van de accu)", Severity.INFO),
        "P1610" to t("immobiliser system fault", "storing in de startonderbreker", Severity.CAREFUL),
        "U0073" to t("the car's network (CAN bus) is down", "het netwerk van de auto (CAN-bus) ligt eruit", Severity.CAREFUL),
        "U0141" to t("lost communication with the body computer", "geen communicatie met de carrosseriecomputer", Severity.CHECK_SOON),
        "U0155" to t("lost communication with the instrument cluster", "geen communicatie met het dashboard", Severity.CHECK_SOON),
        "U0001" to t("communication fault on the car's network", "communicatiestoring op het netwerk van de auto", Severity.CAREFUL),
        "U0100" to t("lost communication with the engine computer", "geen communicatie met de motorcomputer", Severity.CAREFUL),
        "U0101" to t("lost communication with the gearbox computer", "geen communicatie met de versnellingsbakcomputer", Severity.CAREFUL),
        "U0121" to t("lost communication with the ABS unit", "geen communicatie met de ABS-unit", Severity.CAREFUL),
    )

    private val O2_FAULT_EN = mapOf('0' to "circuit fault", '1' to "signal low", '2' to "signal high", '3' to "slow to respond",
        '4' to "no activity", '5' to "heater fault")
    private val O2_FAULT_NL = mapOf('0' to "storing in het circuit", '1' to "signaal te laag", '2' to "signaal te hoog", '3' to "reageert traag",
        '4' to "geen activiteit", '5' to "storing in de verwarming")

    /** Rules that read the code's structure, for the families that follow a pattern. */
    private fun pattern(code: String, dutch: Boolean): Pair<String, Severity>? {
        if (code.length != 5 || code[0] != 'P' || code[1] != '0') return null
        val n = code.substring(2).toIntOrNull(16)?.let { code.substring(2) } ?: return null
        val last = code[4]
        return when {
            n.startsWith("30") && last in '1'..'8' -> (if (dutch) "overslag in cilinder $last" else "misfire in cylinder $last") to Severity.CAREFUL
            n.startsWith("20") && last in '1'..'8' -> (if (dutch) "storing in de injector van cilinder $last" else "fuel injector fault, cylinder $last") to Severity.CAREFUL
            n.startsWith("35") && last in '1'..'8' -> (if (dutch) "storing in bobine $last" else "ignition coil $last fault") to Severity.CAREFUL
            n.toIntOrNull() in 130..167 -> {
                // SAE groups of six: circuit, low, high, slow, no activity, heater.
                val num = n.toInt()
                val groups = listOf(130 to (1 to 1), 136 to (1 to 2), 142 to (1 to 3), 150 to (2 to 1), 156 to (2 to 2), 162 to (2 to 3))
                val (start, pos) = groups.lastOrNull { num >= it.first } ?: return null
                val offset = num - start
                if (offset > 5) return null
                val (bank, sensor) = pos
                val where = if (dutch) (when (sensor) { 1 -> "voorste"; 2 -> "achterste"; else -> "derde" }) + " lambdasonde" + (if (bank == 2) " (bank 2)" else "")
                            else (when (sensor) { 1 -> "front"; 2 -> "rear"; else -> "third" }) + " oxygen sensor" + (if (bank == 2) " (bank 2)" else "")
                val fault = (if (dutch) O2_FAULT_NL else O2_FAULT_EN)['0' + offset] ?: if (dutch) "storing" else "fault"
                "$where: $fault" to Severity.CHECK_SOON
            }
            else -> null
        }
    }

    /** What part of the car the code belongs to, from its structure. */
    private fun category(code: String, dutch: Boolean): Pair<String, Severity> {
        val manufacturer = code.length == 5 && (code[1] == '1' || code[1] == '3')
        val brand = if (manufacturer) (if (dutch) "een Mitsubishi-specifieke code: " else "a Mitsubishi-specific code: ") else ""
        val part = when (code.firstOrNull()) {
            'C' -> (if (dutch) "het onderstel (ABS, remmen, stuur)" else "the chassis (ABS, brakes, steering)") to Severity.CAREFUL
            'B' -> (if (dutch) "de carrosserie (airbags, sloten, klimaat)" else "the body (airbags, locks, climate)") to Severity.CHECK_SOON
            'U' -> (if (dutch) "de communicatie tussen de computers" else "communication between the car's computers") to Severity.CAREFUL
            else -> when (code.getOrNull(2)) {
                '1', '2' -> (if (dutch) "het lucht- en brandstofsysteem" else "air and fuel metering") to Severity.CHECK_SOON
                '3' -> (if (dutch) "de ontsteking of overslagen" else "ignition or misfires") to Severity.CAREFUL
                '4' -> (if (dutch) "de uitlaatgasreiniging" else "the emissions controls") to Severity.CHECK_SOON
                '5' -> (if (dutch) "snelheid, stationair toerental of hulpsystemen" else "speed, idle or auxiliary inputs") to Severity.CHECK_SOON
                '6' -> (if (dutch) "de motorcomputer of de aansturing" else "the engine computer or its outputs") to Severity.CAREFUL
                '7', '8', '9' -> (if (dutch) "de versnellingsbak" else "the gearbox") to Severity.CAREFUL
                else -> (if (dutch) "de aandrijflijn" else "the powertrain") to Severity.CHECK_SOON
            }
        }
        return (brand + (if (dutch) "een storing in " else "a fault in ") + part.first) to part.second
    }

    fun explanation(code: String, dutch: Boolean): Explanation {
        TABLE[code]?.let { (en, nl, sev) -> return Explanation(if (dutch) nl else en, sev, advice(sev, dutch)) }
        pattern(code, dutch)?.let { (what, sev) -> return Explanation(what, sev, advice(sev, dutch)) }
        val (what, sev) = category(code, dutch)
        return Explanation(what, sev, advice(sev, dutch))
    }

    /** In the app's own list or decoded by rule (false = only the general area is known). */
    fun isKnown(code: String) = TABLE.containsKey(code) || pattern(code, false) != null

    /** Short "what it means" (kept for the voice). */
    fun explain(code: String, dutch: Boolean): String = explanation(code, dutch).what

    fun advice(sev: Severity, dutch: Boolean): String = when (sev) {
        Severity.INFO -> if (dutch) "Niet urgent. Vaak een kleinigheid." else "Not urgent. Often something small."
        Severity.CHECK_SOON -> if (dutch) "Je kunt doorrijden; laat het binnenkort nakijken." else "Safe to keep driving; have it checked soon."
        Severity.CAREFUL -> if (dutch) "Rij rustig, vermijd vol gas, en laat het snel nakijken." else "Drive gently, avoid hard acceleration, and get it checked soon."
        Severity.STOP -> if (dutch) "Stop zodra het veilig kan." else "Stop as soon as it's safe."
    }

    /** Codes read out letter by letter, so "P0420" doesn't become "P four hundred and twenty". */
    fun spoken(code: String) = code.toCharArray().joinToString(" ")
}

/**
 * When to say something about the car - once per drive per topic, so it never nags.
 * Pure state machine (unit tested): feed it snapshots, it returns what's worth saying.
 */
class CarAlerts(
    /** How long the engine should idle after a cold start before driving off (your setting). */
    private val readySeconds: Int = 30,
    /**
     * Codes (and "MIL" for a light without codes) already told recently - from earlier drives. A
     * light that's been on for weeks shouldn't be announced like news at every start.
     */
    toldRecently: Set<String> = emptySet(),
    /** How often each stored / pending code showed up in actual reads, across drives (see [CodeTracker]). */
    val storedTracker: CodeTracker = CodeTracker(),
    val pendingTracker: CodeTracker = CodeTracker(),
) {
    enum class Kind { READY_TO_DRIVE, OVERHEAT, CHECK_ENGINE, EARLY_CODE, ICY_ROAD, LOW_BATTERY, WEAK_CHARGING, THERMOSTAT, ENGINE_WARM, LOW_FUEL, BATTERY_CHECK_READY, WEAK_CRANK }
    /** [timely] = only useful right now (say it as soon as possible, or not at all). */
    data class Alert(val kind: Kind, val urgent: Boolean, val value: Double? = null, val codes: List<String> = emptyList(),
                     val timely: Boolean = false, /** Said after it (the cheapest fuel nearby). */ val more: String = "")


    // Fuel level and outside temperature come with the slower full reads (every 9-30 s) and are kept in
    // between, so one garbled read would repeat for a while: they must hold for longer than that.
    private val fuelLow = Held(40_000L)
    private val icyCold = Held(40_000L)
    private val thermostatLow = Held(10_000L)
    private var coldAtStart: Boolean? = null
    private var warmDone = false
    private var fuelDone = false
    private var batteryDone = false
    private var chargingDone = false
    private var lastOverheatAt = 0L
    private val reportedCodes = toldRecently.toMutableSet()
    private var engineEverRan = false
    private var lowBatterySince: Long? = null
    private var hotReadings = 0
    private var icyDone = false
    private var thermostatDone = false
    private var warmDrivingSeconds = 0.0
    private var lastAt: Long? = null
    private var firstCoolant: Int? = null
    private var lowChargeSince: Long? = null
    /** First reading with the engine running this drive: charging is only judged after this + a grace. */
    private var engineStartAt: Long? = null
    private var lastCheckEngine = false
    private var readyDone = false
    private var engineSeen = false
    private var engineSeenAt = 0L

    fun check(s: CarSnapshot): List<Alert> {
        val out = mutableListOf<Alert>()
        readyToDrive(s)?.let { out += it }
        if (s.engineRunning) engineEverRan = true
        // A corrupt byte can read as 215 °C: ignore impossible values, and want two hot readings in a row.
        s.coolantC?.takeIf { it in -40..MAX_PLAUSIBLE_C }?.let { c ->
            if (coldAtStart == null) coldAtStart = c < 50
            hotReadings = if (c >= OVERHEAT_C) hotReadings + 1 else 0
            if (hotReadings >= 2 && s.at - lastOverheatAt > 5 * 60_000L) {
                lastOverheatAt = s.at; out += Alert(Kind.OVERHEAT, urgent = true, value = c.toDouble())
            }
            if (!warmDone && coldAtStart == true && c >= WARM_C) { warmDone = true; out += Alert(Kind.ENGINE_WARM, false, c.toDouble()) }
        }
        // Stored codes: trusted straight away when the list agrees with the car's own count (a separate
        // answer). Otherwise (a garbled answer, or a second control unit answering too) the code must
        // keep showing up: see [CodeTracker.confirmed].
        storedTracker.update(s.storedReadAt, s.codes)
        // The car's own count is the one independent corroboration a code has, so it must be believable:
        // PID 01 carries it in seven bits (0-127), and a garbled answer that says 127 "agrees" with any
        // list at all. Real cars store one to four codes; above MAX_PLAUSIBLE_CODES the count proves
        // nothing, and the code has to come back in several reads like any other unconfirmed one.
        val countAgrees = s.codeCount != null && s.codeCount <= MAX_PLAUSIBLE_CODES && s.codes.size <= s.codeCount
        val newCodes = s.codes.filter { it !in reportedCodes && (countAgrees || storedTracker.confirmed(it)) }
        val lightJustCameOn = s.checkEngine == true && !lastCheckEngine
        if (newCodes.isNotEmpty()) {
            reportedCodes += newCodes
            out += Alert(Kind.CHECK_ENGINE, urgent = true, codes = newCodes)
        } else if (lightJustCameOn && s.codes.isEmpty() && MIL !in reportedCodes) {
            reportedCodes += MIL
            out += Alert(Kind.CHECK_ENGINE, urgent = true, codes = emptyList())
        }
        // Pending codes: the engine computer saw a problem once but hasn't lit the warning light (it
        // waits for a second drive to confirm). The earliest warning there is.
        // A pending code isn't corroborated by anything else (unlike confirmed codes, which the status
        // count must agree with), so one garbled answer could invent one: it must show up in two
        // separate code reads - this drive, or once on an earlier drive and again now.
        pendingTracker.update(s.codesReadAt, s.pendingCodes)
        val newPending = s.pendingCodes.filter { it !in s.codes && pendingKey(it) !in reportedCodes && pendingTracker.confirmed(it) }
        if (newPending.isNotEmpty()) {
            reportedCodes += newPending.map(::pendingKey)
            out += Alert(Kind.EARLY_CODE, urgent = false, codes = newPending)
        }
        if (s.checkEngine != null) lastCheckEngine = s.checkEngine
        s.volts?.let { v ->
            // Resting voltage only means something before the engine has run: restarting after a stall
            // dips to ~10 V for a moment. Two low readings 5+ s apart, so one sample mid-crank can't trigger it.
            if (!s.engineRunning && !engineEverRan && !batteryDone && v < LOW_BATTERY_V) {
                val since = lowBatterySince
                if (since == null) lowBatterySince = s.at
                else if (s.at - since >= 5_000L) { batteryDone = true; out += Alert(Kind.LOW_BATTERY, false, v) }
            } else if (v >= LOW_BATTERY_V) lowBatterySince = null
            if (!s.engineRunning) lowChargeSince = null
            if (s.engineRunning) {
                val started = engineStartAt ?: s.at.also { engineStartAt = it }
                // Two things make a low voltage normal on this car, and neither says anything about the
                // alternator: standing still (the real ASX holds ~12.3 V at a loaded idle - lights, fan,
                // A/C - with the alternator barely spinning) and the first minutes after a start, while
                // the battery recovers. So charging is judged only while the engine is off idle or the
                // car is actually moving, and only once the post-start grace has passed (longer from a
                // cold start); the low voltage must then hold, so one dipping sample can't blame it.
                val chargingCounts = chargingCounts(s)
                if (!chargingCounts || v >= WEAK_CHARGE_V) lowChargeSince = null
                else {
                    val grace = if (coldAtStart == true) COLD_POST_START_CHARGING_MS else POST_START_CHARGING_MS
                    if (s.at - started >= grace) {
                        val since = lowChargeSince ?: s.at.also { lowChargeSince = it }
                        if (!chargingDone && s.at - since >= CHARGING_HOLD_MS) { chargingDone = true; out += Alert(Kind.WEAK_CHARGING, false, v) }
                    }
                }
            }
        }
        // Thermostat stuck open: after 15 min of real driving the engine still isn't near normal
        // temperature (and it isn't freezing outside, which can keep it cool on its own).
        lastAt?.let { prev ->
            val dt = (s.at - prev) / 1000.0
            if (dt in 0.0..15.0 && s.engineRunning && (s.speedKmh ?: 0) > 30) warmDrivingSeconds += dt
        }
        lastAt = s.at
        if (!thermostatDone && warmDrivingSeconds >= 15 * 60) {
            val c = s.coolantC?.takeIf { it in -40..MAX_PLAUSIBLE_C }
            if (c != null && c < THERMOSTAT_C && (s.ambientC ?: 10) > -10) {
                if (thermostatLow.held(true, s.at)) { thermostatDone = true; out += Alert(Kind.THERMOSTAT, urgent = false, value = c.toDouble()) }
            } else if (c != null) thermostatDone = true
        }
        // Icy roads: the car's outside sensor if the engine computer shares it; otherwise the intake air
        // temperature right after a cold start (the engine hasn't heated it yet) is close to outside.
        if (firstCoolant == null) firstCoolant = s.coolantC
        if (!icyDone) outsideC(s)?.let { t ->
            if (icyCold.held(t <= ICY_C, s.at)) { icyDone = true; out += Alert(Kind.ICY_ROAD, urgent = false, value = t) }
        }
        s.fuelPct?.let { f ->
            if (!fuelDone && fuelLow.held(f in 1 until LOW_FUEL_PCT, s.at)) { fuelDone = true; out += Alert(Kind.LOW_FUEL, false, f.toDouble()) }
        }
        return out
    }

    /**
     * "Oil has had its moment": the engine has idled long enough after a cold start. Uses the car's
     * own "seconds since start" when it reports it (Android Auto and the adapter connect a few seconds
     * after you start the engine), otherwise our own clock from the first running reading.
     */
    private fun readyToDrive(s: CarSnapshot): Alert? {
        if (readyDone || !s.engineRunning) return null
        if (!engineSeen) {
            engineSeen = true
            engineSeenAt = s.at
            // Warm engine (short stop) or already well past the wait when we connected: nothing to say.
            if ((s.coolantC ?: 0) >= WARM_RESTART_C || (s.runtimeS ?: 0) > 3 * 60) { readyDone = true; return null }
        }
        if ((s.speedKmh ?: 0) > 5) { readyDone = true; return null }  // already driving: too late to be useful
        val need = waitFor(s.coolantC, s.ambientC, readySeconds)
        val ran = s.runtimeS ?: ((s.at - engineSeenAt) / 1000).toInt()
        if (ran < need) return null
        readyDone = true
        return Alert(Kind.READY_TO_DRIVE, urgent = false, value = need.toDouble(), timely = true)
    }

    /** Outside temperature: the real sensor, or the intake air in the first 90 s of a cold start. */
    private fun outsideC(s: CarSnapshot): Double? {
        s.ambientC?.let { return it.toDouble() }
        val intake = s.extra[0x0F] ?: return null
        val coldStart = (firstCoolant ?: return null) < 40
        val early = (s.runtimeS ?: return null) < 90
        return if (coldStart && early) intake else null
    }

    /** Codes told this drive (to remember across drives). */
    fun told(): Set<String> = reportedCodes.toSet()

    /** True while we're still counting down (the manager polls faster then). */
    fun countingDown() = engineSeen && !readyDone

    companion object {
        /** Key for "light on, but no code read" in the told-codes memory. */
        const val MIL = "MIL"
        /** Readings above this are a garbled answer, not a temperature. */
        const val MAX_PLAUSIBLE_C = 150

        /**
         * The most stored codes one believable answer can carry: the status byte holds 0-127, a real car
         * has a handful, and a second control unit answering makes the list longer than the count (which
         * is the case the tracker is for). Used for the count that backs a code, and for a reported list.
         */
        const val MAX_PLAUSIBLE_CODES = 8
        /** Known codes are mentioned again after this long (until fixed). */
        const val REMIND_AFTER_MS = 7L * 24 * 60 * 60 * 1000

        /** Coolant at or above this when the engine starts = it was only a short stop. */
        const val WARM_RESTART_C = 60

        /** Your setting, but longer when it's cold: at least 45 s near freezing, 60 s below -5 °C. */
        fun waitFor(coolantC: Int?, ambientC: Int?, setting: Int): Int {
            val coldest = listOfNotNull(coolantC, ambientC).minOrNull() ?: return setting
            return when {
                coldest < -5 -> maxOf(setting, 60)
                coldest < 3 -> maxOf(setting, 45)
                else -> setting
            }
        }

        const val OVERHEAT_C = 110
        const val WARM_C = 75
        /**
         * Before starting the battery is read with the ignition ON (the only time the car answers):
         * lights, fan, head unit and fuel pump draw on it, and the engine computer reads it behind the
         * wiring - the ASX shows ~11.7 V like that. Truly resting it'd be 12.4-12.7 V. So: 11.4 V.
         */
        const val LOW_BATTERY_V = 11.4
        const val WEAK_CHARGE_V = 12.8     // engine running: the alternator should give ~13.5-14.7 V
        /** Below this the engine is at idle and the alternator barely turns: the ASX holds ~12.3 V there
         *  with the lights, fan and A/C on, which is normal. Charging is judged above it (or while moving). */
        const val WEAK_CHARGE_MIN_RPM = 1200
        /** "Moving" for the charging check: creeping in a queue still idles the alternator. */
        const val MOVING_KMH = 10

        /**
         * Actually moving: then a low voltage means something. Standing still it doesn't, even off idle -
         * the ASX's cold fast idle is ~1300 rpm with the same loads and the same ~12.3 V. The rpm only
         * stands in when the car doesn't report its speed at all. Same rule as the charging trend
         * (HealthStats takes charge readings only while moving), so the voice and the trend agree.
         */
        fun chargingCounts(s: CarSnapshot) = s.speedKmh?.let { it >= MOVING_KMH } ?: ((s.rpm ?: 0) >= WEAK_CHARGE_MIN_RPM)
        /** The battery recovers after a start (12.3 V then is normal): don't judge charging until this
         *  long after the engine started running - 5 min from a cold start, when recovery is slowest. */
        const val POST_START_CHARGING_MS = 3 * 60_000L
        const val COLD_POST_START_CHARGING_MS = 5 * 60_000L
        /** After the grace: the low voltage must hold this long before it's blamed on the alternator. */
        const val CHARGING_HOLD_MS = 90_000L
        const val LOW_FUEL_PCT = 12
        /** Like the car's own snowflake warning. */
        const val ICY_C = 3.0
        /** How a pending code is remembered (separately from the same code once confirmed). */
        fun pendingKey(code: String) = "pending:$code"

        /** A healthy engine is well above this after 15 minutes of driving. */
        const val THERMOSTAT_C = 70

        /**
         * Battery getting weaker over the days: the last 5 pre-start readings average below 11.5 V, or
         * they're 0.3 V lower than two weeks before. Pure, unit tested.
         */
        fun batteryTrendWeak(log: List<Pair<Long, Double>>): Boolean {
            if (log.size < 5) return false
            val recent = log.takeLast(5).map { it.second }.average()
            if (recent < 11.5) return true   // ignition-on readings (see LOW_BATTERY_V)
            val older = log.dropLast(5).takeLast(5).map { it.second }
            return older.size >= 3 && older.average() - recent >= 0.3
        }

        /**
         * Service status from the car's own dashboard reminder: you type in what it shows (km and days
         * left) and the app counts down from that moment with the km of your drives and the calendar.
         * Returns (km left, days left); either can go negative when overdue.
         */
        fun serviceLeft(syncAt: Long, kmLeftAtSync: Int, daysLeftAtSync: Int, kmSinceSync: Double, now: Long): Pair<Int, Int> =
            (kmLeftAtSync - Math.round(kmSinceSync).toInt()) to (daysLeftAtSync - ((now - syncAt) / 86_400_000L).toInt())

        /** The dashboard sync wins when it's newer than the "last service" date; null = not due. */
        fun serviceStatus(serviceDate: Long, kmSinceService: Double, intervalKm: Int, months: Int,
                          syncAt: Long, kmLeftAtSync: Int, daysLeftAtSync: Int, kmSinceSync: Double, now: Long): String? {
            if (syncAt > 0 && syncAt >= serviceDate) {
                val (km, days) = serviceLeft(syncAt, kmLeftAtSync, daysLeftAtSync, kmSinceSync, now)
                return when { km <= 0 -> "km"; days <= 0 -> "time"; else -> null }
            }
            return serviceDue(serviceDate, kmSinceService, intervalKm, months, now)
        }

        /** "45 days", "2 months", "2 maanden", "45" (days) -> days; null if unreadable. Pure, unit tested. */
        fun parseDays(input: String): Int? {
            val m = Regex("""(-?\d+)\s*([a-zA-Z]*)""").find(input.trim()) ?: return null
            val n = m.groupValues[1].toIntOrNull() ?: return null
            val unit = m.groupValues[2].lowercase()
            val days = when {
                unit.startsWith("m") -> n * 30          // months / maanden
                unit.startsWith("w") -> n * 7           // weeks / weken
                unit.startsWith("y") || unit.startsWith("j") -> n * 365
                else -> n
            }
            return days.takeIf { it in -3650..3650 }
        }

        /** Service due: km driven since the last service or time passed. null = not set / not due. */
        fun serviceDue(serviceDate: Long, kmSince: Double, intervalKm: Int, months: Int, now: Long): String? {
            if (serviceDate <= 0) return null
            val days = (now - serviceDate) / 86_400_000L
            return when {
                kmSince >= intervalKm -> "km"
                days >= months * 30L -> "time"
                else -> null
            }
        }

        /** What the voice says for an alert. */
        fun message(a: Alert, dutch: Boolean, butler: Boolean): String = said(a, dutch, butler) + a.more
        private fun said(a: Alert, dutch: Boolean, butler: Boolean): String {
            fun n(v: Double?) = v?.let { Math.round(it).toString() } ?: ""
            fun volts(v: Double?) = v?.let { "%.1f".format(java.util.Locale.ROOT, it).replace(".", if (dutch) " komma " else " point ") } ?: ""
            return when (a.kind) {
                Kind.OVERHEAT -> when {
                    dutch -> "Let op: de motor wordt te heet, ${n(a.value)} graden. Zet de auto zo snel het veilig kan aan de kant en laat hem afkoelen."
                    butler -> "Sir, the engine is running hot: ${n(a.value)} degrees. Please pull over as soon as it is safe and let it cool."
                    else -> "Heads up: the engine is running hot, ${n(a.value)} degrees. Pull over when it's safe and let it cool down."
                }
                Kind.CHECK_ENGINE -> {
                    val list = a.codes.take(3).joinToString(if (dutch) ". En " else ". And ") {
                        "${TroubleCodes.spoken(it)}: ${TroubleCodes.explain(it, dutch)}"
                    }
                    // The advice for the most serious one ("drive gently, avoid hard acceleration...").
                    val worst = a.codes.map { TroubleCodes.explanation(it, dutch).severity }.maxOrNull() ?: TroubleCodes.Severity.CHECK_SOON
                    val advice = TroubleCodes.advice(worst, dutch)
                    when {
                        dutch && list.isEmpty() -> "Het motorstoringslampje is aangegaan. $advice"
                        dutch -> "Het motorstoringslampje is aan. Code $list. $advice"
                        butler && list.isEmpty() -> "Pardon me, sir. The engine warning light has come on. $advice"
                        butler -> "Pardon me, sir. The engine warning light is on. Code $list. $advice"
                        list.isEmpty() -> "The check-engine light just came on. $advice"
                        else -> "The check-engine light is on. Code $list. $advice"
                    }
                }
                Kind.ICY_ROAD -> {
                    val t = a.value?.let { com.daand.drivemusic.SpeechText.number(Math.round(it).toInt(), dutch) } ?: ""
                    when {
                        dutch -> "Het is $t graden buiten. Pas op voor gladheid."
                        butler -> "It is $t degrees outside, sir. Mind the black ice."
                        else -> "It's $t degrees outside. Watch out for ice."
                    }
                }
                Kind.LOW_BATTERY -> when {
                    // Read with the ignition on (lights, fan, screen drawing on it), often after short cold trips:
                    // usually undercharged rather than worn out (24 Nov 20:29: 11.35 V, then charged fine).
                    dutch -> "De accu staat wat laag, ${volts(a.value)} volt. Een langere rit laadt hem bij. Blijft hij laag, laat hem dan testen."
                    butler -> "The battery is running a little low, sir: ${volts(a.value)} volts. A longer drive should top it up; should it stay low, do have it tested."
                    else -> "The battery is a bit low: ${volts(a.value)} volts. A longer drive will charge it; if it stays low, have it tested."
                }
                Kind.WEAK_CHARGING -> when {
                    dutch -> "De accu wordt niet goed geladen, maar ${volts(a.value)} volt terwijl de motor draait. Laat de dynamo eens controleren."
                    butler -> "The battery is not charging properly: only ${volts(a.value)} volts with the engine running. The alternator may want a look."
                    else -> "The battery isn't charging properly: only ${volts(a.value)} volts with the engine running. Have the alternator checked."
                }
                Kind.READY_TO_DRIVE -> when {
                    dutch && butler -> "De olie is rond, meneer."
                    dutch -> "De olie is rond."
                    butler -> "The oil is ready, sir."
                    else -> "The oil is ready."
                }
                Kind.EARLY_CODE -> {
                    val list = a.codes.take(3).joinToString(if (dutch) ". En " else ". And ") {
                        "${TroubleCodes.spoken(it)}: ${TroubleCodes.explain(it, dutch)}"
                    }
                    when {
                        dutch -> "Een vroege waarschuwing: de motorcomputer heeft één keer iets gezien. Code $list. Het lampje is nog niet aan. Gebeurt het opnieuw, dan gaat het aan. Houd het in de gaten."
                        butler -> "An early word, sir: the engine computer has noticed something once. Code $list. The warning light isn't on yet. Should it happen again, it will be. Worth keeping an eye on."
                        else -> "Early heads-up: the engine computer noticed something once. Code $list. The warning light isn't on yet - if it happens again, it will be. Worth keeping an eye on."
                    }
                }
                Kind.THERMOSTAT -> when {
                    dutch -> "De motor blijft na een kwartier rijden maar ${n(a.value)} graden. Mogelijk blijft de thermostaat open staan. Laat de garage er binnenkort naar kijken."
                    butler -> "Sir, after a quarter of an hour the engine is only at ${n(a.value)} degrees. The thermostat may be stuck open. Worth having it looked at."
                    else -> "After 15 minutes the engine's only at ${n(a.value)} degrees. The thermostat may be stuck open - worth getting it checked."
                }
                Kind.ENGINE_WARM -> when {
                    dutch -> "De motor is op temperatuur."
                    butler -> "The engine is warm now, sir. Do enjoy yourself."
                    else -> "Engine's warmed up. Go ahead and enjoy it."
                }
                Kind.BATTERY_CHECK_READY -> when {
                    dutch -> "Accucontrole klaar. Start de motor maar."
                    butler -> "The battery check is ready, sir. Do start the engine whenever you like."
                    else -> "Battery check ready - go ahead and start the engine."
                }
                Kind.WEAK_CRANK -> when {
                    dutch -> "Bij het starten zakte de accu naar ${volts(a.value)} volt. Hij wordt moe. Laat hem testen voordat het gaat vriezen."
                    butler -> "Starting just now, the battery sank to ${volts(a.value)} volts, sir. It is tiring - best have it tested before the frost decides for us."
                    else -> "Starting just now the battery dropped to ${volts(a.value)} volts - it's getting tired. Have it tested before the frost does."
                }
                Kind.LOW_FUEL -> {
                    val range = a.codes.firstOrNull()?.toIntOrNull()   // range in km, if known
                    val r = if (range == null) "" else if (dutch) " Daarmee kom je nog zo'n $range kilometer." else if (butler) " Enough for roughly $range kilometres." else " That's about $range kilometres."
                    when {
                        dutch -> "De tank raakt leeg, nog ongeveer ${n(a.value)} procent.$r"
                        butler -> "We are running low on fuel, sir. About ${n(a.value)} percent remains.$r"
                        else -> "Fuel's getting low, about ${n(a.value)} percent left.$r"
                    }
                }
            }
        }
    }
}

/**
 * True once a condition has held for [ms]: one bad reading, even one repeated until the next read,
 * can't trigger anything. Time is added per reading and at most [MAX_STEP_MS] at a time, so a clock
 * jump (network time, time zone) can't make it "hold" in one go. Resets as soon as it doesn't hold. Pure.
 */
class Held(private val ms: Long) {
    private var heldFor: Long? = null
    private var lastAt = 0L
    fun held(condition: Boolean, at: Long): Boolean {
        if (!condition) { heldFor = null; return false }
        val sofar = heldFor
        heldFor = if (sofar == null) 0L else sofar + (at - lastAt).coerceIn(0L, MAX_STEP_MS)
        lastAt = at
        return heldFor!! >= ms
    }

    companion object { const val MAX_STEP_MS = 15_000L }
}

/**
 * How often each code showed up in actual fault-code reads, remembered across drives (30 days).
 *
 * A code counts as real when it appeared in at least [MIN_HITS] reads AND in at least half of all
 * reads since it first showed up. A real code keeps coming back, even with a bad connection that
 * drops it from some answers, a bit flip now and then, or only one read per (short) drive. Garbage
 * from a garbled answer is random: it almost never repeats, and when it does by chance, it's a tiny
 * share of the reads. A read is identified by its time, so an answer kept between reads isn't counted
 * twice. Pure, unit tested; saved with [save] / restored with the constructor.
 */
class CodeTracker(saved: String = "") {
    private class Entry(val first: Int, var hits: Int, var lastAt: Long)
    private val entries = HashMap<String, Entry>()
    private var reads = 0
    private var lastReadAt: Long? = null

    init {
        runCatching {
            val parts = saved.split('|')
            if (parts.size == 2) {
                reads = parts[0].toInt()
                parts[1].split(';').filter { it.isNotBlank() }.forEach {
                    val f = it.split(':')
                    if (f.size == 4 && f[0].length in 4..6) entries[f[0]] = Entry(f[1].toInt(), f[2].toInt(), f[3].toLong())
                }
            }
        }.onFailure { reads = 0; entries.clear() }
    }

    fun update(readAt: Long?, codes: List<String>) {
        if (readAt == null || readAt == lastReadAt) return
        lastReadAt = readAt
        reads++
        for (c in codes.distinct()) {
            val e = entries.getOrPut(c) { Entry(reads, 0, readAt) }
            e.hits++; e.lastAt = readAt
        }
        entries.values.removeAll { readAt - it.lastAt > KEEP_MS }
        if (entries.size > MAX) {
            // A flood of garbage: keep the codes that came back most often (then the most recent).
            val keep = entries.entries.sortedWith(compareByDescending<Map.Entry<String, Entry>> { it.value.hits }.thenByDescending { it.value.lastAt })
                .take(MAX).map { it.key }.toSet()
            entries.keys.retainAll(keep)
        }
    }

    fun confirmed(code: String): Boolean {
        val e = entries[code] ?: return false
        return e.hits >= MIN_HITS && e.hits * 2 >= reads - e.first + 1
    }

    fun hits(code: String) = entries[code]?.hits ?: 0

    /** When the car last reported it. */
    fun lastSeen(code: String): Long? = entries[code]?.lastAt

    /** Every code being tracked, most often seen first (for the "Possible issues" page). */
    fun codes(): List<String> = entries.entries.sortedWith(
        compareByDescending<Map.Entry<String, Entry>> { it.value.hits }.thenByDescending { it.value.lastAt }).map { it.key }

    fun save(): String = "$reads|" + entries.entries.joinToString(";") { (c, e) -> "$c:${e.first}:${e.hits}:${e.lastAt}" }

    companion object {
        const val MIN_HITS = 3
        const val MAX = 300
        const val KEEP_MS = 30 * 86_400_000L
    }
}
