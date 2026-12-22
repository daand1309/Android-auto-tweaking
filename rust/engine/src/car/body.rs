//! The doors, lamps and pedals as the ASX's body computer (ETACS) reports them. Kotlin's `Body` says how that was found.

/// The blocks read, in this order.
pub const BLOCKS: [u8; 3] = [0x7E, 0x7A, 0x73];

/// Block, byte, bit, and whether the bit says "shut" - in the order of Kotlin's `Body`: driver's, passenger's, rear left
/// and rear right door, tailgate, bonnet open; side lights, low beam, high beam, front and rear fog, wipers; indicating
/// left and right, the indicator lamps; brake, reverse, locked.
const BITS: [(u8, usize, u8, bool); 18] = [
    (0x7E, 0, 1, true),
    (0x7E, 0, 2, true),
    (0x7E, 0, 4, true),
    (0x7E, 0, 3, true),
    (0x7E, 0, 5, true),
    (0x7E, 1, 3, true),
    (0x73, 0, 0, false),
    (0x73, 0, 1, false),
    (0x7A, 0, 0, false),
    (0x7A, 0, 1, false),
    (0x7A, 2, 4, false),
    (0x7E, 4, 5, false),
    (0x73, 0, 3, false),
    (0x73, 0, 4, false),
    (0x7A, 1, 0, false),
    (0x7E, 4, 4, false),
    (0x7E, 4, 3, false),
    (0x7E, 2, 0, false),
];

/// What the blocks say (none: its block didn't answer), or none when nothing answered.
pub fn decode(blocks: &[(u8, Vec<u8>)]) -> Option<[Option<bool>; 18]> {
    let bit = |(block, byte, bit, shut): (u8, usize, u8, bool)| {
        let bytes = &blocks.iter().find(|b| b.0 == block)?.1;
        Some((bytes.get(byte)? >> bit & 1 == 1) != shut)
    };
    (!blocks.is_empty()).then(|| BITS.map(bit))
}
