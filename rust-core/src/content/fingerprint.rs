use sha2::{Digest, Sha512};
use std::fs;
use std::path::Path;

/// Computes both `(sha512_hex, curseforge_murmur2)` for a file on disk.
pub fn compute_file_fingerprints(path: &Path) -> anyhow::Result<(String, u32)> {
    let bytes = fs::read(path)?;

    let mut sha = Sha512::new();
    sha.update(&bytes);
    let sha512_hex = hex::encode(sha.finalize());

    let murmur2 = curseforge_murmur2(&bytes);
    Ok((sha512_hex, murmur2))
}

/// Official CurseForge MurmurHash2 (seed = 1) over whitespace-stripped bytes (skipping 9, 10, 13, 32).
pub fn curseforge_murmur2(raw: &[u8]) -> u32 {
    const M: u32 = 0x5bd1e995;
    const R: i32 = 24;

    let filtered: Vec<u8> = raw
        .iter()
        .copied()
        .filter(|&b| b != 9 && b != 10 && b != 13 && b != 32)
        .collect();

    let len = filtered.len();
    let mut h: u32 = 1 ^ (len as u32);

    let chunks = filtered.chunks_exact(4);
    let rem = chunks.remainder();

    for chunk in chunks {
        let mut k = u32::from_le_bytes([chunk[0], chunk[1], chunk[2], chunk[3]]);
        k = k.wrapping_mul(M);
        k ^= k >> R;
        k = k.wrapping_mul(M);

        h = h.wrapping_mul(M);
        h ^= k;
    }

    match rem.len() {
        3 => {
            h ^= (rem[2] as u32) << 16;
            h ^= (rem[1] as u32) << 8;
            h ^= rem[0] as u32;
            h = h.wrapping_mul(M);
        }
        2 => {
            h ^= (rem[1] as u32) << 8;
            h ^= rem[0] as u32;
            h = h.wrapping_mul(M);
        }
        1 => {
            h ^= rem[0] as u32;
            h = h.wrapping_mul(M);
        }
        _ => {}
    }

    h ^= h >> 13;
    h = h.wrapping_mul(M);
    h ^= h >> 15;
    h
}
