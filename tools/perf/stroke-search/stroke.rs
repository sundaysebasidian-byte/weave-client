// Prototype of the 161-sample connected stroke. Fixed size/window for the fixture only.
use std::sync::OnceLock;
const N: usize = 161;
static GRID: OnceLock<[[f32; 5]; N]> = OnceLock::new();

#[unsafe(no_mangle)]
pub unsafe extern "C" fn shape(phase: f32, radius: f32, out_x: *mut f32, out_y: *mut f32) {
    let grid = GRID.get_or_init(|| std::array::from_fn(|i| {
        let u = i as f32 / 160.;
        let q = (u - (0.5 - 0.3 / 2.)) / 0.3;
        let phi = if q > 0. && q < 1. { std::f32::consts::TAU * q } else { 0. };
        let (s, c) = (std::f32::consts::TAU * u * 0.8).sin_cos();
        let envelope = (std::f32::consts::PI * u).sin();
        [65. + 950. * u, phi.sin(), 1. - phi.cos(), s * envelope, c * envelope]
    }));
    let (s, c) = phase.sin_cos();
    for (i, &[x, dx, dy, sin, cos]) in grid.iter().enumerate() {
        *out_x.add(i) = x + radius * dx;
        *out_y.add(i) = 320. + 3. * (sin * c + cos * s) - radius * dy * 0.7;
    }
}
