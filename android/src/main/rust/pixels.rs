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
