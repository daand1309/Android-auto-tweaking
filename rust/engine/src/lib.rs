//! The app's logic, with nothing of Android in it. Pure: values in, values out, time passed in.
//! The road engine: `pack` reads the maps, `matcher` finds the road the car is on, `net` guesses the way it will go,
//! `ahead` and `marks` make the picture of it, `tracker` keeps it all going from fix to fix and `wire` hands it to Kotlin.
//! `traffic` reads the live jams and garage spaces.

mod ahead;
pub mod brain;
pub mod car;
mod events;
mod geo;
mod lanes;
mod marks;
pub mod matcher;
pub mod memory;
mod net;
pub mod pack;
pub mod surface;
pub mod tracker;
pub mod traffic;
pub mod wire;

pub use ahead::Maps;
pub use lanes::Moved;

/// For the drive log, so a log says which engine ran.
pub const VERSION: &str = env!("CARGO_PKG_VERSION");
