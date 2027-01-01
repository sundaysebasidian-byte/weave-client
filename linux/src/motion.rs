//! Finite brand transition model adapted from this project's Android
//! HomeWeaveField. No timers or platform calls; the native UI owns frame delivery.
pub const OPEN_US: u64 = 1_700_000;
pub const CLOSE_US: u64 = 900_000;
#[derive(Clone, Copy, Debug)]
pub struct Motion {
    from: f64,
    to: f64,
    start_us: u64,
    duration_us: u64,
}
impl Default for Motion {
    fn default() -> Self { Self { from:0.0,to:0.0,start_us:0,duration_us:0 } }
}
fn cubic(a: f64,b: f64,t: f64) -> f64 {
    let u=1.0-t;
    3.0*u*u*t*a+3.0*u*t*t*b+t*t*t
}
fn easing(x: f64,opening: bool) -> f64 {
    if x<=0.0{return 0.0;} if x>=1.0{return 1.0;}
    // Android WeaveEasing(0.45,0.05,0.3,1) and FastOutSlowIn.
    let (x1,y1,x2,y2)=if opening {(0.45,0.05,0.3,1.0)}else{(0.4,0.0,0.2,1.0)};
    let (mut lo,mut hi)=(0.0,1.0);
    for _ in 0..22 {
        let t=(lo+hi)*0.5;
        if cubic(x1,x2,t)<x {lo=t;} else {hi=t;}
    }
    cubic(y1,y2,(lo+hi)*0.5)
}
impl Motion {
    pub fn sample(&self, now_us: u64) -> (f64,bool) {
        let elapsed=now_us.saturating_sub(self.start_us);
        if self.duration_us==0 || elapsed>=self.duration_us {return (self.to,false);}
        let fraction=elapsed as f64/self.duration_us as f64;
        (self.from+(self.to-self.from)*easing(fraction,self.to>self.from),true)
    }
    pub fn target(&self) -> bool { self.to==1.0 }
    /// Retarget from the actual current position, never jump on reversal.
    /// A full open/close uses the original Android duration; an interrupted
    /// partial return scales by remaining distance. Reduced motion snaps.
    pub fn retarget(&mut self,open: bool,now_us:u64,reduced:bool) {
        let to=if open {1.0}else{0.0};
        if reduced {
            *self=Self{from:to,to,start_us:now_us,duration_us:0};
            return;
        }
        if self.to==to {return;}
        let current=self.sample(now_us).0;
        let distance=(to-current).abs();
        let duration=if distance<1e-9 {0}else{
            ((if open {OPEN_US}else{CLOSE_US}) as f64*distance).round().max(120_000.0) as u64
        };
        *self=Self{from:current,to,start_us:now_us,duration_us:duration};
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test] fn full_transition_exact_endpoints_and_monotone() {
        let mut m=Motion::default();
        m.retarget(true,10,false);
        let mut last=0.0;
        for n in 0..=1000 {
            let (v,active)=m.sample(10+OPEN_US*n/1000);
            assert!(v>=last && v<=1.0);
            assert_eq!(active,n<1000);
            last=v;
        }
        assert_eq!(m.sample(10+OPEN_US),(1.0,false));
        m.retarget(false,10+OPEN_US,false);
        last=1.0;
        for n in 0..=1000 {
            let (v,active)=m.sample(10+OPEN_US+CLOSE_US*n/1000);
            assert!(v<=last && v>=0.0);
            assert_eq!(active,n<1000);
            last=v;
        }
        assert_eq!(m.sample(10+OPEN_US+CLOSE_US),(0.0,false));
    }
    #[test] fn reversal_preserves_position_and_reduced_motion_snaps() {
        let mut m=Motion::default();
        m.retarget(true,0,false);
        let before=m.sample(600_000).0;
        assert!(before>0.0&&before<1.0);
        m.retarget(false,600_000,false);
        assert_eq!(m.sample(600_000).0,before);
        let lower=m.sample(700_000).0;
        assert!(lower<before);
        m.retarget(true,700_000,false);
        assert_eq!(m.sample(700_000).0,lower);
        m.retarget(true,710_000,true);
        assert_eq!(m.sample(710_000),(1.0,false));
        m.retarget(false,710_000,true);
        assert_eq!(m.sample(710_000),(0.0,false));
    }
}
