package com.daand.drivemusic.roads

import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * What the road looks like around a matched car, in the CAR FRAME that Drive Mode draws in:
 * metres, the car at (0, 0) pointing "up", **x positive = the car's LEFT, y negative = AHEAD** (y positive
 * is behind). A road that curves left therefore has x increasing as y decreases. Pure and unit tested.
 *
 * - [Result.centre] is the road's centreline, ordered from 50 m behind to 150 m ahead (y decreasing). It
 *   follows the matched way, then at the end of a way carries on along the best-aligned connected way
 *   (the straightest continuation that a car may drive; dead ends and U-turns stop it).
 * - The car drives in the rightmost lane of its direction unless [LaneTracker] followed it into another
 *   ([Result.carOffsetM] to the right of the centreline), so the centreline is drawn that far to the car's left:
 *   the whole picture is shifted.
 * - [Result.sideRoads] are roads that branch off within 60 m ahead, 30 m of each, for drawing junctions.
 * - The attributes (lanes, width, ...) are those of the matched way; the polyline may run on into
 *   neighbouring ways with other widths.
 */
object RoadAhead {
    const val AHEAD_M = 150.0
    /** How far ahead the road is followed for planning (the gear advice); only [AHEAD_M] of it is drawn. */
    const val PLAN_AHEAD_M = 250.0
    const val BACK_M = 50.0
    const val SIDE_WITHIN_M = 60.0
    const val SIDE_LENGTH_M = 30.0
    /** Ways within this radius of the match are loaded: enough for the 150 m ahead and 50 m behind with margin. */
    private const val LOAD_RADIUS_M = 320.0
    /**
     * Every mapped road this close to the car is drawn ([Result.network]), not only the route and the side roads at the
     * next junctions (owner, 9 Dec: "render 300 m around the car, so the road is always available"): the road the car
     * really takes is on screen already when the prediction guessed another.
     */
    const val NETWORK_M = 300.0
    /** At most this many points of it (a dense town centre), nearest roads first. */
    private const val MAX_NETWORK_PTS = 6000
    private const val MAX_TURN_DEG = 100.0
    private const val MAX_SIDE_ROADS = 8
    private const val MAX_HOPS = 40
    // Route prediction at junctions (see Net.decide): scores are degrees of turn plus these.
    /** Staying on the same way is a little more likely than leaving it at the same angle. */
    private const val STAY_BONUS = 8.0
    /** Per class step down (primary -> secondary -> ...): drivers keep to the bigger road. */
    private const val CLASS_STEP_PENALTY = 6.0
    /** Into a service road (car parks, estates) or onto a slip road only when nothing else goes on (or indicated). */
    private const val SERVICE_PENALTY = 30.0
    private const val LINK_PENALTY = 25.0
    /** The indicator wins at the first junction with a road off to that side, 3..70 m ahead. */
    private const val HINT_BONUS = 800.0
    /** A turn already starting (the phone's gyroscope) at a junction within [TURN_WITHIN_M]: next only to the indicator. */
    private const val TURN_BONUS = 600.0
    private const val TURN_WITHIN_M = 20.0
    /**
     * Times the share of the owner's past passes ([RouteMemory]) that went this way: a way out taken about two
     * times in three beats a straight on taken the rest of the time.
     */
    private const val LEARN_BONUS = 300.0
    /** Braking or slowing clearly towards a junction within [SLOW_WITHIN_M]: worth this many degrees for a turn off. */
    private const val SLOW_BONUS = 35.0
    private const val SLOW_WITHIN_M = 50.0
    private const val HINT_FROM_M = 3.0
    private const val HINT_WITHIN_M = 70.0
    /** A roundabout's exits are looked for up to one lap of this length. */
    private const val RING_MAX_M = 400.0
    /** Roundabouts on the road ahead are drawn whole (ways within this of the car). */
    private const val RING_DRAW_M = 200.0

    /** A point in the car frame (metres). */
    data class Pt(val x: Float, val y: Float)

    class SideRoad(
        val roadClass: Int,
        val widthM: Float,
        val oneway: Boolean,
        /** Starts at the junction, in the car frame. */
        val points: List<Pt>,
        /** How far ahead of the car the junction is, metres. */
        val aheadM: Float,
    )

    /** A building round the car: its outline (car frame, metres, x y pairs, not closed) and its height. */
    class Footprint(val pts: FloatArray, val heightM: Float)

    /**
     * A traffic light on the road ahead: the point on the road's centreline level with it ([x], [y], car frame),
     * the road's direction there ([dx], [dy], a unit vector in the car frame), how far along the road it is
     * ([aheadM], a little negative just after passing it) and its [kind] ([TrafficSignal.JUNCTION] / CROSSING).
     */
    class Signal(val x: Float, val y: Float, val dx: Float, val dy: Float, val aheadM: Float, val kind: Int)

    /**
     * A road sign by the road ahead ([RoadSign]): where it is on the road (car frame, metres), the road's direction
     * there, how far ahead along it, and what it says ([RoadSign.code], an A1's km/h, a place's name).
     */
    class Sign(val x: Float, val y: Float, val dx: Float, val dy: Float, val aheadM: Float, val code: Int, val value: Int, val text: String?)

    /** Signs at most this far ahead along the road. */
    const val SIGNS_AHEAD_M = 150.0
    /** A sign this far beyond the road's edge stands by something else (a cycle path, a side road's approach). */
    private const val SIGN_OFF_ROAD_M = 7.0
    /**
     * A sign facing more than this away from the car's way is for the other direction (or a crossing road). NDW gives
     * most signs only a compass quarter (0 / 90 / 180 / 270), so up to 45 degrees off is the right one.
     */
    private const val SIGN_FACING_DEG = 60.0
    /** The same sign again within this distance along the road (both sides of the road, a repeat) is shown once. */
    private const val SIGN_REPEAT_M = 20.0
    private const val MAX_SIGNS = 8

    /** Lights at most this far ahead along the road (the road ahead is [AHEAD_M]: the picture ends there). */
    const val SIGNALS_AHEAD_M = 150.0
    /** Lights within this much of one another along the road are one junction: only the first is kept. */
    const val SIGNAL_GROUP_M = 25.0
    /** A light this far beyond the road's edge is on something else (a side road's approach, a cycle path). */
    private const val SIGNAL_OFF_ROAD_M = 3.0
    /** A light that faces more than this away from the car's way is for the other direction. */
    private const val SIGNAL_FACING_DEG = 60.0
    private const val MAX_SIGNALS = 4
    /** A light this near a junction point (along the road) is mapped on the junction itself. */
    private const val ON_JUNCTION_M = 3.0
    /** Its stop line: this far before the edge of the widest road at the junction, 4..12 m before its middle. */
    private const val STOP_BEFORE_M = 2.0
    private const val STOP_BACK_MIN_M = 4.0
    private const val STOP_BACK_MAX_M = 12.0

    /** Level with a corner of the road, or with its end: a hair's breadth doesn't decide which piece a thing stands by. */
    private const val ROUNDING = 1e-6

    /** Buildings this far round the car are looked up (the drawing fades out well before). */
    const val BUILDINGS_RADIUS_M = 190.0
    const val MAX_BUILDINGS = 220
    /** Car parks (the car parks map) this near are drawn on the ground; at most [MAX_PARKING]. */
    const val PARKING_RADIUS_M = 250.0
    const val MAX_PARKING = 80
    /** Water, green areas and woods this near are drawn on the ground; at most [MAX_LAND] pieces in all. */
    const val LAND_RADIUS_M = 200.0
    const val MAX_LAND = 150
    /** Trees (the tree map) this near are drawn, at most [MAX_TREES] (the nearest), none within [TREE_CLEAR_M] of the car. */
    const val TREES_M = 80.0      // was 120 m / 300: crowns cost the most per frame of all the layers (bench, 10 Dec)
    const val MAX_TREES = 100
    const val TREE_CLEAR_M = 6.0
    /** Places (the places map) this near are drawn as labels, at most [MAX_PLACES] (the nearest), none within [PLACE_CLEAR_M] of the car. */
    const val PLACES_M = 150.0
    const val MAX_PLACES = 40
    const val PLACE_CLEAR_M = 7.0

    /** A named place round the car: where it is (car frame, metres), its [Place] category and its name. */
    class Spot(val x: Float, val y: Float, val category: Int, val name: String)

    class Result(
        /** Centreline, rear to front. */
        val centre: List<Pt>,
        /** Index in [centre] of the point level with the car (y = 0). */
        val carIndex: Int,
        val roadClass: Int,
        val link: Boolean,
        val roundabout: Boolean,
        val bridge: Boolean,
        val tunnel: Boolean,
        val oneway: Boolean,
        /** Lanes in both directions (one-way: in the carriageway). */
        val lanesTotal: Int,
        /** Lanes in the car's direction. */
        val lanesPerDirection: Int,
        val laneWidthM: Float,
        /** The whole road surface, both directions (one-way: the carriageway). */
        val widthM: Float,
        /** The car's lane centre is this far to the right of the centreline (the whole drawing is shifted by it). */
        val carOffsetM: Float,
        val maxSpeedKmh: Int,
        /** The heading the frame was rotated to, degrees clockwise from north. */
        val headingDeg: Double,
        val sideRoads: List<SideRoad>,
        /** The buildings round the car, nearest first (empty without a buildings map). */
        val buildings: List<Footprint> = emptyList(),
        /**
         * Where the picture's frame is anchored (the fix snapped onto the road), degrees: only to hand one picture
         * over to the next smoothly ([com.daand.drivemusic.drive.MapRoad.carry]). Memory only, never logged or kept.
         */
        val originLat: Double = Double.NaN,
        val originLon: Double = Double.NaN,
        /** The traffic lights on the road ahead, nearest first (empty without a traffic-lights map). */
        val signals: List<Signal> = emptyList(),
        /** The roundabouts on the road ahead, whole (the road itself only runs round to the predicted exit). */
        val rings: List<Ring> = emptyList(),
        /** The first junction on the road ahead (to see which way the car goes there: [RouteMemory]). Memory only. */
        val nextJunction: NextJunction? = null,
        /** What is coming on the road ahead (up to [PLAN_AHEAD_M]): slower limits, bends, a roundabout, lights. */
        val coming: RoadEvents.Coming = RoadEvents.Coming.NONE,
        /** Every mapped road within [NETWORK_M] (car frame, pieces of ways, with their widths), the route's included. */
        val network: List<Ring> = emptyList(),
        /** Car park areas round the car (car frame, metres, x y pairs, not closed), nearest first. */
        val parking: List<FloatArray> = emptyList(),
        /** Water, green areas and woods round the car (car frame, metres), nearest first; none without the land map. */
        val land: LandAround = LandAround.NONE,
        /** Road markings round the car (lane arrows, cycle / bus lanes, shoulders, zebras, shark's teeth); none when off. */
        val marks: MarksAround = MarksAround.NONE,
        /** The street the car is on (road pack v3: its name, else its road number), null when the map has none. */
        val streetName: String? = null,
        /** The car sits this far left of the rightmost lane's middle (a lane change on a multi-lane road), metres. */
        val laneLeftM: Float = 0f,
        /** Road signs by the road ahead, nearest first (empty without a traffic-signs map). */
        val signs: List<Sign> = emptyList(),
        /** Trees round the car (car frame, metres, x y pairs): the nearest [MAX_TREES] within [TREES_M], none within
         *  [TREE_CLEAR_M] of the car, sorted far to near (the drawing order). Empty without the tree map. */
        val trees: FloatArray = NO_TREES,
        /** Places round the car (shops, fuel, ...): the nearest [MAX_PLACES] within [PLACES_M], none within [PLACE_CLEAR_M]
         *  of the car, nearest first. Empty without the places map. */
        val places: List<Spot> = emptyList(),
    )

    /** No trees (shared, never written). */
    val NO_TREES = FloatArray(0)

    /** A junction point (1e-6 deg), how far ahead it is and the heading the road arrives at it with. */
    class NextJunction(val latE6: Int, val lonE6: Int, val aheadM: Float, val inDeg: Double)

    /** A way out of a junction: its direction (12 m on, as the prediction measures it) and its first 60 m (east, north metres of the junction). */
    class Branch(val bearingDeg: Double, val pts: List<Pair<Double, Double>>)

    /** The ways out of the junction at ([latE6], [lonE6]): every road that meets there, both ways along it. */
    fun branchesAt(source: RoadSource, latE6: Int, lonE6: Int): List<Branch> {
        val lat = latE6 / 1e6; val lon = lonE6 / 1e6
        val net = Net(source.waysNear(lat, lon, 80.0), LocalFrame(lat, lon))
        val out = ArrayList<Branch>()
        for (r in net.refsAt(key(latE6, lonE6))) for (d in intArrayOf(1, -1)) {
            if ((r.vertex + d) !in 0 until net.ways[r.way].size) continue
            val near = net.piece(r.way, r.vertex, d, 12.0)
            if (near.size < 2) continue
            out += Branch(MapMatcher.bearing(near.last().first - near[0].first, near.last().second - near[0].second),
                net.piece(r.way, r.vertex, d, 60.0))
        }
        return out
    }

    /** A roundabout (one way of it: rings are often split), its centreline in the car frame and its width. */
    class Ring(val points: List<Pt>, val widthM: Float,
               /** Lanes across and per direction, and one-way (network pieces only; 0 = not known), as the route's [profile] has them. */
               val lanesTotal: Int = 0, val lanesPerDirection: Int = 0, val oneway: Boolean = false,
               /** What kind of road it is, and how far along its way it starts (its dashes stay put from one picture to the next). */
               val cls: Int = RoadWay.CLASS_RESIDENTIAL, val link: Boolean = false, val roundabout: Boolean = false,
               val maxSpeedKmh: Int = 0, val alongM: Float = 0f,
               /** 1 on a bridge, -1 in a tunnel. */
               val level: Int = 0)

    /** Lane/width figures for a road: from its tags where known, from [Defaults] where not. */
    class Profile(val lanesTotal: Int, val lanesPerDirection: Int, val laneWidthM: Double, val widthM: Double, val carOffsetM: Double)

    /**
     * Defaults when the map has no lanes / width (most Dutch residential streets), per class:
     * lanes in EACH direction and the width of one lane, in metres; [totalWidth] overrides lanes x width for the
     * narrow classes where a single track is shared. Typical Dutch figures, not measurements.
     */
    object Defaults {
        // class:            lanes/dir  lane width  total width (0 = lanes x lane width x 2)
        //  motorway             2         3.5            -
        //  trunk                2         3.5            -
        //  primary              1         3.25           -
        //  secondary            1         3.0            -
        //  tertiary             1         2.9            -
        //  unclassified         1         2.5          5.0
        //  residential          1         2.75         5.5
        //  living_street        1         2.25         4.5   (shared street, one track)
        //  service              1         1.75         3.5
        //  *_link               1 lane, one-way, 4.0 m
        private val lanesPerDir = intArrayOf(2, 2, 1, 1, 1, 1, 1, 1, 1)
        private val laneWidth = doubleArrayOf(3.5, 3.5, 3.25, 3.0, 2.9, 2.5, 2.75, 2.25, 1.75)
        private val totalWidth = doubleArrayOf(0.0, 0.0, 0.0, 0.0, 0.0, 5.0, 5.5, 4.5, 3.5)
        const val LINK_WIDTH_M = 4.0
        /** One lane of a road split by an island, kerb to kerb (measured: 4.7 m halfway, 23 Dec 2026). */
        const val HALF_WIDTH_M = 4.7
        const val LANE_FITS_DM = 25

        fun lanesPerDirection(cls: Int) = lanesPerDir[cls.coerceIn(0, 8)]
        fun laneWidth(cls: Int) = laneWidth[cls.coerceIn(0, 8)]
        fun totalWidth(cls: Int) = totalWidth[cls.coerceIn(0, 8)]
    }

    fun profile(w: RoadWay): Profile {
        val c = w.cls.coerceIn(0, 8)
        val oneway = w.isOneway
        val linkOneLane = w.link && w.lanes == 0
        val lanesTotal = when {
            w.lanes > 0 -> w.lanes
            linkOneLane -> 1
            oneway -> Defaults.lanesPerDirection(c)
            else -> 2 * Defaults.lanesPerDirection(c)
        }
        val perDir = if (oneway) lanesTotal else max(1, lanesTotal / 2)
        // Measured where the road had fewer lanes than here (three in 3.4 m).
        val tight = lanesTotal >= (if (oneway) 2 else 3) && w.widthDm < lanesTotal * Defaults.LANE_FITS_DM
        val width = when {
            // One half of a road that splits round an island often has the whole road's width: 7.2 m, where 4.7 is real.
            w.widthDm > 0 && oneway && lanesTotal == 1 && c in 1..5 && !w.link -> min(w.widthDm / 10.0, Defaults.HALF_WIDTH_M)
            w.widthDm > 0 && !tight -> w.widthDm / 10.0
            linkOneLane -> Defaults.LINK_WIDTH_M
            w.lanes > 0 -> w.lanes * Defaults.laneWidth(c)
            Defaults.totalWidth(c) > 0.0 -> if (oneway) Defaults.totalWidth(c) / 2 else Defaults.totalWidth(c)
            else -> lanesTotal * Defaults.laneWidth(c)
        }
        val lane = (width / lanesTotal).coerceIn(1.5, 4.2)
        // The rightmost lane of the car's direction. Two-way: lanes run from the centreline outwards; one-way:
        // the carriageway is centred on the line.
        val offset = if (oneway) (lanesTotal - 1) / 2.0 * lane else (perDir - 0.5) * lane
        return Profile(lanesTotal, perDir, lane, width, offset)
    }

    /**
     * Does [new]'s route part from [old]'s (both pictures of this drive) right where the car is - within
     * [SPLIT_NEAR_M] of it - while the car is still on [old]'s road? That is a fix landing on the junction itself
     * (a roundabout's exit, a side road being turned into): GPS a few metres past the junction point puts the
     * junction behind the walk, and the route snaps to straight on / round the ring, then back a second later
     * (simulated: a 99 m swing at a roundabout exit). [RoadTracker] keeps the old picture then.
     */
    fun divergesNearCar(old: Result, new: Result): Boolean {
        if (old.originLat.isNaN() || new.originLat.isNaN()) return false
        val f = LocalFrame(old.originLat, old.originLon)
        val de = f.east(new.originLon); val dn = f.north(new.originLat)
        fun world(r: Result, p: Pt, out: DoubleArray, i: Int) {
            val th = Math.toRadians(r.headingDeg); val sn = sin(th); val cs = cos(th)
            val x = (p.x - r.carOffsetM).toDouble(); val y = p.y.toDouble()
            out[2 * i] = -cs * x - sn * y; out[2 * i + 1] = sn * x - cs * y
        }
        val from = (old.carIndex - 1).coerceAtLeast(0)
        val o = DoubleArray((old.centre.size - from) * 2)
        for (i in from until old.centre.size) world(old, old.centre[i], o, i - from)
        val n = DoubleArray((new.centre.size - new.carIndex).coerceAtLeast(0) * 2)
        for (i in new.carIndex until new.centre.size) {
            world(new, new.centre[i], n, i - new.carIndex)
            n[2 * (i - new.carIndex)] += de; n[2 * (i - new.carIndex) + 1] += dn
        }
        if (o.size < 4 || n.size < 4) return false
        fun off(x: Double, y: Double): Double {
            var best = Double.MAX_VALUE
            for (i in 1 until o.size / 2) {
                val ax = o[2 * i - 2]; val ay = o[2 * i - 1]; val vx = o[2 * i] - ax; val vy = o[2 * i + 1] - ay
                val l2 = vx * vx + vy * vy
                val t = if (l2 < 1e-9) 0.0 else (((x - ax) * vx + (y - ay) * vy) / l2).coerceIn(0.0, 1.0)
                best = min(best, hypot(x - ax - vx * t, y - ay - vy * t))
            }
            return best
        }
        if (off(n[0], n[1]) > ON_OLD_ROUTE_M) return false                 // the car is somewhere else: a new match
        var along = 0.0
        for (i in 1 until n.size / 2) {
            along += hypot(n[2 * i] - n[2 * i - 2], n[2 * i + 1] - n[2 * i - 1])
            if (off(n[2 * i], n[2 * i + 1]) > SPLIT_OFF_M) return along <= SPLIT_NEAR_M + SPLIT_OFF_M * 2
            if (along > SPLIT_NEAR_M + SPLIT_OFF_M * 2) return false
        }
        return false
    }
    /** See [divergesNearCar]: a route parting within this of the car, by more than [SPLIT_OFF_M]. */
    const val SPLIT_NEAR_M = 15.0
    const val SPLIT_OFF_M = 4.0
    const val ON_OLD_ROUTE_M = 6.0

    fun compute(
        source: RoadSource,
        match: MapMatcher.Match,
        carHeadingDeg: Double? = null,
        aheadM: Double = AHEAD_M,
        backM: Double = BACK_M,
        buildings: BuildingSource? = null,
        signals: SignalSource? = null,
        /** The car parks map (the buildings pack's format, height 0); null = none drawn. */
        parking: BuildingSource? = null,
        /** The water and green map (the buildings pack's format, height byte = kind: 1 water, 2 green, 3 wood); null = none. */
        land: BuildingSource? = null,
        /** The indicator for the route prediction: -1 left, 1 right, 0 none (or both: hazards). */
        hint: Int = 0,
        /** On a roundabout: the car's heading before it drove onto it (so the exit straight on is predicted). */
        entryHeadingDeg: Double? = null,
        /** The car is already turning (gyroscope): -1 left, 1 right, 0 not; counts at a junction just ahead. */
        turning: Int = 0,
        /** The owner's usual ways at junctions, learned while driving (null: not used). */
        memory: RouteMemory? = null,
        /** The car is braking / clearly slowing down: a turn at the next junction is a little likelier. */
        slowing: Boolean = false,
        /** Road markings wanted: the lanes' from the road map, and with [markings] its zebras / give-way / stop lines. */
        marks: Boolean = false,
        markings: SignalSource? = null,
        /** The cycle-path map (separate cycle paths drawn beside the roads); null = none. */
        cycleways: RoadSource? = null,
        /** How far the car sits left of the rightmost lane's middle ([LaneTracker]): 0 = in the rightmost lane. */
        laneLeftM: Double = 0.0,
        /** The traffic-signs map (NDW signs + municipality borders); null = no signs. */
        signs: SignSource? = null,
        /** The tree map (points, the traffic-lights pack's layout); null = no trees. */
        trees: SignalSource? = null,
        /** The sidewalk map (the road pack's layout; pale strips beside the roads); null = none. */
        sidewalks: RoadSource? = null,
        /** The places map (shops, fuel, ...); null = none. */
        places: PlaceSource? = null,
    ): Result {
        val frame = LocalFrame(match.lat, match.lon)
        val net = Net(source.waysNear(match.lat, match.lon, LOAD_RADIUS_M), frame)
        var start = net.indexOf(match.way.id)
        if (start < 0) start = net.add(match.way)

        // Heading of the picture: the car's own bearing if it agrees with the road, otherwise the road's.
        val heading = if (carHeadingDeg != null && MapMatcher.angleDiff(carHeadingDeg, match.bearingDeg) <= 35.0)
            carHeadingDeg else match.bearingDeg

        val used = HashSet<Long>()   // edges (way, lower vertex) the centreline runs along
        used += edge(start, match.segment)
        // The gyroscope's "turning" only counts when the car is leaving the road it is on: its heading already off the
        // road's own direction that way. A tight bend of the road itself (or the swing onto a roundabout, which the
        // ring follows) turns the car just as much and used to swing the route into a side road or out at the next
        // exit for a second or two (the demo film: 34 km/h through a bend, the route jumped 47 m and back).
        val turnSide = turning.coerceIn(-1, 1).let { t ->
            if (t == 0 || carHeadingDeg == null) t
            else if (signed(carHeadingDeg - match.bearingDeg) * t >= TURN_LEAVE_DEG) t else 0
        }
        val plan = Plan(hint.coerceIn(-1, 1), entryHeadingDeg, turnSide, memory, slowing)
        // Walked further than drawn: what is coming (slower roads, bends, a roundabout) is planned for from further off.
        val planned = net.walk(start, match.segment, match.forward, max(aheadM, PLAN_AHEAD_M), against = false, used = used, recordJunctions = true, plan = plan)
        val ahead = clip(planned, aheadM)
        val behind = net.walk(start, match.segment, !match.forward, backM, against = true, used = used, recordJunctions = false)

        val p = profile(match.way)
        // The car in its own lane: left of the rightmost one by [laneLeftM], never off its own lanes.
        val laneLeft = laneLeftM.coerceIn(-p.laneWidthM / 2, (p.lanesPerDirection - 0.5) * p.laneWidthM)
        val shift = p.carOffsetM - laneLeft
        val th = Math.toRadians(heading)
        val sn = sin(th); val cs = cos(th)
        fun car(e: Double, n: Double) = Pt(((-e * cs + n * sn) + shift).toFloat(), (-(e * sn + n * cs)).toFloat())

        val centre = ArrayList<Pt>()
        for (i in behind.size - 1 downTo 1) centre += car(behind.xs[i], behind.ys[i])
        val carIndex = centre.size
        for (i in 0 until ahead.size) centre += car(ahead.xs[i], ahead.ys[i])

        // Side roads: at each vertex of the ahead path within 60 m, the other ways that touch it.
        val sides = ArrayList<SideRoad>()
        for (j in ahead.junctions) {
            if (j.dist > SIDE_WITHIN_M || sides.size >= MAX_SIDE_ROADS) continue
            for (ref in net.refsAt(j.key)) {
                for (d in intArrayOf(1, -1)) {
                    val nv = ref.vertex + d
                    val w = net.ways[ref.way]
                    if (nv < 0 || nv >= w.size) continue
                    if (edge(ref.way, min(ref.vertex, nv)) in used) continue
                    val pts = net.piece(ref.way, ref.vertex, d, SIDE_LENGTH_M)
                    if (pts.size < 2) continue
                    val prof = profile(w)
                    sides += SideRoad(w.cls, prof.widthM.toFloat(), w.isOneway,
                        pts.map { car(it.first, it.second) }, j.dist.toFloat())
                    used += edge(ref.way, min(ref.vertex, nv))   // the other end of a loop must not repeat it
                    if (sides.size >= MAX_SIDE_ROADS) break
                }
            }
        }

        val blocks = ArrayList<Footprint>()
        if (buildings != null) {
            for (b in runCatching { buildings.buildingsNear(match.lat, match.lon, BUILDINGS_RADIUS_M) }.getOrDefault(emptyList())) {
                val c = car(frame.eastE6(b.centreLonE6), frame.northE6(b.centreLatE6))
                if (c.y > 70f || kotlin.math.abs(c.x) > 150f) continue      // well behind, or far off to the side
                blocks += Footprint(FloatArray(b.size * 2).also { a ->
                    for (i in 0 until b.size) {
                        val p = car(frame.eastE6(b.lonE6[i]), frame.northE6(b.latE6[i]))
                        a[2 * i] = p.x; a[2 * i + 1] = p.y
                    }
                }, b.heightM)
                if (blocks.size >= MAX_BUILDINGS) break
            }
        }

        val parks = ArrayList<FloatArray>()
        if (parking != null) {
            for (b in runCatching { parking.buildingsNear(match.lat, match.lon, PARKING_RADIUS_M) }.getOrDefault(emptyList())) {
                parks += FloatArray(b.size * 2).also { a ->
                    for (i in 0 until b.size) {
                        val p = car(frame.eastE6(b.lonE6[i]), frame.northE6(b.latE6[i]))
                        a[2 * i] = p.x; a[2 * i + 1] = p.y
                    }
                }
                if (parks.size >= MAX_PARKING) break
            }
        }

        var landAround = LandAround.NONE
        if (land != null) {
            val water = ArrayList<FloatArray>(); val green = ArrayList<FloatArray>(); val wood = ArrayList<FloatArray>()
            var n = 0
            for (b in runCatching { land.buildingsNear(match.lat, match.lon, LAND_RADIUS_M) }.getOrDefault(emptyList())) {
                val into = when (b.kind) { 1 -> water; 2 -> green; 3 -> wood; else -> continue }
                into += FloatArray(b.size * 2).also { a ->
                    for (i in 0 until b.size) {
                        val p = car(frame.eastE6(b.lonE6[i]), frame.northE6(b.latE6[i]))
                        a[2 * i] = p.x; a[2 * i + 1] = p.y
                    }
                }
                if (++n >= MAX_LAND) break
            }
            if (n > 0) landAround = LandAround(water, green, wood)
        }

        val treesAround = if (trees == null) NO_TREES else treesAround(
            runCatching { trees.signalsNear(match.lat, match.lon, TREES_M) }.getOrDefault(emptyList()), frame, ::car)

        val placesAround = if (places == null) emptyList() else placesAround(
            runCatching { places.placesNear(match.lat, match.lon, PLACES_M) }.getOrDefault(emptyList()), frame, ::car)

        // Junctions on the road ahead (three or more ways out of one point) and how far before each a stop line
        // stands: clear of the widest road there. Lights mapped on the junction point itself are drawn there.
        val next = ahead.junctions.firstOrNull { j ->
            j.dist > 0.5 && net.refsAt(j.key).sumOf { r -> (if (r.vertex > 0) 1 else 0) + (if (r.vertex < net.ways[r.way].size - 1) 1 else 0) } >= 3
        }?.let { j ->
            val q = pointAt(ahead.xs, ahead.ys, j.dist - 0.5)
            NextJunction((j.key shr 32).toInt(), j.key.toInt(), j.dist.toFloat(), MapMatcher.bearing(q[2], q[3]))
        }
        val stops = if (signals == null) emptyList() else ahead.junctions.mapNotNull { j ->
            val refs = net.refsAt(j.key)
            val branches = refs.sumOf { r -> (if (r.vertex > 0) 1 else 0) + (if (r.vertex < net.ways[r.way].size - 1) 1 else 0) }
            if (branches < 3) null
            else j.dist to (refs.maxOf { profile(net.ways[it.way]).widthM / 2 } + STOP_BEFORE_M).coerceIn(STOP_BACK_MIN_M, STOP_BACK_MAX_M)
        }
        val lights = if (signals == null) emptyList() else signalsAhead(
            runCatching { signals.signalsNear(match.lat, match.lon, min(aheadM, SIGNALS_AHEAD_M) + 30.0) }.getOrDefault(emptyList()),
            frame, ahead.xs, ahead.ys, p.widthM / 2 + SIGNAL_OFF_ROAD_M, min(aheadM, SIGNALS_AHEAD_M), stops, ::car, sn, cs)

        // Roundabouts the road ahead runs onto: drawn whole, every way of them.
        val rings = net.ringWays(plan.visited).mapNotNull { wi ->
            val rw = net.ways[wi]
            val pts = (0 until rw.size).map { car(net.xs[wi][it], net.ys[wi][it]) }
            if (pts.size < 2 || pts.none { hypot(it.x, it.y) < RING_DRAW_M }) null
            else Ring(pts, profile(rw).widthM.toFloat())
        }

        // Every road round the car, in pieces of ways inside the circle; the nearest ways first if there are too many.
        val network = ArrayList<Ring>()
        run {
            // Each way's distance worked out once (sortedBy asks its selector on every comparison).
            val near = DoubleArray(net.ways.size) { wi ->
                val xs = net.xs[wi]; val ys = net.ys[wi]
                var m = Double.MAX_VALUE
                for (i in 0 until xs.size) m = min(m, hypot(xs[i], ys[i]))
                m
            }
            val order = net.ways.indices.filter { near[it] <= NETWORK_M + 50 }.sortedBy { nearness(near[it], net.ways[it]) }
            var points = 0
            for (wi in order) {
                if (points >= MAX_NETWORK_PTS) break
                val xs = net.xs[wi]; val ys = net.ys[wi]
                val prof = profile(net.ways[wi])
                val width = prof.widthM.toFloat()
                val way = net.ways[wi]
                var run = ArrayList<Pt>(); var from = 0f; var along = 0.0
                fun done() {
                    if (run.size >= 2) {
                        network += Ring(run, width, prof.lanesTotal, prof.lanesPerDirection, way.isOneway, way.cls, way.link, way.roundabout, way.maxSpeedKmh, from, if (way.tunnel) -1 else if (way.bridge) 1 else 0)
                        points += run.size
                    }
                    run = ArrayList()
                }
                for (v in 0 until xs.size - 1) {
                    if (min(hypot(xs[v], ys[v]), hypot(xs[v + 1], ys[v + 1])) > NETWORK_M) done()
                    else {
                        if (run.isEmpty()) { run += car(xs[v], ys[v]); from = along.toFloat() }
                        run += car(xs[v + 1], ys[v + 1])
                    }
                    along += hypot(xs[v + 1] - xs[v], ys[v + 1] - ys[v])
                }
                done()
            }
        }

        // What is coming, for the gear advice: from the whole planned walk.
        val coming = run {
            val limits = planned.ways.map { it.dist to net.ways[it.way].maxSpeedKmh }
            val ring = planned.ways.firstOrNull { it.dist > 0.5 && net.ways[it.way].roundabout }?.dist
                ?.takeIf { !match.way.roundabout }
            RoadEvents.find(planned.xs, planned.ys, limits, ring, lights.map { it.aheadM.toDouble() })
        }

        val w = match.way
        return Result(
            centre, carIndex, w.cls, w.link, w.roundabout, w.bridge, w.tunnel, w.isOneway,
            p.lanesTotal, p.lanesPerDirection, p.laneWidthM.toFloat(), p.widthM.toFloat(), shift.toFloat(),
            w.maxSpeedKmh, heading, sides, blocks, match.lat, match.lon, lights, rings, next, coming, network,
            parks, landAround, if (marks || cycleways != null || sidewalks != null) marksAround(net, match, if (marks) markings else null, ::car, marks, cycleways, sidewalks) else MarksAround.NONE,
            w.name, laneLeft.toFloat(),
            if (signs == null) emptyList() else signsAhead(
                runCatching { signs.signsNear(match.lat, match.lon, min(aheadM, SIGNS_AHEAD_M) + 30.0) }.getOrDefault(emptyList()),
                frame, ahead.xs, ahead.ys, p.widthM / 2 + SIGN_OFF_ROAD_M, min(aheadM, SIGNS_AHEAD_M), ::car, sn, cs),
            treesAround, placesAround,
        )
    }

    /** The places as car-frame spots: those [PLACE_CLEAR_M]..[PLACES_M] from the car, the nearest [MAX_PLACES], nearest first. */
    internal fun placesAround(all: List<Place>, frame: LocalFrame, car: (Double, Double) -> Pt): List<Spot> =
        all.map { p ->
            val c = car(frame.eastE6(p.lonE6), frame.northE6(p.latE6))
            Spot(c.x, c.y, p.category, p.name) to hypot(c.x.toDouble(), c.y.toDouble())
        }.filter { it.second in PLACE_CLEAR_M..PLACES_M }.sortedBy { it.second }.take(MAX_PLACES).map { it.first }

    /**
     * The trees as car-frame x y pairs: those 6 m or more from the car, the nearest [MAX_TREES] of them, sorted far to
     * near. A tree has no facing: every one in range counts.
     */
    internal fun treesAround(all: List<TrafficSignal>, frame: LocalFrame, car: (Double, Double) -> Pt): FloatArray {
        if (all.isEmpty()) return NO_TREES
        val xs = FloatArray(all.size); val ys = FloatArray(all.size); val d = FloatArray(all.size)
        var n = 0
        for (t in all) {
            val p = car(frame.eastE6(t.lonE6), frame.northE6(t.latE6))
            val dist = hypot(p.x.toDouble(), p.y.toDouble())
            if (dist < TREE_CLEAR_M || dist > TREES_M) continue
            xs[n] = p.x; ys[n] = p.y; d[n] = dist.toFloat(); n++
        }
        val order = (0 until n).sortedBy { d[it] }.take(MAX_TREES).reversed()   // nearest 300, drawn far -> near
        val out = FloatArray(order.size * 2)
        for ((k, i) in order.withIndex()) { out[2 * k] = xs[i]; out[2 * k + 1] = ys[i] }
        return out
    }

    /** The nearest the polyline's vertices [from]..[to] come to the origin (metres). */
    private fun nearestOn(xs: DoubleArray, ys: DoubleArray, from: Int, to: Int): Double {
        var m = Double.MAX_VALUE
        if (to <= from) return if (from < xs.size) hypot(xs[from], ys[from]) else m
        for (i in from until to) {
            val sx = xs[i + 1] - xs[i]; val sy = ys[i + 1] - ys[i]
            val l2 = sx * sx + sy * sy
            val t = if (l2 < 1e-9) 0.0 else (-(xs[i] * sx + ys[i] * sy) / l2).coerceIn(0.0, 1.0)
            m = min(m, hypot(xs[i] + sx * t, ys[i] + sy * t))
        }
        return m
    }

    /** Markings this near the car are made (the drawing shows ~160 m; the route ends at 120 m). */
    const val MARKS_M = 140.0
    /** A zebra / give-way / stop point this near a road's middle line is on it. */
    private const val MARK_SNAP_M = 3.5
    /** Shark's teeth or a stop line mapped on a junction point: pulled back this far clear of the other road's edge. */
    private const val MARK_CLEAR_M = 1.0
    /** No roundabout teeth made up where the map already has a give-way this near. */
    private const val MARK_DUPLICATE_M = 8.0
    /** Lane arrows: this far before the end of a way that says which way its lanes go (and again 20 m earlier). */
    private const val ARROW_BACK_M = 9.0
    private const val ARROW_AGAIN_M = 20.0
    private const val SHOULDER_M = 2.5
    private const val BUS_LANE_M = 3.0

    /**
     * Road markings round the car (see [MarksAround]): from each way's lane tags (pack v2) and the markings map's
     * points; Dutch roundabouts get shark's teeth on every way that enters them (always painted there).
     */
    private fun marksAround(net: Net, match: MapMatcher.Match, markings: SignalSource?, car: (Double, Double) -> Pt,
                            lanes: Boolean = true, cycleways: RoadSource? = null, sidewalks: RoadSource? = null): MarksAround {
        val b = MarkBuilder(car)
        val paths = cycleways?.let { cyclePathsAround(it, match, net.frame, car) }.orEmpty()
        val walks = sidewalks?.let { sidewalksAround(it, match, net.frame, car) }.orEmpty()
        if (!lanes) return MarksAround(cyclePath = paths, sidewalk = walks)
        // Each way's nearest point to the car (along its stretches: a long straight one can pass close by).
        val nearM = DoubleArray(net.ways.size) { wi -> nearestOn(net.xs[wi], net.ys[wi], 0, net.xs[wi].size - 1) }
        val order = net.ways.indices.filter { nearM[it] <= MARKS_M }.sortedBy { nearness(nearM[it], net.ways[it]) }
        fun inside(x: Double, y: Double) = hypot(x, y) <= MARKS_M + 20
        fun stretchNear(xs: DoubleArray, ys: DoubleArray, i: Int) = nearestOn(xs, ys, i, i + 1) <= MARKS_M + 20

        // The lanes' paint along each way, and its arrows.
        for (wi in order) {
            if (b.full) break
            val w = net.ways[wi]; val lm = w.marks
            if (lm.isEmpty) continue
            val xs = net.xs[wi]; val ys = net.ys[wi]
            val half = profile(w).widthM / 2
            val cyc = if (half >= 3.5) 1.5 else 1.2
            val cR = if (lm.cycleRight != 0 && half >= 2.0) cyc else 0.0
            val cL = if (lm.cycleLeft != 0 && half >= 2.0) cyc else 0.0
            val busR = lm.busRight && half - cR >= BUS_LANE_M + 1.0
            val busL = lm.busLeft && half - cL >= BUS_LANE_M + 1.0
            // Pieces of the way near the car.
            var v = 0
            while (v < xs.size - 1) {
                if (!stretchNear(xs, ys, v)) { v++; continue }
                var e = v + 1
                while (e < xs.size - 1 && stretchNear(xs, ys, e)) e++
                if (cR > 0) b.strip(if (lm.cycleRight == LaneMarks.CYCLE_SHARED) b.cycleShared else b.cycle, xs, ys, v, e, half - cR, half)
                if (cL > 0) b.strip(if (lm.cycleLeft == LaneMarks.CYCLE_SHARED) b.cycleShared else b.cycle, xs, ys, v, e, -half, -half + cL)
                if (busR) b.strip(b.bus, xs, ys, v, e, half - cR - BUS_LANE_M, half - cR)
                if (busL) b.strip(b.bus, xs, ys, v, e, -half + cL, -half + cL + BUS_LANE_M)
                if (lm.shoulderRight) b.strip(b.shoulder, xs, ys, v, e, half, half + SHOULDER_M)
                if (lm.shoulderLeft) b.strip(b.shoulder, xs, ys, v, e, -half - SHOULDER_M, -half)
                v = e
            }
            // Arrows: lanes listed left to right in the direction of travel, painted before the way's end.
            for (fwd in booleanArrayOf(true, false)) {
                val lanes = (if (fwd) lm.turnForward else lm.turnBackward) ?: continue
                if (lanes.isEmpty() || (fwd && !w.allowsForward) || (!fwd && !w.allowsBackward)) continue
                // The lanes' span, to the right of the travel direction: one-way the whole road, else its right half.
                val rightCycle = if (fwd) cR else cL; val leftCycle = if (fwd) cL else cR
                val lo = if (w.isOneway) -half + leftCycle else 0.0
                val hi = half - rightCycle - (if ((fwd && busR) || (!fwd && busL)) BUS_LANE_M else 0.0)
                if (hi - lo < 1.5 * lanes.size) continue
                val laneW = (hi - lo) / lanes.size
                for (back in doubleArrayOf(ARROW_BACK_M, ARROW_BACK_M + ARROW_AGAIN_M)) {
                    val at = MarkBuilder.before(xs, ys, fwd, back) ?: continue
                    if (!inside(at[0], at[1])) continue
                    for (k in lanes.indices) {
                        val c = lo + (k + 0.5) * laneW
                        // Right of the travel direction (dx, dy) is (dy, -dx).
                        b.arrow(at[0] + at[3] * c, at[1] - at[2] * c, at[2], at[3], lanes[k].toInt())
                    }
                }
            }
        }

        // The markings map's points, each on the nearest road (its middle line) within reach.
        val placedTeeth = ArrayList<DoubleArray>()
        val points = if (markings == null) emptyList()
            else runCatching { markings.signalsNear(match.lat, match.lon, MARKS_M) }.getOrDefault(emptyList())
        for (m in points) {
            if (b.full) break
            val px = net.frame.eastE6(m.lonE6); val py = net.frame.northE6(m.latE6)
            var best = MARK_SNAP_M; var bw = -1; var bs = 0; var bt = 0.0
            for (wi in order) {
                if (nearM[wi] > hypot(px, py) + MARK_SNAP_M) continue
                val xs = net.xs[wi]; val ys = net.ys[wi]
                for (i in 0 until xs.size - 1) {
                    val sx = xs[i + 1] - xs[i]; val sy = ys[i + 1] - ys[i]
                    val l2 = sx * sx + sy * sy
                    val t = if (l2 < 1e-9) 0.0 else (((px - xs[i]) * sx + (py - ys[i]) * sy) / l2).coerceIn(0.0, 1.0)
                    val d = hypot(xs[i] + sx * t - px, ys[i] + sy * t - py)
                    if (d < best) { best = d; bw = wi; bs = i; bt = t }
                }
            }
            if (bw < 0) continue
            val w = net.ways[bw]; val xs = net.xs[bw]; val ys = net.ys[bw]
            val half = profile(w).widthM / 2
            val sx = xs[bs + 1] - xs[bs]; val sy = ys[bs + 1] - ys[bs]
            val sl = hypot(sx, sy).coerceAtLeast(1e-6)
            var dx = sx / sl; var dy = sy / sl
            var ox = xs[bs] + sx * bt; var oy = ys[bs] + sy * bt
            if (m.kind == RoadMarks.ZEBRA) { b.zebra(ox, oy, dx, dy, half * 2); continue }
            // Shark's teeth / a stop line: for the traffic going the way the map says (else the way the road allows,
            // else towards the nearer end of the way: they stand where it meets another road).
            val along = DoubleArray(xs.size).also { a -> for (i in 1 until xs.size) a[i] = a[i - 1] + hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1]) }
            val here = along[bs] + sl * bt
            val fwd = when {
                !m.facingDeg.isNaN() -> { val (fx, fy) = MarkBuilder.dirOf(m.facingDeg.toDouble()); fx * dx + fy * dy >= 0 }
                !w.allowsBackward -> true
                !w.allowsForward -> false
                else -> along.last() - here <= here
            }
            if (!fwd) { dx = -dx; dy = -dy }
            // Mapped on the junction point itself: pulled back clear of the other road.
            val toEnd = if (fwd) along.last() - here else here
            val endV = if (fwd) xs.size - 1 else 0
            if (toEnd < 2.0) {
                val others = net.refsAt(key(w.latE6[endV], w.lonE6[endV])).filter { it.way != bw }
                if (others.isNotEmpty()) {
                    val back = others.maxOf { profile(net.ways[it.way]).widthM / 2 } + MARK_CLEAR_M + toEnd
                    val at = MarkBuilder.before(xs, ys, fwd, back)
                    if (at != null) { ox = at[0]; oy = at[1]; dx = at[2]; dy = at[3] }
                }
            }
            val v0 = if (w.isOneway) -half else 0.0
            if (m.kind == RoadMarks.GIVE_WAY) { b.teeth(ox, oy, dx, dy, v0, half); placedTeeth += doubleArrayOf(ox, oy) }
            else b.stopLine(ox, oy, dx, dy, v0, half)
        }

        // Every way onto a roundabout gets shark's teeth (the rule in the Netherlands), unless the map placed them.
        val doneEntry = HashSet<Long>()
        for (ri in order) {
            if (b.full) break
            val ring = net.ways[ri]
            if (!ring.roundabout) continue
            val ringHalf = profile(ring).widthM / 2
            for (v in 0 until ring.size) {
                for (r in net.refsAt(key(ring.latE6[v], ring.lonE6[v]))) {
                    val w = net.ways[r.way]
                    if (w.roundabout) continue
                    val last = w.size - 1
                    val fwd = when {
                        r.vertex == last && w.allowsForward -> true
                        r.vertex == 0 && w.allowsBackward -> false
                        else -> continue
                    }
                    if (!doneEntry.add(edge(r.way, r.vertex))) continue
                    val xs = net.xs[r.way]; val ys = net.ys[r.way]
                    val at = MarkBuilder.before(xs, ys, fwd, ringHalf + MARK_CLEAR_M) ?: continue
                    if (!inside(at[0], at[1])) continue
                    if (placedTeeth.any { hypot(it[0] - at[0], it[1] - at[1]) < MARK_DUPLICATE_M }) continue
                    val half = profile(w).widthM / 2
                    b.teeth(at[0], at[1], at[2], at[3], if (w.isOneway) -half else 0.0, half)
                }
            }
        }
        return b.build().let { m -> MarksAround(m.white, m.cycle, m.cycleShared, m.bus, m.shoulder, paths, walks) }
    }

    /** Cycle paths as flat strips (their own width, else 2.5 m) within [MARKS_M]; at most [MAX_CYCLE_PTS] points. */
    private fun cyclePathsAround(src: RoadSource, match: MapMatcher.Match, frame: LocalFrame, car: (Double, Double) -> Pt): List<FloatArray> {
        val b = MarkBuilder(car, MAX_CYCLE_PTS)
        stripsAround(b, b.cyclePath, src, match, frame, CYCLE_PATH_M, 1.2, 4.5)
        return b.cyclePath
    }

    /** Sidewalks as flat strips (their own width, else 1.8 m) within [MARKS_M]; at most [MAX_SIDEWALK_PTS] points. */
    private fun sidewalksAround(src: RoadSource, match: MapMatcher.Match, frame: LocalFrame, car: (Double, Double) -> Pt): List<FloatArray> {
        val b = MarkBuilder(car, MAX_SIDEWALK_PTS)
        // Upper bound 5 m only guards against an absurd mapped width (a plaza tagged as a sidewalk).
        stripsAround(b, b.sidewalk, src, match, frame, SIDEWALK_M, 0.8, 5.0)
        return b.sidewalk
    }

    /** Shared by the cycle paths and the sidewalks on purpose: the same strip logic with different widths. The mapped ways of [src] within [MARKS_M] as strips into [into], each [defaultM] wide (or its width tag) clamped to [minM]..[maxM]. */
    private fun stripsAround(b: MarkBuilder, into: MutableList<FloatArray>, src: RoadSource, match: MapMatcher.Match, frame: LocalFrame,
                             defaultM: Double, minM: Double, maxM: Double) {
        val ways = runCatching { src.waysNear(match.lat, match.lon, MARKS_M) }.getOrDefault(emptyList())
        for (w in ways) {
            if (b.full) break
            val xs = DoubleArray(w.size) { frame.eastE6(w.lonE6[it]) }
            val ys = DoubleArray(w.size) { frame.northE6(w.latE6[it]) }
            val half = ((w.widthDm.takeIf { it > 0 }?.div(10.0)) ?: defaultM).coerceIn(minM, maxM) / 2
            var v = 0
            while (v < xs.size - 1) {
                if (nearestOn(xs, ys, v, v + 1) > MARKS_M + 20) { v++; continue }
                var e = v + 1
                while (e < xs.size - 1 && nearestOn(xs, ys, e, e + 1) <= MARKS_M + 20) e++
                b.strip(into, xs, ys, v, e, -half, half)
                v = e
            }
        }
    }
    private const val CYCLE_PATH_M = 2.5
    private const val MAX_CYCLE_PTS = 3000
    private const val SIDEWALK_M = 1.8
    private const val MAX_SIDEWALK_PTS = 3000

    /**
     * Of [all], the lights standing on the road ahead ([xs], [ys]: the path in metres east / north of the match,
     * from the car outwards): within [maxOffM] of it, at most [maxAheadM] along, and for the car's direction
     * when the map says which way they face. One per junction, nearest first. [car] turns east / north into the
     * car frame; [sn] / [cs] the frame's rotation (for directions).
     */
    private fun signalsAhead(all: List<TrafficSignal>, frame: LocalFrame, xs: List<Double>, ys: List<Double>, maxOffM: Double,
                             maxAheadM: Double, stops: List<Pair<Double, Double>>, car: (Double, Double) -> Pt,
                             sn: Double, cs: Double): List<Signal> {
        if (all.isEmpty() || xs.size < 2) return emptyList()
        class Hit(val along: Double, val e: Double, val n: Double, val ux: Double, val uy: Double, val kind: Int)
        val hits = ArrayList<Hit>()
        for (sg in all) {
            val e = frame.eastE6(sg.lonE6); val n = frame.northE6(sg.latE6)
            var best = Double.MAX_VALUE; var bestAlong = 0.0; var be = 0.0; var bn = 0.0; var bux = 0.0; var buy = 1.0
            var s = 0.0
            for (i in 1 until xs.size) {
                val ax = xs[i - 1]; val ay = ys[i - 1]
                val vx = xs[i] - ax; val vy = ys[i] - ay
                val len = hypot(vx, vy)
                if (len < 1e-6) continue
                val ux = vx / len; val uy = vy / len
                // The first stretch reaches a little behind the car: a light just passed still shows under it.
                // Further behind than that is not on the road ahead at all.
                val raw = (e - ax) * ux + (n - ay) * uy
                if (i == 1 && raw < -5.0) { s += len; continue }
                val t = raw.coerceIn(if (i == 1) -5.0 else 0.0, len)
                val px = ax + ux * t; val py = ay + uy * t
                val off = hypot(e - px, n - py)
                if (off < best - ROUNDING) { best = off; bestAlong = s + t; be = px; bn = py; bux = ux; buy = uy }
                s += len
            }
            if (best > maxOffM || bestAlong > maxAheadM + ROUNDING || bestAlong < -5.0) continue
            if (!sg.facingDeg.isNaN() && MapMatcher.angleDiff(sg.facingDeg.toDouble(), MapMatcher.bearing(bux, buy)) > SIGNAL_FACING_DEG) continue
            // Mapped on the junction point itself (common): the stop line stands before the junction, not in it.
            val back = stops.firstOrNull { Math.abs(it.first - bestAlong) <= ON_JUNCTION_M }?.second ?: 0.0
            if (back > 0.0) {
                val at = (bestAlong - back).coerceAtLeast(-5.0)
                val q = pointAt(xs, ys, at)
                hits += Hit(at, q[0], q[1], q[2], q[3], sg.kind)
            } else hits += Hit(bestAlong, be, bn, bux, buy, sg.kind)
        }
        hits.sortBy { it.along }
        val out = ArrayList<Signal>()
        var lastAlong = Double.NEGATIVE_INFINITY
        for (h in hits) {
            if (h.along - lastAlong < SIGNAL_GROUP_M) continue
            lastAlong = h.along
            val c = car(h.e, h.n)
            // A direction (east, north) into the car frame: the rotation of car() without its shift.
            val dx = -h.ux * cs + h.uy * sn; val dy = -(h.ux * sn + h.uy * cs)
            out += Signal(c.x, c.y, dx.toFloat(), dy.toFloat(), h.along.toFloat(), h.kind)
            if (out.size >= MAX_SIGNALS) break
        }
        return out
    }

    /**
     * Of [all], the signs standing by the road ahead ([xs], [ys] as in [signalsAhead]): within [maxOffM] of it, at
     * most [maxAheadM] along, for the car's direction. The same sign repeated close by (both sides of a wide road)
     * once. Nearest first.
     */
    internal fun signsAhead(all: List<RoadSign>, frame: LocalFrame, xs: List<Double>, ys: List<Double>, maxOffM: Double,
                            maxAheadM: Double, car: (Double, Double) -> Pt, sn: Double, cs: Double): List<Sign> {
        if (all.isEmpty() || xs.size < 2) return emptyList()
        class Hit(val along: Double, val e: Double, val n: Double, val ux: Double, val uy: Double, val s: RoadSign)
        val hits = ArrayList<Hit>()
        for (sg in all) {
            val e = frame.eastE6(sg.lonE6); val n = frame.northE6(sg.latE6)
            var best = Double.MAX_VALUE; var bestAlong = 0.0; var be = 0.0; var bn = 0.0; var bux = 0.0; var buy = 1.0
            var s = 0.0
            for (i in 1 until xs.size) {
                val ax = xs[i - 1]; val ay = ys[i - 1]
                val vx = xs[i] - ax; val vy = ys[i] - ay
                val len = hypot(vx, vy)
                if (len < 1e-6) continue
                val ux = vx / len; val uy = vy / len
                val raw = (e - ax) * ux + (n - ay) * uy
                if (i == 1 && raw < -5.0) { s += len; continue }
                if (i == xs.size - 1 && raw > len + 2.0) continue   // past the end of the road ahead: not on it (yet)
                val t = raw.coerceIn(if (i == 1) -5.0 else 0.0, len)
                val px = ax + ux * t; val py = ay + uy * t
                val off = hypot(e - px, n - py)
                if (off < best - ROUNDING) { best = off; bestAlong = s + t; be = px; bn = py; bux = ux; buy = uy }
                s += len
            }
            if (best > maxOffM || bestAlong > maxAheadM + ROUNDING || bestAlong < -5.0) continue
            if (MapMatcher.angleDiff(sg.facingDeg.toDouble(), MapMatcher.bearing(bux, buy)) > SIGN_FACING_DEG) continue
            hits += Hit(bestAlong, be, bn, bux, buy, sg)
        }
        hits.sortBy { it.along }
        val out = ArrayList<Sign>()
        for (h in hits) {
            if (out.any { it.code == h.s.code && it.value == h.s.value && it.text == h.s.text && h.along - it.aheadM < SIGN_REPEAT_M }) continue
            val c = car(h.e, h.n)
            val dx = -h.ux * cs + h.uy * sn; val dy = -(h.ux * sn + h.uy * cs)
            out += Sign(c.x, c.y, dx.toFloat(), dy.toFloat(), h.along.toFloat(), h.s.code, h.s.value, h.s.text)
            if (out.size >= MAX_SIGNS) break
        }
        return out
    }

    /** [p] cut off [m] metres along (the drawn part of a longer walk); its junctions and ways as they were. */
    private fun clip(p: Path, m: Double): Path {
        val xs = arrayListOf(p.xs[0]); val ys = arrayListOf(p.ys[0])
        var left = m
        for (i in 1 until p.size) {
            val len = hypot(p.xs[i] - p.xs[i - 1], p.ys[i] - p.ys[i - 1])
            if (len >= left) {
                if (left > 1e-6 && len > 0.0) { val f = left / len; xs += p.xs[i - 1] + (p.xs[i] - p.xs[i - 1]) * f; ys += p.ys[i - 1] + (p.ys[i] - p.ys[i - 1]) * f }
                return Path(xs, ys, p.junctions, p.ways)
            }
            xs += p.xs[i]; ys += p.ys[i]; left -= len
        }
        return Path(xs, ys, p.junctions, p.ways)
    }

    /** The point [s] metres along the path ([xs], [ys]) and the path's direction there: east, north, ux, uy. */
    private fun pointAt(xs: List<Double>, ys: List<Double>, s: Double): DoubleArray {
        var left = s
        for (i in 1 until xs.size) {
            val vx = xs[i] - xs[i - 1]; val vy = ys[i] - ys[i - 1]
            val len = hypot(vx, vy)
            if (len < 1e-6) continue
            val ux = vx / len; val uy = vy / len
            // Before the start (just passed): straight back along the first stretch.
            if (left <= len || i == xs.size - 1) { val t = left.coerceAtMost(len); return doubleArrayOf(xs[i - 1] + ux * t, ys[i - 1] + uy * t, ux, uy) }
            left -= len
        }
        return doubleArrayOf(xs[0], ys[0], 0.0, 1.0)
    }

    private fun edge(way: Int, lowerVertex: Int): Long = (way.toLong() shl 32) or lowerVertex.toLong()
    private fun key(latE6: Int, lonE6: Int): Long = (latE6.toLong() shl 32) xor (lonE6.toLong() and 0xFFFFFFFFL)

    private class Ref(val way: Int, val vertex: Int)

    /**
     * What the route prediction knows for one walk ahead: the indicator ([hint]: -1 left, 1 right, 0 none) and the
     * car's heading before it drove onto the roundabout it is on, if it is on one ([entryHeadingDeg]).
     */
    private class Plan(val hint: Int, val entryHeadingDeg: Double?, val turning: Int = 0, val memory: RouteMemory? = null,
                       val slowing: Boolean = false) {
        /** The slowing-down nudge is for the first junction only. */
        var slowUsed = false
        var hintUsed = false
        var ring: Net.RingPlan? = null
        /** The ways the road ahead runs along (for drawing the roundabouts on it whole). */
        val visited = HashSet<Int>()
        /** The way out of a roundabout to aim for: straight on from [inDeg], or a quarter turn to the indicated side. */
        fun ringTarget(inDeg: Double) = inDeg + if (hintUsed) 0.0 else when (hint) { -1 -> -90.0; else -> 0.0 }
    }

    /** -180..180: positive = to the right. */
    /** How far the car's heading must already be off the road's direction for "turning" to mean turning off it. */
    internal const val TURN_LEAVE_DEG = 10.0

    private fun signed(deg: Double): Double { var a = deg % 360.0; if (a > 180.0) a -= 360.0; if (a <= -180.0) a += 360.0; return a }
    private class Junction(val key: Long, val dist: Double)

    /** A way the walk ran onto, [dist] metres along it. */
    private class WayAt(val dist: Double, val way: Int)

    private class Path(val xs: ArrayList<Double>, val ys: ArrayList<Double>, val junctions: List<Junction>,
                       val ways: List<WayAt> = emptyList()) {
        val size get() = xs.size
    }

    /** The ways around the match, projected into metres east/north of the match point. */
    private class Net(ways0: List<RoadWay>, val frame: LocalFrame) {
        val ways = ArrayList<RoadWay>()
        val xs = ArrayList<DoubleArray>()
        val ys = ArrayList<DoubleArray>()
        private val byVertex = HashMap<Long, MutableList<Ref>>()
        private val ids = HashMap<Int, Int>()

        init { ways0.forEach { add(it) } }

        fun add(w: RoadWay): Int {
            val i = ways.size
            ways += w
            xs += DoubleArray(w.size) { frame.eastE6(w.lonE6[it]) }
            ys += DoubleArray(w.size) { frame.northE6(w.latE6[it]) }
            ids[w.id] = i
            for (v in 0 until w.size) byVertex.getOrPut(key(w.latE6[v], w.lonE6[v])) { ArrayList(2) } += Ref(i, v)
            return i
        }

        fun indexOf(id: Int) = ids[id] ?: -1
        fun refsAt(key: Long): List<Ref> = byVertex[key] ?: emptyList()

        /**
         * Walks [limit] metres from the origin (the matched point on stretch [seg] of way [wi]). [forward] says whether
         * the walk goes along the drawing direction. With [against] the car is NOT driving this way (the road
         * behind it), so one-way permissions are judged in the opposite direction. With a [plan] (the road ahead)
         * it predicts the car's route at every junction ([decide]); without one it only carries on at way ends.
         */
        fun walk(wi: Int, seg: Int, forward: Boolean, limit: Double, against: Boolean, used: MutableSet<Long>,
                 recordJunctions: Boolean, plan: Plan? = null): Path {
            val px = arrayListOf(0.0); val py = arrayListOf(0.0)
            val junctions = ArrayList<Junction>()
            var way = wi
            var step = if (forward) 1 else -1
            var next = if (forward) seg + 1 else seg
            var remaining = limit
            var cx = 0.0; var cy = 0.0
            var travelled = 0.0
            var hops = 0
            val onto = arrayListOf(WayAt(0.0, wi))
            plan?.visited?.add(way)
            // Already on a roundabout: which exit it will take, decided now (from the heading it came in with; without
            // that, the exit that leaves most along the way it is going now: usually the next).
            val back = next - step
            if (plan != null && ways[way].roundabout && next in 0 until ways[way].size && back in 0 until ways[way].size) {
                val now = MapMatcher.bearing(xs[way][next] - xs[way][back], ys[way][next] - ys[way][back])
                // Indicating right, or already turning right (out of a left-turning ring): the next exit.
                plan.ring = planRing(way, back, step, plan.ringTarget(plan.entryHeadingDeg ?: now), plan.hint > 0 || plan.turning > 0, plan.memory,
                    // Driving on, the ring (anticlockwise here) starts a quarter turn right of the way in and turns left from there.
                    plan.entryHeadingDeg?.let { MapMatcher.norm360(it + 90.0 - now + 30.0) - 30.0 })
            }
            while (remaining > 1e-6) {
                val w = ways[way]
                if (next < 0 || next >= w.size) {
                    // End of this way: continue on the likeliest connected way (the straightest, without a plan).
                    val endV = next - step
                    val k = key(w.latE6[endV], w.lonE6[endV])
                    if (++hops > MAX_HOPS) break
                    // The way's own last stretch when nothing has been walked yet: the car stands on the way's end
                    // point (a fix right on a junction). Giving up there left no road ahead for a whole second.
                    val heading = recentHeading(px, py) ?: endHeading(way, endV, step) ?: break
                    val c = (if (plan != null) decide(way, endV, step, heading, travelled, plan, atEnd = true, used = used) else choose(k, way, endV, heading, against)) ?: break
                    way = c.way; step = c.dir; next = c.vertex + c.dir
                    plan?.visited?.add(way)
                    onto += WayAt(travelled, way)
                    used += edge(way, min(c.vertex, next))
                    continue
                }
                val tx = xs[way][next]; val ty = ys[way][next]
                val len = hypot(tx - cx, ty - cy)
                if (len >= remaining && len > 0.0) {
                    val f = remaining / len
                    px += cx + (tx - cx) * f; py += cy + (ty - cy) * f
                    remaining = 0.0
                    break
                }
                if (len > 0.01) { px += tx; py += ty }
                travelled += len
                remaining -= len
                cx = tx; cy = ty
                if (recordJunctions) junctions += Junction(key(ways[way].latE6[next], ways[way].lonE6[next]), travelled)
                val after = next + step
                // A junction on the way: which way will the car go? (Only with a plan, and only where roads meet.)
                if (plan != null && after in 0 until w.size && refsAt(key(w.latE6[next], w.lonE6[next])).size > 1) {
                    val heading = recentHeading(px, py) ?: endHeading(way, next, step)
                    val c = if (heading == null) null else decide(way, next, step, heading, travelled, plan, atEnd = false, used = used)
                    if (c != null && ++hops <= MAX_HOPS) {
                        way = c.way; step = c.dir; next = c.vertex + c.dir
                        plan.visited.add(way)
                        onto += WayAt(travelled, way)
                        used += edge(way, min(c.vertex, next))
                        continue
                    }
                }
                if (after in 0 until w.size) used += edge(way, min(next, after))
                next = after
            }
            return Path(px, py, junctions, onto)
        }

        /**
         * At vertex [v] of way [wi], arrived along [step] heading [heading]: the way the car will likely go on, or null
         * to stay on this way ([atEnd]: this way ends here, so null means nothing goes on). In order:
         *  - on a roundabout: round the ring to the planned exit ([planRing]), then out;
         *  - the indicator ([Plan.hint]): the first road off to that side within [HINT_WITHIN_M];
         *  - otherwise the most natural way on: the straightest, staying on the bigger road, this way preferred,
         *    service roads and slip roads only when nothing else goes on.
         */
        fun decide(wi: Int, v: Int, step: Int, heading: Double, travelled: Double, plan: Plan, atEnd: Boolean,
                   used: Set<Long> = emptySet()): Choice? {
            val cur = ways[wi]
            val k = key(cur.latE6[v], cur.lonE6[v])
            val ring = plan.ring
            if (cur.roundabout && ring != null && ring.key == k) {
                plan.ring = null
                return ring.exit
            }
            var best: Choice? = null
            var bestScore = Double.MAX_VALUE
            val hintNow = plan.hint != 0 && !plan.hintUsed && travelled in HINT_FROM_M..HINT_WITHIN_M
            val turningNow = plan.turning != 0 && travelled <= TURN_WITHIN_M
            val slowNow = plan.slowing && !plan.slowUsed && travelled <= SLOW_WITHIN_M
            var bestHinted = false
            for (r in refsAt(k)) {
                val w = ways[r.way]
                for (d in intArrayOf(1, -1)) {
                    val nv = r.vertex + d
                    if (nv < 0 || nv >= w.size) continue
                    if (r.way == wi && r.vertex == v && d == -step) continue          // back where it came from
                    if (edge(r.way, min(r.vertex, nv)) in used) continue               // round a block onto itself
                    if (if (d > 0) !w.allowsForward else !w.allowsBackward) continue
                    val same = r.way == wi && r.vertex == v
                    val pts = piece(r.way, r.vertex, d, 12.0)
                    if (pts.size < 2) continue
                    val brg = MapMatcher.bearing(pts.last().first - pts[0].first, pts.last().second - pts[0].second)
                    val turn = signed(brg - heading)   // positive = right
                    if (Math.abs(turn) > MAX_TURN_DEG && !same) continue
                    var score: Double
                    if (cur.roundabout) {
                        // On the ring with no exit planned here: round the ring.
                        score = if (w.roundabout) Math.abs(turn) else 1e6 + Math.abs(turn)
                    } else {
                        score = Math.abs(turn)
                        if (same) score -= STAY_BONUS
                        score += (w.cls - cur.cls).coerceAtLeast(0) * CLASS_STEP_PENALTY
                        if (w.cls == RoadWay.CLASS_SERVICE && cur.cls != RoadWay.CLASS_SERVICE) score += SERVICE_PENALTY
                        if (w.link && !cur.link) score += LINK_PENALTY
                        // What the owner usually does here, arriving this way.
                        plan.memory?.share(cur.latE6[v], cur.lonE6[v], heading, brg)?.let { score -= LEARN_BONUS * it }
                        // Slowing down towards it: turning off is a little likelier than straight on (only tips a close call).
                        if (slowNow && !w.roundabout && Math.abs(turn) in 45.0..135.0) score -= SLOW_BONUS
                        // Already turning that way, right at the junction: a road off to that side.
                        if (turningNow && !w.roundabout && turn * plan.turning > 0 && Math.abs(turn) in 35.0..160.0)
                            score = minOf(score, -TURN_BONUS + Math.abs(Math.abs(turn) - 90.0) * 0.3)
                    }
                    // Indicating: the road off to that side (the one nearest a quarter turn, at the first junction that has one).
                    val hinted = !cur.roundabout && hintNow && !w.roundabout && turn * plan.hint > 0 && Math.abs(turn) in 20.0..160.0
                    if (hinted) score = -HINT_BONUS + Math.abs(Math.abs(turn) - 90.0) * 0.3
                    if (score < bestScore) { bestScore = score; best = Choice(r.way, r.vertex, d); bestHinted = hinted }
                }
            }
            val b = best ?: return null
            if (!atEnd && b.way == wi && b.vertex == v && b.dir == step) return null    // straight on along this way
            if (bestHinted) plan.hintUsed = true
            if (!cur.roundabout) plan.slowUsed = true
            // Onto a roundabout: plan its exit now (straight on from the way the car came in, or as indicated).
            if (ways[b.way].roundabout && !cur.roundabout) {
                plan.ring = planRing(b.way, b.vertex, b.dir, plan.ringTarget(heading), plan.hint > 0 && !plan.hintUsed, plan.memory)
            }
            return b
        }

        /**
         * Round a roundabout from vertex [v] of ring way [wi] (direction [d]): the exits on the way (up to one lap)
         * and the one to take: the first one with [firstExit] (indicating right), else the one leaving closest to
         * [target] (the direction the car came in: straight on). [drivenDeg]: the car is on it already and
         * has gone this far round; an exit it has passed is not gone round for again, then it is the next one.
         * Null when the ring has no exit.
         */
        fun planRing(wi: Int, v: Int, d: Int, target: Double, firstExit: Boolean, memory: RouteMemory? = null, drivenDeg: Double? = null): RingPlan? {
            var way = wi; var at = v; var dir = d
            val startKey = key(ways[wi].latE6[v], ways[wi].lonE6[v])
            var dist = 0.0
            var best: RingPlan? = null; var bestDiff = Double.MAX_VALUE; var bestAt = 0.0; var next: RingPlan? = null
            var guard = 0
            while (dist < RING_MAX_M && guard++ < 400) {
                val w = ways[way]
                val nv = at + dir
                if (nv < 0 || nv >= w.size) {
                    // The ring goes on in another way (rings are often split): its roundabout continuation.
                    val k = key(w.latE6[at], w.lonE6[at])
                    val c = refsAt(k).firstNotNullOfOrNull { r ->
                        val rw = ways[r.way]
                        if (!rw.roundabout || (r.way == way && r.vertex == at)) null
                        else intArrayOf(1, -1).firstOrNull { dd -> (r.vertex + dd) in 0 until rw.size && (if (dd > 0) rw.allowsForward else rw.allowsBackward) }
                            ?.let { Choice(r.way, r.vertex, it) }
                    } ?: return best
                    way = c.way; at = c.vertex; dir = c.dir
                    continue
                }
                dist += hypot(xs[way][nv] - xs[way][at], ys[way][nv] - ys[way][at])
                val inBrg = MapMatcher.bearing(xs[way][nv] - xs[way][at], ys[way][nv] - ys[way][at])
                at = nv
                val k = key(w.latE6[at], w.lonE6[at])
                if (k == startKey) break                                   // once round
                // The owner usually goes on round here, arriving like this: no exit at this point.
                val stay = (memory?.share(w.latE6[at], w.lonE6[at], inBrg, ringOnBearing(way, at, dir) ?: inBrg) ?: 0f) >= 0.5f
                for (r in refsAt(k)) {
                    val rw = ways[r.way]
                    if (rw.roundabout) continue
                    for (dd in intArrayOf(1, -1)) {
                        if ((r.vertex + dd) !in 0 until rw.size) continue
                        if (if (dd > 0) !rw.allowsForward else !rw.allowsBackward) continue
                        val pts = piece(r.way, r.vertex, dd, 12.0)
                        if (pts.size < 2) continue
                        val brg = MapMatcher.bearing(pts.last().first - pts[0].first, pts.last().second - pts[0].second)
                        val plan = RingPlan(k, Choice(r.way, r.vertex, dd))
                        if (firstExit) return plan
                        // The exit the owner usually takes from here: that one (the indicator still comes first).
                        if (!stay && (memory?.share(w.latE6[at], w.lonE6[at], inBrg, brg) ?: 0f) >= 0.5f) return plan
                        val diff = MapMatcher.angleDiff(brg, target)
                        if (next == null && !stay) next = plan
                        if (diff < bestDiff) { bestDiff = diff; best = plan; bestAt = dist }
                    }
                }
            }
            val passed = drivenDeg != null && drivenDeg + 360.0 * bestAt / dist > 360.0     // more than once round to get there
            return if (passed) next ?: best else best
        }

        /** The ring's own direction on from vertex [v] of way [wi] going [d] (12 m on), or null at the way's end. */
        private fun ringOnBearing(wi: Int, v: Int, d: Int): Double? {
            val pts = piece(wi, v, d, 12.0)
            return if (pts.size < 2) null else MapMatcher.bearing(pts.last().first - pts[0].first, pts.last().second - pts[0].second)
        }

        /** Every roundabout way connected to the ones in [seed] (a ring is often several ways). */
        fun ringWays(seed: Set<Int>): List<Int> {
            val out = HashSet<Int>(); val todo = ArrayDeque(seed.filter { ways[it].roundabout })
            while (todo.isNotEmpty()) {
                val wi = todo.removeFirst()
                if (!out.add(wi)) continue
                val w = ways[wi]
                for (v in intArrayOf(0, w.size - 1)) for (r in refsAt(key(w.latE6[v], w.lonE6[v]))) if (ways[r.way].roundabout && r.way !in out) todo += r.way
            }
            return out.sorted()
        }

        /** The direction way [wi] arrives at vertex [v] in, travelling along [step] (degrees), or null. */
        private fun endHeading(wi: Int, v: Int, step: Int): Double? {
            var u = v - step
            while (u in 0 until ways[wi].size && hypot(xs[wi][v] - xs[wi][u], ys[wi][v] - ys[wi][u]) < 0.5) u -= step
            if (u !in 0 until ways[wi].size) return null
            return MapMatcher.bearing(xs[wi][v] - xs[wi][u], ys[wi][v] - ys[wi][u])
        }

        /** Direction of the last ~15 m of the path so far (degrees), or null if there is none. */
        private fun recentHeading(px: List<Double>, py: List<Double>): Double? {
            val n = px.size
            if (n < 2) return null
            val ex = px[n - 1]; val ey = py[n - 1]
            var i = n - 2
            while (i > 0 && hypot(ex - px[i], ey - py[i]) < 15.0) i--
            val dx = ex - px[i]; val dy = ey - py[i]
            if (hypot(dx, dy) < 0.05) return null
            return MapMatcher.bearing(dx, dy)
        }

        class Choice(val way: Int, val vertex: Int, val dir: Int)
        /** A roundabout's exit: at the ring vertex [key], onto [exit]. */
        class RingPlan(val key: Long, val exit: Choice)

        /** Of the ways that continue from vertex [k], the one whose start points closest to [heading]. */
        private fun choose(k: Long, curWay: Int, curVertex: Int, heading: Double, against: Boolean): Choice? {
            var best: Choice? = null
            var bestDiff = MAX_TURN_DEG
            for (r in refsAt(k)) {
                if (r.way == curWay && r.vertex == curVertex) continue
                val w = ways[r.way]
                for (d in intArrayOf(1, -1)) {
                    val nv = r.vertex + d
                    if (nv < 0 || nv >= w.size) continue
                    // May a car drive from this vertex along d? (Walking the road behind us, the car drove it the other way round.)
                    val drives = if (against) -d else d
                    if (if (drives > 0) !w.allowsForward else !w.allowsBackward) continue
                    val pts = piece(r.way, r.vertex, d, 12.0)
                    if (pts.size < 2) continue
                    val diff = MapMatcher.angleDiff(heading, MapMatcher.bearing(pts.last().first - pts[0].first, pts.last().second - pts[0].second))
                    if (diff < bestDiff) { bestDiff = diff; best = Choice(r.way, r.vertex, d) }
                }
            }
            return best
        }

        /** [length] metres of way [wi] from vertex [v] in direction [d] (+1 / -1), as (east, north) metres. */
        fun piece(wi: Int, v: Int, d: Int, length: Double): List<Pair<Double, Double>> {
            val out = ArrayList<Pair<Double, Double>>()
            var cx = xs[wi][v]; var cy = ys[wi][v]
            out += cx to cy
            var remaining = length
            var i = v + d
            while (i in 0 until ways[wi].size && remaining > 1e-6) {
                val tx = xs[wi][i]; val ty = ys[wi][i]
                val len = hypot(tx - cx, ty - cy)
                if (len >= remaining && len > 0.0) {
                    val f = remaining / len
                    out += (cx + (tx - cx) * f) to (cy + (ty - cy) * f)
                    break
                }
                if (len > 0.01) out += tx to ty
                remaining -= len
                cx = tx; cy = ty
                i += d
            }
            return out
        }
    }
}
