package com.daand.drivemusic.obd

/**
 * What usually lies behind a fault on this car, and what to look at first.
 *
 * The codes are the ones the engine computer of the ASX 1.6 (4A92) can store according to Mitsubishi's workshop manual
 * (2012 and 2013, group 13A; docs/ASX_CAR_RESEARCH.md says where). The causes are partly the manual's and partly general
 * workshop knowledge; the order (what is cheap and common first) and the first checks are ours. This engine measures
 * pressure, not air flow, so the "dirty air flow sensor" of general web pages can't be it. Pure, unit tested.
 */
object FaultCauses {
    class Help(val first: String, val causes: List<String>)

    private class T(val en: String, val nl: String)
    private class Family(val first: T, val causes: List<T>, val electrical: Boolean = false)

    private val PLUG = T("A loose or corroded plug, or damaged wiring", "Een losse of verroeste stekker, of beschadigde bedrading")
    private val COMPUTER = T("Rarely: the engine computer itself", "Zelden: de motorcomputer zelf")
    private val AIR_LEAK = T("An air leak behind the throttle (hose, manifold gasket, brake booster hose)",
        "Een luchtlek achter de gasklep (slang, pakking van het spruitstuk, slang van de rembekrachtiger)")
    private val EXHAUST_LEAK = T("A small exhaust leak before the sensor", "Een klein uitlaatlek voor de sensor")

    /** Something electric: nearly always its plug, its wiring or the part itself. */
    private fun part(en: String, nl: String, vararg more: T) = Family(
        T("Look at the plug and wiring of the $en first: that costs less than a new part.",
            "Kijk eerst naar de stekker en bedrading van $nl: dat kost minder dan een nieuw onderdeel."),
        listOf(PLUG, T("The $en itself", nl.replaceFirstChar { it.uppercase() } + " zelf")) + more + COMPUTER, electrical = true)

    /** Another computer isn't heard. */
    private fun silent(en: String, nl: String) = Family(
        T("Check the battery voltage first: computers drop off the network when it is low.",
            "Controleer eerst de accuspanning: bij een lage spanning vallen computers van het netwerk."),
        listOf(T("A weak battery or a bad earth", "Een zwakke accu of een slechte massa"),
            T("The network wiring or a plug", "De netwerkbedrading of een stekker"),
            T("The $en", nl.replaceFirstChar { it.uppercase() })), electrical = true)

    private val MISFIRE = Family(
        T("How old are the spark plugs? If the engine light flashes, ease off: unburnt fuel ruins the catalytic converter.",
            "Hoe oud zijn de bougies? Knippert het motorlampje, neem dan gas terug: onverbrande benzine sloopt de katalysator."),
        listOf(T("Worn spark plugs or an ignition coil", "Versleten bougies of een bobine"), AIR_LEAK,
            T("An injector, or too little fuel pressure", "Een injector, of te weinig benzinedruk"),
            T("Low compression, or a timing chain that has skipped", "Lage compressie, of een distributieketting die is versprongen")))
    private val ONE_CYLINDER = Family(
        T("Have that cylinder's coil swapped with its neighbour's: if the misfire moves along, it is the coil.",
            "Laat de bobine van die cilinder wisselen met die ernaast: verhuist de overslag mee, dan is het de bobine."),
        listOf(T("The spark plug or ignition coil of that cylinder", "De bougie of bobine van die cilinder"),
            T("Its injector or the injector's plug", "De injector of de stekker daarvan"),
            T("Low compression in that cylinder", "Lage compressie in die cilinder")))
    private val CATALYST = Family(
        T("Have misfires, the oxygen sensors and exhaust leaks ruled out first: the converter is the expensive part.",
            "Laat eerst overslagen, de lambdasondes en uitlaatlekken uitsluiten: de katalysator is het dure onderdeel."),
        listOf(T("A worn catalytic converter", "Een versleten katalysator"),
            T("An exhaust leak, or a tired rear oxygen sensor", "Een uitlaatlek, of een vermoeide achterste lambdasonde"),
            T("Damage from misfires or burning oil", "Schade door overslagen of olieverbruik")))
    private val COMPUTER_INSIDE = Family(
        T("Check the battery first: engine computers store odd codes after a low voltage.",
            "Controleer eerst de accu: motorcomputers slaan vreemde codes op na een lage spanning."),
        listOf(T("Low voltage, or a bad feed or earth of the engine computer", "Lage spanning, of een slechte voeding of massa van de motorcomputer"),
            T("The engine computer itself", "De motorcomputer zelf")), electrical = true)
    private val THROTTLE = part("throttle housing", "het gasklephuis",
        T("A throttle that sticks", "Een gasklep die blijft hangen"))
    private val BATTERY_SENSOR = part("sensor on the battery's minus pole", "de sensor op de minpool van de accu")
    private val IMMOBILISER = Family(
        T("Try your other key, and keep other keys and tags away from the ignition lock.",
            "Probeer je andere sleutel, en houd andere sleutels en tags weg bij het contactslot."),
        listOf(T("The key's chip isn't read", "De chip in de sleutel wordt niet gelezen"),
            T("The immobiliser or its wiring (a job for a dealer)", "De startonderbreker of zijn bedrading (werk voor de dealer)")))
    private val STABILITY = Family(
        T("Is the ABS or stability light on too? Then the fault is there, not in the engine.",
            "Brandt het ABS- of stabiliteitslampje ook? Dan zit de storing daar, niet in de motor."),
        listOf(T("The ABS / stability control, often a wheel speed sensor", "Het ABS / de stabiliteitsregeling, vaak een wielsensor"),
            T("The network wiring or a plug", "De netwerkbedrading of een stekker")), electrical = true)

    private val CODES: Map<String, Family> = buildMap {
        fun add(f: Family, vararg codes: String) = codes.forEach { put(it, f) }
        add(Family(
            T("Listen for hissing around the intake with the engine idling, and look at the hoses. Skip any advice about an air flow sensor: this engine has none.",
                "Luister of je bij stationair draaien gesis hoort bij de inlaat, en bekijk de slangen. Advies over een luchtmassameter kun je overslaan: deze motor heeft er geen."),
            listOf(AIR_LEAK, T("The fuel vapour valve staying open", "De klep van het brandstofdampsysteem die open blijft staan"),
                T("Too little fuel pressure, or a dirty injector", "Te weinig benzinedruk, of een vuile injector"), EXHAUST_LEAK,
                T("The front oxygen sensor, or the intake pressure or temperature sensor", "De voorste lambdasonde, of de inlaatdruk- of temperatuursensor"),
                T("Bad fuel", "Slechte benzine"))), "P0171")
        add(Family(
            T("Look at the coolant temperature on Car data once the engine is warm: a sensor that reads too cold makes it run rich.",
                "Kijk bij een warme motor naar de koelvloeistoftemperatuur bij Car data: een sensor die te koud meet maakt het mengsel rijk."),
            listOf(T("A leaking injector, or too much fuel pressure", "Een lekkende injector, of te veel benzinedruk"),
                T("The coolant or intake temperature sensor, or the intake pressure sensor", "De koelvloeistof- of inlaattemperatuursensor, of de inlaatdruksensor"),
                T("The front oxygen sensor", "De voorste lambdasonde"), T("Bad fuel", "Slechte benzine"))), "P0172")
        add(MISFIRE, "P0300")
        add(ONE_CYLINDER, "P0301", "P0302", "P0303", "P0304")
        add(CATALYST, "P0420", "P0421")
        add(part("valve timing oil valve", "de olieklep van de kleptiming"), "P0010")
        add(Family(
            T("Check the oil level first, and when the oil was last changed.", "Controleer eerst het oliepeil, en wanneer de olie voor het laatst is ververst."),
            listOf(T("Too little or old oil", "Te weinig of oude olie"), T("The valve timing oil valve sticking", "De olieklep van de kleptiming die blijft hangen"),
                T("A blocked oil passage", "Een verstopt oliekanaal"), T("The camshaft sprocket", "Het nokkenastandwiel"))), "P0011")
        add(part("intake pressure sensor", "de inlaatdruksensor"), "P0107", "P0108")
        add(part("intake pressure sensor", "de inlaatdruksensor", AIR_LEAK), "P0068", "P1238")
        add(part("intake air temperature sensor", "de inlaatluchttemperatuursensor"), "P0112", "P0113")
        add(part("coolant temperature sensor", "de koelvloeistoftemperatuursensor"), "P0117", "P0118")
        add(part("coolant temperature sensor", "de koelvloeistoftemperatuursensor",
            T("A thermostat that stays open", "Een thermostaat die open blijft staan")), "P0125")
        add(THROTTLE, "P0122", "P0123", "P0222", "P0223", "P0638", "P2100", "P2101", "P2135")
        add(part("throttle housing", "het gasklephuis", AIR_LEAK), "P0121", "P0221", "P061A")
        add(part("throttle motor relay", "het relais van de gasklepmotor"), "P0657", "P061F")
        add(part("accelerator pedal sensor", "de gaspedaalsensor"), "P2122", "P2123", "P2127", "P2128", "P2138", "P060D")
        add(part("front oxygen sensor", "de voorste lambdasonde"), "P0031", "P0032", "P0131", "P0132", "P0133")
        add(part("front oxygen sensor", "de voorste lambdasonde", EXHAUST_LEAK, AIR_LEAK,
            T("An injector, or the wrong fuel pressure", "Een injector, of verkeerde benzinedruk")), "P0134")
        add(part("rear oxygen sensor", "de achterste lambdasonde"), "P0037", "P0038", "P0137", "P0138", "P0140")
        add(part("front or rear oxygen sensor", "de voorste of achterste lambdasonde"), "P2252", "P2253")
        add(part("injector of that cylinder", "de injector van die cilinder"), "P0201", "P0202", "P0203", "P0204")
        add(part("knock sensor", "de klopsensor"), "P0327", "P0328")
        add(part("crankshaft sensor", "de krukassensor"), "P0335")
        add(part("camshaft sensor", "de nokkenassensor"), "P0340")
        add(part("fuel vapour valve", "de klep van het brandstofdampsysteem"), "P0443")
        add(Family(
            T("Look at the drive belt: squealing or slack means it slips.", "Kijk naar de V-snaar: piept hij of staat hij slap, dan slipt hij."),
            listOf(T("A worn or slack drive belt", "Een versleten of slappe V-snaar"), T("A worn battery", "Een versleten accu"),
                T("A plug or wire of the alternator", "Een stekker of draad van de dynamo"), T("The alternator", "De dynamo"))), "P0620")
        add(part("alternator", "de dynamo"), "P0622")
        add(BATTERY_SENSOR, "P0515", "P1608")
        add(Family(
            T("Have the battery tested. With Stop & Go it has to be an EFB or AGM battery.", "Laat de accu testen. Met Stop & Go moet het een EFB- of AGM-accu zijn."),
            listOf(T("A worn battery", "Een versleten accu"), PLUG, T("The battery sensor", "De accusensor"), COMPUTER), electrical = true), "P1609")
        add(Family(
            T("Was the battery flat or disconnected? Then it may be a one-off. If it returns: the fuse and the constant feed of the engine computer.",
                "Is de accu leeg of losgekoppeld geweest? Dan kan het eenmalig zijn. Komt hij terug: de zekering en de vaste voeding van de motorcomputer."),
            listOf(T("A battery that was flat or disconnected", "Een accu die leeg of losgekoppeld was"),
                T("The fuse or wire of the constant feed", "De zekering of draad van de vaste voeding"), COMPUTER), electrical = true), "P1603")
        add(STABILITY, "P0500", "P1231", "P1240", "U0121", "U0415")
        add(IMMOBILISER, "P0513", "U0167")
        add(COMPUTER_INSIDE, "P0602", "P0604", "P0606", "P060B", "P061C", "P062F", "P0630", "P0642", "P1242", "P1243")
        add(part("ignition switch", "het contactslot"), "P2530")
        add(silent("engine computer or another one on the network", "de motorcomputer of een andere op het netwerk"), "U0001")
        add(silent("power steering computer", "de computer van de stuurbekrachtiging"), "U0131")
        add(silent("body computer", "de carrosseriecomputer"), "U0141")
        add(silent("Stop & Go computer", "de Stop & Go-computer"), "U1004")
    }

    /** Codes this engine never stores, but whose general pages are about what the app itself noticed ([CarTrends], the battery). */
    const val THERMOSTAT = "P0128"
    const val HOT = "P0217"
    const val BATTERY = "P0562"
    private val TOPICS = mapOf(
        THERMOSTAT to Family(
            T("On a cold morning, feel the thick radiator hose after five minutes of driving: warm that early means the thermostat stays open.",
                "Voel op een koude ochtend na vijf minuten rijden aan de dikke radiateurslang: al warm betekent dat de thermostaat open blijft staan."),
            listOf(T("A thermostat that stays open", "Een thermostaat die open blijft staan"),
                T("The coolant temperature sensor", "De koelvloeistoftemperatuursensor"), T("Shorter trips or colder weather than before", "Kortere ritten of kouder weer dan eerst"))),
        HOT to Family(
            T("Check the coolant level with a cold engine. Never open the cap while it is hot.",
                "Controleer het koelvloeistofniveau bij een koude motor. Open de dop nooit als hij heet is."),
            listOf(T("Too little coolant, so a leak", "Te weinig koelvloeistof, dus een lek"), T("The radiator fan or its relay", "De radiateurventilator of zijn relais"),
                T("A thermostat that no longer opens fully", "Een thermostaat die niet meer helemaal opent"), T("A blocked radiator or a worn water pump", "Een verstopte radiateur of een versleten waterpomp"))),
        BATTERY to Family(
            T("Have the battery tested (most garages do it for free). With Stop & Go it has to be an EFB or AGM battery.",
                "Laat de accu testen (vaak gratis bij een garage). Met Stop & Go moet het een EFB- of AGM-accu zijn."),
            listOf(T("A battery at the end of its life", "Een accu aan het eind van zijn leven"), T("Short trips that never fill it up", "Korte ritten waarin hij nooit vol raakt"),
                T("Something that keeps drawing power when parked (the adapter does, a little)", "Iets dat stroom blijft trekken als hij staat (de adapter doet dat ook, een beetje)"),
                T("The belt or alternator", "De V-snaar of dynamo"))),
    )

    /** Null: not on the workshop manual's list for this engine, so more likely a garbled answer. */
    fun of(topic: String, dutch: Boolean): Help? = (CODES[topic] ?: TOPICS[topic])?.let { f ->
        fun T.say() = if (dutch) nl else en
        Help(f.first.say(), f.causes.map { it.say() })
    }

    /** What several things say together that none of them says alone. [topics]: codes, and what the trends would become. */
    fun together(topics: Collection<String>, dutch: Boolean): List<String> {
        val misfire = topics.any { it.startsWith("P030") }
        val lean = "P0171" in topics
        val catalyst = "P0420" in topics || "P0421" in topics
        val out = ArrayList<T>()
        if (misfire && lean) out += T("Uneven running and a lean mixture point the same way: an air leak or too little fuel, rather than the spark plugs.",
            "Onrustig lopen en een arm mengsel wijzen dezelfde kant op: een luchtlek of te weinig benzine, eerder dan de bougies.")
        if (catalyst && misfire) out += T("Have the misfires fixed first: unburnt fuel damages the catalytic converter, and its own fault may go away with them.",
            "Laat eerst de overslagen verhelpen: onverbrande benzine beschadigt de katalysator, en zijn eigen storing kan daarmee verdwijnen.")
        else if (catalyst && (lean || "P0172" in topics || topics.any { it.startsWith("P013") || it.startsWith("P014") }))
            out += T("Have the mixture and oxygen sensors sorted first: the car's catalyst test depends on them.",
                "Laat eerst het mengsel en de lambdasondes nakijken: de katalysatortest van de auto hangt daarvan af.")
        if (topics.distinct().count { CODES[it]?.electrical == true } >= 3)
            out += T("Several electrical faults at once usually share one cause: a weak battery, a bad earth or one plug. Check those before buying parts.",
                "Meerdere elektrische storingen tegelijk hebben meestal één oorzaak: een zwakke accu, een slechte massa of één stekker. Controleer die voor je onderdelen koopt.")
        if (BATTERY in topics && ("P0620" in topics || "P0622" in topics))
            out += T("A weak battery and low charging go together: have the belt and alternator checked before buying a battery.",
                "Een zwakke accu en slecht laden horen bij elkaar: laat de V-snaar en dynamo nakijken voor je een accu koopt.")
        return out.map { if (dutch) it.nl else it.en }
    }
}
