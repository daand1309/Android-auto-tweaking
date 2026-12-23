//! The offline maps (`roads-nl.bin` and the others of the `roads` release), as `tools/roads/build_*.py` write them; the
//! Kotlin readers (`com.daand.drivemusic.roads`) describe the formats. Read from the file a piece at a time.
//! A damaged file gives no map, a damaged tile an empty one: never a panic.

use std::cell::{Cell, RefCell};
use std::collections::{HashMap, HashSet};
use std::fs::File;
use std::os::unix::fs::FileExt;
use std::path::Path;
use std::sync::Arc;

use crate::geo::{self, Frame, M_PER_DEG};

/// A pack's file.
struct Bytes {
    file: File,
    len: u64,
}

impl Bytes {
    fn open(path: &Path) -> Option<Bytes> {
        let file = File::open(path).ok()?;
        let len = file.metadata().ok()?.len();
        Some(Bytes { file, len })
    }
    fn read(&self, at: u64, n: u64) -> Option<Vec<u8>> {
        if at.checked_add(n)? > self.len {
            return None;
        }
        let mut b = vec![0; n as usize];
        self.file.read_exact_at(&mut b, at).ok()?;
        Some(b)
    }
}

struct Reader<'a>(&'a [u8]);

impl<'a> Reader<'a> {
    fn take(&mut self, n: usize) -> Option<&'a [u8]> {
        let (a, b) = self.0.split_at_checked(n)?;
        self.0 = b;
        Some(a)
    }
    fn u8(&mut self) -> Option<u8> {
        Some(self.take(1)?[0])
    }
    fn u16(&mut self) -> Option<u16> {
        Some(u16::from_le_bytes(self.take(2)?.try_into().ok()?))
    }
    fn i32(&mut self) -> Option<i32> {
        Some(i32::from_le_bytes(self.take(4)?.try_into().ok()?))
    }
    fn varint(&mut self) -> Option<i32> {
        let mut n = 0;
        for shift in (0..35).step_by(7) {
            let b = self.u8()? as i32;
            n |= (b & 0x7F) << shift;
            if b < 0x80 {
                return Some(n);
            }
        }
        None
    }
    fn zigzag(&mut self) -> Option<i32> {
        let z = self.varint()?;
        Some((z as u32 >> 1) as i32 ^ -(z & 1))
    }
    /// A number that must lie in `range`.
    fn count(&mut self, range: std::ops::RangeInclusive<i32>) -> Option<usize> {
        self.varint()
            .filter(|n| range.contains(n))
            .map(|n| n as usize)
    }
    fn text(&mut self, n: usize) -> Option<Arc<str>> {
        Some(String::from_utf8_lossy(self.take(n)?).into())
    }
}

/// The square (1e-6 degrees) round a place: south, north, west, east.
fn square(lat: f64, lon: f64, radius: f64) -> [f64; 4] {
    let d_lat = radius / M_PER_DEG * 1e6;
    let d_lon = radius / (M_PER_DEG * lat.to_radians().cos()) * 1e6;
    let (la, lo) = (lat * 1e6, lon * 1e6);
    [la - d_lat, la + d_lat, lo - d_lon, lo + d_lon]
}

/// When it was last asked for, and what is in it.
type Kept<T> = (u64, Arc<[T]>);

/// A map in tiles: an index of them, each read when it is asked for and the last few kept.
struct Tiles<T> {
    bytes: Bytes,
    version: i32,
    /// The header's last number (the buildings' step).
    extra: i32,
    index: Vec<[u32; 3]>,
    lat: i32,
    lon: i32,
    keep: usize,
    cache: RefCell<HashMap<u32, Kept<T>>>,
    asked: Cell<u64>,
}

impl<T> Tiles<T> {
    const HEADER: u64 = 48;

    fn open(path: &Path, magic: &str, newest: i32, keep: usize) -> Option<Tiles<T>> {
        let bytes = Bytes::open(path)?;
        let head = bytes.read(0, Self::HEADER)?;
        let mut r = Reader(&head);
        if r.take(4)? != magic.as_bytes() {
            return None;
        }
        let version = r.i32().filter(|v| (1..=newest).contains(v))?;
        r.take(20)?; // the build date and the area it covers
        let lat = r.i32().filter(|v| *v > 0)?;
        let lon = r.i32().filter(|v| *v > 0)?;
        let count = u64::try_from(r.i32()?).ok()?;
        r.take(4)?;
        let extra = r.i32()?;
        let index = bytes.read(Self::HEADER, 12 * count)?;
        let le = |b: &[u8]| u32::from_le_bytes([b[0], b[1], b[2], b[3]]);
        let index = index
            .as_chunks::<12>()
            .0
            .iter()
            .map(|b| [le(b), le(&b[4..]), le(&b[8..])])
            .collect();
        Some(Tiles {
            bytes,
            version,
            extra,
            index,
            lat,
            lon,
            keep,
            cache: RefCell::default(),
            asked: Cell::default(),
        })
    }

    /// A tile's things; none when there is no such tile or it is damaged.
    fn tile(&self, row: i32, col: i32, decode: impl Fn(&[u8]) -> Option<Vec<T>>) -> Arc<[T]> {
        let key = (row << 16 | col) as u32;
        let now = self.asked.get() + 1;
        self.asked.set(now);
        let mut cache = self.cache.borrow_mut();
        if let Some((at, t)) = cache.get_mut(&key) {
            *at = now;
            return t.clone();
        }
        let read = || {
            let [_, at, len] = self.index[self.index.binary_search_by_key(&key, |t| t[0]).ok()?];
            decode(&self.bytes.read(at.into(), len.into())?)
        };
        let t: Arc<[T]> = read().unwrap_or_default().into();
        cache.insert(key, (now, t.clone()));
        if cache.len() > self.keep
            && let Some(old) = cache.iter().min_by_key(|(_, v)| v.0).map(|(k, _)| *k)
        {
            cache.remove(&old);
        }
        t
    }
}

pub const SERVICE: u8 = 8;
pub const LIVING_STREET: u8 = 7;

/// One road: its attributes and its middle line, in the direction OpenStreetMap drew it.
pub struct Way {
    /// The same in every tile it touches.
    pub id: i32,
    /// 0 motorway .. 8 service; 9 a cycle path, 10 a sidewalk.
    pub class: u8,
    pub link: bool,
    pub roundabout: bool,
    pub bridge: bool,
    pub tunnel: bool,
    /// 0 no, 1 along the drawing direction, 2 against it.
    oneway: u8,
    /// Both directions (one-way: the carriageway); 0 = not known.
    pub lanes: i32,
    /// Decimetres, 0 = not known.
    pub width_dm: i32,
    /// km/h, 0 = not known.
    pub max_speed: i32,
    /// Latitude, longitude, 1e-6 degrees: at least two. Roads that meet share the exact point.
    pub points: Vec<[i32; 2]>,
    pub marks: LaneMarks,
    pub name: Option<Arc<str>>,
}

impl Way {
    /// May a car drive it this way (1: along the drawing direction, -1: against it)?
    pub fn allows(&self, dir: i32) -> bool {
        self.oneway != if dir > 0 { 2 } else { 1 }
    }
    pub fn is_oneway(&self) -> bool {
        self.oneway != 0
    }
    pub fn last(&self) -> i32 {
        self.points.len() as i32 - 1
    }
}

/// To sort roads nearest first: to the millimetre, and of two equally near (they meet there) always the same one first.
pub fn nearness(m: f64, way: &Way) -> (i64, i32) {
    ((m * 1000.0).round() as i64, way.id)
}

/// What is painted on a road; right and left of the drawing direction.
#[derive(Default)]
pub struct LaneMarks {
    /// The arrows in every lane, left to right, driving along and against the drawing direction.
    pub turn: [Option<Vec<u8>>; 2],
    /// Right, left: 0 no cycle lane, 1 a marked one, 2 a suggestion.
    pub cycle: [u8; 2],
    pub bus: [bool; 2],
    pub shoulder: [bool; 2],
}

pub struct RoadPack(Tiles<Arc<Way>>);

impl RoadPack {
    pub const ROADS: &str = "DMRP";
    pub const CYCLE_PATHS: &str = "DMCP";
    pub const SIDEWALKS: &str = "DMSW";
    const NEWEST: i32 = 3;

    pub fn open(path: &Path, magic: &str) -> Option<RoadPack> {
        Tiles::open(path, magic, Self::NEWEST, 24).map(RoadPack)
    }

    /// The roads with any part within `radius` metres, nearest first.
    pub fn near(&self, lat: f64, lon: f64, radius: f64) -> Vec<Arc<Way>> {
        let [la0, la1, lo0, lo1] = square(lat, lon, radius).map(|x| x.floor() as i32);
        if la0 < 0 || lo0 < 0 {
            return vec![];
        }
        let frame = Frame::new(lat, lon);
        let mut seen = HashSet::new();
        let mut out = vec![];
        let t = &self.0;
        for row in la0 / t.lat..=la1 / t.lat {
            for col in lo0 / t.lon..=lo1 / t.lon {
                let corner = [row.wrapping_mul(t.lat), col.wrapping_mul(t.lon)];
                for w in t.tile(row, col, |b| ways(b, t.version, corner)).iter() {
                    if !seen.insert(w.id) {
                        continue;
                    }
                    let d = w
                        .points
                        .array_windows()
                        .map(|&[a, b]| geo::nearest(frame.e6(a), frame.e6(b), [0.0; 2]).1)
                        .fold(f64::MAX, f64::min);
                    if d <= radius {
                        out.push((d, w.clone()));
                    }
                }
            }
        }
        out.sort_by_key(|(d, w)| nearness(*d, w));
        out.into_iter().map(|(_, w)| w).collect()
    }
}

fn ways(tile: &[u8], version: i32, corner: [i32; 2]) -> Option<Vec<Arc<Way>>> {
    let mut r = Reader(tile);
    let mut names = vec![];
    if version >= 3 {
        for _ in 0..r.count(0..=100_000)? {
            let n = r.count(0..=1024)?;
            names.push(r.text(n)?);
        }
    }
    let mut out = vec![];
    let mut id = 0i32;
    for _ in 0..r.count(0..=i32::MAX)? {
        id = id.wrapping_add(r.varint()?);
        let (a, b) = (r.u8()?, r.u8()?);
        let lanes = if b & 0x20 != 0 { r.u8()?.into() } else { 0 };
        let width_dm = if b & 0x40 != 0 { r.varint()? } else { 0 };
        let max_speed = if b & 0x80 != 0 { r.u8()?.into() } else { 0 };
        let mut marks = LaneMarks::default();
        if version >= 2 {
            let (x, y) = (r.u8()?, r.u8()?);
            for (dir, turn) in marks.turn.iter_mut().enumerate() {
                if x & (1 << dir) != 0 {
                    let n = r.u8().filter(|n| (1..=8).contains(n))?;
                    *turn = Some(r.take(n.into())?.to_vec());
                }
            }
            marks.cycle = [x >> 2 & 3, x >> 4 & 3];
            marks.bus = [x & 0x40 != 0, x & 0x80 != 0];
            marks.shoulder = [y & 1 != 0, y & 2 != 0];
        }
        let mut name = None;
        if version >= 3 {
            let i = r.count(0..=names.len() as i32)?;
            name = i.checked_sub(1).map(|i| names[i].clone());
        }
        let mut at = corner;
        let points = (0..r.count(2..=100_000)?)
            .map(|_| {
                at[0] = at[0].wrapping_add(r.zigzag()?);
                at[1] = at[1].wrapping_add(r.zigzag()?);
                Some(at)
            })
            .collect::<Option<_>>()?;
        out.push(Arc::new(Way {
            id,
            class: a & 15,
            link: a & 0x10 != 0,
            roundabout: a & 0x20 != 0,
            bridge: a & 0x40 != 0,
            tunnel: a & 0x80 != 0,
            oneway: b & 3,
            lanes,
            width_dm,
            max_speed,
            points,
            marks,
            name,
        }));
    }
    Some(out)
}

/// An outline on the ground: a house, a car park, water or green.
pub struct Block {
    /// Latitude, longitude, 1e-6 degrees; not closed.
    pub points: Vec<[i32; 2]>,
    /// Half metres; in the land map what it is (1 water, 2 green, 3 wood).
    pub height: u8,
    pub centre: [i32; 2],
}

pub struct BlockPack(Tiles<Arc<Block>>);

impl BlockPack {
    pub fn open(path: &Path) -> Option<BlockPack> {
        Tiles::open(path, "DMRB", 1, 16)
            .filter(|t| t.extra > 0 && t.lat % t.extra == 0 && t.lon % t.extra == 0)
            .map(BlockPack)
    }

    /// Those whose middle is within `radius` metres, nearest first.
    pub fn near(&self, lat: f64, lon: f64, radius: f64) -> Vec<Arc<Block>> {
        let [la0, la1, lo0, lo1] = square(lat, lon, radius).map(|x| x as i32);
        if la0 < 0 || lo0 < 0 {
            return vec![];
        }
        let frame = Frame::new(lat, lon);
        let mut out = vec![];
        let t = &self.0;
        for row in la0 / t.lat..=la1 / t.lat {
            for col in lo0 / t.lon..=lo1 / t.lon {
                let corner = [
                    row.wrapping_mul(t.lat) / t.extra,
                    col.wrapping_mul(t.lon) / t.extra,
                ];
                for b in t.tile(row, col, |b| blocks(b, t.extra, corner)).iter() {
                    let [la, lo] = b.centre;
                    let d = geo::len(frame.e6(b.centre));
                    if (la0..=la1).contains(&la) && (lo0..=lo1).contains(&lo) && d <= radius {
                        out.push((d, b.clone()));
                    }
                }
            }
        }
        out.sort_by(|a, b| a.0.total_cmp(&b.0));
        out.into_iter().map(|(_, b)| b).collect()
    }
}

fn blocks(tile: &[u8], step: i32, corner: [i32; 2]) -> Option<Vec<Arc<Block>>> {
    let raw = miniz_oxide::inflate::decompress_to_vec_zlib_with_limit(tile, 16 << 20).ok()?;
    let mut r = Reader(&raw);
    let mut first = corner;
    (0..r.count(0..=1_000_000)?)
        .map(|_| {
            let n = r.count(3..=1000)?;
            let height = r.u8()?;
            let mut at = first;
            let mut points = Vec::with_capacity(n);
            for i in 0..n {
                at[0] = at[0].wrapping_add(r.zigzag()?);
                at[1] = at[1].wrapping_add(r.zigzag()?);
                if i == 0 {
                    first = at;
                }
                points.push(at.map(|x| x.wrapping_mul(step)));
            }
            let mean =
                |k: usize| (points.iter().map(|p| p[k] as f64).sum::<f64>() / n as f64) as i32;
            let centre = [mean(0), mean(1)];
            Some(Arc::new(Block {
                points,
                height,
                centre,
            }))
        })
        .collect()
}

/// A piece of the ground as it really lies there (the BGT's outlines): a road, a pavement, an island ...
pub struct Surface {
    /// [`ROAD`] ..= [`ISLAND`].
    pub kind: u8,
    /// -1 below the ground, 0 on it, 1 above.
    pub level: i8,
    /// Latitude, longitude, 1e-6 degrees; anticlockwise, not closed.
    pub points: Vec<[i32; 2]>,
    /// Roads: what runs along the sides, as (sides, edge) from the first point on.
    pub edges: Vec<(u32, u8)>,
}

pub const ROAD: u8 = 1;
pub const BRICK: u8 = 2;
pub const CYCLE: u8 = 3;
pub const ISLAND: u8 = 7;

pub struct SurfacePack(Tiles<Arc<Surface>>);

impl SurfacePack {
    pub fn open(path: &Path) -> Option<SurfacePack> {
        Tiles::open(path, "DMSF", 1, 12).map(SurfacePack)
    }

    /// Those that come within `radius` metres (a square, near enough: they are pieces of 130 m at most).
    pub fn near(&self, lat: f64, lon: f64, radius: f64) -> Vec<Arc<Surface>> {
        let [la0, la1, lo0, lo1] = square(lat, lon, radius).map(|x| x as i32);
        if la0 < 0 || lo0 < 0 {
            return vec![];
        }
        let t = &self.0;
        let mut out = vec![];
        for row in la0 / t.lat..=la1 / t.lat {
            for col in lo0 / t.lon..=lo1 / t.lon {
                let corner = [row.wrapping_mul(t.lat), col.wrapping_mul(t.lon)];
                for s in t.tile(row, col, |b| surfaces(b, corner)).iter() {
                    let within = |k: usize, from: i32, to: i32| {
                        s.points.iter().any(|p| p[k] >= from) && s.points.iter().any(|p| p[k] <= to)
                    };
                    if within(0, la0, la1) && within(1, lo0, lo1) {
                        out.push(s.clone());
                    }
                }
            }
        }
        out
    }
}

fn surfaces(tile: &[u8], corner: [i32; 2]) -> Option<Vec<Arc<Surface>>> {
    let raw = miniz_oxide::inflate::decompress_to_vec_zlib_with_limit(tile, 16 << 20).ok()?;
    let mut r = Reader(&raw);
    let mut first = corner;
    (0..r.count(0..=1_000_000)?)
        .map(|_| {
            let head = r.u8()?;
            let kind = head & 15;
            let level = match head >> 4 {
                0 => 0,
                1 => 1,
                2 => -1,
                _ => return None,
            };
            let n = r.count(3..=100_000)?;
            let mut at = first;
            let mut points = Vec::with_capacity(n);
            for i in 0..n {
                at[0] = at[0].wrapping_add(r.zigzag()?);
                at[1] = at[1].wrapping_add(r.zigzag()?);
                if i == 0 {
                    first = at;
                }
                points.push(at);
            }
            let mut edges = vec![];
            let mut sides = 0;
            while kind <= BRICK && sides < n as u32 {
                let run = r.count(8..=8 * n as i32 + 7)? as u32;
                sides += run >> 3;
                edges.push((run >> 3, (run & 7) as u8));
            }
            (sides <= n as u32 && (ROAD..=ISLAND).contains(&kind)).then(|| {
                Arc::new(Surface {
                    kind,
                    level,
                    points,
                    edges,
                })
            })
        })
        .collect()
}

/// Points sorted by latitude, `N` bytes each: latitude, longitude, then what they are. Some with names after them.
struct Points<const N: usize> {
    bytes: Bytes,
    count: u64,
    names: Vec<Arc<str>>,
}

impl<const N: usize> Points<N> {
    const HEADER: u64 = 20;

    fn open(path: &Path, magic: &str) -> Option<Points<N>> {
        let bytes = Bytes::open(path)?;
        let head = bytes.read(0, Self::HEADER)?;
        let mut r = Reader(&head);
        if r.take(4)? != magic.as_bytes() || r.i32()? != 1 {
            return None;
        }
        r.take(4)?;
        let count = u64::try_from(r.i32()?).ok().filter(|n| *n <= 5_000_000)?;
        let named = r.i32()?;
        let end = Self::HEADER + N as u64 * count;
        let tail = bytes.read(end, bytes.len.checked_sub(end)?)?;
        let mut r = Reader(&tail);
        let names = (0..named)
            .map(|_| {
                let n = r.u16()?;
                r.text(n.into())
            })
            .collect::<Option<_>>()?;
        r.0.is_empty().then_some(Points {
            bytes,
            count,
            names,
        })
    }

    fn latitude(&self, i: u64) -> Option<i32> {
        Reader(&self.bytes.read(Self::HEADER + N as u64 * i, 4)?).i32()
    }

    /// Those in the square round a place: where each is and what the rest of it says.
    fn near(&self, lat: f64, lon: f64, radius: f64) -> Option<Vec<([i32; 2], [u8; N])>> {
        let [la0, la1, lo0, lo1] = square(lat, lon, radius).map(|x| x as i32);
        let first = |from: i64| {
            let (mut a, mut b) = (0, self.count);
            while a < b {
                let m = (a + b) / 2;
                if i64::from(self.latitude(m)?) < from {
                    a = m + 1;
                } else {
                    b = m;
                }
            }
            Some(a)
        };
        let (a, b) = (first(la0.into())?, first(i64::from(la1) + 1)?);
        let n = N as u64;
        let some = self
            .bytes
            .read(Self::HEADER + n * a, n * b.checked_sub(a)?)?;
        let mut out = vec![];
        for rest in some.as_chunks::<N>().0 {
            let mut r = Reader(rest);
            let at = [r.i32()?, r.i32()?];
            if (lo0..=lo1).contains(&at[1]) {
                out.push((at, *rest));
            }
        }
        Some(out)
    }
}

/// A traffic light, a marking or a tree.
pub struct Point {
    pub at: [i32; 2],
    pub kind: u8,
    /// The direction of travel it is for, degrees clockwise from north; none: every direction, or not known.
    pub facing: Option<f64>,
}

pub struct PointPack(Points<10>);

impl PointPack {
    pub const LIGHTS: &str = "DMTL";
    pub const MARKINGS: &str = "DMMK";
    pub const TREES: &str = "DMTR";

    pub fn open(path: &Path, magic: &str) -> Option<PointPack> {
        Points::open(path, magic).map(PointPack)
    }
    pub fn near(&self, lat: f64, lon: f64, radius: f64) -> Vec<Point> {
        let frame = Frame::new(lat, lon);
        let all = self.0.near(lat, lon, radius).unwrap_or_default();
        all.into_iter()
            .filter(|(at, _)| geo::len(frame.e6(*at)) <= radius)
            .map(|(at, b)| Point {
                at,
                kind: b[8],
                facing: (b[9] < 240).then(|| f64::from(b[9]) * 1.5),
            })
            .collect()
    }
}

pub struct Sign {
    pub at: [i32; 2],
    pub code: u8,
    pub facing: f64,
    /// A speed sign's km/h.
    pub value: i32,
    /// The place's name on its sign.
    pub text: Option<Arc<str>>,
}

pub struct SignPack(Points<12>);

impl SignPack {
    pub fn open(path: &Path) -> Option<SignPack> {
        Points::open(path, "DMTS").map(SignPack)
    }
    pub fn near(&self, lat: f64, lon: f64, radius: f64) -> Vec<Sign> {
        let all = self.0.near(lat, lon, radius).unwrap_or_default();
        all.into_iter()
            .map(|(at, b)| {
                let v = u16::from_le_bytes([b[10], b[11]]);
                let named = matches!(b[8], 9 | 10 | 20); // a town begins, ends; another municipality
                Sign {
                    at,
                    code: b[8],
                    facing: f64::from(b[9]) * 1.5,
                    value: if named { 0 } else { v.into() },
                    text: self.0.names.get(usize::from(v)).filter(|_| named).cloned(),
                }
            })
            .collect()
    }
}

pub struct Shop {
    pub at: [i32; 2],
    pub category: u8,
    pub name: Arc<str>,
}

pub struct ShopPack(Points<12>);

impl ShopPack {
    pub fn open(path: &Path) -> Option<ShopPack> {
        Points::open(path, "DMPL").map(ShopPack)
    }
    pub fn near(&self, lat: f64, lon: f64, radius: f64) -> Vec<Shop> {
        let all = self.0.near(lat, lon, radius).unwrap_or_default();
        all.into_iter()
            .map(|(at, b)| {
                let i = usize::from(b[9]) << 16 | usize::from(u16::from_le_bytes([b[10], b[11]]));
                Shop {
                    at,
                    category: b[8],
                    name: self.0.names.get(i).cloned().unwrap_or_default(),
                }
            })
            .collect()
    }
}
