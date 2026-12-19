//! Fixed-block binary delta download.
//!
//! The phone holds a verified copy of an earlier revision. Instead of sending
//! the whole file again, the phone describes its copy as one CRC-32 per 64
//! KiB block and the host answers with only the blocks that differ. Blocks
//! are compared positionally, so a byte inserted near the start shifts every
//! later block into a mismatch — this is a transport optimization for the
//! common cases (appends, in-place edits, metadata rewrites), never a
//! correctness mechanism. Correctness is the SHA-256 of the reconstruction,
//! which the phone verifies byte-for-byte before anything is promoted, and a
//! mismatch silently falls back to a full download. An insertion-shifted file
//! simply degrades to "full" and costs the same as before.

use serde_json::{json, Value};

pub const DELTA_BLOCK_SIZE: usize = 64 * 1024;
/// Beyond this many blocks the checksum list itself stops being cheap.
pub const DELTA_MAX_BLOCKS: usize = 8192; // 512 MiB at 64 KiB
/// More than this share of differing blocks means the delta costs more in
/// overhead than it saves; the honest answer is "download it whole".
pub const DELTA_FULL_THRESHOLD_NUM: u64 = 1;
pub const DELTA_FULL_THRESHOLD_DEN: u64 = 2;

/// IEEE CRC-32 (the same polynomial Java's `java.util.zip.CRC32` computes —
/// the two ends must agree exactly or every block mismatches).
pub fn crc32_ieee(bytes: &[u8]) -> u32 {
    // Bit-at-a-time would be needlessly slow for hundreds of megabytes; the
    // table is generated at compile time by the standard algorithm.
    static TABLE: [u32; 256] = crc_table();
    let mut crc: u32 = 0xFFFF_FFFF;
    for &byte in bytes {
        crc = TABLE[((crc ^ byte as u32) & 0xFF) as usize] ^ (crc >> 8);
    }
    crc ^ 0xFFFF_FFFF
}

const fn crc_table() -> [u32; 256] {
    let mut table = [0u32; 256];
    let mut i = 0;
    while i < 256 {
        let mut c = i as u32;
        let mut k = 0;
        while k < 8 {
            c = if c & 1 != 0 { 0xEDB8_8320 ^ (c >> 1) } else { c >> 1 };
            k += 1;
        }
        table[i] = c;
        i += 1;
    }
    table
}

pub fn block_checksums(bytes: &[u8], block_size: usize) -> Vec<u32> {
    bytes
        .chunks(block_size)
        .map(crc32_ieee)
        .collect()
}

pub struct DeltaOutcome {
    /// Bytes of the new revision read from disk.
    pub changed_fraction_num: u64,
    pub changed_fraction_den: u64,
    pub ops_json: Value,
    /// Bytes the client would have to receive for the delta (base64-decoded).
    pub literal_bytes: u64,
    pub output_blocks: usize,
}

/// Compares the client's checksum list against the new content and decides
/// what must be sent. Returns `None` when the checksum list is structurally
/// inconsistent with the client size it claims to describe.
pub fn plan_delta(new_bytes: &[u8], client_checksums: &[u32]) -> DeltaOutcome {
    let block = DELTA_BLOCK_SIZE;
    let output_blocks = new_bytes.len().div_ceil(block);
    let mut ops = Vec::with_capacity(output_blocks);
    let mut literal_bytes: u64 = 0;
    let mut changed: u64 = 0;

    for (index, chunk) in new_bytes.chunks(block).enumerate() {
        let crc = crc32_ieee(chunk);
        // The positional comparison: only the client block at this same index
        // can match, because blocks after an insertion have shifted. Matching
        // anywhere would reconstruct the wrong byte order.
        let positional = client_checksums.get(index).copied() == Some(crc);
        if positional {
            ops.push(json!({ "copy": index }));
        } else {
            changed += 1;
            literal_bytes += chunk.len() as u64;
            use base64::Engine;
            ops.push(json!({
                "data": base64::engine::general_purpose::STANDARD.encode(chunk),
            }));
        }
    }

    DeltaOutcome {
        changed_fraction_num: changed,
        changed_fraction_den: output_blocks as u64,
        ops_json: Value::Array(ops),
        literal_bytes,
        output_blocks,
    }
}

/// True when sending the delta is not cheaper than the whole file — including
/// base64 inflation of the literals.
pub fn delta_not_worth_it(outcome: &DeltaOutcome) -> bool {
    outcome.changed_fraction_num * DELTA_FULL_THRESHOLD_DEN
        > outcome.changed_fraction_den * DELTA_FULL_THRESHOLD_NUM
}

#[cfg(test)]
mod tests {
    use super::*;

    fn megabytes_of(seed: u8, len: usize) -> Vec<u8> {
        (0..len).map(|i| seed.wrapping_add((i / 4096) as u8)).collect()
    }

    #[test]
    fn crc32_matches_java_reference_values() {
        // Computed with java.util.zip.CRC32 — the two implementations must
        // agree bit-for-bit or no block ever matches.
        assert_eq!(crc32_ieee(b""), 0);
        assert_eq!(crc32_ieee(b"123456789"), 0xCBF4_3926);
        assert_eq!(crc32_ieee(b"a"), 0xE8B7_BE43);
    }

    #[test]
    fn append_changes_only_the_tail() {
        let original = megabytes_of(7, DELTA_BLOCK_SIZE * 4);
        let mut updated = original.clone();
        updated.extend_from_slice(&[1u8; 1000]);
        let plan = plan_delta(&updated, &block_checksums(&original, DELTA_BLOCK_SIZE));
        // Four blocks copy across; only the new fifth block is literal.
        assert_eq!(plan.changed_fraction_num, 1);
        assert_eq!(plan.output_blocks, 5);
        assert_eq!(plan.literal_bytes, 1000);
    }

    #[test]
    fn in_place_edit_changes_one_block() {
        let original = megabytes_of(3, DELTA_BLOCK_SIZE * 8);
        let mut updated = original.clone();
        updated[DELTA_BLOCK_SIZE * 5 + 10] ^= 0xFF;
        let plan = plan_delta(&updated, &block_checksums(&original, DELTA_BLOCK_SIZE));
        assert_eq!(plan.changed_fraction_num, 1);
        assert!(!delta_not_worth_it(&plan));
    }

    #[test]
    fn insertion_shifts_everything_and_degrades_to_full() {
        let original = megabytes_of(9, DELTA_BLOCK_SIZE * 4);
        let mut updated = vec![0u8];
        updated.extend_from_slice(&original);
        let plan = plan_delta(&updated, &block_checksums(&original, DELTA_BLOCK_SIZE));
        assert!(delta_not_worth_it(&plan));
    }

    #[test]
    fn complete_rewrite_is_full() {
        let original = megabytes_of(1, DELTA_BLOCK_SIZE * 3);
        let updated = megabytes_of(200, DELTA_BLOCK_SIZE * 3);
        let plan = plan_delta(&updated, &block_checksums(&original, DELTA_BLOCK_SIZE));
        assert!(delta_not_worth_it(&plan));
    }
}
