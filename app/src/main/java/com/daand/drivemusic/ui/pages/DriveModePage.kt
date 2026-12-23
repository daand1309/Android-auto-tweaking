package com.daand.drivemusic.ui.pages

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import com.daand.drivemusic.*

/** Drive Mode settings: opening, the road map and its layers, map downloads. */
@SuppressLint("UseSwitchCompatOrMaterialCode", "SetTextI18n")
class DriveModePage(host: PageHost) : SettingsPage(host) {

    override fun render() {
        pageHeader()
        button("Open Drive Mode now", accent = true) { ctx.startActivity(Intent(ctx, DriveModeActivity::class.java)) }
        for ((label, leiden) in listOf((if (prefs.greetingDutch) "Demorit door Noordwijk" else "Demo drive through Noordwijk") to false,
                (if (prefs.greetingDutch) "Demorit door Leiden" else "Demo drive through Leiden") to true)) button(label) {
            if (com.daand.drivemusic.roads.RoadPackStore.installed(ctx) == null)
                host.toast(if (prefs.greetingDutch) "Download eerst de wegenkaart (hieronder), dan rijdt de demo over echte wegen."
                      else "Download the road map first (below): the demo drives on real roads.")
            ctx.startActivity(Intent(ctx, DriveModeActivity::class.java).putExtra(DriveModeActivity.EXTRA_DEMO, true)
                .putExtra(DriveModeActivity.EXTRA_DEMO_LEIDEN, leiden))
        }
        text(if (prefs.greetingDutch) "Een nagemaakte ASX rijdt een rondje van 4,7 km door Noordwijk (zes rotondes, ongeveer 8 minuten) of 12 km door Leiden-Noord en Oegstgeest (drukke kruispunten en een stuk A44, ongeveer 17 minuten): Drive Mode laat zien wat het tijdens het rijden doet. Niets ervan wordt bewaard of geleerd."
             else "A mock ASX drives a 4.7 km loop through Noordwijk (six roundabouts, about 8 minutes) or 12 km through the north of Leiden and Oegstgeest (busy junctions and a stretch of A44, about 17 minutes): Drive Mode shows what it does on a drive. Nothing from it is kept or learned.")

        header("When it opens")
        switch("Open automatically when the car connects", prefs.autoOpenDriveMode) { prefs.autoOpenDriveMode = it; host.refresh() }
        if (prefs.autoOpenDriveMode && CompanionLink.supported(ctx)) {
            // The key to opening while the phone is in use (Android's companion-device exception).
            val names = CompanionLink.linkedNames(ctx)
            if (names.isEmpty()) {
                warnCard("While you're using the phone, Android only shows a banner to tap. Link your OBD adapter (or the " +
                    "screen in the car) once and Drive Mode opens by itself every time.", action = "Link") { host.carPage.linkCompanion() }
            } else statRow("Opens by itself", "yes - linked to " + names.joinToString())
        }
        if (prefs.autoOpenDriveMode) {
            text("The adapter or Android Auto connecting is enough - whichever comes first opens it once. " +
                "It takes the whole screen when the phone is locked or the screen is off; if you're using the " +
                "phone at that moment, Android shows a banner and Drive Mode opens by itself the moment the " +
                "screen goes off.")
            if (!host.setupPage.fullScreenAllowed()) {
                warnCard("Android won't let Drive Mode take the screen yet: full-screen notifications are off for Bijrijder.",
                    action = "Allow it") { host.setupPage.openFullScreenSetting() }
            }
        }

        header("Sounds")
        switch("Chime when a door opens", prefs.doorChime) { prefs.doorChime = it; if (it) DoorChime.play(ctx) }
        roadMapBlock()
    }

    private fun roadGpsAllowed() = ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    private fun askRoadGps() = ctx.requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), MainActivity.REQ_ROAD_GPS)

    /** "Real road around the car": the switch, the offline road map's status and its download button; then the 3D buildings. */
    private fun roadMapBlock() {
        val dutch = prefs.greetingDutch
        header(if (dutch) "Echte weg" else "Real road")
        switch(if (dutch) "Echte weg rond de auto" else "Real road around the car", prefs.realRoad) {
            prefs.realRoad = it
            // It needs the phone's precise location (GPS): ask now, not silently do nothing in the car.
            if (it && !roadGpsAllowed()) askRoadGps() else host.refresh()
        }
        if (prefs.realRoad && !roadGpsAllowed()) warnCard(
            if (dutch) "De echte weg heeft je precieze locatie nodig (alleen terwijl Drive Mode de weg toont, nooit opgeslagen)."
            else "The real road needs your precise location (only while Drive Mode shows the road, never stored).",
            action = if (dutch) "Toestaan" else "Allow") { askRoadGps() }
        mapPackRows(com.daand.drivemusic.roads.RoadPackStore, if (dutch) "Wegenkaart" else "Road map",
            if (dutch) "Download de wegenkaart" else "Download the road map", dutch)
        if (com.daand.drivemusic.roads.RoadPackStore.installed(ctx) == null) return
        text(if (dutch) "Maximumsnelheid, rijstroken en wegbreedte uit OpenStreetMap, en waar die ontbreken die van Rijkswaterstaat (de breedte gemeten uit de BGT). De kaart wordt elke maand ververst."
             else "Speed limits, lanes and road widths from OpenStreetMap, and where it has none, Rijkswaterstaat's (widths measured from the BGT). The map is refreshed monthly.")
        switch(if (dutch) "Verkeerslichten op de weg vooruit" else "Traffic lights on the road ahead", prefs.trafficLights) { prefs.trafficLights = it; host.refresh() }
        if (prefs.trafficLights) {
            mapPackRows(com.daand.drivemusic.roads.SignalPackStore, if (dutch) "Verkeerslichtenkaart" else "Traffic-lights map",
                if (dutch) "Download de verkeerslichtenkaart" else "Download the traffic-lights map", dutch)
            text(if (dutch) "Waar de verkeerslichten staan, uit OpenStreetMap: een stopstreep op de weg, de paal ernaast en hoe ver het volgende licht is. " +
                    "Of het rood of groen is, is niet openbaar - die gegevens krijgen alleen erkende dienstverleners."
                 else "Where the traffic lights stand, from OpenStreetMap: a stop line on the road, the pole beside it and how far the next one is. " +
                    "Whether it is red or green is not public - only certified service providers get that data.")
        }
        switch(if (dutch) "Wegmarkering" else "Road markings", prefs.roadMarkings) { prefs.roadMarkings = it; host.refresh() }
        if (prefs.roadMarkings) {
            mapPackRows(com.daand.drivemusic.roads.MarkingPackStore, if (dutch) "Markeringskaart" else "Road-markings map",
                if (dutch) "Download de markeringskaart" else "Download the road-markings map", dutch)
            text(if (dutch) "Uit OpenStreetMap: pijlen in de rijstroken voor kruisingen, rode fietsstroken, busstroken, vluchtstroken, " +
                    "zebrapaden en haaientanden (ook bij elke rotonde). Alleen waar de kaart ze kent - doorgetrokken of gestreepte lijnen staan er niet in."
                 else "From OpenStreetMap: arrows in the lanes before junctions, red cycle lanes, bus lanes, hard shoulders, " +
                    "zebra crossings and shark's teeth (also at every roundabout). Only where the map knows them - solid or dashed lines aren't in it.")
        }
        if (prefs.rustScene) {
            switch(if (dutch) "Wegen zoals ze echt liggen" else "Roads as they really are", prefs.roadSurfaces) { prefs.roadSurfaces = it; host.refresh() }
            if (prefs.roadSurfaces) {
                mapPackRows(com.daand.drivemusic.roads.SurfacePackStore, if (dutch) "Wegvlakkenkaart" else "Road surfaces map",
                    if (dutch) "Download de wegvlakkenkaart" else "Download the road surfaces map", dutch)
                text(if (dutch) "De echte omtrek van elke weg, stoep, parkeerplaats en verkeersheuvel, uit de Basisregistratie Grootschalige Topografie (BGT, Kadaster). " +
                        "Een grote kaart: hij komt vanzelf via wifi. Zonder die kaart worden de wegen op hun breedte getekend."
                     else "The real outline of every road, pavement, parking bay and traffic island, from the Dutch large-scale base map (BGT, Kadaster). " +
                        "A big map: it comes by itself on Wi-Fi. Without it the roads are drawn by their width.")
            }
        }
        switch(if (dutch) "Fietspaden" else "Cycle paths", prefs.cyclePaths) { prefs.cyclePaths = it; host.refresh() }
        if (prefs.cyclePaths) {
            mapPackRows(com.daand.drivemusic.roads.CyclePackStore, if (dutch) "Fietspadenkaart" else "Cycle-path map",
                if (dutch) "Download de fietspadenkaart" else "Download the cycle-path map", dutch)
            text(if (dutch) "De vrijliggende fietspaden uit OpenStreetMap, roodbruin naast de weg (fietsstroken op de weg zelf horen bij de wegmarkering)."
                 else "Separate cycle paths from OpenStreetMap, red-brown beside the road (cycle lanes on the road itself are part of the road markings).")
        }
        switch(if (dutch) "Stoepen" else "Sidewalks", prefs.sidewalks) { prefs.sidewalks = it; host.refresh() }
        if (prefs.sidewalks) {
            mapPackRows(com.daand.drivemusic.roads.SidewalkPackStore, if (dutch) "Stoepenkaart" else "Sidewalk map",
                if (dutch) "Download de stoepenkaart" else "Download the sidewalk map", dutch)
            text(if (dutch) "De stoepen uit OpenStreetMap, als lichte stroken naast de weg."
                 else "Sidewalks from OpenStreetMap, as pale strips beside the road.")
        }
        switch(if (dutch) "Verkeersborden en gemeentegrenzen" else "Traffic signs and municipality borders", prefs.roadSigns) { prefs.roadSigns = it; host.refresh() }
        if (prefs.roadSigns) {
            mapPackRows(com.daand.drivemusic.roads.SignPackStore, if (dutch) "Verkeersbordenkaart" else "Traffic-signs map",
                if (dutch) "Download de verkeersbordenkaart" else "Download the traffic-signs map", dutch)
            text(if (dutch) "Borden naast de weg vooruit, uit de landelijke verkeersbordendatabase van de NDW: maximumsnelheid, voorrang, stop, " +
                    "eenrichtingsverkeer, parkeren en de plaatsnaamborden. Waar de weg een andere gemeente in gaat een blauw gemeentebord " +
                    "(grenzen van PDOK / Kadaster). Niet elk bord is even recent opgenomen. Gegevens: NDW en PDOK / Kadaster, CC-BY 4.0."
                 else "Signs beside the road ahead, from NDW's national traffic-sign database: speed limits, priority, give way, stop, " +
                    "no entry, parking and the place-name signs. Where the road enters another municipality, a blue municipality sign " +
                    "(borders from PDOK / Kadaster). Not every sign was recorded equally recently. Data: NDW and PDOK / Kadaster, CC-BY 4.0.")
        }
        switch(if (dutch) "Files op de weg vooruit" else "Traffic jams on the road ahead", prefs.trafficJams) { prefs.trafficJams = it; host.refresh() }
        if (prefs.trafficJams) text(if (dutch) "Live van de NDW (de Nationale Databank Wegverkeersgegevens), elke 2 minuten: hoe ver de file is en hoeveel vertraging, en de weg rood waar hij staat. " +
                "De hele landelijke lijst wordt opgehaald, je positie wordt niet verstuurd. Ongeveer 10 MB per uur rijden."
             else "Live from NDW (the Dutch national road data office), every 2 minutes: how far the jam is and the delay, and the road red where it stands. " +
                "The whole country's list is fetched, your position is never sent. About 10 MB per hour of driving.")
        switch(if (dutch) "Parkeerplaatsen en vrije plekken" else "Car parks and garage spaces", prefs.parking) { prefs.parking = it; host.refresh() }
        if (prefs.parking) {
            mapPackRows(com.daand.drivemusic.roads.ParkingPackStore, if (dutch) "Parkeerkaart" else "Car parks map",
                if (dutch) "Download de parkeerkaart" else "Download the car parks map", dutch)
            mapPackRows(com.daand.drivemusic.roads.GaragePackStore, if (dutch) "Garagelijst" else "Garages list",
                if (dutch) "Download de garagelijst" else "Download the garages list", dutch)
            text(if (dutch) "Parkeerterreinen uit OpenStreetMap op de grond rond de auto. Rij je bij een garage of P+R die zijn vrije plekken " +
                    "deelt (open data van de RDW), dan zie je hoeveel er vrij zijn. Alleen de garages in de buurt worden gevraagd, " +
                    "dus de RDW ziet in welke plaats je bent; verder wordt niets verstuurd."
                 else "Car parks from OpenStreetMap on the ground round the car. Near a garage or P+R that shares its free spaces " +
                    "(the RDW's open data) you see how many are free. Only the garages near you are asked, so the RDW can tell " +
                    "which town you are in; nothing else is sent.")
        }
        switch(if (dutch) "Water en groen" else "Water and green areas", prefs.landAreas) { prefs.landAreas = it; host.refresh() }
        if (prefs.landAreas) {
            mapPackRows(com.daand.drivemusic.roads.LandPackStore, if (dutch) "Water- en groenkaart" else "Water and green map",
                if (dutch) "Download de water- en groenkaart" else "Download the water and green map", dutch)
            text(if (dutch) "Water, parken, weilanden en bossen uit OpenStreetMap plat op de grond rond de auto, onder de weg."
                 else "Water, parks, meadows and woods from OpenStreetMap, flat on the ground round the car, under the road.")
        }
        switch(if (dutch) "Bomen langs de weg" else "Trees along the road", prefs.trees) { prefs.trees = it; host.refresh() }
        if (prefs.trees) {
            mapPackRows(com.daand.drivemusic.roads.TreePackStore, if (dutch) "Bomenkaart" else "Tree map",
                if (dutch) "Download de bomenkaart" else "Download the tree map", dutch)
            text(if (dutch) "Bomen en bomenrijen uit OpenStreetMap, rechtop naast de weg getekend."
                 else "Trees and tree rows from OpenStreetMap, drawn upright beside the road.")
        }
        switch(if (dutch) "Winkels en plekken" else "Shops and places", prefs.places) { prefs.places = it; host.refresh() }
        if (prefs.places) {
            mapPackRows(com.daand.drivemusic.roads.PlacePackStore, if (dutch) "Plekkenkaart" else "Places map",
                if (dutch) "Download de plekkenkaart" else "Download the places map", dutch)
            text(if (dutch) "Winkels, tankstations, laadpunten, eten en apotheken uit OpenStreetMap, als klein bordje naast de weg."
                 else "Shops, fuel, charging points, food and pharmacies from OpenStreetMap, as small labels beside the road.")
        }
        traceRows(dutch)
        switch(if (dutch) "Leer mijn vaste routes" else "Learn my usual routes", prefs.learnRoutes) { prefs.learnRoutes = it; host.refresh() }
        if (prefs.learnRoutes) {
            val learned = com.daand.drivemusic.roads.RouteMemory.get(ctx).size
            text(if (dutch) "Drive Mode onthoudt welke kant je op gaat bij kruisingen en rotondes, en tekent de weg vooruit daarna zo. " +
                    "Je richtingaanwijzer gaat altijd voor. Alleen op deze telefoon."
                 else "Drive Mode remembers which way you go at junctions and roundabouts, and draws the road ahead that way next time. " +
                    "Your indicator always comes first. Kept on this phone only.")
            if (learned > 0) {
                statRow(if (dutch) "Geleerd" else "Learned", if (dutch) "$learned kruisingen" else "$learned junctions")
                button(if (dutch) "Vergeet geleerde routes" else "Forget learned routes", danger = true) {
                    AlertDialog.Builder(ctx).setTitle(if (dutch) "Alles vergeten?" else "Forget everything?")
                        .setMessage(if (dutch) "Drive Mode begint opnieuw met leren." else "Drive Mode starts learning again from scratch.")
                        .setPositiveButton(if (dutch) "Vergeten" else "Forget") { _, _ -> com.daand.drivemusic.roads.RouteMemory.get(ctx).clear(); host.refresh() }
                        .setNegativeButton(if (dutch) "Bewaren" else "Keep", null).show()
                }
            }
        }
        switch(if (dutch) "3D-gebouwen langs de weg" else "3D buildings along the road", prefs.buildings3d) { prefs.buildings3d = it }
        mapPackRows(com.daand.drivemusic.roads.BuildingPackStore, if (dutch) "Gebouwenkaart" else "Buildings map",
            if (dutch) "Download de gebouwenkaart" else "Download the buildings map", dutch)
        text(if (dutch) "Gebouwen uit OpenStreetMap, met hun hoogte waar die bekend is. De kaart is groter dan de wegenkaart: download hem via wifi."
             else "Buildings from OpenStreetMap, with their height where it is known. The map is bigger than the road map: download it on Wi-Fi.")
        if (RustEngine.version != null) {
            switch(if (dutch) "Nieuwe tekenmotor" else "New drawing engine", prefs.rustScene) { prefs.rustScene = it }
            text(if (dutch) "Tekent de wereld in Drive Mode, met schaduwen, verlichte ramen en sterren. Uit = zoals het was, mocht er iets niet kloppen of de telefoon warm worden. Telt vanaf de volgende keer dat Drive Mode opent."
                 else "Draws the world in Drive Mode, with shadows, lit windows and stars. Off = as it was, should something look wrong or the phone get warm. Counts from the next time Drive Mode opens.")
        }
    }

    /**
     * "Record my drives' GPS" (owner's wish, 19 Dec 2026): to replay the road on what the phone really did. Positions
     * stay on this phone, off until switched on; shared only with the button below, without the first and last 200 m.
     */
    private fun traceRows(dutch: Boolean) {
        switch(if (dutch) "Neem mijn ritten op (GPS)" else "Record my drives (GPS)", prefs.recordTraces) { prefs.recordTraces = it; host.refresh() }
        text(if (dutch) "Bewaart per rit de GPS-punten en de snelheid op deze telefoon, om de weg erop na te kunnen spelen en te verbeteren. " +
                "Staat standaard uit, wordt niet gelogd of verstuurd, en alleen als je zelf op Deel tikt, zonder de eerste en laatste 200 m (thuis, werk)."
             else "Keeps each drive's GPS points and speed on this phone, so the road can be replayed on what really happened and improved. " +
                "Off by default, never logged or sent - only when you tap Share, without the first and last 200 m (home, work).")
        val n = com.daand.drivemusic.drive.TraceRecorder.files(ctx).size
        if (n > 0) {
            statRow(if (dutch) "Opgeslagen" else "Saved", if (dutch) "$n ritten" else if (n == 1) "1 drive" else "$n drives")
            button(if (dutch) "Deel laatste rit" else "Share last drive") {
                Thread({
                    val f = com.daand.drivemusic.quietly("sharing a drive") { com.daand.drivemusic.drive.TraceRecorder.exportLast(ctx) }
                    (ctx as? android.app.Activity)?.runOnUiThread {
                        if (f == null) android.widget.Toast.makeText(ctx, if (dutch) "Geen rit lang genoeg om te delen" else "No drive long enough to share", android.widget.Toast.LENGTH_LONG).show()
                        else {
                            val uri = androidx.core.content.FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", f)
                            ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                                .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), if (dutch) "Deel rit" else "Share drive"))
                        }
                    }
                }, "trace-share").start()
            }
            button(if (dutch) "Verwijder opgeslagen ritten" else "Delete saved drives", danger = true) {
                com.daand.drivemusic.drive.TraceRecorder.clear(ctx); host.refresh()
            }
        }
    }

    /** A map pack's status row and download button ([store]: the road map or the buildings map). */
    private fun mapPackRows(store: com.daand.drivemusic.roads.MapPackStore<*>, title: String, downloadLabel: String, dutch: Boolean) {
        val st = store.status(ctx)
        val have = store.installed(ctx)
        // A download reports progress from its own thread; redraw this page while it is showing.
        store.onChange = { ctx.runOnUiThread { if (!ctx.isDestroyed && host.page == Page.DRIVE_MODE) host.refresh() } }
        val value = when (st) {
            is com.daand.drivemusic.roads.MapPackStore.Status.None -> if (dutch) "Nog niet gedownload" else "Not downloaded yet"
            is com.daand.drivemusic.roads.MapPackStore.Status.Downloading -> (if (dutch) "Downloaden " else "Downloading ") + st.percent + "%"
            is com.daand.drivemusic.roads.MapPackStore.Status.Ready -> roadMapSummary(st, dutch)
            is com.daand.drivemusic.roads.MapPackStore.Status.Failed -> when (st.why) {
                com.daand.drivemusic.roads.MapPackStore.Why.NEEDS_WIFI ->
                    if (dutch) "Wacht op wifi - tik nogmaals om mobiel internet te gebruiken" else "Waiting for Wi-Fi - tap again to use mobile data"
                com.daand.drivemusic.roads.MapPackStore.Why.OFFLINE -> if (dutch) "Geen verbinding, probeer het later" else "No connection, try again later"
                com.daand.drivemusic.roads.MapPackStore.Why.NO_SPACE -> if (dutch) "Te weinig opslagruimte" else "Not enough free storage"
                com.daand.drivemusic.roads.MapPackStore.Why.NOT_PUBLISHED -> if (dutch) "De kaart is nog niet gepubliceerd" else "The map is not published yet"
                com.daand.drivemusic.roads.MapPackStore.Why.BAD_CHECKSUM -> if (dutch) "Download beschadigd, probeer opnieuw" else "Download damaged, try again"
                else -> if (dutch) "Downloaden mislukt" else "Download failed"
            } + (if (have != null) "\n" + roadMapSummary(have, dutch) else "")
        }
        statRow(title, value)
        val busy = st is com.daand.drivemusic.roads.MapPackStore.Status.Downloading
        val label = when {
            busy -> if (dutch) "Bezig met downloaden..." else "Downloading..."
            have == null -> downloadLabel
            else -> if (dutch) "Zoek een nieuwere kaart" else "Check for a newer map"
        }
        button(label, accent = have == null && !busy, enabled = !busy) {
            store.download(ctx, allowMetered = st is com.daand.drivemusic.roads.MapPackStore.Status.Failed && st.needsUnmetered)
        }
    }

    private fun roadMapSummary(r: com.daand.drivemusic.roads.MapPackStore.Status.Ready, dutch: Boolean): String {
        val months = java.text.DateFormatSymbols(java.util.Locale(if (dutch) "nl" else "en")).shortMonths
        val m = (r.buildDate / 100 % 100 - 1).coerceIn(0, 11)
        val size = if (r.sizeBytes < 1_048_576L) "${maxOf(1L, Math.round(r.sizeBytes / 1024.0))} KB" else "${Math.round(r.sizeBytes / 1_048_576.0)} MB"
        return (if (dutch) "Nederland" else "Netherlands") + ", $size, ${r.buildDate % 100} ${months[m]}"
    }
}
