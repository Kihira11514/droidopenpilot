//! Host tests for Apple Silicon or Linux arm64. Also covered by PipelineTest on Android.
#[path = "../../main/rust/pixels.rs"]
mod kernels;
use kernels::*;

const PLANE: usize = 256 * 128;
const PAIR: usize = 12 * PLANE;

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
