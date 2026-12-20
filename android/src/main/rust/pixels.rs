//! arm64 kernels. The JNI bridge checks array sizes, alignment and non-aliasing
//! before entry. No persistent pointers, allocation, unwinding or VM callbacks.
#![cfg_attr(not(test), no_std)]
use core::arch::aarch64::*;

const N: usize = 128 * 256;
const FRAME: usize = 6 * N;

#[cfg(not(test))]
#[panic_handler]
fn invariant_failure(_: &core::panic::PanicInfo<'_>) -> ! {
    // No panic is used for input errors. This is only for internal logic bugs.
    extern "C" {
        fn abort() -> !;
    }
    unsafe { abort() }
}

// Camera2 crop changes and calibration updates invalidate the gather table. Build it
// in place, once per distinct plane layout. Layout matches Projection.parameters:
// vehicle rotation, relative rotation, baseline, K, Brown-Conrady, mount, model cy/f.
#[no_mangle]
pub unsafe extern "C" fn road_map(
    params: *const f64,
    width: i32,
    height: i32,
    row: i32,
    pixel: i32,
    dst: *mut i32,
    n: usize,
) -> i32 {
    // SAFETY: JNI supplies a private array of 34 doubles and a separate aligned
    // writable direct buffer with exactly n integer entries.
    let p = &*(params as *const [f64; 34]);
    if width < 2
        || height < 2
        || row < 1
        || pixel < 1
        || (n != N && n != 4 * N)
        || i64::from(height - 1) * i64::from(row) + i64::from(width - 1) * i64::from(pixel)
            > i64::from(i32::MAX)
        || !p.iter().all(|x| x.is_finite())
        || p[21] <= 0.0
        || p[22] <= 0.0
        || p[31] <= 0.0
        || p[33] <= 0.0
    {
        return 0;
    }
    let table = core::slice::from_raw_parts_mut(dst, n);
    let step = if n == N { 2 } else { 1 };
    let dx = f64::from(step);
    let sample = |value: f64, size: i32| {
        // ARM FCVTNS has the same ties-to-even rounding as Math.rint.
        vcvtnd_s64_f64(value / dx).clamp(0, i64::from(size / step - 1)) as i32
    };
    for y in 0..256 / step {
        let ry = (f64::from(y * step) - p[32]) / p[33];
        let plane = if ry > 0.0 { ry / p[31] } else { 0.0 };
        for x in 0..512 / step {
            let rx = (f64::from(x * step) - 256.0) / p[33];
            let right = p[3] + p[4] * rx + p[5] * ry;
            let down = p[6] + p[7] * rx + p[8] * ry;
            let forward = p[0] + p[1] * rx + p[2] * ry;
            let ray = |j: usize| {
                p[9 + 3 * j] * right
                    + p[10 + 3 * j] * down
                    + p[11 + 3 * j] * forward
                    + p[18 + j] * plane
            };
            let z = ray(2);
            let u = ray(0) / z;
            let v = ray(1) / z;
            let r2 = u * u + v * v;
            let radial = 1.0 + r2 * (p[26] + r2 * (p[27] + r2 * p[28]));
            let uv = 2.0 * u * v;
            let a = u * radial + (p[29] * uv + p[30] * (r2 + 2.0 * u * u));
            let b = v * radial + (p[30] * uv + p[29] * (r2 + 2.0 * v * v));
            let sx = sample(p[23] + p[21] * a + p[25] * b, width);
            let sy = sample(p[24] + p[22] * b, height);
            let i = if n == N {
                (y * 256 + x) as usize
            } else {
                (2 * (x % 2) + y % 2) as usize * N + (y / 2 * 256 + x / 2) as usize
            };
            let Some(entry) = table.get_mut(i) else {
                return 0;
            };
            *entry = sy * row + sx * pixel;
        }
    }
    1
}

// SAFETY: src covers length bytes, map has n aligned i32 entries, dst has n writable bytes.
#[no_mangle]
pub unsafe extern "C" fn road_gather(
    src: *const u8,
    length: usize,
    map: *const i32,
    dst: *mut u8,
    n: usize,
) -> i32 {
    let bytes = core::slice::from_raw_parts(src, length);
    let indexes = core::slice::from_raw_parts(map, n);
    let output = core::slice::from_raw_parts_mut(dst, n);
    for (index, pixel) in indexes.iter().zip(output) {
        let Some(&value) = bytes.get(*index as usize) else {
            return 0;
        };
        *pixel = value;
    }
    1
}

#[inline(always)]
unsafe fn normalized(x: uint16x4_t) -> float32x4_t {
    let f = vcvtq_f32_u32(vmovl_u16(x));
    vmulq_n_f32(vsubq_f32(f, vdupq_n_f32(127.5)), 1.0 / 63.75)
}

// Transpose four planar channels into eight consecutive NHWC pixels.
#[inline(always)]
unsafe fn group(a: *const u8, b: *const u8, out: *mut f32) {
    let ab = vzip_u8(vld1_u8(a), vld1_u8(a.add(N)));
    let cd = vzip_u8(vld1_u8(b), vld1_u8(b.add(N)));
    let lo = vzip_u16(vreinterpret_u16_u8(ab.0), vreinterpret_u16_u8(cd.0));
    let hi = vzip_u16(vreinterpret_u16_u8(ab.1), vreinterpret_u16_u8(cd.1));
    for (i, pair) in [lo.0, lo.1, hi.0, hi.1].into_iter().enumerate() {
        let u = vmovl_u8(vreinterpret_u8_u16(pair));
        vst1q_f32(out.add(48 * i), normalized(vget_low_u16(u)));
        vst1q_f32(out.add(48 * i + 24), normalized(vget_high_u16(u)));
    }
}

// SAFETY: both inputs contain 2*FRAME bytes. Output is a separate 24*N float buffer.
// Old single-camera graphs consume unscaled byte values as planar f32, in time
// order. JNI validates the writable destination and the full pair for 'now'.
// Only the narrow image is read. Fixed-size slices allow auto-vectorization.
#[no_mangle]
pub unsafe extern "C" fn road_legacy(old: *const u8, now: *const u8, out: *mut f32) {
    let dst = core::slice::from_raw_parts_mut(out, 2 * FRAME);
    for (src, plane) in [old, now].into_iter().zip(dst.chunks_exact_mut(FRAME)) {
        let input = core::slice::from_raw_parts(src, FRAME);
        for (pixel, byte) in plane.iter_mut().zip(input) {
            *pixel = f32::from(*byte);
        }
    }
}

#[no_mangle]
pub unsafe extern "C" fn road_normalize(old: *const u8, now: *const u8, out: *mut f32) {
    for i in (0..N).step_by(8) {
        for eye in 0..2 {
            let a = old.add(eye * FRAME + i);
            let b = now.add(eye * FRAME + i);
            let p = out.add(i * 24 + eye * 12);
            group(a, a.add(2 * N), p);
            group(a.add(4 * N), b, p.add(4));
            group(b.add(2 * N), b.add(4 * N), p.add(8));
        }
    }
}

#[inline(always)]
unsafe fn centered(src: *const u8, bias: i16) -> int16x8_t {
    vsubq_s16(
        vreinterpretq_s16_u16(vmovl_u8(vld1_u8(src))),
        vdupq_n_s16(bias),
    )
}

#[inline(always)]
unsafe fn scale(v: int16x8_t, weight: i16) -> int32x4x2_t {
    int32x4x2_t(
        vmull_n_s16(vget_low_s16(v), weight),
        vmull_high_n_s16(v, weight),
    )
}

#[inline(always)]
unsafe fn add(a: int32x4x2_t, b: int32x4x2_t) -> int32x4x2_t {
    int32x4x2_t(vaddq_s32(a.0, b.0), vaddq_s32(a.1, b.1))
}

#[inline(always)]
unsafe fn interleave(a: int32x4x2_t, b: int32x4x2_t, bias: int32x4x2_t) -> uint8x16_t {
    let channel = |y| {
        let rgb = add(y, bias);
        vqmovun_s16(vcombine_s16(
            vshrn_n_s32::<8>(rgb.0),
            vshrn_n_s32::<8>(rgb.1),
        ))
    };
    let pairs = vzip_u8(channel(a), channel(b));
    vcombine_u8(pairs.0, pairs.1)
}

// The three read-only plane windows can share chroma storage. Never retain them
// after MediaCodec returns the image, or alias them with the destination.
#[repr(C)]
pub struct Plane {
    pub src: *const u8,
    pub len: usize,
    pub row: i32,
    pub pixel: i32,
}

#[no_mangle]
pub unsafe extern "C" fn road_recording(
    input: *const Plane,
    width: i32,
    height: i32,
    output: *mut u32,
    columns: i32,
    rows: i32,
    capacity: usize,
) -> i32 {
    if input.is_null()
        || output.is_null()
        || !(2..=16384).contains(&width)
        || !(2..=16384).contains(&height)
        || !(1..=960).contains(&columns)
        || !(1..=960).contains(&rows)
        || columns > width
        || rows > height
        || capacity != (columns * rows) as usize
    {
        return 0;
    }
    let src = &*(input as *const [Plane; 3]);
    for (i, p) in src.iter().enumerate() {
        let shift = usize::from(i != 0);
        let w = (width - 1) >> shift;
        let h = (height - 1) >> shift;
        if p.src.is_null()
            || p.pixel <= 0
            || p.row <= 0
            || i64::from(w) * i64::from(p.pixel) >= i64::from(p.row)
            || i64::from(h) * i64::from(p.row) + i64::from(w) * i64::from(p.pixel) >= p.len as i64
        {
            return 0;
        }
    }
    // Precompute horizontal nearest-neighbour samples once per frame, in the
    // *source* field of view. This never modifies the recurrent model inputs.
    let mut col = [0usize; 960];
    for (i, x) in col[..columns as usize].iter_mut().enumerate() {
        *x = (i * 2 + 1) * width as usize / (columns as usize * 2);
    }
    let dst = core::slice::from_raw_parts_mut(output, capacity);
    let clamp = |n: i32| ((n + 128) >> 8).clamp(0, 255) as u32;
    for j in 0..rows as usize {
        let start = j * columns as usize;
        let Some(line) = dst.get_mut(start..start + columns as usize) else {
            return 0;
        };
        let y = (j * 2 + 1) * height as usize / (rows as usize * 2);
        let plane = |p: &Plane, v: usize| p.src.add(v * p.row as usize);
        let a = plane(&src[0], y);
        let b = plane(&src[1], y / 2);
        let c = plane(&src[2], y / 2);
        for (pixel, &x) in line.iter_mut().zip(&col) {
            // Every sample, including the last column of an odd crop, is
            // bounded above by the bottom-right offset checked above.
            let l = (*a.add(x * src[0].pixel as usize) as i32 - 16) * 298;
            let u = *b.add((x / 2) * src[1].pixel as usize) as i32 - 128;
            let v = *c.add((x / 2) * src[2].pixel as usize) as i32 - 128;
            *pixel = 0xff000000
                | (clamp(l + 409 * v) << 16)
                | (clamp(l - 100 * u - 208 * v) << 8)
                | clamp(l + 516 * u);
        }
    }
    1
}

// SAFETY: src points at one complete FRAME in Y00, Y10, Y01, Y11, U, V order.
// dst is separate and covers 4*N little-endian Android ARGB pixels.
#[no_mangle]
pub unsafe extern "C" fn road_preview(src: *const u8, dst: *mut u8) {
    let round = int32x4x2_t(vdupq_n_s32(128), vdupq_n_s32(128));
    for i in (0..N).step_by(8) {
        let p = src.add(i);
        let u = centered(p.add(4 * N), 128);
        let v = centered(p.add(5 * N), 128);
        let red = add(scale(v, 409), round);
        let green = add(add(scale(u, -100), scale(v, -208)), round);
        let blue = add(scale(u, 516), round);
        for row in 0..2 {
            let left = scale(centered(p.add(row * N), 16), 298);
            let right = scale(centered(p.add((row + 2) * N), 16), 298);
            let bgra = uint8x16x4_t(
                interleave(left, right, blue),
                interleave(left, right, green),
                interleave(left, right, red),
                vdupq_n_u8(255),
            );
            vst4q_u8(
                dst.add(4 * ((i / 256) * 1024 + (i % 256) * 2 + row * 512)),
                bgra,
            );
        }
    }
}
