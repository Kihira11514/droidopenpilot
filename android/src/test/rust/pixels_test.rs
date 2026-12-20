//! Host tests for Apple Silicon or Linux arm64. Also covered by PipelineTest on Android.
#[path = "../../main/rust/pixels.rs"]
mod kernels;
use kernels::*;

const PLANE: usize = 256 * 128;
const PAIR: usize = 12 * PLANE;

#[test]
fn recorded_frame_keeps_full_source_view_and_rejects_bad_crops() {
    let y = [16, 17, 235, 0, 63, 64, 65, 0, 70, 71, 72];
    let uv = [128u8, 128, 128, 128, 128, 128, 240, 120];
    let mut src = [
        Plane {
            src: y.as_ptr(),
            len: y.len(),
            row: 4,
            pixel: 1,
        },
        Plane {
            src: uv.as_ptr(),
            len: 8,
            row: 4,
            pixel: 2,
        },
        Plane {
            src: unsafe { uv.as_ptr().add(1) },
            len: 7,
            row: 4,
            pixel: 2,
        },
    ];
    let mut v = [0; 6];
    let convert = |p: &[Plane; 3], v: &mut [u32; 6]| unsafe {
        road_recording(p.as_ptr(), 3, 3, v.as_mut_ptr().add(1), 2, 2, 4)
    };
    assert_eq!(convert(&src, &mut v), 1);
    assert_eq!(v[1], 0xff000000);
    assert_eq!(v[2], 0xffffffff);
    assert_eq!(v[3], 0xff3f3f3f);
    assert_eq!(v[4] & 255, 255);
    assert_eq!((v[0], v[5]), (0, 0));
    src[2].len -= 1;
    v.fill(0);
    assert_eq!(convert(&src, &mut v), 0);
    assert_eq!(v, [0; 6]);
    src[2].len += 1;
    src[0].row = i32::MAX;
    assert_eq!(convert(&src, &mut v), 0);
}

#[test]
fn legacy_preserves_all_luma_chroma_values_and_skips_wide() {
    let old: Vec<u8> = (0..PAIR / 2).map(|i| (3 * i) as u8).collect();
    let now: Vec<u8> = (0..PAIR).map(|i| (5 * i + 7) as u8).collect();
    let mut buf = vec![-1f32; PAIR + 2];
    unsafe { road_legacy(old.as_ptr(), now.as_ptr(), buf.as_mut_ptr().add(1)) };
    for (i, v) in old.iter().chain(&now[..PAIR / 2]).enumerate() {
        assert_eq!(buf[i + 1], f32::from(*v));
    }
    assert_eq!(buf[0], -1.);
    assert_eq!(buf[PAIR + 1], -1.);
}

#[test]
fn calibrated_map_is_bounded_and_rounds_ties_even() {
    let mut p = [0.; 34];
    for i in [0, 4, 8, 9, 13, 17] {
        p[i] = 1.;
    }
    p[21..26].copy_from_slice(&[910., 910., 320.5, 240.5, 0.]);
    p[31..].copy_from_slice(&[1.22, 48., 910.]);
    let mut storage = vec![-1; 4 * PLANE + 2];
    let map = unsafe { storage.as_mut_ptr().add(1) };
    for (w, h, row, pixel, n) in [
        (0, 480, 640, 1, 4 * PLANE),
        (640, 480, i32::MAX, 1, PLANE),
        (640, 480, 640, 0, PLANE),
        (640, 480, 640, 1, PLANE - 1),
    ] {
        assert_eq!(unsafe { road_map(p.as_ptr(), w, h, row, pixel, map, n) }, 0);
    }
    assert!(storage.iter().all(|v| *v == -1));
    assert_eq!(
        unsafe { road_map(p.as_ptr(), 640, 480, 640, 1, map, 4 * PLANE) },
        1
    );
    let center = 1 + 24 * 256 + 128;
    assert_eq!(storage[center], 240 * 640 + 320);
    assert_eq!(storage[center + 2 * PLANE], 240 * 640 + 322);
    assert_eq!(storage[0], -1);
    assert_eq!(*storage.last().unwrap(), -1);
    p[27] = f64::NAN;
    assert_eq!(
        unsafe { road_map(p.as_ptr(), 640, 480, 640, 2, map, PLANE) },
        0
    );
}

#[test]
fn reject_indices_outside_the_plane() {
    let input = [4, 7, 2];
    let mut output = [0; 3];
    for (map, expected) in [
        ([2, 0, 1], 1),
        ([-1, 0, 0], 0),
        ([3, 0, 0], 0),
        ([i32::MAX, 1, 2], 0),
    ] {
        let ok = unsafe {
            road_gather(
                input.as_ptr(),
                input.len(),
                map.as_ptr(),
                output.as_mut_ptr(),
                output.len(),
            )
        };
        assert_eq!(ok, expected);
        assert_eq!(output, [2, 4, 7]);
    }
}

#[test]
fn every_float_matches_the_scalar_input() {
    let a: Vec<_> = (0..PAIR).map(|i| ((i / 101) ^ i) as u8).collect();
    let b: Vec<_> = (0..PAIR).map(|i| ((i / 73) ^ (i * 3)) as u8).collect();
    let mut output = vec![f32::NAN; 2 * PAIR];
    unsafe { road_normalize(a.as_ptr(), b.as_ptr(), output.as_mut_ptr()) };
    for (i, actual) in output.iter().enumerate() {
        let channel = i % 24;
        let plane = 6 * (channel / 12) + channel % 6;
        let src = if channel % 12 < 6 { &a } else { &b };
        let value = src[plane * PLANE + i / 24];
        assert_eq!(*actual, (value as f32 - 127.5) * (1.0 / 63.75));
    }
}

#[test]
fn preview_exact_with_guards() {
    let pixels: Vec<_> = (0..6 * PLANE).map(|i| ((i / 19) ^ i) as u8).collect();
    let mut output = vec![0xa5; 16 * PLANE + 32];
    unsafe { road_preview(pixels.as_ptr(), output[16..].as_mut_ptr()) };
    assert_eq!(&output[..16], &[0xa5; 16]);
    assert_eq!(&output[output.len() - 16..], &[0xa5; 16]);
    for i in 0..PLANE {
        let u = pixels[4 * PLANE + i] as i32 - 128;
        let v = pixels[5 * PLANE + i] as i32 - 128;
        for k in 0..4 {
            let y = 298 * (pixels[k * PLANE + i] as i32 - 16) + 128;
            let offset = 16 + 4 * (i / 256 * 1024 + i % 256 * 2 + (k & 1) * 512 + k / 2);
            let byte = |n: i32| ((y + n) >> 8).clamp(0, 255) as u8;
            assert_eq!(
                &output[offset..offset + 4],
                &[byte(516 * u), byte(-100 * u - 208 * v), byte(409 * v), 255]
            );
        }
    }
}
